"""Pure protocol tests; no sockets, database, or model calls."""
import json
import unittest
from knowledge_client import KnowledgeError
from knowledge_mcp import Server


class UnicodeProtocolTest(unittest.TestCase):
    def ready(self, client):
        server = Server(client)
        server.handle({"id": 1, "method": "initialize"})
        server.handle({"method": "notifications/initialized"})
        return server

    def request(self):
        return {"id": 2, "method": "tools/call", "params": {"name": "knowledge_read", "arguments": {"type": "capture", "id": "synthetic", "start": 21, "max_chars": 1}}}

    def test_invalid_surrogate_response_is_error_not_process_encoding_crash(self):
        class Client:
            def call(self, method, payload):
                return {"item": {"text": "\ud83d"}}
        result = self.ready(Client()).handle(self.request())
        self.assertTrue(result["result"]["isError"])
        self.assertEqual("KNOWLEDGE_INVALID_UNICODE", result["result"]["structuredContent"]["code"])
        json.dumps(result, ensure_ascii=False).encode("utf-8")

    def test_server_boundary_error_is_preserved_and_next_request_can_succeed(self):
        class Client:
            def call(self, method, payload):
                if payload["max_chars"] == 1:
                    raise KnowledgeError({"code": "KNOWLEDGE_CHAR_LIMIT", "message": "至少使用 2 个 UTF-16 单位"})
                return {"item": {"text": "🙂", "next_start": 23}}
        server = self.ready(Client())
        first = server.handle(self.request())
        self.assertTrue(first["result"]["isError"])
        self.assertEqual("KNOWLEDGE_CHAR_LIMIT", first["result"]["structuredContent"]["code"])
        request = self.request()
        request["params"]["arguments"]["max_chars"] = 2
        second = server.handle(request)
        self.assertFalse(second["result"]["isError"])
        self.assertEqual("🙂", second["result"]["structuredContent"]["item"]["text"])
        json.dumps(second, ensure_ascii=False).encode("utf-8")


if __name__ == "__main__":
    unittest.main()
