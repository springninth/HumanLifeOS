"""Local Mi Fitness transport bridge. One JSON request on stdin; JSON lines on stdout.

Only this process reads Xiaomi credentials from the OS keyring. It never prints them.
Transport/QR flow adapted from HUAYUE1024/mi-fitness-mcp-cn@1767b492 (MIT).
"""

import asyncio
import base64
import hashlib
import json
import os
import re
import sys
import time
from datetime import datetime, timedelta, timezone
from urllib.parse import urlparse

import httpx
import keyring
from mi_fitness_mcp.adapters.mi_fitness_cloud import MiFitnessCloudAdapter, MiFitnessAuthenticationError


# Cloud opt-in: a private service account directory, separate from release assets.
if os.environ.get("LIFEOS_HEALTH_KEYRING_DIR"):
    from health_private_keyring import PrivateKeyring
    keyring.set_keyring(PrivateKeyring(os.environ["LIFEOS_HEALTH_KEYRING_DIR"]))

def health_client(**kwargs):
    proxy = os.environ.get("LIFEOS_HEALTH_PROXY")
    if proxy:
        kwargs["proxy"] = proxy
    return httpx.AsyncClient(**kwargs)


class HealthAdapter(MiFitnessCloudAdapter):
    async def connect(self):
        # Mirrors the pinned adapter's client setup; proxy applies only to this bridge.
        async with self._connect_lock:
            if not self.user_id or not self.pass_token:
                self.last_error = "Missing Mi Fitness credentials"
                self._connected = False
                return False
            await self._close_client()
            self._client = health_client(timeout=self.http_timeout, follow_redirects=False,
                headers={"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"})
            try:
                await self._login_with_token(self.user_id, self.pass_token)
                if not self.region:
                    self.region = await self._discover_region("cn")
                self._available_types = await self._discover_data_types()
                self._connected = True
                self.last_error = None
                return True
            except Exception as exc:
                self.last_error = f"{type(exc).__name__}: {exc}"
                self._connected = False
                await self._close_client()
                return False


SERVICE = "djlife-health-mi-fitness"
LOGIN_URL = "https://account.xiaomi.com/longPolling/loginUrl"
LOGIN_PREFIX = "&&&START&&&"


def emit(value):
    print(json.dumps(value, ensure_ascii=False, separators=(",", ":")), flush=True)


def parse_xiaomi(text):
    return json.loads(text[len(LOGIN_PREFIX):] if text.startswith(LOGIN_PREFIX) else text)


def credential_key(connection_id, part):
    return f"{connection_id}:{part}"


def account_hash(user_id, region):
    return hashlib.sha256(f"mi_fitness:{region}:{user_id}".encode()).hexdigest()[:24]


def timestamp(item, value=None):
    seconds = int(value if value is not None else item.get("time", 0))
    offset = int(item.get("zone_offset", 0) or 0)
    zone = timezone(timedelta(seconds=offset))
    return datetime.fromtimestamp(seconds, tz=zone).isoformat()


def payload(item):
    value = item.get("value", "{}")
    return value if isinstance(value, dict) else json.loads(value)


def health_payload(item):
    """Retain cloud measurement fields, never transport or account credentials."""
    forbidden = {"passtoken", "password", "ssecurity", "service_token", "cookie", "authorization", "user_id", "userid"}
    def clean(value):
        if isinstance(value, dict):
            return {key: clean(part) for key, part in value.items() if key.casefold() not in forbidden}
        if isinstance(value, list):
            return [clean(part) for part in value]
        return value
    result = clean(item)
    if isinstance(result.get("value"), str):
        try:
            result["value"] = clean(json.loads(result["value"]))
        except (ValueError, TypeError):
            pass
    return result


def identity(item, prefix):
    sid = item.get("sid")
    key = item.get("key")
    instant = item.get("time")
    if instant is not None:
        return f"{prefix}:{sid or ''}:{key or ''}:{instant}", "provider_time"
    digest = hashlib.sha256(json.dumps(item, sort_keys=True, ensure_ascii=False).encode()).hexdigest()
    return f"{prefix}:hash:{digest}", "payload_hash"


async def qr_start(request):
    region = request.get("region") or "cn"
    connection_id = request["connection_id"]
    params = {
        "_qrsize": "480", "qs": "%3Fsid%3Dxiaomiio%26_json%3Dtrue",
        "callback": "https://sts.api.io.mi.com/sts", "_hasLogo": "false",
        "sid": "xiaomiio", "serviceParam": "", "_locale": "zh_CN",
        "_dc": str(int(time.time() * 1000)),
    }
    async with health_client(follow_redirects=False, timeout=20) as client:
        response = await client.get(LOGIN_URL, params=params)
        response.raise_for_status()
        data = parse_xiaomi(response.text)
        if "qr" not in data or "lp" not in data:
            raise RuntimeError("QR_RESPONSE_INVALID")
        image = await client.get(data["qr"])
        image.raise_for_status()
        keyring.set_password(SERVICE, credential_key(connection_id, "qr_lp"), data["lp"])
        emit({"state": "waiting",
              "login_url": data.get("loginUrl"),
              "qr_image_data_url": "data:image/png;base64," + base64.b64encode(image.content).decode(),
              "expires_in": int(data.get("timeout", 300)), "region": region})


async def qr_poll(request):
    connection_id = request["connection_id"]
    lp = keyring.get_password(SERVICE, credential_key(connection_id, "qr_lp")) or ""
    parsed = urlparse(lp)
    host = parsed.hostname or ""
    try:
        safe_port = parsed.port in (None, 443)
    except ValueError:
        safe_port = False
    allowed_host = host in ("account.xiaomi.com", "sts.api.io.mi.com") or bool(
        re.fullmatch(r"[a-z0-9-]+\.lp\.account\.xiaomi\.com", host)
    )
    if parsed.scheme != "https" or "@" in parsed.netloc or not safe_port or not allowed_host:
        raise RuntimeError("QR_SESSION_INVALID")
    try:
        async with health_client(timeout=15) as client:
            response = await client.get(lp)
    except httpx.HTTPError:
        emit({"state": "waiting"})
        return
    if response.status_code != 200:
        emit({"state": "waiting"})
        return
    try:
        body = parse_xiaomi(response.text)
    except (ValueError, KeyError):
        emit({"state": "waiting"})
        return
    if body.get("code") != 0 or not body.get("userId"):
        emit({"state": "waiting"})
        return
    user_id = str(body["userId"])
    pass_token = body.get("passToken")
    if not pass_token:
        emit({"state": "failed", "error_code": "QR_TOKEN_UNAVAILABLE"})
        return
    region = request.get("region") or "cn"
    expected_hash = request.get("expected_account_hash")
    if expected_hash and account_hash(user_id, region) != expected_hash:
        emit({"state": "failed", "error_code": "ACCOUNT_MISMATCH"})
        return
    adapter = HealthAdapter(user_id=user_id, pass_token=pass_token, region=region)
    try:
        if not await adapter.connect():
            emit({"state": "failed", "error_code": "HEALTH_AUTH_FAILED"})
            return
        keyring.set_password(SERVICE, credential_key(connection_id, "user_id"), adapter.user_id)
        keyring.set_password(SERVICE, credential_key(connection_id, "pass_token"), adapter.pass_token)
        try:
            keyring.delete_password(SERVICE, credential_key(connection_id, "qr_lp"))
        except keyring.errors.PasswordDeleteError:
            pass
        emit({"state": "authorized", "account_hash": account_hash(adapter.user_id, region)})
    finally:
        await adapter.close()


def record(metric, item, normalized, source_prefix):
    source_key, basis = identity(item, source_prefix)
    emit({"kind": "record", "metric": metric, "source_key": source_key,
          "identity_basis": basis,
          "source_schema_version": "mi-fitness-cloud-v2" if metric in ("sleep", "daily_activity") else "mi-fitness-cloud-v1",
          "source_payload": health_payload(item), "normalized": normalized,
          "source_time": item.get("time"), "zone_offset": item.get("zone_offset"),
          "zone_name": item.get("zone_name"), "collected_at": datetime.now(timezone.utc).isoformat()})


def stages(adapter, value):
    result = []
    for part in value.get("items", []) or []:
        try:
            minutes = max(0, (int(part.get("end_time", 0)) - int(part.get("start_time", 0))) // 60)
            if minutes:
                result.append({"stage": adapter._sleep_stage_name(part.get("state")), "minutes": minutes})
        except (ValueError, TypeError):
            continue
    return result


async def sync(request):
    connection_id = request["connection_id"]
    user_id = keyring.get_password(SERVICE, credential_key(connection_id, "user_id"))
    pass_token = keyring.get_password(SERVICE, credential_key(connection_id, "pass_token"))
    if not user_id or not pass_token:
        emit({"kind": "fatal", "error_code": "AUTH_EXPIRED"})
        return
    adapter = HealthAdapter(user_id=user_id, pass_token=pass_token,
                                    region=request.get("region") or "cn")
    try:
        if not await adapter.connect():
            failure = (adapter.last_error or "").casefold()
            code = "AUTH_EXPIRED" if any(marker in failure for marker in
                ("authentication", "invalid credential", "invalid pass", "unauthorized", "401", "403")) else "SOURCE_UNAVAILABLE"
            emit({"kind": "fatal", "error_code": code})
            return
        keyring.set_password(SERVICE, credential_key(connection_id, "pass_token"), adapter.pass_token)
        start = request["start_date"]
        end = request["end_date"]
        requested = set(request.get("metrics", ("daily_activity", "sleep", "heart_rate")))
        for metric, source_keys in (("daily_activity", ("steps", "calories")),
                                    ("sleep", ("sleep",)),
                                    ("heart_rate", ("heart_rate", "resting_heart_rate")),
                                    ("spo2", ("spo2",)),
                                    ("stress", ("stress",)),
                                    ("workouts", ("sport_records",))):
            if metric not in requested:
                continue
            try:
                count = 0
                for source_kind in source_keys:
                    query_start = (datetime.fromisoformat(start) - timedelta(days=1)).date().isoformat() if metric == "sleep" else start
                    items = (await adapter._fetch_sport_records_by_time(query_start, end)
                             if metric == "workouts" else await adapter._fetch_key(source_kind, query_start, end))
                    for item in items:
                        value = payload(item)
                        if metric == "daily_activity":
                            normalized = {"at": timestamp(item), "source_kind": source_kind,
                                          "steps": int(value.get("steps", 0)) if source_kind == "steps" else 0,
                                          "distance_m": float(value.get("distance", 0)) if source_kind == "steps" else 0.0,
                                          "step_calories_kcal": float(value.get("calories", 0)) if source_kind == "steps" else None,
                                          "device_calories_kcal": float(value.get("calories", 0)) if source_kind == "calories" else None}
                        elif metric == "sleep":
                            start_ts = value.get("bedtime") or value.get("device_bedtime") or value.get("bed_timestamp")
                            end_ts = value.get("wake_up_time") or value.get("device_wake_up_time") or value.get("out_bed_timestamp") or item.get("time")
                            if not start_ts or not end_ts:
                                continue
                            span = max(0, (int(end_ts) - int(start_ts)) // 60)
                            awake = int(value.get("awake_duration") or value.get("sleep_awake_duration") or 0)
                            asleep = int(value.get("duration") or max(0, span - awake))
                            normalized = {"start_at": timestamp(item, start_ts), "end_at": timestamp(item, end_ts),
                                          "duration_minutes": span, "time_asleep_minutes": asleep,
                                          "time_awake_minutes": awake,
                                          "sleep_score": int(value.get("score") or value.get("sleep_score")) if (value.get("score") or value.get("sleep_score")) else None,
                                          "is_nap": bool(value.get("is_nap", False)), "stages": stages(adapter, value)}
                            wake_day = datetime.fromtimestamp(int(end_ts), tz=timezone(timedelta(hours=8))).date().isoformat()
                            if wake_day < start or wake_day > end:
                                continue
                        elif metric == "heart_rate":
                            at = value.get("date_time") or item.get("time") if source_kind == "resting_heart_rate" else item.get("time")
                            if at is None:
                                continue
                            bpm = value.get("bpm")
                            if bpm is None or int(bpm) <= 0:
                                continue
                            normalized = {"at": timestamp(item, at), "bpm": int(bpm),
                                          "sample_type": "resting" if source_kind == "resting_heart_rate" else "passive" if int(value.get("type", 0)) == 0 else "active"}
                        elif metric in ("spo2", "stress"):
                            at = value.get("time") if value.get("time") is not None else item.get("time")
                            score = next((value[k] for k in (("spo2", "value") if metric == "spo2" else ("stress", "score", "value"))
                                          if value.get(k) is not None), None)
                            if at is None or score is None:
                                continue
                            numeric_score = int(float(score))
                            if metric == "spo2" and not 1 <= numeric_score <= 100:
                                continue
                            if metric == "stress" and not 0 <= numeric_score <= 100:
                                continue
                            normalized = {"at": timestamp(item, at),
                                          ("spo2_pct" if metric == "spo2" else "score"): numeric_score}
                        else:
                            start_ts = value.get("start_time") if value.get("start_time") is not None else item.get("time")
                            end_ts = value.get("end_time")
                            duration = value.get("duration")
                            if end_ts is None and start_ts is not None and duration is not None:
                                end_ts = int(start_ts) + int(duration)
                            if start_ts is None or end_ts is None or int(end_ts) < int(start_ts):
                                continue
                            minutes = int(duration) // 60 if duration is not None else (int(end_ts) - int(start_ts)) // 60
                            normalized = {"start_at": timestamp(item, start_ts), "end_at": timestamp(item, end_ts),
                                          "duration_minutes": max(0, minutes),
                                          "activity_type": str(next((x for x in (item.get("category"), item.get("key"), value.get("sport_type")) if x is not None), "workout")),
                                          "distance_m": float(value["distance"]) if value.get("distance") is not None else None,
                                          "calories_kcal": float(next(value[k] for k in ("calories", "total_cal") if value.get(k) is not None)) if any(value.get(k) is not None for k in ("calories", "total_cal")) else None,
                                          "avg_heart_rate_bpm": int(value["avg_hrm"]) if value.get("avg_hrm") is not None else None,
                                          "max_heart_rate_bpm": int(value["max_hrm"]) if value.get("max_hrm") is not None else None,
                                          "total_steps": int(next(value[k] for k in ("steps", "total_steps") if value.get(k) is not None)) if any(value.get(k) is not None for k in ("steps", "total_steps")) else None}
                        record(metric, item, normalized, source_kind)
                        count += 1
                emit({"kind": "metric", "metric": metric, "state": "ok", "count": count})
            except MiFitnessAuthenticationError:
                emit({"kind": "fatal", "error_code": "AUTH_EXPIRED"})
                return
            except Exception as exc:
                emit({"kind": "metric", "metric": metric, "state": "error", "error_code": type(exc).__name__})
    finally:
        await adapter.close()


async def main():
    request = json.loads(sys.stdin.readline())
    operation = request.get("op")
    if operation == "qr_start":
        await qr_start(request)
    elif operation == "qr_poll":
        await qr_poll(request)
    elif operation == "sync":
        await sync(request)
    elif operation == "disconnect":
        connection_id = request["connection_id"]
        for part in ("user_id", "pass_token", "qr_lp"):
            try:
                keyring.delete_password(SERVICE, credential_key(connection_id, part))
            except keyring.errors.PasswordDeleteError:
                pass
        emit({"state": "disconnected"})
    else:
        raise RuntimeError("INVALID_OPERATION")


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except Exception as exc:
        emit({"kind": "fatal", "error_code": type(exc).__name__})
        sys.exit(1)
