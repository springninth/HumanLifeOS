"""Read a local ManicTime application timeline and sync one day to LifeOS.

Only Ar_ApplicationByDay, Ar_Timeline and Ar_CommonGroup are queried. Window
titles, document activity, URLs, screenshots and raw activity notes are not read.
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
from pathlib import Path
import sqlite3
import sys
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


DEFAULT_DB = Path(os.environ.get("LOCALAPPDATA", "")) / "Finkit" / "ManicTime" / "ManicTimeReports.db"
API = "http://127.0.0.1:17830/api/v1/manictime/day-import"

if not sys.stdout.isatty():
    sys.stdout.reconfigure(encoding="utf-8")
if not sys.stderr.isatty():
    sys.stderr.reconfigure(encoding="utf-8")


def read_day(database: Path, date: dt.date) -> dict:
    if not database.is_file():
        raise RuntimeError(f"ManicTime 报表库不存在：{database}")
    connection = sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True, timeout=10)
    try:
        connection.execute("PRAGMA query_only=ON")
        timeline = connection.execute(
            "SELECT ReportId, SchemaVersion FROM Ar_Timeline "
            "WHERE SchemaName='ManicTime/Applications'"
        ).fetchall()
        if len(timeline) != 1:
            raise RuntimeError("无法唯一识别 ManicTime/Applications 时间线，已停止导入。")
        report_id, schema_version = timeline[0]
        end = date + dt.timedelta(days=1)
        rows = connection.execute(
            "SELECT d.ReportId, d.Hour, d.CommonId, g.Name, SUM(d.TotalSeconds) "
            "FROM Ar_ApplicationByDay d "
            "JOIN Ar_CommonGroup g ON g.CommonId=d.CommonId "
            "WHERE d.ReportId=? AND d.Hour>=? AND d.Hour<? "
            "GROUP BY d.ReportId,d.Hour,d.CommonId,g.Name "
            "ORDER BY d.Hour,d.CommonId",
            (report_id, date.isoformat(), end.isoformat()),
        ).fetchall()
    finally:
        connection.close()
    if not rows:
        raise RuntimeError(f"{date} 在应用时间线中没有按小时记录；未向 LifeOS 发送空批次。")
    observations = [
        {
            "report_id": int(report),
            "hour_local": str(hour),
            "common_id": int(common),
            "application": str(name) if name is not None and str(name).strip() else f"应用 {common}",
            "seconds": int(seconds),
        }
        for report, hour, common, name, seconds in rows
    ]
    hours: dict[str, int] = {}
    for item in observations:
        hours[item["hour_local"]] = hours.get(item["hour_local"], 0) + item["seconds"]
    # Keep the source's small per-hour aggregation error; reject larger overruns.
    if any(seconds < 0 or seconds > 3605 for seconds in hours.values()):
        raise RuntimeError("应用时间线出现超出单小时的合计值，已停止导入并保留原记录。")
    return {
        "date": date.isoformat(),
        "source_id": "local-manic-time-reports",
        "source_version": f"ManicTime/Applications@{schema_version}",
        "observations": observations,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="只读取 ManicTime 某一天的应用前台时间并同步到本机 LifeOS")
    parser.add_argument("--date", required=True, help="本机日期 YYYY-MM-DD")
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="ManicTimeReports.db 的路径")
    parser.add_argument("--preview", action="store_true", help="只显示记录数与总时长，不发送")
    args = parser.parse_args()
    try:
        day = dt.date.fromisoformat(args.date)
        if day.isoformat() != args.date:
            raise ValueError("日期格式应为 YYYY-MM-DD")
        payload = read_day(args.db, day)
        observations = payload["observations"]
        seconds = sum(item["seconds"] for item in observations)
        print(f"{day}：{len(observations)} 条应用/小时汇总，{seconds} 秒（{seconds / 3600:.2f} 小时）。")
        if args.preview:
            print("仅预览；ManicTime 和 LifeOS 均未修改。")
            return 0
        request = Request(
            API,
            data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
            headers={"Content-Type": "application/json; charset=utf-8"},
            method="POST",
        )
        with urlopen(request, timeout=30) as response:
            result = json.load(response)
        if result.get("date") != day.isoformat() or result.get("total_seconds") != seconds:
            raise RuntimeError("LifeOS 回读日期或总时长不一致，请检查本机数据。")
        print(
            "LifeOS 已同步："
            + ("本次有更新" if result.get("changed") else "与已有记录相同，未重复写入")
            + f"；应用 {len(result.get('applications', []))} 种，来源版本 {result.get('source_version')}。"
        )
        return 0
    except (ValueError, RuntimeError, sqlite3.Error, HTTPError, URLError) as error:
        print(f"同步失败，原数据未改：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
