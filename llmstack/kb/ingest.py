#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
知识库文档摄取：扫描目录，提取文本（md/txt/rst/py/json/csv/docx），分块入索引。
PDF 优先用 pdftotext（poppler-utils），没有则跳过并在结尾提示。

用法：
  python3 ingest.py --root /path/to/docs --db kb.db [--glob "*.md"]
"""
import argparse
import glob as globmod
import json
import os
import re
import zipfile
import xml.etree.ElementTree as ET

from kbindex import KbIndex

EXT_TEXT = {".md", ".txt", ".rst", ".py", ".json", ".csv", ".log", ".yaml", ".yml",
            ".html", ".xml", ".sql", ".sh", ".go", ".java", ".c", ".cpp", ".h", ".rs"}
EXT_DOCX = {".docx"}
EXT_PDF = {".pdf"}


def extract_docx(path):
    """零依赖 docx 文本提取（docx 即 zip+xml）。"""
    with zipfile.ZipFile(path) as z:
        xml = z.read("word/document.xml")
    root = ET.fromstring(xml)
    ns = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
    parts = []
    for p in root.iter("{http://schemas.openxmlformats.org/wordprocessingml/2006/main}p"):
        texts = [t.text or "" for t in p.iter(
            "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}t")]
        parts.append("".join(texts))
    return "\n".join(parts)


def extract_pdf(path):
    """调 pdftotext（poppler-utils）；不可用返回 None。"""
    import shutil
    import subprocess
    import tempfile
    if not shutil.which("pdftotext"):
        return None
    with tempfile.NamedTemporaryFile(suffix=".txt", delete=False) as f:
        out = f.name
    try:
        subprocess.run(["pdftotext", "-enc", "UTF-8", path, out],
                       check=True, capture_output=True, timeout=120)
        with open(out, encoding="utf-8", errors="replace") as f:
            return f.read()
    except Exception:
        return None
    finally:
        try:
            os.unlink(out)
        except OSError:
            pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", required=True)
    ap.add_argument("--db", default="kb.db")
    ap.add_argument("--glob", default="*")
    ap.add_argument("--max-mb", type=float, default=20)
    args = ap.parse_args()

    kb = KbIndex(args.db)
    files = [f for f in globmod.glob(os.path.join(args.root, "**", args.glob),
                                     recursive=True) if os.path.isfile(f)]
    skipped = []
    ok = 0
    for path in sorted(files):
        ext = os.path.splitext(path)[1].lower()
        try:
            if os.path.getsize(path) > args.max_mb * 1024 * 1024:
                skipped.append((path, "too large"))
                continue
            if ext in EXT_TEXT:
                with open(path, encoding="utf-8", errors="replace") as f:
                    text = f.read()
            elif ext in EXT_DOCX:
                text = extract_docx(path)
            elif ext in EXT_PDF:
                text = extract_pdf(path)
                if text is None:
                    skipped.append((path, "pdftotext not found"))
                    continue
            else:
                continue
            title = os.path.relpath(path, args.root)
            n = kb.add_doc(path, title, text)
            ok += 1
            print("  [+%d chunks] %s" % (n, title))
        except Exception as e:
            skipped.append((path, str(e)[:80]))
    print("\n完成: %d 个文档入库, 跳过 %d 个" % (ok, len(skipped)))
    for p, why in skipped[:20]:
        print("  [skip] %s (%s)" % (p, why))
    print("索引统计: %s" % json.dumps(kb.stats(), ensure_ascii=False))


if __name__ == "__main__":
    main()
