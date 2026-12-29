#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
零依赖 MCP stdio 框架（JSON-RPC 2.0 over stdio）。
只实现 MCP 需要的子集：initialize / tools/list / tools/call / ping。
子类注册 tools 后 run() 即可被 opencode / Claude Desktop 等客户端加载。
"""
import json
import sys
import traceback


class McpServer:
    def __init__(self, name, version="1.0.0"):
        self.name = name
        self.version = version
        self.tools = {}

    def tool(self, name, description, schema, fn):
        schema = dict(schema)
        schema.setdefault("type", "object")
        self.tools[name] = {"description": description, "schema": schema, "fn": fn}

    def _rpc(self, msg):
        rid = msg.get("id")
        method = msg.get("method", "")
        params = msg.get("params") or {}
        try:
            if method == "initialize":
                return {"jsonrpc": "2.0", "id": rid, "result": {
                    "protocolVersion": "2024-11-05",
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": self.name, "version": self.version}}}
            if method == "notifications/initialized":
                return None
            if method == "ping":
                return {"jsonrpc": "2.0", "id": rid, "result": {}}
            if method == "tools/list":
                tools = [{"name": n, "description": t["description"],
                          "inputSchema": t["schema"]} for n, t in self.tools.items()]
                return {"jsonrpc": "2.0", "id": rid, "result": {"tools": tools}}
            if method == "tools/call":
                name = params.get("name", "")
                args = params.get("arguments") or {}
                t = self.tools.get(name)
                if not t:
                    return {"jsonrpc": "2.0", "id": rid,
                            "error": {"code": -32602, "message": "unknown tool: " + name}}
                try:
                    result = t["fn"](args)
                    text = result if isinstance(result, str) else \
                        json.dumps(result, ensure_ascii=False, indent=1, default=str)
                    return {"jsonrpc": "2.0", "id": rid, "result": {
                        "content": [{"type": "text", "text": text}]}}
                except Exception as e:
                    traceback.print_exc(file=sys.stderr)
                    return {"jsonrpc": "2.0", "id": rid, "result": {
                        "content": [{"type": "text", "text": "工具执行失败: %s" % e}],
                        "isError": True}}
            return {"jsonrpc": "2.0", "id": rid,
                    "error": {"code": -32601, "message": "method not found"}}
        except Exception as e:
            return {"jsonrpc": "2.0", "id": rid,
                    "error": {"code": -32603, "message": str(e)}}

    def run(self):
        for line in sys.stdin:
            line = line.strip()
            if not line:
                continue
            try:
                msg = json.loads(line)
            except Exception:
                continue
            resp = self._rpc(msg)
            if resp is not None:
                sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\n")
                sys.stdout.flush()
