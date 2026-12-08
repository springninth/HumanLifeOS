"""Offline boundary test: all cloud calls and keyring access are replaced."""
import asyncio
import contextlib
import io
import json
import unittest
from unittest.mock import patch

import health_mi_bridge as bridge


class FakeAdapter:
    def __init__(self, user_id, pass_token, region):
        self.pass_token = pass_token
        self.last_error = None

    async def connect(self):
        return True

    async def close(self):
        return None

    async def _fetch_key(self, key, start, end):
        base = {"sid": "device", "time": 1793136000, "zone_offset": 28800}
        if key == "spo2":
            return [dict(base, key=key, value={"time": 1793136000, "spo2": 97}),
                    dict(base, key=key, time=1793136060, value={"time": 1793136060, "spo2": 0})]
        if key == "stress":
            return [dict(base, key=key, value={"time": 1793136000, "stress": 0})]
        return []

    async def _fetch_sport_records_by_time(self, start, end):
        return [{"sid": "device", "key": "outdoor_walking", "category": "walking",
                 "time": 1793136000, "zone_offset": 28800,
                 "value": {"start_time": 1793136000, "end_time": 1793136914,
                           "duration": 908, "distance": 633, "calories": 0,
                           "total_cal": 123, "avg_hrm": 92, "steps": 810}}]


class BridgeSyncTest(unittest.TestCase):
    def test_extra_types_keep_zero_stress_source_duration_and_raw_identity(self):
        output = io.StringIO()
        with patch.object(bridge, "HealthAdapter", FakeAdapter), \
             patch.object(bridge.keyring, "get_password", side_effect=["fixture-user", "fixture-token"]), \
             patch.object(bridge.keyring, "set_password"), contextlib.redirect_stdout(output):
            asyncio.run(bridge.sync({"connection_id": "fixture-connection", "region": "cn",
                                     "start_date": "2026-10-27", "end_date": "2026-10-28",
                                     "metrics": ["daily_activity", "sleep", "heart_rate", "spo2", "stress", "workouts"]}))
        lines = [json.loads(line) for line in output.getvalue().splitlines()]
        records = {line["metric"]: line for line in lines if line.get("kind") == "record"}
        self.assertEqual({"spo2", "stress", "workouts"}, set(records))
        self.assertEqual(97, records["spo2"]["normalized"]["spo2_pct"])
        self.assertEqual(0, records["stress"]["normalized"]["score"])
        workout = records["workouts"]
        self.assertEqual(15, workout["normalized"]["duration_minutes"])
        self.assertEqual(0, workout["normalized"]["calories_kcal"])
        self.assertEqual(908, workout["source_payload"]["value"]["duration"])
        self.assertEqual(123, workout["source_payload"]["value"]["total_cal"])
        self.assertEqual("sport_records:device:outdoor_walking:1793136000", workout["source_key"])
        result = {line["metric"]: line for line in lines if line.get("kind") == "metric"}
        self.assertEqual(1, result["spo2"]["count"])
        self.assertEqual(1, result["stress"]["count"])
        self.assertEqual(1, result["workouts"]["count"])
        self.assertEqual(6, len(result))

    def test_old_request_without_metrics_only_fetches_original_three(self):
        output = io.StringIO()
        with patch.object(bridge, "HealthAdapter", FakeAdapter), \
             patch.object(bridge.keyring, "get_password", side_effect=["fixture-user", "fixture-token"]), \
             patch.object(bridge.keyring, "set_password"), contextlib.redirect_stdout(output):
            asyncio.run(bridge.sync({"connection_id": "fixture-connection", "region": "cn",
                                     "start_date": "2026-10-27", "end_date": "2026-10-28"}))
        lines = [json.loads(line) for line in output.getvalue().splitlines()]
        self.assertEqual({"daily_activity", "sleep", "heart_rate"},
                         {line["metric"] for line in lines if line.get("kind") == "metric"})
        self.assertFalse(any(line.get("kind") == "record" for line in lines))


class ProxyTest(unittest.TestCase):
    def test_bridge_client_and_adapter_use_health_proxy(self):
        with patch.dict('os.environ', {'LIFEOS_HEALTH_PROXY': 'http://127.0.0.1:40000'}), \
             patch.object(bridge.httpx, 'AsyncClient') as client:
            bridge.health_client(timeout=15)
            self.assertEqual(client.call_args.kwargs['proxy'], 'http://127.0.0.1:40000')
            adapter = bridge.HealthAdapter(user_id='u', pass_token='p', region='cn')
            async def login(*args): pass
            async def discover(): return []
            with patch.object(adapter, '_login_with_token', login), patch.object(adapter, '_discover_data_types', discover):
                self.assertTrue(asyncio.run(adapter.connect()))
            self.assertEqual(client.call_args.kwargs['proxy'], 'http://127.0.0.1:40000')


if __name__ == "__main__":
    unittest.main()
