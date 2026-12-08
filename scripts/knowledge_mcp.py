"""Local stdio MCP adapter. Stdout contains only newline-delimited JSON-RPC."""
import argparse
import json
import sys
from knowledge_client import KnowledgeClient, KnowledgeError

PROTOCOL = "2025-06-18"
REFERENCE = {"type": "object", "properties": {"type": {"type": "string"}, "id": {"type": "string"}, "version": {"type": "string"}}, "required": ["type", "id", "version"], "additionalProperties": False}
CONTEXT_REFERENCE = {"type": "object", "properties": {**REFERENCE["properties"], "start": {"type": ["integer", "null"], "minimum": 0}, "end": {"type": ["integer", "null"], "minimum": 0}}, "required": REFERENCE["required"], "additionalProperties": False}
SCHEMAS = {
    "capabilities": {"type": "object", "properties": {}, "additionalProperties": False},
    "query": {"type": "object", "properties": {"q": {"type": "string", "maxLength": 200}, "match": {"type": "string", "enum": ["literal", "semantic", "hybrid"], "default": "literal"}, "types": {"type": "array", "items": {"type": "string"}}, "from": {"type": "string"}, "to": {"type": "string"}, "include_undated": {"type": "boolean"}, "include_unavailable": {"type": "boolean"}, "cursor": {"type": "string"}, "limit": {"type": "integer", "minimum": 1, "maximum": 50}, "budget_chars": {"type": "integer", "minimum": 256, "maximum": 50000}}, "additionalProperties": False},
    "read": {"type": "object", "properties": {**REFERENCE["properties"], "start": {"type": "integer", "minimum": 0}, "max_chars": {"type": "integer", "minimum": 1, "maximum": 50000}}, "required": ["type", "id"], "additionalProperties": False},
    "context": {"type": "object", "properties": {"references": {"type": "array", "items": CONTEXT_REFERENCE, "maxItems": 50}, "budget_chars": {"type": "integer", "minimum": 256, "maximum": 50000}}, "required": ["references"], "additionalProperties": False},
    "relations": {"type": "object", "properties": {"anchor": {"type": "object", "properties": {"type": {"type": "string"}, "id": {"type": "string"}, "version": {"type": "string"}}, "required": ["type", "id"], "additionalProperties": False}, "direction": {"type": "string", "enum": ["in", "out", "both"], "default": "both"}, "types": {"type": "array", "items": {"type": "string"}}, "include_unavailable": {"type": "boolean", "default": False}, "limit": {"type": "integer", "minimum": 1, "maximum": 50}, "cursor": {"type": ["string", "null"]}}, "required": ["anchor"], "additionalProperties": False},
}


class Server:
    def __init__(self, client):
        self.client = client
        self.initializing = False
        self.ready = False

    def handle(self, request):
        identity = request.get("id")
        method = request.get("method")
        params = request.get("params", {})
        if method == "notifications/initialized" and "id" not in request:
            self.ready = self.initializing
            return None
        if "id" not in request:
            return None
        def error(code, message):
            return {"jsonrpc": "2.0", "id": identity, "error": {"code": code, "message": message}}
        if not isinstance(params, dict):
            return error(-32602, "Invalid params")
        if method == "initialize":
            self.initializing = True
            result = {"protocolVersion": PROTOCOL, "capabilities": {"tools": {"listChanged": False}}, "serverInfo": {"name": "djlife-knowledge", "version": "1"}, "instructions": "Read-only persisted evidence. Keep source, claim, ledger and observation boundaries; use pinned versions and coverage."}
        elif method == "ping":
            result = {}
        elif method not in ("tools/list", "tools/call"):
            return error(-32601, "Method not found")
        elif not self.ready:
            return error(-32000, "Initialize and send notifications/initialized first")
        elif method == "tools/list":
            result = {"tools": [{"name": "knowledge_" + name,
                                 "description": ("Read explicit one-hop relationships; follow returned references with knowledge_read"
                                                 if name == "relations" else
                                                 "Read-only " + name + " of persisted LifeOS evidence"),
                                 "inputSchema": schema,
                                 "annotations": {"readOnlyHint": True, "destructiveHint": False, "openWorldHint": False}}
                                for name, schema in SCHEMAS.items()]}
        else:
            name = params.get("name", "")
            if name not in ["knowledge_" + method for method in SCHEMAS] or not isinstance(params.get("arguments", {}), dict):
                return error(-32602, "Unknown tool or invalid arguments")
            try:
                data = self.client.call(name.removeprefix("knowledge_"), params.get("arguments", {}))
                rendered = json.dumps(data, ensure_ascii=False)
                rendered.encode("utf-8")
                result = {"content": [{"type": "text", "text": rendered}], "structuredContent": data, "isError": False}
            except UnicodeError:
                data = {"code": "KNOWLEDGE_INVALID_UNICODE", "message": "Knowledge response contains an incomplete Unicode character"}
                result = {"content": [{"type": "text", "text": json.dumps(data)}], "structuredContent": data, "isError": True}
            except (KnowledgeError, OSError, ValueError) as exception:
                data = exception.data if isinstance(exception, KnowledgeError) else {"code": "KNOWLEDGE_CLIENT_ERROR", "message": str(exception)}
                result = {"content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}], "structuredContent": data, "isError": True}
        return {"jsonrpc": "2.0", "id": identity, "result": result}


def main():
    parser = argparse.ArgumentParser(description=__doc__, epilog="For query, JSON payloads may set match=literal|semantic|hybrid. Unknown modes and offline semantic/hybrid requests return KNOWLEDGE_MATCH_UNSUPPORTED; the message distinguishes the reason.")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--base-url", help="Loopback KnowledgeAccess service URL (default: http://127.0.0.1:17830)")
    source.add_argument("--archive", help="Read a portable knowledge archive ZIP or extracted directory offline")
    args = parser.parse_args()
    try:
        if args.archive:
            from knowledge_archive import KnowledgeArchiveClient
            client = KnowledgeArchiveClient(args.archive)
        else:
            client = KnowledgeClient(args.base_url or "http://127.0.0.1:17830")
    except (KnowledgeError, OSError, ValueError) as exception:
        data = exception.data if isinstance(exception, KnowledgeError) else {"code": "KNOWLEDGE_CLIENT_ERROR", "message": str(exception)}
        print(json.dumps(data, ensure_ascii=False), file=sys.stderr)
        return 2
    server = Server(client)
    try:
        for line in sys.stdin:
            try:
                request = json.loads(line)
                if not isinstance(request, dict) or request.get("jsonrpc") != "2.0" or not isinstance(request.get("method"), str):
                    response = {"jsonrpc": "2.0", "id": request.get("id") if isinstance(request, dict) else None, "error": {"code": -32600, "message": "Invalid request"}}
                else:
                    # Invalid escaped lone surrogates in client frames must not be echoed to stdout.
                    try:
                        json.dumps(request, ensure_ascii=False).encode("utf-8")
                    except UnicodeError:
                        response = {"jsonrpc": "2.0", "id": None, "error": {"code": -32600, "message": "Invalid Unicode in request"}}
                    else:
                        response = server.handle(request)
            except (ValueError, TypeError, AttributeError):
                response = {"jsonrpc": "2.0", "id": None, "error": {"code": -32700, "message": "Invalid JSON-RPC request"}}
            if response is not None:
                print(json.dumps(response, ensure_ascii=False), flush=True)
    finally:
        close = getattr(client, "close", None)
        if close:
            close()


if __name__ == "__main__":
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8")
    main()
