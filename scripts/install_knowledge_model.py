"""Explicitly install the pinned public embedding model; no personal data is sent.

The running provider never calls this installer or downloads dependencies.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
from urllib.request import ProxyHandler, build_opener


def valid(path, expected):
    if not path.is_file() or path.stat().st_size != expected["size"]:
        return False
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest() == expected["sha256"]


def main():
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-dir", type=Path, default=root / ".runtime/models/bge-small-zh-v1.5")
    parser.add_argument("--proxy", help="Optional HTTP(S) proxy for this public download only")
    args = parser.parse_args()
    manifest = json.loads((root / "scripts/knowledge_model_manifest.json").read_text(encoding="utf-8"))
    destination = args.model_dir.resolve()
    destination.mkdir(parents=True, exist_ok=True)
    opener = build_opener(ProxyHandler({"http": args.proxy, "https": args.proxy})) if args.proxy else build_opener()
    for name, expected in manifest["files"].items():
        path = destination / name
        if valid(path, expected):
            print("Already installed:", name, flush=True)
            continue
        path.parent.mkdir(parents=True, exist_ok=True)
        temporary = path.with_name(path.name + ".download")
        url = f"https://huggingface.co/{manifest['model_id']}/resolve/{manifest['revision']}/{name}"
        try:
            with opener.open(url, timeout=120) as response, temporary.open("wb") as output:
                count = 0
                while block := response.read(1024 * 1024):
                    count += len(block)
                    if count > expected["size"]:
                        raise ValueError("Public model file exceeds its pinned size: " + name)
                    output.write(block)
            if not valid(temporary, expected):
                raise ValueError("Public model file does not match its pinned hash: " + name)
            os.replace(temporary, path)
            print("Installed:", name, flush=True)
        finally:
            if temporary.exists():
                temporary.unlink()
    (destination / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("Local model files ready:", destination)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, ValueError) as error:
        print("Model installation failed:", error, file=sys.stderr)
        raise SystemExit(1)
