"""Read-only query/read/context adapter for a portable LifeOS knowledge archive."""
import base64
import hashlib
import json
import zipfile
from datetime import date
from pathlib import Path, PurePosixPath

from knowledge_errors import KnowledgeError


TYPE_LABELS = {
    "capture": "随手记", "journal": "人工日记", "source": "原文资料",
    "daily_event": "生活活动", "finance_manual_record": "手动收支",
    "finance_ledger_event": "已整理账本", "collection": "物品与足迹",
    "memory": "已确认记忆", "project": "项目", "task": "任务",
    "manual_activity": "手动活动", "manictime": "ManicTime观测",
    "steam": "Steam快照", "source_file": "原文件登记",
}
ALLOWED_TYPES = set(TYPE_LABELS)


def _error(code, message, **extra):
    return KnowledgeError({"code": code, "message": message, **extra})


def _json_bytes(data, label):
    try:
        return json.loads(data.decode("utf-8"))
    except (UnicodeError, ValueError) as exc:
        raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"Invalid UTF-8 JSON in {label}") from exc


def _safe_member(value):
    if not isinstance(value, str) or not value or "\\" in value or "\x00" in value:
        raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Archive member path is invalid")
    path = PurePosixPath(value)
    if path.is_absolute() or path.as_posix() != value or any(part in ("", ".", "..") for part in path.parts):
        raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Archive member path is unsafe")
    return path.as_posix()


def _check_unicode(value):
    if isinstance(value, str):
        try:
            value.encode("utf-8", errors="strict")
        except UnicodeError as exc:
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Archive contains an invalid Unicode string") from exc
    elif isinstance(value, dict):
        for key, item in value.items():
            _check_unicode(key)
            _check_unicode(item)
    elif isinstance(value, list):
        for item in value:
            _check_unicode(item)


def _utf16_len(value):
    return len(value.encode("utf-16-le", errors="strict")) // 2


def _utf16_index(value, units):
    """Map a UTF-16 offset to a Python index, rejecting surrogate-pair interiors."""
    if not isinstance(units, int) or units < 0:
        raise _error("KNOWLEDGE_INVALID_TEXT_BOUNDARY", "start must be a non-negative UTF-16 offset")
    used = 0
    for index, char in enumerate(value):
        width = 2 if ord(char) > 0xFFFF else 1
        if used == units:
            return index
        if used < units < used + width:
            raise _error("KNOWLEDGE_INVALID_TEXT_BOUNDARY", "start splits a Unicode surrogate pair")
        used += width
    if used == units:
        return len(value)
    raise _error("KNOWLEDGE_INVALID_TEXT_BOUNDARY", "start is beyond the end of the text")


def _slice_utf16(value, start, maximum):
    if not isinstance(maximum, int) or maximum < 1:
        raise _error("KNOWLEDGE_CHAR_LIMIT", "max_chars must be at least 1")
    begin = _utf16_index(value, start)
    used = 0
    end = begin
    for index in range(begin, len(value)):
        width = 2 if ord(value[index]) > 0xFFFF else 1
        if used + width > maximum:
            if used == 0:
                raise _error("KNOWLEDGE_CHAR_LIMIT", "max_chars cannot fit the next Unicode character")
            break
        used += width
        end = index + 1
    return value[begin:end], start + used


def _json_size(value):
    return _utf16_len(json.dumps(value, ensure_ascii=False, separators=(",", ":")))


def _commonmark_ascii_unescape(value):
    punctuation = set(r'!"#$%&\'()*+,-./:;<=>?@[\\]^_`{|}~')
    result, index = [], 0
    while index < len(value):
        if value[index] == "\\" and index + 1 < len(value) and value[index + 1] in punctuation:
            result.append(value[index + 1])
            index += 2
        else:
            result.append(value[index])
            index += 1
    return "".join(result)


def _matches_query(row, q):
    search_text = row.get("query_search_text")
    unescaped = row.get("query_search_unescaped")
    if isinstance(search_text, str):
        if q.lower() in search_text.lower():
            return True
        return isinstance(unescaped, str) and _commonmark_ascii_unescape(q).lower() in unescaped.lower()
    # Older archives predate canonical search projections. Keep a narrow fallback and
    # report the weaker scope in query.coverage instead of claiming online equivalence.
    title_body = "\n".join(value for value in (row.get("title"), row.get("text")) if isinstance(value, str))
    return q.lower() in title_body.lower()


class KnowledgeArchiveClient:
    """Load archive snapshots only; never extracts files or opens a network connection."""
    METHODS = {"query", "read", "context", "relations", "capabilities"}

    def __init__(self, archive_path):
        self.path = Path(archive_path).expanduser().resolve(strict=True)
        self._zip = None
        if self.path.is_dir():
            self.root = self.path
            self._read_member = self._read_directory_member
        elif self.path.is_file() and zipfile.is_zipfile(self.path):
            self.root = None
            self._zip = zipfile.ZipFile(self.path, "r")
            names = [info.filename for info in self._zip.infolist() if not info.is_dir()]
            if len(names) != len(set(names)):
                self._zip.close()
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "ZIP contains duplicate file paths")
            self._zip_names = set(names)
            self._read_member = self._read_zip_member
        else:
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Archive must be a ZIP file or a directory")
        try:
            self.manifest = self._load_manifest()
            self.archive_id = str(self.manifest["archive_id"])
            self.as_of = str(self.manifest.get("snapshot", {}).get("as_of", self.archive_id))
            self.coverage = self.manifest.get("coverage", {})
            self.issues_count = int(self.manifest.get("counts", {}).get("issues", 0))
            self.asset_status_counts = self.manifest.get("asset_status_counts", {})
            self.records = self._load_jsonl("records.jsonl", required=True)
            records_hash = self.declared_files["records.jsonl"].get("sha256")
            if not records_hash:
                records_hash = hashlib.sha256(self._read_member("records.jsonl")).hexdigest()
            relations_hash = self.declared_files.get("edges.jsonl", {}).get("sha256")
            snapshot = self.manifest.get("snapshot", {})
            self.snapshot_token = hashlib.sha256(json.dumps(
                {"as_of": snapshot.get("as_of"), "records_sha256": records_hash,
                 "edges_sha256": relations_hash},
                sort_keys=True, ensure_ascii=False, separators=(",", ":")
            ).encode("utf-8")).hexdigest()
            self.history = self._load_jsonl("history.jsonl", required=True)
            self.assets = self._load_jsonl("assets.jsonl", required=True)
            self.issues = self._load_jsonl("issues.jsonl", required=True)
            relation_info = self.manifest.get("relations")
            self.relation_info = relation_info if isinstance(relation_info, dict) else {}
            claims_relations = isinstance(relation_info, dict) and relation_info.get("supported") is True
            if claims_relations and (relation_info.get("file") != "edges.jsonl"
                                     or relation_info.get("schema_version") != 1
                                     or relation_info.get("scope") != "current_explicit_links"
                                     or relation_info.get("history") != "unavailable"
                                     or "edges.jsonl" not in self.declared_files
                                     or not self._member_exists("edges.jsonl")):
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Manifest relation projection is incomplete")
            self.relations_supported = claims_relations
            self.edges = self._load_jsonl("edges.jsonl", required=True) if self.relations_supported else []
            if self.relations_supported:
                edge_file = self.declared_files["edges.jsonl"]
                if (not isinstance(edge_file.get("bytes"), int)
                        or not isinstance(edge_file.get("sha256"), str)
                        or len(edge_file["sha256"]) != 64):
                    raise _error("KNOWLEDGE_ARCHIVE_INVALID", "edges.jsonl must declare byte count and SHA-256")
                if self.manifest.get("counts", {}).get("edges") != len(self.edges):
                    raise _error("KNOWLEDGE_ARCHIVE_INVALID", "manifest edge count differs from edges.jsonl")
                edge_ids = set()
                for number, edge in enumerate(self.edges, 1):
                    edge_id = edge.get("id")
                    if (not isinstance(edge_id, str) or not edge_id or edge_id in edge_ids
                            or not isinstance(edge.get("relationship"), str)
                            or edge.get("direction") != "out"
                            or not isinstance(edge.get("source"), dict) or not isinstance(edge.get("target"), dict)):
                        raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"edges.jsonl:{number} has an invalid edge shape")
                    edge_ids.add(edge_id)
                    for endpoint_name in ("source", "target"):
                        endpoint = edge[endpoint_name]
                        reference = endpoint.get("reference")
                        if (not isinstance(reference, dict) or reference.get("type") not in ALLOWED_TYPES
                                or not isinstance(reference.get("id"), str)
                                or (reference.get("version") is not None and not isinstance(reference.get("version"), str))
                                or endpoint.get("archive_state") not in ("included", "outside_archive")):
                            raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"edges.jsonl:{number} has an invalid endpoint")
            self._current = {}
            self._versions = {}
            self._history_by_identity = {}
            self._ambiguous_versions = set()
            self._validate_rows()
            self._apply_ambiguity_issues()
            self._validate_asset_paths()
        except Exception:
            self.close()
            raise

    def close(self):
        if self._zip is not None:
            self._zip.close()

    def _load_manifest(self):
        try:
            value = _json_bytes(self._read_member("manifest.json"), "manifest.json")
        except (OSError, KeyError, zipfile.BadZipFile) as exc:
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "manifest.json is missing or unreadable") from exc
        if (not isinstance(value, dict) or value.get("format") != "djlife-knowledge-archive"
                or value.get("schema_version") != 1 or not isinstance(value.get("archive_id"), str)
                or not isinstance(value.get("files"), list)):
            raise _error("KNOWLEDGE_ARCHIVE_UNSUPPORTED", "Unsupported knowledge archive manifest")
        declared = {}
        for entry in value["files"]:
            if not isinstance(entry, dict):
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "manifest files entries must be objects")
            name = _safe_member(entry.get("path"))
            if name in declared:
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "manifest contains duplicate file paths")
            declared[name] = entry
        self.declared_files = declared
        for required in ("records.jsonl", "history.jsonl", "assets.jsonl", "issues.jsonl",
                         "tools/knowledge_client.py", "tools/knowledge_archive.py",
                         "tools/knowledge_errors.py", "tools/knowledge_mcp.py"):
            if required not in declared:
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"{required} is not declared by the manifest")
            if not self._member_exists(required):
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"{required} is missing from the archive")
            if required.startswith("tools/"):
                self._verify_declared_file(required)
        return value

    def _verify_declared_file(self, name):
        data = self._read_member(name)
        declared = self.declared_files[name]
        if declared.get("bytes") is not None and len(data) != declared["bytes"]:
            raise _error("KNOWLEDGE_ARCHIVE_INTEGRITY", f"{name} byte count differs from manifest")
        expected_hash = declared.get("sha256")
        if expected_hash and hashlib.sha256(data).hexdigest() != expected_hash:
            raise _error("KNOWLEDGE_ARCHIVE_INTEGRITY", f"{name} hash differs from manifest")

    def _member_exists(self, name):
        name = _safe_member(name)
        if self._zip is not None:
            return name in self._zip_names
        candidate = (self.root / Path(*PurePosixPath(name).parts)).resolve(strict=False)
        try:
            candidate.relative_to(self.root)
        except ValueError:
            return False
        return candidate.is_file()

    def _read_directory_member(self, name):
        name = _safe_member(name)
        candidate = (self.root / Path(*PurePosixPath(name).parts)).resolve(strict=True)
        try:
            candidate.relative_to(self.root)
        except ValueError as exc:
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Archive path escapes its directory") from exc
        if not candidate.is_file():
            raise FileNotFoundError(name)
        return candidate.read_bytes()

    def _read_zip_member(self, name):
        name = _safe_member(name)
        return self._zip.read(name)

    def _load_jsonl(self, name, required=False):
        try:
            data = self._read_member(name)
        except (OSError, KeyError, zipfile.BadZipFile) as exc:
            if not required:
                return []
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"{name} is missing or unreadable") from exc
        declared = self.declared_files[name]
        expected_size = declared.get("bytes")
        expected_hash = declared.get("sha256")
        if expected_size is not None and len(data) != expected_size:
            raise _error("KNOWLEDGE_ARCHIVE_INTEGRITY", f"{name} byte count differs from manifest")
        if expected_hash and hashlib.sha256(data).hexdigest() != expected_hash:
            raise _error("KNOWLEDGE_ARCHIVE_INTEGRITY", f"{name} hash differs from manifest")
        rows = []
        for number, line in enumerate(data.splitlines(), 1):
            if not line.strip():
                continue
            row = _json_bytes(line, f"{name}:{number}")
            if not isinstance(row, dict):
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", f"{name}:{number} must be a JSON object")
            _check_unicode(row)
            rows.append(row)
        return rows

    def _validate_rows(self):
        current_identities = set()
        for row in self.records:
            key = self._row_key(row)
            if row.get("version_state") != "current":
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "records.jsonl rows must be current versions")
            if key[:2] in current_identities:
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "records.jsonl contains duplicate identities")
            current_identities.add(key[:2])
            self._current[key] = row
            self._versions[key] = row
        for row in self.history:
            key = self._row_key(row)
            if row.get("version_state") != "historical":
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "history.jsonl rows must be historical versions")
            prior = self._versions.get(key)
            if prior is not None and prior.get("content_hash") != row.get("content_hash"):
                self._ambiguous_versions.add(key)
                self._versions.pop(key, None)
            elif key not in self._ambiguous_versions:
                self._versions.setdefault(key, row)
            self._history_by_identity.setdefault(key[:2], []).append(row)
        declared_types = set(self.manifest.get("types", []))
        if not declared_types.issubset(ALLOWED_TYPES):
            raise _error("KNOWLEDGE_ARCHIVE_UNSUPPORTED", "Manifest lists an unsupported record type")
        if any(row["type"] not in declared_types for row in self._versions.values()):
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "A record type is absent from manifest.types")

    def _apply_ambiguity_issues(self):
        for issue in self.issues:
            reference = issue.get("reference")
            if issue.get("code") != "HISTORY_VERSION_AMBIGUOUS" or not isinstance(reference, dict):
                continue
            key = (reference.get("type"), reference.get("id"), reference.get("version"))
            if all(isinstance(value, str) for value in key):
                self._ambiguous_versions.add(key)
                self._versions.pop(key, None)

    def _validate_asset_paths(self):
        descriptors = list(self.assets)
        for row in self._versions.values():
            descriptors.extend(asset for asset in row.get("assets", []) if isinstance(asset, dict))
        for asset in descriptors:
            if asset.get("status") == "included":
                if not self._member_exists(_safe_member(asset.get("archive_path"))):
                    raise _error("KNOWLEDGE_ARCHIVE_INVALID", "An included asset is missing from the archive")

    @staticmethod
    def _row_key(row):
        ref = row.get("reference")
        if not isinstance(ref, dict):
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "archive row has no reference identity")
        kind, identity, version = ref.get("type"), ref.get("id"), ref.get("version")
        if kind not in ALLOWED_TYPES or not isinstance(identity, str) or not isinstance(version, str):
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "archive row reference is malformed")
        if row.get("type") != kind or row.get("id") != identity or row.get("version") != version:
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "archive row identity fields do not match reference")
        return kind, identity, version

    def call(self, method, payload=None):
        if method not in self.METHODS:
            raise ValueError("Unsupported knowledge method")
        payload = payload or {}
        if not isinstance(payload, dict):
            raise _error("KNOWLEDGE_INVALID_REQUEST", "request must be an object")
        return getattr(self, "_" + method)(payload)

    def _capabilities(self, _payload):
        records = self.records
        types = []
        for kind in self.manifest.get("types", []):
            if kind not in ALLOWED_TYPES:
                continue
            selected = [row for row in records if row["type"] == kind]
            types.append({"type": kind, "label": TYPE_LABELS[kind], "supported": True,
                          "count": len(selected), "available_count": sum(bool(row.get("available")) for row in selected),
                          "coverage": self.coverage.get("history", "archive_snapshot")})
        return {"schema_version": 1, "mode": "offline_archive", "archive_id": self.archive_id,
                "snapshot": self.manifest.get("snapshot"), "types": types,
                "unsupported": self.coverage.get("unsupported", []),
                "supported_matches": ["literal"],
                "coverage": self.coverage, "counts": self.manifest.get("counts", {}),
                "asset_status_counts": self.asset_status_counts, "issues_count": self.issues_count,
                "vault_link_counts": self.manifest.get("vault_link_counts", {}),
                "relations": {"supported": self.relations_supported,
                              "scope": "current_explicit_links" if self.relations_supported else None,
                              "history": "unavailable" if self.relations_supported else None,
                              "edge_count": self.manifest.get("counts", {}).get("edges") if self.relations_supported else None,
                              "outside_archive_endpoints": self.relation_info.get("outside_archive_endpoints")
                              if self.relations_supported else None,
                              "reason": None if self.relations_supported else "KNOWLEDGE_RELATIONS_UNSUPPORTED"},
                "history_access": "exact_version_read_only"}

    @staticmethod
    def _reference_key(reference):
        return (reference.get("type"), reference.get("id"), reference.get("version"))

    def _relation_anchor(self, row, current=None, explicit_version=False):
        reference = row["reference"]
        is_current = row["version"] == (current or row)["version"]
        return {"reference": reference, "title": row.get("title"), "date": row.get("date"),
                "date_basis": row.get("date_basis"), "available": bool(row.get("available")),
                "current_reference": (current or row)["reference"],
                "current_available": bool((current or row).get("available")),
                "version_current": is_current,
                "version_basis": "recorded" if explicit_version or not is_current else "current_lookup",
                "recorded_version": row["version"] if explicit_version or not is_current else None,
                "source_review_state": row.get("source_review_state")}

    def _relations(self, payload):
        if not self.relations_supported:
            raise _error("KNOWLEDGE_RELATIONS_UNSUPPORTED",
                         "This archive does not contain a complete explicit relation projection")
        anchor = payload.get("anchor")
        if not isinstance(anchor, dict) or anchor.get("type") not in ALLOWED_TYPES or not isinstance(anchor.get("id"), str):
            raise _error("KNOWLEDGE_INVALID_REFERENCE", "anchor.type and anchor.id are required")
        direction = payload.get("direction", "both")
        if direction not in ("in", "out", "both"):
            raise _error("KNOWLEDGE_INVALID_REQUEST", "direction must be in, out, or both")
        types = payload.get("types")
        if types is not None and (not isinstance(types, list)
                                  or any(not isinstance(kind, str) or kind not in ALLOWED_TYPES for kind in types)):
            raise _error("KNOWLEDGE_INVALID_REQUEST", "types contains an unsupported type")
        types = sorted(set(types or []))
        include_unavailable = payload.get("include_unavailable", False)
        if not isinstance(include_unavailable, bool):
            raise _error("KNOWLEDGE_INVALID_REQUEST", "include_unavailable must be a boolean")
        limit = payload.get("limit", 20)
        if isinstance(limit, bool) or not isinstance(limit, int) or not 1 <= limit <= 50:
            raise _error("KNOWLEDGE_INVALID_REQUEST", "limit must be between 1 and 50")
        requested_version = anchor.get("version")
        if requested_version is not None and not isinstance(requested_version, str):
            raise _error("KNOWLEDGE_INVALID_REFERENCE", "anchor.version must be a string")
        if requested_version == "":
            raise _error("KNOWLEDGE_INVALID_REFERENCE", "anchor.version must not be blank")

        identity = (anchor["type"], anchor["id"])
        current = next((row for key, row in self._current.items() if key[:2] == identity), None)
        if current is None:
            raise _error("KNOWLEDGE_REFERENCE_NOT_FOUND", "Anchor is not present in this archive")
        if requested_version is not None and requested_version != current["version"]:
            archived_history = self._versions.get((anchor["type"], anchor["id"], requested_version))
            if archived_history is None:
                archived_history = {"reference": {"type": anchor["type"], "id": anchor["id"],
                                                  "version": requested_version},
                                    "type": anchor["type"], "id": anchor["id"], "version": requested_version,
                                    "title": "历史版本未留存", "date": None, "date_basis": "unknown",
                                    "available": False, "source_review_state": "unavailable"}
            return {"anchor": self._relation_anchor(archived_history, current, explicit_version=True),
                    "current_anchor": self._relation_anchor(current),
                    "state": "history_unavailable", "items": [], "total": 0, "counts": {},
                    "has_more": False, "next_cursor": None, "as_of": self.as_of,
                    "coverage": {"complete": False, "scope": "historical_relation_state",
                                 "reason": "relation_history_not_retained", "snapshot": self.archive_id}}
        anchor_row = current
        anchor_reference = anchor_row["reference"]
        criteria = {"archive_id": self.archive_id, "snapshot": self.snapshot_token,
                    "anchor": anchor_reference, "direction": direction, "types": types,
                    "include_unavailable": include_unavailable}
        fingerprint = hashlib.sha256(json.dumps(criteria, sort_keys=True, ensure_ascii=False,
                                                separators=(",", ":")).encode("utf-8")).hexdigest()
        offset = self._decode_relations_cursor(payload.get("cursor"), fingerprint)
        selected, excluded_unavailable = [], 0
        anchor_result = self._relation_anchor(anchor_row, explicit_version=requested_version is not None)
        for edge in self.edges:
            source, target = edge.get("source"), edge.get("target")
            if not isinstance(source, dict) or not isinstance(target, dict):
                continue
            source_ref, target_ref = source.get("reference"), target.get("reference")
            if not isinstance(source_ref, dict) or not isinstance(target_ref, dict):
                continue
            source_match = (source_ref.get("type"), source_ref.get("id")) == (anchor_reference.get("type"), anchor_reference.get("id"))
            target_match = (target_ref.get("type"), target_ref.get("id")) == (anchor_reference.get("type"), anchor_reference.get("id"))
            if source_match and target_match:
                relative, neighbor = ("in", source) if direction == "in" else ("out", target)
            elif source_match:
                relative, neighbor = "out", target
            elif target_match:
                relative, neighbor = "in", source
            else:
                continue
            if direction != "both" and relative != direction:
                continue
            neighbor_ref = neighbor.get("reference", {})
            if types and neighbor_ref.get("type") not in types:
                continue
            # outside_archive only means this package did not include the target;
            # it does not mean the target was deleted or unavailable at source.
            unavailable = source.get("available") is False or target.get("available") is False
            if unavailable and not include_unavailable:
                excluded_unavailable += 1
                continue
            item = dict(edge)
            item["direction"] = relative
            selected.append(item)
        selected.sort(key=lambda edge: str(edge.get("id", "")))
        total = len(selected)
        if offset > total:
            raise _error("KNOWLEDGE_CURSOR_STALE", "Archive relation cursor is outside the result set")
        items = selected[offset:offset + limit]
        next_offset = offset + len(items)
        has_more = next_offset < total
        next_cursor = self._encode_cursor(fingerprint, next_offset) if has_more else None
        counts = {}
        for edge in selected:
            relationship = edge.get("relationship")
            if isinstance(relationship, str):
                counts[relationship] = counts.get(relationship, 0) + 1
        return {"anchor": anchor_result, "state": "current", "items": items,
                "total": total, "counts": counts, "has_more": has_more, "next_cursor": next_cursor,
                "as_of": self.as_of,
                "coverage": {"complete": True, "scope": "current_explicit_links",
                             "version_scope": "archive_snapshot_current_relation_state_with_recorded_evidence_versions",
                             "excluded_unavailable": excluded_unavailable, "inference": False,
                             "recursive": False, "snapshot": self.archive_id}}

    def _query(self, payload):
        q = payload.get("q", "")
        if not isinstance(q, str):
            raise _error("KNOWLEDGE_INVALID_QUERY", "q must be a string")
        q = q.strip()
        if _utf16_len(q) > 200:
            raise _error("KNOWLEDGE_LIMIT", "q must contain at most 200 characters")
        match = payload.get("match")
        if match is None:
            match = "literal"
        if not isinstance(match, str) or match not in ("literal", "semantic", "hybrid"):
            raise _error("KNOWLEDGE_MATCH_UNSUPPORTED", "unknown match mode; expected literal, semantic, or hybrid")
        if match != "literal":
            raise _error("KNOWLEDGE_MATCH_UNSUPPORTED", "offline archives support literal matching only")
        kinds = payload.get("types")
        if kinds is not None and (not isinstance(kinds, list)
                                  or any(not isinstance(kind, str) or kind not in ALLOWED_TYPES for kind in kinds)):
            raise _error("KNOWLEDGE_INVALID_QUERY", "types contains an unsupported type")
        kinds = sorted(set(kinds or []))
        start_date, end_date = payload.get("from"), payload.get("to")
        parsed_start = parsed_end = None
        try:
            if start_date is not None:
                if not isinstance(start_date, str):
                    raise ValueError
                parsed_start = date.fromisoformat(start_date)
                if parsed_start.isoformat() != start_date:
                    raise ValueError
            if end_date is not None:
                if not isinstance(end_date, str):
                    raise ValueError
                parsed_end = date.fromisoformat(end_date)
                if parsed_end.isoformat() != end_date:
                    raise ValueError
        except (TypeError, ValueError) as exc:
            raise _error("KNOWLEDGE_INVALID_QUERY", "from/to must be ISO dates") from exc
        if parsed_start is not None and parsed_end is not None and parsed_start > parsed_end:
            raise _error("INVALID_DATE_RANGE", "from must not be after to")
        include_undated = payload.get("include_undated", True)
        include_unavailable = payload.get("include_unavailable", False)
        if not isinstance(include_undated, bool) or not isinstance(include_unavailable, bool):
            raise _error("KNOWLEDGE_INVALID_QUERY", "include flags must be booleans")
        limit = payload.get("limit", 20)
        budget = payload.get("budget_chars", 12000)
        if not isinstance(limit, int) or not 1 <= limit <= 50:
            raise _error("KNOWLEDGE_INVALID_QUERY", "limit must be between 1 and 50")
        if not isinstance(budget, int) or not 256 <= budget <= 50000:
            raise _error("KNOWLEDGE_INVALID_QUERY", "budget_chars must be between 256 and 50000")
        criteria = {"q": q, "match": match, "types": kinds, "from": start_date, "to": end_date,
                    "include_undated": include_undated, "include_unavailable": include_unavailable}
        fingerprint = hashlib.sha256(json.dumps(criteria, sort_keys=True, ensure_ascii=False).encode("utf-8")).hexdigest()
        offset = self._decode_cursor(payload.get("cursor"), fingerprint)
        # Match online semantics: query current retained records only. Real old
        # revisions remain available through an exact-version read, not a second index.
        haystack = [row for row in self.records
                    if (not kinds or row["type"] in kinds)
                    and (include_unavailable or row.get("available", True))
                    and (include_undated or row.get("date") is not None)
                    and (start_date is None or row.get("date") is None or row.get("date") >= start_date)
                    and (end_date is None or row.get("date") is None or row.get("date") <= end_date)
                    and (not q or _matches_query(row, q))]
        haystack.sort(key=lambda row: (row.get("date") is None, -(int(str(row.get("date", "0001-01-01")).replace("-", "")) if row.get("date") else 0), row["type"], row["id"], row["version"]))
        total = len(haystack)
        page, used, returned = [], 0, 0
        candidate_count = min(limit, max(0, total - offset))
        while returned < candidate_count:
            row = haystack[offset + returned]
            remaining = budget - used
            if page and remaining <= 0:
                break
            item = self._query_item(row)
            text = row.get("text", "")
            if not isinstance(text, str):
                raise _error("KNOWLEDGE_ARCHIVE_INVALID", "record text must be a string")
            base_excerpt, _ = _slice_utf16(text, 0, 500)
            excerpt_limit = min(max(remaining, 0), 500)
            excerpt = ""
            if excerpt_limit:
                excerpt, _ = _slice_utf16(base_excerpt, 0, excerpt_limit)
            item["excerpt"] = excerpt
            item["truncated"] = (_utf16_len(base_excerpt) < _utf16_len(text)
                                 or _utf16_len(excerpt) < _utf16_len(base_excerpt))
            page.append(item)
            used += _utf16_len(excerpt)
            returned += 1
        if offset > total:
            raise _error("KNOWLEDGE_CURSOR_STALE", "Archive cursor offset is outside the result set")
        next_offset = offset + returned
        next_cursor = self._encode_cursor(fingerprint, next_offset) if next_offset < total else None
        return {"as_of": self.as_of, "items": page, "total": total,
                "counts": {kind: sum(row["type"] == kind for row in haystack) for kind in sorted({r["type"] for r in haystack})},
                "next_cursor": next_cursor, "has_more": next_cursor is not None,
                "omitted_budget": candidate_count - returned,
                "coverage": {"scope": "archive_snapshot",
                             "match": "literal",
                             "match_detail": "lowercase substring over archived query_search_text and CommonMark ASCII-unescaped projection",
                             "supported_matches": ["literal"],
                             "budget_scope": "excerpt_chars",
                             "legacy_fallback": any(not isinstance(row.get("query_search_text"), str) for row in self.records),
                             "history_query": "unsupported", "history_read": "exact_version_only",
                             "archive_id": self.archive_id}}

    def _query_item(self, row):
        item = {key: row.get(key) for key in ("type", "id", "version", "title", "date", "date_basis",
                                                    "available", "current_available", "evidence_class",
                                                    "source_review_state", "content_hash", "source_locator") if key in row}
        item["reference"] = row["reference"]
        item["truncated"] = False
        return item

    def _encode_cursor(self, fingerprint, offset):
        raw = json.dumps({"archive_id": self.archive_id, "snapshot": self.snapshot_token,
                          "filter": fingerprint, "offset": offset},
                         separators=(",", ":")).encode("utf-8")
        return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")

    def _decode_cursor(self, cursor, fingerprint):
        if cursor is None:
            return 0
        try:
            raw = base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4))
            value = json.loads(raw.decode("utf-8"))
            if (value.get("archive_id") != self.archive_id
                    or value.get("snapshot") != self.snapshot_token
                    or value.get("filter") != fingerprint):
                raise ValueError
            offset = value.get("offset")
            if not isinstance(offset, int) or offset < 0:
                raise ValueError
            return offset
        except (ValueError, UnicodeError, AttributeError, TypeError) as exc:
            raise _error("KNOWLEDGE_CURSOR_STALE", "Archive cursor is invalid or belongs to another query") from exc

    def _decode_relations_cursor(self, cursor, fingerprint):
        if cursor is None:
            return 0
        if not isinstance(cursor, str):
            raise _error("KNOWLEDGE_INVALID_CURSOR", "Relation cursor must be a string or null")
        try:
            raw = base64.urlsafe_b64decode(cursor + "=" * (-len(cursor) % 4))
            value = json.loads(raw.decode("utf-8"))
            if value.get("archive_id") != self.archive_id or value.get("snapshot") != self.snapshot_token:
                raise _error("KNOWLEDGE_CURSOR_STALE", "Relation cursor belongs to a different archive snapshot")
            if value.get("filter") != fingerprint:
                raise _error("KNOWLEDGE_INVALID_CURSOR", "Relation cursor does not match anchor or filters")
            offset = value.get("offset")
            if isinstance(offset, bool) or not isinstance(offset, int) or offset < 0:
                raise _error("KNOWLEDGE_INVALID_CURSOR", "Relation cursor offset is invalid")
            return offset
        except KnowledgeError:
            raise
        except (ValueError, UnicodeError, AttributeError, TypeError) as exc:
            raise _error("KNOWLEDGE_INVALID_CURSOR", "Relation cursor is malformed") from exc

    def _read(self, payload):
        kind, identity = payload.get("type"), payload.get("id")
        if kind not in ALLOWED_TYPES or not isinstance(identity, str):
            raise _error("KNOWLEDGE_INVALID_REFERENCE", "type and id are required")
        version = payload.get("version")
        row = self._current.get((kind, identity, version)) if version is not None else None
        if version is None:
            row = next((record for key, record in self._current.items() if key[:2] == (kind, identity)), None)
        else:
            row = self._versions.get((kind, identity, str(version)))
        if row is None:
            if version is not None and (kind, identity, str(version)) in self._ambiguous_versions:
                raise _error("KNOWLEDGE_VERSION_UNAVAILABLE", "Multiple retained snapshots conflict for this version")
            if any(key[:2] == (kind, identity) for key in self._current):
                raise _error("KNOWLEDGE_VERSION_UNAVAILABLE", "Requested version is not retained in this archive")
            raise _error("KNOWLEDGE_REFERENCE_NOT_FOUND", "Reference is not present in this archive")
        text = row.get("text", "")
        if not isinstance(text, str):
            raise _error("KNOWLEDGE_ARCHIVE_INVALID", "record text must be a string")
        start = payload.get("start", 0)
        max_chars = payload.get("max_chars", 12000)
        if not isinstance(max_chars, int) or not 1 <= max_chars <= 50000:
            raise _error("KNOWLEDGE_CHAR_LIMIT", "max_chars must be between 1 and 50000")
        part, next_offset = _slice_utf16(text, start, max_chars)
        next_start = next_offset if next_offset < _utf16_len(text) else None
        item = dict(row)
        item["projection"] = part
        item["text"] = part
        item["start"] = start
        item["next_start"] = next_start
        item["total_chars"] = _utf16_len(row.get("text", ""))
        item["version_state"] = row.get("version_state", "current")
        item["related_references"] = row.get("related_references", [])
        item["relations"] = row.get("relations", [])
        item["assets"] = self._localize_assets(row.get("assets", []))
        # Link mappings are export observations attached to the exact source
        # revision. Keep them alongside their localized archive assets; they
        # are not evidence that those bytes existed when the source was written.
        item["vault_links"] = self._localize_vault_links(row.get("vault_links", []))
        identity_key = (kind, identity)
        current = next((record for key, record in self._current.items() if key[:2] == identity_key), None)
        versions = current.get("available_versions") if current else None
        if isinstance(versions, list):
            item["available_versions"] = [entry for entry in versions
                                           if isinstance(entry, dict) and
                                           (kind, identity, str(entry.get("version", ""))) not in self._ambiguous_versions]
        else:
            history = list(self._history_by_identity.get(identity_key, []))
            history.sort(key=lambda entry: (entry.get("recorded_at") or "", entry.get("version") or ""))
            item["available_versions"] = [{"version": entry["version"], "recorded_at": entry.get("recorded_at")}
                                           for entry in history if (kind, identity, entry["version"]) not in self._ambiguous_versions]
            if current is not None:
                item["available_versions"].append({"version": current["version"], "recorded_at": None})
        return {"item": item, "as_of": self.as_of, "as_of_scope": "selected_read"}

    def _localize_assets(self, assets):
        localized = []
        for asset in assets:
            if not isinstance(asset, dict):
                localized.append(asset)
                continue
            copied = dict(asset)
            archive_path = copied.get("archive_path")
            if archive_path:
                member = _safe_member(archive_path)
                if self.root is not None:
                    path = (self.root / Path(*PurePosixPath(member).parts)).resolve(strict=True)
                    try:
                        path.relative_to(self.root)
                    except ValueError as exc:
                        raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Asset path escapes archive directory") from exc
                    copied["local_path"] = str(path)
                else:
                    copied["archive_file"] = str(self.path)
            localized.append(copied)
        return localized

    def _localize_vault_links(self, links):
        localized = []
        for link in links:
            if not isinstance(link, dict):
                localized.append(link)
                continue
            copied = dict(link)
            archive_path = copied.get("archive_path")
            if archive_path:
                member = _safe_member(archive_path)
                if self.root is not None:
                    path = (self.root / Path(*PurePosixPath(member).parts)).resolve(strict=True)
                    try:
                        path.relative_to(self.root)
                    except ValueError as exc:
                        raise _error("KNOWLEDGE_ARCHIVE_INVALID", "Vault attachment path escapes archive directory") from exc
                    copied["local_path"] = str(path)
                else:
                    copied["archive_file"] = str(self.path)
            localized.append(copied)
        return localized

    def _context(self, payload):
        references = payload.get("references")
        budget = payload.get("budget_chars", 12000)
        if not isinstance(references, list) or len(references) > 50:
            raise _error("KNOWLEDGE_INVALID_CONTEXT", "references must contain at most 50 items")
        if not isinstance(budget, int) or not 256 <= budget <= 50000:
            raise _error("KNOWLEDGE_INVALID_CONTEXT", "budget_chars must be between 256 and 50000")
        items, omissions, notes, sections, used = [], [], [], [], 0
        for reference in references:
            if not isinstance(reference, dict) or not isinstance(reference.get("version"), str):
                omissions.append({"reference": reference, "reason": "KNOWLEDGE_INVALID_REFERENCE"})
                continue
            start_value, end_value = reference.get("start"), reference.get("end")
            has_start, has_end = start_value is not None, end_value is not None
            explicit_span = has_start or has_end
            if explicit_span:
                start, end = start_value, end_value
                if (not has_start or not has_end or isinstance(start, bool) or isinstance(end, bool)
                        or not isinstance(start, int) or not isinstance(end, int)
                        or start < 0 or end <= start):
                    omissions.append({"reference": reference, "reason": "KNOWLEDGE_INVALID_SPAN"})
                    continue
            else:
                start, end = 0, None
            try:
                result = self._read({**reference, "start": start, "max_chars": 50000})
                row = result["item"]
            except KnowledgeError as error:
                code = error.data.get("code", "unavailable")
                if explicit_span and code == "KNOWLEDGE_INVALID_TEXT_BOUNDARY":
                    code = "KNOWLEDGE_INVALID_SPAN"
                omissions.append({"reference": reference, "reason": code})
                continue
            source_text = row.get("text", "")
            source_width = row["total_chars"]
            requested_width = source_width
            if explicit_span:
                stored = self._versions.get((reference.get("type"), reference.get("id"), reference["version"]))
                canonical = stored.get("text", "") if isinstance(stored, dict) else ""
                try:
                    if end > source_width:
                        raise _error("KNOWLEDGE_INVALID_SPAN", "span exceeds the selected source version")
                    _utf16_index(canonical, end)
                    source_text, _ = _slice_utf16(canonical, start, min(50000, end - start))
                except KnowledgeError:
                    omissions.append({"reference": reference, "reason": "KNOWLEDGE_INVALID_SPAN"})
                    continue
                requested_width = end - start
            requested_span = {"start": start, "end": end} if explicit_span else None
            header_base = f"[{row.get('title','')} · {row.get('date') or '日期未注明'} · {row.get('date_basis') or '日期依据未注明'}]"
            # Use the requested end for the first budget calculation. The final
            # actual end can only be shorter, so rewriting it cannot exceed budget.
            header = header_base[:-1] + f" · 原文UTF-16 [{start},{end})]" if explicit_span else header_base
            separator_chars = 2 if sections else 0
            remaining = budget - used - separator_chars - _utf16_len(header) - 1
            if remaining <= 0:
                omissions.append({"reference": reference, "reason": "budget"})
                continue
            try:
                text, consumed = _slice_utf16(source_text, 0, remaining)
            except KnowledgeError as error:
                if error.data.get("code") != "KNOWLEDGE_CHAR_LIMIT":
                    raise
                omissions.append({"reference": reference, "reason": "budget"})
                continue
            actual_end = start + consumed
            if explicit_span:
                header = header_base[:-1] + f" · 原文UTF-16 [{start},{actual_end})]"
            truncated = consumed < requested_width
            section = header + "\n" + text
            sections.append(section)
            used += _utf16_len(section) + separator_chars
            packed = {key: row.get(key) for key in ("reference", "title", "date", "date_basis", "available",
                                                         "source_review_state", "evidence_class", "fields",
                                                         "related_references", "relations") if key in row}
            packed.update({"assets": self._localize_assets(row.get("assets", [])),
                           "text": text, "truncated": truncated})
            if explicit_span:
                packed["requested_span"] = requested_span
                packed["actual_span"] = {"start": start, "end": actual_end}
            items.append(packed)
            if truncated:
                omissions.append({"reference": reference, "reason": "truncated"})
        context_text = "\n\n".join(sections)
        return {"references": references, "items": items, "context_text": context_text,
                "used_chars": _utf16_len(context_text), "budget_chars": budget, "omissions": omissions,
                "coverage_notes": notes,
                "context_hash": hashlib.sha256(context_text.encode("utf-8")).hexdigest(), "as_of": self.as_of}
