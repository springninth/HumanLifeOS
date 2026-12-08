"""Isolated automatic-sync checks; no formal LifeOS or ManicTime writes."""

from contextlib import closing
import json
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import import_manictime_history as history
import run_manictime_sync as worker


class AutomaticSyncTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.database = root / "reports.db"
        self.state = root / "state.json"
        self.status = root / "status.json"
        with closing(sqlite3.connect(self.database)) as connection:
            connection.executescript("""
                CREATE TABLE Ar_Timeline(ReportId INTEGER, SchemaName TEXT, SchemaVersion INTEGER);
                CREATE TABLE Ar_CommonGroup(CommonId INTEGER, Name TEXT);
                CREATE TABLE Ar_ApplicationByDay(ReportId INTEGER, Hour TEXT, CommonId INTEGER, TotalSeconds INTEGER);
                INSERT INTO Ar_Timeline VALUES(1,'ManicTime/Applications',3);
                INSERT INTO Ar_Timeline VALUES(2,'ManicTime/Documents',1);
                INSERT INTO Ar_CommonGroup VALUES(10,'Editor');
                INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-28 10:00:00',10,600);
                INSERT INTO Ar_ApplicationByDay VALUES(2,'2026-09-28 10:00:00',10,1200);
            """)

    def test_new_day_imports_once_and_status_reports_result(self):
        sent = []

        def submit(payload):
            sent.append(payload["date"])
            return {"date": payload["date"], "total_seconds": sum(row["seconds"] for row in payload["observations"]), "changed": True}

        with patch.object(history, "DEFAULT_DB", self.database), patch.object(history, "submit_day", side_effect=submit):
            first = worker.run_once(self.status, self.state)
            with closing(sqlite3.connect(self.database)) as connection:
                connection.execute("INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-29 08:00:00',10,900)")
                connection.commit()
            second = worker.run_once(self.status, self.state)
            third = worker.run_once(self.status, self.state)
        self.assertEqual([first["state"], second["state"], third["state"]], ["ok"] * 3)
        self.assertEqual(sent, ["2026-09-28", "2026-09-29"])
        self.assertIn("updated=1", second["last_result"])
        self.assertIn("resumed=2", third["last_result"])
        self.assertEqual(json.loads(self.status.read_text(encoding="utf-8"))["source"], "ManicTime/Applications")
        self.assertEqual(third["source_coverage"], {"reported_days": 2, "synced_days": 2, "first_date": "2026-09-28", "last_date": "2026-09-29"})

    def test_source_failure_is_receipted_and_next_pass_recovers(self):
        with patch.object(history, "DEFAULT_DB", self.database), patch.object(history, "recorded_days", side_effect=[RuntimeError("temporary source error"), []]):
            first = worker.run_once(self.status, self.state)
            second = worker.run_once(self.status, self.state)
        self.assertEqual(first["state"], "error")
        self.assertIn("temporary source error", first["message"])
        self.assertEqual(second["state"], "ok")
        self.assertIsNotNone(second["last_success_at"])

    def test_manual_and_worker_apply_share_bounded_lock(self):
        with history.apply_lock(self.state):
            with self.assertRaisesRegex(RuntimeError, "同步正在运行"):
                with history.apply_lock(self.state, wait_seconds=0):
                    pass


if __name__ == "__main__":
    unittest.main()
