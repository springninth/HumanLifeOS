"""Local, isolated checks for the batch importer; no LifeOS API calls."""

from contextlib import redirect_stderr, redirect_stdout
from contextlib import closing
import datetime as dt
import io
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import import_manictime_history as history
from import_manictime_day import read_day


class HistoryImportTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        root = Path(self.temporary.name)
        self.database = root / "reports.db"
        self.state = root / "state.json"
        with closing(sqlite3.connect(self.database)) as connection:
            connection.executescript("""
                CREATE TABLE Ar_Timeline(ReportId INTEGER, SchemaName TEXT, SchemaVersion INTEGER);
                CREATE TABLE Ar_CommonGroup(CommonId INTEGER, Name TEXT);
                CREATE TABLE Ar_ApplicationByDay(ReportId INTEGER, Hour TEXT, CommonId INTEGER, TotalSeconds INTEGER);
                INSERT INTO Ar_Timeline VALUES(1,'ManicTime/Applications',3);
                INSERT INTO Ar_Timeline VALUES(2,'ManicTime/Documents',1);
                INSERT INTO Ar_CommonGroup VALUES(10,'Editor');
                INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-24 09:00:00',10,600);
                INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-26 10:00:00',10,900);
                INSERT INTO Ar_ApplicationByDay VALUES(2,'2026-09-25 10:00:00',10,1200);
            """)

    def run_main(self, *args: str) -> tuple[int, str, str]:
        output, errors = io.StringIO(), io.StringIO()
        with redirect_stdout(output), redirect_stderr(errors):
            code = history.main(["--db", str(self.database), "--state", str(self.state), *args])
        return code, output.getvalue(), errors.getvalue()

    def test_preview_only_recorded_application_dates_in_range(self) -> None:
        code, output, errors = self.run_main("--from", "2026-09-24", "--to", "2026-09-25")
        self.assertEqual((code, errors), (0, ""))
        self.assertIn("1 天", output)
        self.assertIn("2026-09-24 预览", output)
        self.assertNotIn("2026-09-25 预览", output)
        self.assertFalse(self.state.exists())

    def test_apply_resume_and_changed_source(self) -> None:
        sent = []

        def submit(payload):
            sent.append(payload["date"])
            return {"date": payload["date"], "total_seconds": sum(x["seconds"] for x in payload["observations"]), "changed": True}

        with patch.object(history, "submit_day", side_effect=submit):
            self.assertEqual(self.run_main("--apply")[0], 0)
            self.assertEqual(self.run_main("--apply", "--resume")[0], 0)
            self.assertEqual(sent, ["2026-09-24", "2026-09-26"])
            with closing(sqlite3.connect(self.database)) as connection:
                connection.execute("UPDATE Ar_ApplicationByDay SET TotalSeconds=650 WHERE Hour LIKE '2026-09-24%'")
                connection.commit()
            self.assertEqual(self.run_main("--apply", "--resume")[0], 0)
            self.assertEqual(sent, ["2026-09-24", "2026-09-26", "2026-09-24"])

    def test_day_failure_is_recorded_and_next_day_runs(self) -> None:
        with closing(sqlite3.connect(self.database)) as connection:
            connection.execute("UPDATE Ar_ApplicationByDay SET TotalSeconds=4000 WHERE Hour LIKE '2026-09-24%'")
            connection.commit()
        with patch.object(history, "submit_day", return_value={"date": "2026-09-26", "total_seconds": 900, "changed": True}) as submit:
            code, output, errors = self.run_main("--apply")
        self.assertEqual(code, 1)
        self.assertIn("2026-09-24 失败", errors)
        self.assertIn("2026-09-26 成功", output)
        self.assertEqual(submit.call_count, 1)
        state = history.load_state(self.state, self.database)
        self.assertEqual(state["days"]["2026-09-24"]["status"], "failed")
        self.assertEqual(state["days"]["2026-09-26"]["status"], "success")

    def test_blank_application_name_and_small_hour_overrun(self) -> None:
        with closing(sqlite3.connect(self.database)) as connection:
            connection.execute("INSERT INTO Ar_CommonGroup VALUES(11,'   ')")
            connection.execute("INSERT INTO Ar_CommonGroup VALUES(12,' Editor with spaces ')")
            connection.execute("INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-24 09:00:00',11,3005)")
            connection.execute("INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-24 10:00:00',12,20)")
            connection.commit()
        payload = read_day(self.database, dt.date(2026, 9, 24))
        names = {item["common_id"]: item["application"] for item in payload["observations"]}
        self.assertEqual(names[11], "应用 11")
        self.assertEqual(names[12], " Editor with spaces ")

    def test_hour_over_3605_is_rejected(self) -> None:
        with closing(sqlite3.connect(self.database)) as connection:
            connection.execute("INSERT INTO Ar_CommonGroup VALUES(11,'')")
            connection.execute("INSERT INTO Ar_ApplicationByDay VALUES(1,'2026-09-24 09:00:00',11,3006)")
            connection.commit()
        with self.assertRaisesRegex(RuntimeError, "超出单小时"):
            read_day(self.database, dt.date(2026, 9, 24))

    def test_state_replace_transient_permission_error_retries(self) -> None:
        real_replace = os.replace
        attempts = []

        def flaky_replace(source, destination):
            attempts.append((source, destination))
            if len(attempts) == 1:
                raise PermissionError(5, "Access denied")
            return real_replace(source, destination)

        response = {"date": "2026-09-24", "total_seconds": 600, "changed": False}
        with patch.object(history, "submit_day", return_value=response), patch.object(history.os, "replace", side_effect=flaky_replace), patch.object(history.time, "sleep") as sleep:
            code, output, errors = self.run_main("--apply", "--from", "2026-09-24", "--to", "2026-09-24")
        self.assertEqual((code, errors), (0, ""))
        self.assertIn("unchanged=1", output)
        self.assertIn("failed=0，unrecorded=0", output)
        self.assertEqual(len(attempts), 2)
        sleep.assert_called_once_with(0.1)
        self.assertEqual(history.load_state(self.state, self.database)["days"]["2026-09-24"]["status"], "success")

    def test_state_replace_permanent_failure_does_not_double_count(self) -> None:
        response = {"date": "2026-09-24", "total_seconds": 600, "changed": False}
        with patch.object(history, "submit_day", return_value=response) as submit, patch.object(history.os, "replace", side_effect=PermissionError(5, "Access denied")) as replace, patch.object(history.time, "sleep") as sleep:
            code, output, errors = self.run_main("--apply", "--from", "2026-09-24", "--to", "2026-09-24")
        self.assertEqual(code, 1)
        self.assertIn("API 已成功（内容相同）", errors)
        self.assertIn("本地断点未写入", errors)
        self.assertIn("重跑即可幂等", errors)
        self.assertNotIn("2026-09-24 失败", errors)
        self.assertIn("unchanged=0", output)
        self.assertIn("failed=0，unrecorded=1", output)
        self.assertEqual(submit.call_count, 1)
        self.assertEqual(replace.call_count, 3)
        self.assertEqual(sleep.call_count, 2)
        self.assertFalse(self.state.exists())


if __name__ == "__main__":
    unittest.main()
