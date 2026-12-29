#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
SQLite 查询 MCP（stdio）：智能体可对白名单内的 sqlite 库执行只读查询。

用法：
  python3 mcp_sqlite.py --dbs /path/a.db,/path/b.db
"""
import argparse
import os
import sqlite3
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from mcplib import McpServer

DBS = {}


def do_query(args):
    name = args.get("db", "")
    sql = (args.get("sql") or "").strip()
    if name not in DBS:
        return {"error": "未知数据库，可用: %s" % ", ".join(DBS)}
    if not sql.lower().startswith(("select", "with", "pragma", "explain")):
        return {"error": "仅允许只读查询（SELECT/PRAGMA/WITH）"}
    max_rows = int(args.get("max_rows", 50))
    try:
        conn = sqlite3.connect("file:%s?mode=ro" % DBS[name], uri=True)
        cur = conn.execute(sql)
        cols = [d[0] for d in cur.description or []]
        rows = cur.fetchmany(max_rows + 1)
        conn.close()
        return {"columns": cols,
                "rows": [list(r) for r in rows[:max_rows]],
                "truncated": len(rows) > max_rows}
    except sqlite3.Error as e:
        return {"error": str(e)}


def main():
    global DBS
    ap = argparse.ArgumentParser()
    ap.add_argument("--dbs", required=True, help="name=path 逗号分隔")
    args = ap.parse_args()
    for item in args.dbs.split(","):
        item = item.strip()
        if not item:
            continue
        if "=" in item:
            name, path = item.split("=", 1)
        else:
            name, path = os.path.splitext(os.path.basename(item))[0], item
        DBS[name.strip()] = path.strip()

    srv = McpServer("corp-sqlite")
    srv.tool("sqlite_query", "对白名单 sqlite 数据库执行只读 SQL 查询。",
             {"properties": {
                 "db": {"type": "string"},
                 "sql": {"type": "string"},
                 "max_rows": {"type": "integer", "default": 50}},
              "required": ["db", "sql"]},
             do_query)
    srv.run()


if __name__ == "__main__":
    main()
