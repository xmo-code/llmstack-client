#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""知识库命令行检索：python3 search.py --db kb.db "查询词" --top 5"""
import argparse
import json

from kbindex import KbIndex


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("query")
    ap.add_argument("--db", default="kb.db")
    ap.add_argument("--top", type=int, default=5)
    args = ap.parse_args()

    kb = KbIndex(args.db)
    hits = kb.search(args.query, args.top)
    if not hits:
        print("无结果")
        return
    for h in hits:
        print("-" * 60)
        print("#%s [%.3f] %s (%s)" % (h["id"], h["score"], h["title"], h["source"]))
        print(h["text"])


if __name__ == "__main__":
    main()
