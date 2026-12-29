#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
代码库 Grep MCP（stdio）：在限定根目录内做正则搜索，返回文件名+行号+上下文。
避免智能体直接 shell grep 的注入与路径逃逸问题。

用法：
  python3 mcp_grep.py --root /path/to/repo1,/path/to/repo2
"""
import argparse
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mcplib import McpServer

ROOTS = []
MAX_FILES = 500
MAX_RESULTS = 60


def in_roots(path):
    real = os.path.realpath(path)
    for r in ROOTS:
        if real == r or real.startswith(r + os.sep):
            return True
    return False


def walk(root, include):
    out = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in
                       (".git", "node_modules", ".venv", "venv", "__pycache__",
                        "dist", "build", "target", ".idea", ".next")]
        for fn in filenames:
            if include and not re.match(include, fn):
                continue
            out.append(os.path.join(dirpath, fn))
            if len(out) >= MAX_FILES:
                return out
    return out


def do_grep(args):
    pattern = args.get("pattern", "")
    if not pattern:
        return {"error": "pattern 为空"}
    try:
        rx = re.compile(pattern, re.IGNORECASE if args.get("ignore_case", True) else 0)
    except re.error as e:
        return {"error": "正则错误: %s" % e}
    include = args.get("include") or None
    context = int(args.get("context", 0))
    max_results = int(args.get("max_results", MAX_RESULTS))

    results = []
    files_scanned = 0
    for root in ROOTS:
        for path in walk(root, include):
            files_scanned += 1
            try:
                with open(path, encoding="utf-8", errors="replace") as f:
                    lines = f.readlines()
            except Exception:
                continue
            hits = []
            for i, line in enumerate(lines):
                if rx.search(line):
                    hits.append(i)
                    if len(hits) >= max_results:
                        break
            for i in hits:
                lo = max(0, i - context)
                hi = min(len(lines), i + context + 1)
                results.append({
                    "path": os.path.relpath(path, root),
                    "line": i + 1,
                    "text": "".join(lines[lo:hi]).rstrip()[:600],
                })
                if len(results) >= max_results:
                    break
            if len(results) >= max_results:
                break
        if len(results) >= max_results:
            break
    return {"files_scanned": files_scanned, "matches": results,
            "truncated": len(results) >= max_results}


def main():
    global ROOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True, help="逗号分隔的可搜索根目录")
    args = ap.parse_args()
    ROOTS = [os.path.realpath(r) for r in args.root.split(",") if r.strip()]

    srv = McpServer("corp-grep")
    srv.tool("grep", "在允许的目录内做正则搜索，返回文件路径、行号和上下文。",
             {"properties": {
                 "pattern": {"type": "string"},
                 "include": {"type": "string", "description": "文件名正则，如 .*\\.py$"},
                 "context": {"type": "integer", "default": 1},
                 "max_results": {"type": "integer", "default": 60},
                 "ignore_case": {"type": "boolean", "default": True}},
              "required": ["pattern"]},
             do_grep)
    srv.run()


if __name__ == "__main__":
    main()
