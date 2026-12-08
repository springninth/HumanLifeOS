"""Read-only loopback HTTP adapter for the authoritative KnowledgeAccess module."""
import argparse
import json
import sys
from urllib.parse import urlparse
from urllib.request import Request, build_opener, ProxyHandler
from urllib.error import HTTPError
from knowledge_errors import KnowledgeError


class KnowledgeClient:
    def __init__(self, base_url="http://127.0.0.1:17830"):
        parsed = urlparse(base_url)
        if parsed.scheme != "http" or parsed.hostname not in ("127.0.0.1", "localhost", "::1") or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path not in ("", "/"):
            raise ValueError("Knowledge access requires a loopback HTTP base URL")
        self.base_url = base_url.rstrip("/")
        self.opener = build_opener(ProxyHandler({}))

    def call(self, method, payload=None):
        if method not in ("query", "read", "context", "relations", "capabilities"):
            raise ValueError("Unsupported knowledge method")
        data = None if method == "capabilities" else json.dumps(payload or {}, ensure_ascii=False).encode("utf-8")
        request = Request(self.base_url + "/api/v1/knowledge/" + method, data=data, headers={"Content-Type": "application/json"}, method="GET" if data is None else "POST")
        try:
            with self.opener.open(request, timeout=60) as response:
                return json.loads(response.read().decode("utf-8"))
        except HTTPError as error:
            try:
                detail = json.loads(error.read().decode("utf-8"))
            except (ValueError, UnicodeError):
                detail = {"code": "KNOWLEDGE_HTTP_ERROR", "status": error.code}
            raise KnowledgeError(detail) from None


def main():
    parser = argparse.ArgumentParser(description=__doc__, epilog="For query, include match=literal|semantic|hybrid in the JSON request. Unknown modes and offline semantic/hybrid requests return KNOWLEDGE_MATCH_UNSUPPORTED; the message distinguishes the reason.")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--base-url", help="Loopback KnowledgeAccess service URL (default: http://127.0.0.1:17830)")
    source.add_argument("--archive", help="Read a portable knowledge archive ZIP or extracted directory offline")
    parser.add_argument("method", choices=("query", "read", "context", "relations", "capabilities"),
                        help="relations returns one explicit relationship hop; follow returned references with read")
    parser.add_argument("--json", help="JSON request; omit to read stdin")
    args = parser.parse_args()
    try:
        payload = None if args.method == "capabilities" else json.loads(args.json if args.json is not None else sys.stdin.read())
        if args.archive:
            from knowledge_archive import KnowledgeArchiveClient
            client = KnowledgeArchiveClient(args.archive)
        else:
            client = KnowledgeClient(args.base_url or "http://127.0.0.1:17830")
        try:
            result = client.call(args.method, payload)
        finally:
            close = getattr(client, "close", None)
            if close:
                close()
    except KnowledgeError as error:
        print(json.dumps(error.data, ensure_ascii=False))
        return 1
    except (ValueError, OSError) as error:
        print(json.dumps({"code": "KNOWLEDGE_CLIENT_ERROR", "message": str(error)}, ensure_ascii=False))
        return 1
    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())
