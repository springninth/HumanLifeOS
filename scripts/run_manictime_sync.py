"""Keep ManicTime Applications daily aggregates current while LifeOS runs.

This worker uses the same read-only source importer and resume state as the
manual command. It never reads document/window timelines, screenshots or Steam.
"""

from __future__ import annotations

import argparse
from contextlib import redirect_stderr, redirect_stdout
import datetime as dt
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import time
from urllib.request import urlopen

import import_manictime_history as history


ROOT = Path(__file__).resolve().parent.parent
STATUS = ROOT / ".runtime" / "run" / "manictime-sync-status.json"
HEALTH = "http://127.0.0.1:17830/api/v1/health"
RESULT = re.compile(r"结果：(.*)")
SOURCE_DAYS = re.compile(r"来源库中有记录的日期：(\d+) 天")


def now() -> str:
    return dt.datetime.now().astimezone().isoformat(timespec="seconds")


def save_status(path: Path, payload: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", dir=path.parent,
            prefix=path.name + ".", suffix=".tmp", delete=False,
        ) as output:
            temporary = output.name
            json.dump(payload, output, ensure_ascii=False, indent=2)
            output.write("\n")
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, path)
    finally:
        if temporary and os.path.exists(temporary):
            os.unlink(temporary)


def server_healthy(url: str = HEALTH) -> bool:
    try:
        with urlopen(url, timeout=5) as response:
            return json.load(response).get("app") == "DJlife_OS"
    except (OSError, ValueError, KeyError):
        return False


def run_lock(status_path: Path, wait_seconds: float = 0.0):
    """Keep concurrent one-shot requests from racing their status receipt.

    The history importer still owns the data/state lock. This smaller lock only
    serializes workers that share one status file, so a manual import remains
    safe and a second web request can return promptly instead of queuing.
    """
    return history.apply_lock(status_path.with_name(status_path.name + ".run"), wait_seconds)


def _run_once(status_path: Path, state_path: Path) -> dict:
    """Perform one idempotent pass and record a readable local receipt."""
    previous = {}
    try:
        if status_path.exists():
            previous = json.loads(status_path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        pass
    status = {
        "source": "ManicTime/Applications",
        "state": "running",
        "last_attempt_at": now(),
        "last_success_at": previous.get("last_success_at"),
        "last_result": previous.get("last_result"),
    }
    save_status(status_path, status)
    output, errors = io.StringIO(), io.StringIO()
    try:
        with redirect_stdout(output), redirect_stderr(errors):
            exit_code = history.main(["--apply", "--resume", "--state", str(state_path)])
        summary = next((m.group(1) for line in reversed(output.getvalue().splitlines()) if (m := RESULT.fullmatch(line))), "")
        source_days = next((int(m.group(1)) for line in output.getvalue().splitlines() if (m := SOURCE_DAYS.search(line))), None)
        status["state"] = "ok" if exit_code == 0 else "error"
        status["last_result"] = summary or None
        if exit_code == 0:
            status["last_success_at"] = now()
            try:
                state = history.load_state(state_path, history.DEFAULT_DB)
                successful = sorted(date for date, row in state["days"].items() if row.get("status") == "success")
                status["source_coverage"] = {
                    "reported_days": source_days,
                    "synced_days": len(successful),
                    "first_date": successful[0] if successful else None,
                    "last_date": successful[-1] if successful else None,
                }
            except (OSError, ValueError, KeyError, json.JSONDecodeError):
                # A complete pass is still valid if the optional receipt summary
                # cannot be reconstructed. Do not turn it into a false failure.
                pass
        else:
            status["message"] = errors.getvalue().strip().splitlines()[-1] if errors.getvalue().strip() else "同步失败，详见手动导入输出"
    except Exception as error:
        status["state"] = "error"
        status["last_result"] = None
        status["message"] = str(error)
    status["last_finished_at"] = now()
    save_status(status_path, status)
    print(f"{status['last_finished_at']} ManicTime {status['state']}: {status['last_result'] or status.get('message', '')}", flush=True)
    return status


def run_once(status_path: Path = STATUS, state_path: Path = history.DEFAULT_STATE) -> dict:
    """Run one pass if no other worker currently owns this receipt."""
    try:
        with run_lock(status_path):
            return _run_once(status_path, state_path)
    except RuntimeError as error:
        return {
            "source": "ManicTime/Applications",
            "state": "busy",
            "last_attempt_at": now(),
            "message": "已有 ManicTime 检查正在运行，请稍后刷新。",
            "lock_error": str(error),
        }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="LifeOS 运行期间自动同步 ManicTime 应用时长")
    parser.add_argument("--interval-minutes", type=int, default=30)
    parser.add_argument("--once", action="store_true", help="只运行一轮，便于本机检查")
    parser.add_argument("--status", type=Path, default=STATUS)
    parser.add_argument("--state", type=Path, default=history.DEFAULT_STATE)
    args = parser.parse_args(argv)
    if args.interval_minutes < 1:
        parser.error("--interval-minutes 必须至少为 1")
    if not server_healthy():
        print("LifeOS 未就绪；ManicTime 自动同步未开始。", file=sys.stderr)
        return 1
    while True:
        status = run_once(args.status, args.state)
        if args.once:
            return 0 if status["state"] == "ok" else 1
        # Poll health while sleeping so a crashed server does not leave an
        # orphan worker for the whole interval. Startup/stop scripts also own PID.
        deadline = time.monotonic() + args.interval_minutes * 60
        failures = 0
        while time.monotonic() < deadline:
            time.sleep(min(10.0, max(0.0, deadline - time.monotonic())))
            if server_healthy():
                failures = 0
            else:
                failures += 1
                if failures >= 3:
                    print("LifeOS 已断开；ManicTime 自动同步退出。", flush=True)
                    return 0


if __name__ == "__main__":
    raise SystemExit(main())
