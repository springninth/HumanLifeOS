"""Preview or sync recorded ManicTime application days to local LifeOS.

The source database is opened read-only. Only the aggregated Applications
timeline is queried; window titles, URLs, notes and screenshots are excluded.
"""

from __future__ import annotations

import argparse
from contextlib import contextmanager, nullcontext
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

from import_manictime_day import API, DEFAULT_DB, read_day


DEFAULT_STATE = Path(__file__).resolve().parent.parent / ".runtime" / "manictime-history-state.json"


@contextmanager
def apply_lock(state_path: Path, wait_seconds: float = 10.0):
    """Serialize writers of one resume file across CLI and background sync."""
    lock_path = state_path.with_name(state_path.name + ".lock")
    lock_path.parent.mkdir(parents=True, exist_ok=True)
    deadline = time.monotonic() + wait_seconds
    with open(lock_path, "a+b") as handle:
        handle.seek(0, os.SEEK_END)
        if handle.tell() == 0:
            handle.write(b"0")
            handle.flush()
        while True:
            handle.seek(0)
            try:
                if os.name == "nt":
                    import msvcrt

                    msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
                else:
                    import fcntl

                    fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except OSError as error:
                if time.monotonic() >= deadline:
                    raise RuntimeError(f"ManicTime 同步正在运行；等待 {wait_seconds:g} 秒后仍未取得锁：{lock_path}") from error
                time.sleep(0.2)
        try:
            yield
        finally:
            handle.seek(0)
            if os.name == "nt":
                msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(handle.fileno(), fcntl.LOCK_UN)

if not sys.stdout.isatty():
    sys.stdout.reconfigure(encoding="utf-8")
if not sys.stderr.isatty():
    sys.stderr.reconfigure(encoding="utf-8")


def parse_date(value: str) -> dt.date:
    day = dt.date.fromisoformat(value)
    if day.isoformat() != value:
        raise ValueError("日期格式应为 YYYY-MM-DD")
    return day


def recorded_days(database: Path, first: dt.date | None, last: dt.date | None) -> list[dt.date]:
    """Find only dates with aggregate rows for the unique Applications report."""
    if not database.is_file():
        raise RuntimeError(f"ManicTime 报表库不存在：{database}")
    connection = sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True, timeout=10)
    try:
        connection.execute("PRAGMA query_only=ON")
        timeline = connection.execute(
            "SELECT ReportId FROM Ar_Timeline WHERE SchemaName='ManicTime/Applications'"
        ).fetchall()
        if len(timeline) != 1:
            raise RuntimeError("无法唯一识别 ManicTime/Applications 时间线，已停止同步。")
        conditions = ["ReportId=?"]
        values: list[object] = [timeline[0][0]]
        if first is not None:
            conditions.append("Hour>=?")
            values.append(first.isoformat())
        if last is not None:
            conditions.append("Hour<?")
            values.append((last + dt.timedelta(days=1)).isoformat())
        rows = connection.execute(
            "SELECT DISTINCT substr(Hour,1,10) FROM Ar_ApplicationByDay WHERE "
            + " AND ".join(conditions)
            + " ORDER BY 1",
            values,
        ).fetchall()
    finally:
        connection.close()
    try:
        return [parse_date(row[0]) for row in rows]
    except (TypeError, ValueError) as error:
        raise RuntimeError(f"来源库中存在无法识别的本地日期：{error}") from error


def fingerprint(payload: dict) -> str:
    raw = json.dumps(payload, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def load_state(path: Path, database: Path) -> dict:
    if not path.exists():
        return {"version": 1, "database": str(database.resolve()), "days": {}}
    state = json.loads(path.read_text(encoding="utf-8"))
    if state.get("version") != 1 or not isinstance(state.get("days"), dict):
        raise RuntimeError(f"断点文件格式无法识别：{path}")
    if state.get("database") != str(database.resolve()):
        raise RuntimeError("断点文件属于另一来源库；请指定独立的 --state 路径。")
    return state


def save_state(path: Path, state: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary: str | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", dir=path.parent, prefix=path.name + ".", suffix=".tmp", delete=False
        ) as output:
            temporary = output.name
            json.dump(state, output, ensure_ascii=False, indent=2, sort_keys=True)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        # Windows scanners can briefly hold the destination; retry the same
        # fully written temporary file without exposing a partial state file.
        for attempt in range(3):
            try:
                os.replace(temporary, path)
                break
            except PermissionError:
                if attempt == 2:
                    raise
                time.sleep(0.1)
    finally:
        if temporary is not None and os.path.exists(temporary):
            os.unlink(temporary)


def submit_day(payload: dict) -> dict:
    request = Request(
        API,
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    with urlopen(request, timeout=30) as response:
        result = json.load(response)
    expected_seconds = sum(item["seconds"] for item in payload["observations"])
    if result.get("date") != payload["date"] or result.get("total_seconds") != expected_seconds:
        raise RuntimeError("LifeOS 回读日期或总时长不一致；该日未记为成功。")
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="预览或批量同步 ManicTime 已有应用记录日到本机 LifeOS")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="ManicTimeReports.db 路径")
    parser.add_argument("--from", dest="first", type=parse_date, help="起始日期 YYYY-MM-DD，含当天")
    parser.add_argument("--to", dest="last", type=parse_date, help="结束日期 YYYY-MM-DD，含当天")
    parser.add_argument("--apply", action="store_true", help="向本机 LifeOS 逐日同步；默认仅预览")
    parser.add_argument("--resume", action="store_true", help="跳过断点文件中来源内容未变化的成功日期，仅与 --apply 合用")
    parser.add_argument("--state", type=Path, default=DEFAULT_STATE, help="成功/失败逐日记录文件")
    args = parser.parse_args(argv)
    if args.first and args.last and args.first > args.last:
        parser.error("--from 不可晚于 --to")
    if args.resume and not args.apply:
        parser.error("--resume 只与 --apply 合用")
    try:
        with apply_lock(args.state) if args.apply else nullcontext():
            return _sync(args)
    except (RuntimeError, OSError) as error:
        print(f"无法开始同步：{error}", file=sys.stderr)
        return 1


def _sync(args: argparse.Namespace) -> int:
    try:
        days = recorded_days(args.db, args.first, args.last)
        state = load_state(args.state, args.db) if args.apply else None
    except (RuntimeError, sqlite3.Error, OSError, json.JSONDecodeError) as error:
        print(f"无法开始同步：{error}", file=sys.stderr)
        return 1
    print(f"来源库中有记录的日期：{len(days)} 天。" + ("开始同步。" if args.apply else "仅预览，不发送。"))
    counts = {"preview": 0, "updated": 0, "unchanged": 0, "resumed": 0, "failed": 0, "unrecorded": 0}
    for day in days:
        date = day.isoformat()
        try:
            payload = read_day(args.db, day)
            seconds = sum(item["seconds"] for item in payload["observations"])
            digest = fingerprint(payload)
            if not args.apply:
                counts["preview"] += 1
                print(f"{date} 预览：{len(payload['observations'])} 条，{seconds} 秒")
                continue
            assert state is not None
            previous = state["days"].get(date, {})
            if args.resume and previous.get("status") == "success" and previous.get("fingerprint") == digest:
                counts["resumed"] += 1
                print(f"{date} 跳过：此前成功，来源内容未变化")
                continue
            result = submit_day(payload)
            category = "updated" if result.get("changed") else "unchanged"
            state["days"][date] = {"status": "success", "fingerprint": digest, "seconds": seconds}
            try:
                save_state(args.state, state)
            except OSError as save_error:
                counts["unrecorded"] += 1
                print(
                    f"{date} API 已成功（{'已更新' if result.get('changed') else '内容相同'}），"
                    f"但本地断点未写入：{save_error}。重跑即可幂等；停止后续同步。",
                    file=sys.stderr,
                )
                print("结果：" + "，".join(f"{key}={value}" for key, value in counts.items()))
                return 1
            counts[category] += 1
            print(f"{date} 成功：{seconds} 秒，" + ("已更新" if result.get("changed") else "内容相同"))
        except (RuntimeError, sqlite3.Error, HTTPError, URLError, OSError, ValueError, json.JSONDecodeError) as error:
            counts["failed"] += 1
            print(f"{date} 失败：{error}", file=sys.stderr)
            if state is not None:
                state["days"][date] = {"status": "failed", "error": str(error)}
                try:
                    save_state(args.state, state)
                except OSError as save_error:
                    print(f"断点文件写入失败，停止后续同步：{save_error}", file=sys.stderr)
                    return 1
    print("结果：" + "，".join(f"{key}={value}" for key, value in counts.items()))
    return 1 if counts["failed"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
