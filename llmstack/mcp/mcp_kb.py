#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
知识库检索 MCP（stdio）：把本地 TF-IDF 知识库暴露给智能体。
工具：kb_search（检索）、kb_get（取全文块）、kb_stats（索引概况）。

用法：
  python3 mcp_kb.py --index /path/to/kb.db
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "kb"))
from mcplib import McpServer
from kbindex import KbIndex

KB = None


def main():
    global KB
    ap = argparse.ArgumentParser()
    ap.add_argument("--index", required=True, help="kb.db 路径")
    args = ap.parse_args()
    KB = KbIndex(args.index)

    srv = McpServer("corp-knowledge-base")
    srv.tool("kb_search", "在知识库中检索与问题最相关的文档片段（TF-IDF 余弦相似度）。",
             {"properties": {"query": {"type": "string"},
                             "top_k": {"type": "integer", "default": 5}}},
             lambda a: KB.search(a.get("query", ""), int(a.get("top_k", 5))))
    srv.tool("kb_get", "按 id 取知识库片段全文。",
             {"properties": {"chunk_id": {"type": "integer"}},
              "required": ["chunk_id"]},
             lambda a: KB.get(int(a["chunk_id"])))
    srv.tool("kb_stats", "知识库索引概况（文档数、片段数）。",
             {"properties": {}},
             lambda a: KB.stats())
    srv.run()


if __name__ == "__main__":
    main()
