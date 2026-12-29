#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
零依赖 OpenAI 兼容多模型网关（仅 Python 标准库，内网离线可用）。

功能：
  1. 统一入口 /v1/models、/v1/chat/completions（流式 SSE + 非流式）
  2. 别名路由：corp/<alias> -> 上游真实模型；corp/auto -> 按任务内容自动选模型
  3. 负载均衡：同一上游可配多个 base_urls 轮询
  4. 测速统计：TTFT / 总耗时 / tokens 落 sqlite，/stats 查询各模型真实表现

用法：
  python3 gateway.py --config ../config/models.json
"""
import argparse
import json
import socket
import sqlite3
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from itertools import cycle


# ---------------------------------------------------------------- 配置
class Config:
    def __init__(self, path):
        with open(path, encoding="utf-8") as f:
            self.raw = json.load(f)
        self.upstreams = self.raw["upstreams"]
        self.aliases = self.raw["aliases"]
        self.rules = self.raw["rules"]
        self.default_alias = self.raw.get("default_alias", "fast")
        self.api_key = self.raw.get("api_key", "")
        self.timeouts = self.raw.get("timeouts", {"connect": 5, "read": 600})
        # 每个上游一个轮询器（多实例负载均衡）
        self._locks = {}
        self._cycles = {}
        for name, up in self.upstreams.items():
            urls = up.get("base_urls") or [up.get("base_url")]
            self._locks[name] = threading.Lock()
            self._cycles[name] = cycle(urls)

    def next_url(self, upstream_name):
        with self._locks[upstream_name]:
            return next(self._cycles[upstream_name])


# ---------------------------------------------------------------- 统计
class Stats:
    def __init__(self, db_path):
        self._local = threading.local()
        self.db_path = db_path
        self._init_db()

    def _conn(self):
        conn = getattr(self._local, "conn", None)
        if conn is None:
            conn = sqlite3.connect(self.db_path, check_same_thread=False)
            conn.execute("PRAGMA journal_mode=WAL")
            self._local.conn = conn
        return conn

    def _init_db(self):
        conn = sqlite3.connect(self.db_path)
        conn.execute(
            """CREATE TABLE IF NOT EXISTS req(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                model TEXT, upstream TEXT, ts REAL,
                ttft_ms REAL, total_ms REAL,
                prompt_tokens INTEGER, completion_tokens INTEGER,
                status INTEGER, error TEXT)"""
        )
        conn.commit()
        conn.close()

    def record(self, model, upstream, ttft_ms, total_ms, pt, ct, status, error=""):
        try:
            self._conn().execute(
                "INSERT INTO req(model,upstream,ts,ttft_ms,total_ms,prompt_tokens,"
                "completion_tokens,status,error) VALUES(?,?,?,?,?,?,?,?,?)",
                (model, upstream, time.time(), ttft_ms, total_ms, pt, ct, status, error),
            )
            self._conn().commit()
        except Exception:
            pass

    def summary(self):
        conn = sqlite3.connect(self.db_path)
        rows = conn.execute(
            "SELECT model, COUNT(*), AVG(ttft_ms), AVG(total_ms), "
            "SUM(prompt_tokens), SUM(completion_tokens), SUM(error!='') "
            "FROM req GROUP BY model"
        ).fetchall()
        out = {}
        for model, n, ttft, total, pt, ct, errs in rows:
            ttfts = [r[0] for r in conn.execute(
                "SELECT ttft_ms FROM req WHERE model=? AND ttft_ms IS NOT NULL", (model,))]
            ttfts.sort()

            def pct(xs, p):
                if not xs:
                    return None
                i = min(len(xs) - 1, int(len(xs) * p))
                return round(xs[i], 1)
            tok_s = round(ct / (total / 1000), 1) if total else None
            out[model] = {
                "n": n, "ttft_avg_ms": round(ttft, 1) if ttft else None,
                "ttft_p50_ms": pct(ttfts, 0.5), "ttft_p95_ms": pct(ttfts, 0.95),
                "total_avg_ms": round(total, 1) if total else None,
                "completion_tokens": ct, "tok_s": tok_s, "errors": errs,
            }
        conn.close()
        return out


# ---------------------------------------------------------------- 路由
def pick_alias(cfg, body):
    model = body.get("model", "")
    alias = model.split("/")[-1]
    if alias == "auto":
        text = ""
        for m in body.get("messages", []):
            text += str(m.get("content", "")) + "\n"
        text = text.lower()
        for rule in cfg.rules:
            for pat in rule["patterns"]:
                if pat.lower() in text:
                    return rule["alias"]
        return cfg.default_alias
    if alias in cfg.aliases:
        return alias
    return cfg.default_alias


def resolve_route(cfg, alias):
    """返回 (upstream_name, upstream_model)。"""
    if alias in cfg.upstreams:
        return alias, cfg.upstreams[alias]["model"]
    target = cfg.aliases.get(alias)
    if target in cfg.upstreams:
        return target, cfg.upstreams[target]["model"]
    return cfg.default_alias, cfg.upstreams[cfg.default_alias]["model"]


# ---------------------------------------------------------------- 上游调用
def parse_sse_token(line):
    """从 SSE 行提取 (content, completion_tokens 增量)。"""
    if not line.startswith("data:"):
        return None, 0
    data = line[5:].strip()
    if not data or data == "[DONE]":
        return None, 0
    try:
        obj = json.loads(data)
    except Exception:
        return None, 0
    ct = 0
    content = None
    for ch in obj.get("choices", []):
        d = ch.get("delta", {})
        if d.get("content"):
            content = (content or "") + d["content"]
            ct += len(d["content"])
    if obj.get("usage"):
        ct = obj["usage"].get("completion_tokens", ct)
    return content, ct


def call_upstream(cfg, upstream_name, upstream_model, payload):
    base = cfg.next_url(upstream_name).rstrip("/")
    url = base + "/chat/completions"
    up = cfg.upstreams[upstream_name]
    body = dict(payload)
    body["model"] = upstream_model
    req = urllib.request.Request(
        url,
        data=json.dumps(body).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": "Bearer " + up.get("api_key", ""),
        },
        method="POST",
    )
    # 分离连接/读超时：用 http.client 避免 socket.setdefaulttimeout 全局副作用
    import http.client
    from urllib.parse import urlparse
    parsed = urlparse(url)
    conn = http.client.HTTPConnection(parsed.hostname, parsed.port or 80,
                                      timeout=cfg.timeouts["connect"])
    conn.request("POST", parsed.path, body=json.dumps(body).encode("utf-8"),
                 headers={"Content-Type": "application/json",
                          "Authorization": "Bearer " + up.get("api_key", "")})
    resp = conn.getresponse()
    # 读取超时在 socket 层面已由 connect timeout 覆盖；如需更精细可用 sock.settimeout
    return resp


def count_prompt_tokens(body):
    text = ""
    for m in body.get("messages", []):
        c = m.get("content", "")
        if isinstance(c, str):
            text += c + "\n"
    # 中文约 1 token/字，英文约 4 字符/token 的粗略估算
    cn = sum(1 for ch in text if "\u4e00" <= ch <= "\u9fff")
    en = len(text) - cn
    return cn + en // 4


# ---------------------------------------------------------------- HTTP
class Handler(BaseHTTPRequestHandler):
    cfg = None  # type: Config
    stats = None  # type: Stats
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def _check_auth(self):
        if not self.cfg.api_key:
            return True
        auth = self.headers.get("Authorization", "")
        return auth == "Bearer " + self.cfg.api_key

    def _json(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if not self._check_auth():
            return self._json(401, {"error": "unauthorized"})
        if self.path == "/health":
            return self._json(200, {"ok": True})
        if self.path == "/stats":
            return self._json(200, {"models": self.stats.summary()})
        if self.path == "/v1/models":
            models = [
                {"id": "corp/" + a, "object": "model", "owned_by": "corp"}
                for a in self.cfg.aliases
            ]
            return self._json(200, {"object": "list", "data": models})
        return self._json(404, {"error": "not found"})

    def do_POST(self):
        if not self._check_auth():
            return self._json(401, {"error": "unauthorized"})
        if self.path not in ("/v1/chat/completions", "/chat/completions"):
            return self._json(404, {"error": "not found"})
        length = int(self.headers.get("Content-Length", 0))
        raw = self.rfile.read(length)
        try:
            body = json.loads(raw)
        except Exception:
            return self._json(400, {"error": "bad json"})
        self._chat(body)

    def _chat(self, body):
        alias = pick_alias(self.cfg, body)
        upstream_name, upstream_model = resolve_route(self.cfg, alias)
        stream = bool(body.get("stream", False))
        pt = count_prompt_tokens(body)
        t0 = time.time()
        ttft = None
        ct = 0
        status = 200
        error = ""
        try:
            resp = call_upstream(self.cfg, upstream_name, upstream_model, body)
            if stream:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.send_header("Cache-Control", "no-cache")
                self.end_headers()
                for line in resp:
                    line = line.decode("utf-8", "replace")
                    content, dct = parse_sse_token(line)
                    if content and ttft is None:
                        ttft = (time.time() - t0) * 1000
                    ct += dct
                    try:
                        self.wfile.write(line.encode("utf-8"))
                        self.wfile.flush()
                    except OSError:
                        # 客户端主动断开（含 Windows 的 ConnectionAbortedError）：视为正常结束
                        break
                    # 上游可能保持 keep-alive 连接不关闭：收到 [DONE] 立即结束，避免线程挂起、统计漏记
                    if line.strip() == "data: [DONE]":
                        break
            else:
                data = json.load(resp)
                ct = (data.get("usage") or {}).get("completion_tokens", 0)
                ttft = (time.time() - t0) * 1000
                self._json(200, data)
        except urllib.error.HTTPError as e:
            status = e.code
            error = "upstream http %d" % e.code
            try:
                body_text = e.read().decode("utf-8", "replace")
                self._json(e.code, json.loads(body_text))
            except Exception:
                self._json(e.code, {"error": error})
        except Exception as e:
            status = 502
            error = "%s: %s" % (type(e).__name__, e)
            self._json(502, {"error": error})
        finally:
            total = (time.time() - t0) * 1000
            self.stats.record(alias, upstream_name, ttft, total, pt, ct, status, error)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", default="../config/models.json")
    ap.add_argument("--host", default=None)
    ap.add_argument("--port", type=int, default=None)
    args = ap.parse_args()

    cfg = Config(args.config)
    listen = cfg.raw.get("listen", {})
    host = args.host or listen.get("host", "0.0.0.0")
    port = args.port or listen.get("port", 8080)

    Handler.cfg = cfg
    Handler.stats = Stats(cfg.raw.get("stats_db", "stats.db"))

    srv = ThreadingHTTPServer((host, port), Handler)
    print("[gateway] listening on http://%s:%d  (stats: /stats)" % (host, port))
    print("[gateway] aliases: " + ", ".join("corp/" + a for a in cfg.aliases))
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
