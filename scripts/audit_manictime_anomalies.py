"""Read-only detail audit for known ManicTime application-hour anomalies.

This script reads only Ar_Timeline, Ar_ApplicationByDay, and Ar_CommonGroup
from ManicTimeReports.db. It never writes to ManicTime or LifeOS.
"""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import datetime as dt
import os
from pathlib import Path
import re
import sqlite3
import sys


DEFAULT_DB = Path(os.environ.get("LOCALAPPDATA", "")) / "Finkit" / "ManicTime" / "ManicTimeReports.db"
DEFAULT_DATES = ("2026-09-11", "2026-09-17", "2026-08-19")
HOUR_FORMAT = re.compile(r"\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\Z")

if not sys.stdout.isatty():
    sys.stdout.reconfigure(encoding="utf-8")


def aggregate_rows(rows):
    """Aggregate already-fetched rows; kept separate for database-free tests."""
    hour_stats: dict[str, list[int]] = defaultdict(lambda: [0, 0])
    key_counts: Counter[tuple[str, int, int]] = Counter()
    app_by_hour: dict[str, dict[tuple[int, str], list[int]]] = defaultdict(
        lambda: defaultdict(lambda: [0, 0])
    )
    unmapped = 0
    negative = 0
    for row_report, hour, common_id, name, seconds in rows:
        hour_text = str(hour)
        common = int(common_id)
        value = int(seconds)
        hour_stats[hour_text][0] += 1
        hour_stats[hour_text][1] += value
        key_counts[(hour_text, int(row_report), common)] += 1
        app = (common, str(name) if name is not None else "<未映射>")
        app_by_hour[hour_text][app][0] += 1
        app_by_hour[hour_text][app][1] += value
        unmapped += name is None
        negative += value < 0
    return hour_stats, key_counts, app_by_hour, unmapped, negative


def validation_stats(rows, date: str):
    """Count row-level fields rejected by the LifeOS day-import contract."""
    result = Counter()
    for _, hour, _, name, seconds in rows:
        try:
            value = int(seconds)
        except (TypeError, ValueError):
            result["seconds_not_integer"] += 1
        else:
            result["seconds_negative"] += value < 0
            result["seconds_over_3600"] += value > 3600

        app = "" if name is None else str(name)
        result["application_empty"] += not app.strip()
        result["application_over_200_chars"] += len(app) > 200

        hour_text = str(hour)
        if not HOUR_FORMAT.fullmatch(hour_text):
            result["hour_format_invalid"] += 1
            continue
        try:
            parsed = dt.datetime.strptime(hour_text, "%Y-%m-%d %H:%M:%S")
        except ValueError:
            result["hour_format_invalid"] += 1
            continue
        result["hour_cross_date"] += parsed.date().isoformat() != date
        result["hour_not_exact_hour"] += parsed.minute != 0 or parsed.second != 0
    return result


def audit(database: Path, dates: tuple[str, ...]) -> None:
    if not database.is_file():
        raise RuntimeError(f"ManicTime 报表库不存在：{database}")

    # SQLite URI read-only mode plus query_only provides two independent guards.
    connection = sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True, timeout=10)
    try:
        connection.execute("PRAGMA query_only=ON")
        timelines = connection.execute(
            "SELECT ReportId, SchemaVersion FROM Ar_Timeline "
            "WHERE SchemaName='ManicTime/Applications'"
        ).fetchall()
        if len(timelines) != 1:
            raise RuntimeError("无法唯一识别 ManicTime/Applications 时间线，已停止审计。")
        report_id, schema_version = timelines[0]
        print(f"时间线=ManicTime/Applications report_id={report_id} schema={schema_version}")

        for date in dates:
            day = dt.date.fromisoformat(date)
            end = (day + dt.timedelta(days=1)).isoformat()
            rows = connection.execute(
                "SELECT d.ReportId, d.Hour, d.CommonId, g.Name, d.TotalSeconds "
                "FROM Ar_ApplicationByDay d "
                "LEFT JOIN Ar_CommonGroup g ON g.CommonId=d.CommonId "
                "WHERE d.ReportId=? AND d.Hour>=? AND d.Hour<? "
                "ORDER BY d.Hour,d.CommonId,d.TotalSeconds",
                (report_id, day.isoformat(), end),
            ).fetchall()
            if not rows:
                print(f"\n日期 {date}: 无记录")
                continue

            hour_stats, key_counts, app_by_hour, unmapped, negative = aggregate_rows(rows)
            checks = validation_stats(rows, day.isoformat())

            duplicate_keys = {key: count for key, count in key_counts.items() if count > 1}
            duplicate_rows = sum(count - 1 for count in duplicate_keys.values())
            over_hours = [hour for hour, (_, total) in hour_stats.items() if total > 3600]
            print(f"\n日期 {date}: {len(rows)} 条原始行；小时数={len(hour_stats)}；")
            print(
                f"重复键={len(duplicate_keys)} 组（多余行={duplicate_rows}）；"
                f"未映射行={unmapped}；负秒数行={negative}；超额小时={len(over_hours)}"
            )
            print(
                "服务端字段校验计数："
                f"秒数<0 {checks['seconds_negative']}，秒数>3600 {checks['seconds_over_3600']}，"
                f"应用名空 {checks['application_empty']}，应用名>200字符 {checks['application_over_200_chars']}，"
                f"Hour格式无效 {checks['hour_format_invalid']}，非整点 {checks['hour_not_exact_hour']}，"
                f"跨日 {checks['hour_cross_date']}"
            )
            print("每小时：小时 | 原始行数 | 秒数合计")
            for hour in sorted(hour_stats):
                count, total = hour_stats[hour]
                flag = "  **超过3600**" if total > 3600 else ""
                print(f"  {hour} | {count} | {total}{flag}")

            if duplicate_keys:
                print("重复键详情：Hour / ReportId / CommonId / 行数")
                for (hour, dup_report, common), count in sorted(duplicate_keys.items()):
                    print(f"  {hour} / {dup_report} / {common} / {count}")

            for hour in over_hours:
                print(f"超额小时应用构成 {hour}: CommonId / Name / 原始行数 / 秒数合计")
                for (common, name), (count, total) in sorted(
                    app_by_hour[hour].items(), key=lambda item: (-item[1][1], item[0][0])
                ):
                    print(f"  {common} / {name} / {count} / {total}")
    finally:
        connection.close()


def main() -> int:
    parser = argparse.ArgumentParser(
        description="只读检查指定 ManicTime 应用时间线日期的小时异常与重复键"
    )
    parser.add_argument("--db", type=Path, default=DEFAULT_DB, help="ManicTimeReports.db 路径")
    parser.add_argument(
        "--dates",
        nargs="+",
        default=DEFAULT_DATES,
        metavar="YYYY-MM-DD",
        help="要检查的日期，默认 2026-09-11、2026-09-17 和 2026-08-19",
    )
    args = parser.parse_args()
    for date in args.dates:
        try:
            parsed = dt.date.fromisoformat(date)
        except ValueError:
            parser.error(f"日期格式应为 YYYY-MM-DD：{date}")
        if parsed.isoformat() != date:
            parser.error(f"日期格式应为 YYYY-MM-DD：{date}")
    try:
        audit(args.db, tuple(args.dates))
        print("\n只读审计完成；未向任何数据库写入。")
        return 0
    except (OSError, RuntimeError, sqlite3.Error, ValueError) as error:
        print(f"审计失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
