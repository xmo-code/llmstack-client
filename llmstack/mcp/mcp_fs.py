#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
受控文件系统 MCP（stdio）：智能体在限定根目录内读写文件，
realpath 校验防止符号链接逃逸，单文件读取上限 256KB。

用法：
  python3 mcp_fs.py --roots /path/to/project,/path/to/notes
"""
import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mcplib import McpServer

ROOTS = []
MAX_READ = 256 * 1024


def resolve(path):
    """把路径解析到根目录内，返回绝对路径；越界返回 None。"""
    if not path:
        return None
    if os.path.isabs(path):
        cand = os.path.realpath(path)
        for r in ROOTS:
            if cand == r or cand.startswith(r + os.sep):
                return cand
        return None
    for r in ROOTS:
        cand = os.path.realpath(os.path.join(r, path))
        if cand == r or cand.startswith(r + os.sep):
            return cand
    return None


def do_read(args):
    p = resolve(args.get("path", ""))
    if not p:
        return {"error": "路径不在允许范围内"}
    if not os.path.isfile(p):
        return {"error": "不是文件"}
    size = os.path.getsize(p)
    if size > MAX_READ:
        return {"error": "文件过大（%d 字节，上限 %d）" % (size, MAX_READ)}
    with open(p, encoding="utf-8", errors="replace") as f:
        return {"path": p, "content": f.read()}


def do_write(args):
    p = resolve(args.get("path", ""))
    if not p:
        return {"error": "路径不在允许范围内"}
    content = args.get("content", "")
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8") as f:
        f.write(content)
    return {"path": p, "bytes": len(content.encode("utf-8"))}


def do_list(args):
    p = resolve(args.get("path", "")) or ROOTS[0]
    if not os.path.isdir(p):
        return {"error": "不是目录"}
    items = []
    for name in sorted(os.listdir(p)):
        full = os.path.join(p, name)
        items.append({"name": name, "type": "dir" if os.path.isdir(full) else "file",
                      "size": os.path.getsize(full) if os.path.isfile(full) else None})
    return {"path": p, "items": items[:500]}


def main():
    global ROOTS
    ap = argparse.ArgumentParser()
    ap.add_argument("--roots", required=True, help="逗号分隔的允许根目录")
    args = ap.parse_args()
    ROOTS = [os.path.realpath(r) for r in args.roots.split(",") if r.strip()]

    srv = McpServer("corp-fs")
    srv.tool("fs_read", "读取允许范围内的文本文件。",
             {"properties": {"path": {"type": "string"}}, "required": ["path"]}, do_read)
    srv.tool("fs_write", "写文本文件（覆盖）。",
             {"properties": {"path": {"type": "string"}, "content": {"type": "string"}},
              "required": ["path", "content"]}, do_write)
    srv.tool("fs_list", "列出目录内容。",
             {"properties": {"path": {"type": "string"}}}, do_list)
    srv.run()


if __name__ == "__main__":
    main()
