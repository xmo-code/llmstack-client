#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""LLMStack Client 与 llmstack 知识库之间的 JSON 桥。

用法：
  python kb_bridge.py --backend <llmstack 目录> stats  --db kb.db
  python kb_bridge.py --backend <llmstack 目录> search --db kb.db --query "查询" --top 5
  python kb_bridge.py --backend <llmstack 目录> ingest --db kb.db --root /data/docs [--glob "*"] [--max-mb 20]

输出：每行一个 JSON（stdout）。
"""
import argparse
import glob as globmod
import json
import os
import sys


def out(obj):
    print(json.dumps(obj, ensure_ascii=False), flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--backend", required=True, help="llmstack 代码根目录")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("stats")
    p.add_argument("--db", required=True)

    p = sub.add_parser("search")
    p.add_argument("--db", required=True)
    p.add_argument("--query", required=True)
    p.add_argument("--top", type=int, default=5)

    p = sub.add_parser("ingest")
    p.add_argument("--db", required=True)
    p.add_argument("--root", required=True)
    p.add_argument("--glob", default="*")
    p.add_argument("--max-mb", type=float, default=20)

    args = ap.parse_args()

    kbdir = os.path.join(args.backend, "kb")
    if os.path.isdir(kbdir):
        sys.path.insert(0, kbdir)

    try:
        from kbindex import KbIndex

        if args.cmd == "stats":
            kb = KbIndex(args.db)
            st = kb.stats()
            size = os.path.getsize(args.db) if os.path.exists(args.db) else 0
            out({"docs": st["docs"], "chunks": st["chunks"], "size_bytes": size})

        elif args.cmd == "search":
            kb = KbIndex(args.db)
            hits = kb.search(args.query, args.top)
            out([
                {
                    "id": h.get("id"),
                    "title": h.get("title", ""),
                    "source": h.get("source", ""),
                    "score": h.get("score", 0.0),
                    "text": h.get("text", ""),
                }
                for h in hits
            ])

        elif args.cmd == "ingest":
            import ingest as ingest_mod

            kb = KbIndex(args.db)
            files = [
                f
                for f in globmod.glob(os.path.join(args.root, "**", args.glob), recursive=True)
                if os.path.isfile(f)
            ]
            files.sort()
            out({"type": "total", "count": len(files)})

            ok = 0
            skipped = 0
            for path in files:
                ext = os.path.splitext(path)[1].lower()
                try:
                    if os.path.getsize(path) > args.max_mb * 1024 * 1024:
                        skipped += 1
                        out({"type": "skip", "path": path, "reason": "too large"})
                        continue

                    if ext in ingest_mod.EXT_TEXT:
                        with open(path, encoding="utf-8", errors="replace") as f:
                            text = f.read()
                    elif ext in ingest_mod.EXT_DOCX:
                        text = ingest_mod.extract_docx(path)
                    elif ext in ingest_mod.EXT_PDF:
                        text = ingest_mod.extract_pdf(path)
                        if text is None:
                            skipped += 1
                            out({"type": "skip", "path": path, "reason": "pdftotext not found"})
                            continue
                    else:
                        continue

                    if not text or not text.strip():
                        skipped += 1
                        out({"type": "skip", "path": path, "reason": "empty"})
                        continue

                    title = os.path.relpath(path, args.root)
                    n = kb.add_doc(path, title, text)
                    ok += 1
                    out({"type": "file", "path": title, "chunks": n})
                except Exception as e:  # noqa: BLE001
                    skipped += 1
                    out({"type": "skip", "path": path, "reason": str(e)[:120]})

            st = kb.stats()
            out({
                "type": "done",
                "ok": ok,
                "skipped": skipped,
                "docs": st["docs"],
                "chunks": st["chunks"],
            })

    except Exception as e:  # noqa: BLE001
        out({"error": str(e)})
        sys.exit(1)


if __name__ == "__main__":
    main()
