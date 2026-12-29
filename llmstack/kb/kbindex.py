#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
零依赖知识库核心：分块、中文 bigram + 英文分词、TF-IDF 索引、余弦检索。
纯标准库，向量以 JSON 存 sqlite，万级文档内暴力检索毫秒级。
供 ingest.py / search.py / mcp_kb.py 复用。
"""
import json
import math
import re
import sqlite3

STOPWORDS = set("""的 了 和 是 在 有 与 及 或 对 为 以 于 之 这 那 一个 我们 你们 他们 可以
能够 需要 进行 通过 因为 所以 但是 如果 然后 以及 没有 什么 怎么 如何 为什么 一些
这个 这些 那些 自己 已经 就是 不是 还是 只是 比如 例如 其中 关于 由于 根据 按照 作为
都 也 就 而 但 或 不 没 很 更 最 被 把 让 使 从 到 上 下 中 内 外 前 后 时 后 还 又 再""".split())

WORD_RE = re.compile(r"[a-z0-9_]+")
CN_RE = re.compile(r"[\u4e00-\u9fff]")


def tokenize(text):
    """中文按 bigram，英文/数字按词，去停用词。返回 token 列表。"""
    text = text.lower()
    tokens = []
    # 先处理英文/数字词
    for m in WORD_RE.finditer(text):
        w = m.group()
        if w not in STOPWORDS:
            tokens.append(w)
    # 中文连续段做 bigram
    for seg in CN_RE.split(text):
        pass  # 英文段已处理，中文段在下面单独提取
    cn_runs = re.findall(r"[\u4e00-\u9fff]+", text)
    for run in cn_runs:
        run = re.sub(r"[的了和是在有与及或对为以于之这那]", " ", run)
        for part in run.split():
            if len(part) == 1:
                if part not in STOPWORDS:
                    tokens.append(part)
            else:
                for i in range(len(part) - 1):
                    tokens.append(part[i:i + 2])
    return tokens


def split_chunks(text, max_len=700, overlap=80):
    """按段落/句子边界分块，块间重叠 overlap 字符。"""
    paras = re.split(r"\n\s*\n", text)
    chunks = []
    buf = ""
    for para in paras:
        para = para.strip()
        if not para:
            continue
        if len(buf) + len(para) + 1 <= max_len:
            buf = (buf + "\n" + para).strip()
            continue
        # 当前段放不下：先把 buf 切成句级补满
        if buf:
            chunks.append(buf)
        # 段落本身太长，按句子切
        while len(para) > max_len:
            cut = max_len
            for m in re.finditer(r"[。！？!?；;]", para):
                if m.end() <= max_len:
                    cut = m.end()
            chunks.append(para[:cut])
            para = para[max(0, cut - overlap):]
        buf = para
    if buf:
        chunks.append(buf)
    return chunks


class KbIndex:
    """TF-IDF 稀疏向量索引（sqlite 存储）。"""

    def __init__(self, db_path):
        self.db = sqlite3.connect(db_path)
        self.db.execute(
            """CREATE TABLE IF NOT EXISTS chunks(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source TEXT, title TEXT, idx INTEGER,
                text TEXT, terms TEXT, UNIQUE(source, idx))"""
        )
        self.db.execute(
            """CREATE TABLE IF NOT EXISTS docs(
                path TEXT PRIMARY KEY, title TEXT, mtime REAL, n_chunks INTEGER)"""
        )
        self.db.commit()

    # ---- 写入
    def add_doc(self, path, title, text):
        chunks = split_chunks(text)
        # 清理旧版本
        self.db.execute("DELETE FROM chunks WHERE source=?", (path,))
        self.db.execute("DELETE FROM docs WHERE path=?", (path,))
        for i, ch in enumerate(chunks):
            terms = tokenize(ch)
            tf = {}
            for t in terms:
                tf[t] = tf.get(t, 0) + 1
            # 归一化 tf（cosine 用）
            norm = math.sqrt(sum(v * v for v in tf.values())) or 1.0
            vec = {t: v / norm for t, v in tf.items()}
            self.db.execute(
                "INSERT INTO chunks(source,title,idx,text,terms) VALUES(?,?,?,?,?)",
                (path, title, i, ch, json.dumps(vec, ensure_ascii=False)))
        self.db.execute(
            "INSERT INTO docs(path,title,mtime,n_chunks) VALUES(?,?,?,?)",
            (path, title, 0, len(chunks)))
        self.db.commit()
        return len(chunks)

    def rebuild_idf(self):
        """从 chunks 重建全局 idf（新文档入库后调用一次）。"""
        df = {}
        n = 0
        for (terms_json,) in self.db.execute("SELECT terms FROM chunks"):
            vec = json.loads(terms_json)
            n += 1
            for t in vec:
                df[t] = df.get(t, 0) + 1
        idf = {t: math.log((n + 1) / (d + 1)) + 1.0 for t, d in df.items()}
        return idf, n

    # ---- 检索
    def search(self, query, top_k=5):
        idf, n = self.rebuild_idf()
        q_tf = {}
        for t in tokenize(query):
            q_tf[t] = q_tf.get(t, 0) + 1
        norm = math.sqrt(sum(v * v for v in q_tf.values())) or 1.0
        hits = []
        for cid, source, title, text, terms_json in self.db.execute(
                "SELECT id,source,title,text,terms FROM chunks"):
            vec = json.loads(terms_json)
            score = 0.0
            for t, qv in q_tf.items():
                tv = vec.get(t)
                if tv:
                    score += (qv / norm) * tv * idf.get(t, 1.0)
            if score > 0:
                hits.append((score, cid, source, title, text))
        hits.sort(key=lambda h: -h[0])
        out = []
        for score, cid, source, title, text in hits[:top_k]:
            out.append({
                "id": cid, "source": source, "title": title,
                "score": round(score, 4),
                "text": text[:500],
            })
        return out

    def get(self, chunk_id):
        row = self.db.execute(
            "SELECT id,source,title,text FROM chunks WHERE id=?", (chunk_id,)).fetchone()
        if not row:
            return None
        return {"id": row[0], "source": row[1], "title": row[2], "text": row[3]}

    def stats(self):
        n_docs = self.db.execute("SELECT COUNT(*) FROM docs").fetchone()[0]
        n_chunks = self.db.execute("SELECT COUNT(*) FROM chunks").fetchone()[0]
        return {"docs": n_docs, "chunks": n_chunks}
