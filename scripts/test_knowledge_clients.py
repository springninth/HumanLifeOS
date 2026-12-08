import json
import os
from pathlib import Path
import subprocess
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from knowledge_client import KnowledgeClient
from knowledge_mcp import Server

ROOT = Path(__file__).resolve().parent
ITEM = {"type": "capture", "id": "00000000-0000-4000-8000-000000000123", "version": "7", "text": "中文原文"}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if payload.get("cursor") == "stale":
            self.send_response(409)
            data = {"code": "KNOWLEDGE_CURSOR_STALE"}
        else:
            self.send_response(200)
            data = {"items": [ITEM], "as_of": "same-version"}
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        self.wfile.write(json.dumps(data, ensure_ascii=False).encode("utf-8"))


class KnowledgeClientTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.http = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.thread = threading.Thread(target=cls.http.serve_forever, daemon=True)
        cls.thread.start()
        cls.url = "http://127.0.0.1:" + str(cls.http.server_port)

    @classmethod
    def tearDownClass(cls):
        cls.http.shutdown()
        cls.http.server_close()
        cls.thread.join()

    def run_script(self, script, args, text):
        process = subprocess.run([sys.executable, str(ROOT / script), "--base-url", self.url, *args], input=text, encoding="utf-8", capture_output=True, timeout=10)
        self.assertEqual(0, process.returncode, process.stderr)
        return [json.loads(line) for line in process.stdout.splitlines()]

    def test_real_cli_and_mcp_subprocess_share_ids_versions_unicode(self):
        cli = self.run_script("knowledge_client.py", ["query"], '{"q":"中文"}')[0]
        messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "test", "version": "1"}}}, {"jsonrpc": "2.0", "method": "notifications/initialized"}, {"jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": {"name": "knowledge_query", "arguments": {"q": "中文"}}}]
        mcp = self.run_script("knowledge_mcp.py", [], "\n".join(json.dumps(message, ensure_ascii=False) for message in messages) + "\n")[-1]["result"]
        self.assertEqual(cli, mcp["structuredContent"])
        self.assertEqual(cli, json.loads(mcp["content"][0]["text"]))
        self.assertFalse(mcp["isError"])

    def test_lifecycle_unknown_methods_invalid_params_and_tool_errors(self):
        server = Server(KnowledgeClient(self.url))
        request = lambda method, params={}: {"jsonrpc": "2.0", "id": 1, "method": method, "params": params}
        self.assertEqual(-32000, server.handle(request("tools/list"))["error"]["code"])
        self.assertEqual(-32601, server.handle(request("missing"))["error"]["code"])
        self.assertEqual(-32602, server.handle(request("initialize", []))["error"]["code"])
        self.assertEqual("2025-06-18", server.handle(request("initialize"))["result"]["protocolVersion"])
        self.assertEqual(-32000, server.handle(request("tools/list"))["error"]["code"])
        server.handle({"method": "notifications/initialized"})
        self.assertEqual(4, len(server.handle(request("tools/list"))["result"]["tools"]))
        result = server.handle(request("tools/call", {"name": "knowledge_query", "arguments": {"cursor": "stale"}}))["result"]
        self.assertTrue(result["isError"])
        self.assertEqual("KNOWLEDGE_CURSOR_STALE", result["structuredContent"]["code"])

    def test_loopback_only_and_explicit_proxy_bypass(self):
        for url in ("https://example.com", "http://example.com", "http://user@localhost:17830", "http://localhost:17830/elsewhere"):
            with self.assertRaises(ValueError):
                KnowledgeClient(url)
        old = os.environ.get("http_proxy")
        os.environ["http_proxy"] = "http://127.0.0.1:1"
        try:
            self.assertEqual(ITEM, KnowledgeClient(self.url).call("read", {})["items"][0])
        finally:
            if old is None:
                os.environ.pop("http_proxy", None)
            else:
                os.environ["http_proxy"] = old


if __name__ == "__main__":
    unittest.main()
