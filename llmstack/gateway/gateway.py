#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
零依赖 OpenAI 兼容多模型网关（仅 Python 标准库，内网离线可用）。

功能：
  1. 统一入口 /v1/models、/v1/chat/completions（流式 SSE + 非流式）
  2. 别名路由：corp/<alias> -> 上游真实模型；corp/auto -> 按任务内容自动选模型
     自动路由顺序：消息长度(longctx) > 工具调用(coder) > 关键词规则 > 默认别名
  3. 负载均衡：同一上游可配多个 base_urls 轮询；上游支持 http/https
  4. 测速统计：TTFT / 总耗时 / tokens 落 sqlite，/stats 查询
  5. 实时事件：/events SSE 推送每条请求的路由与耗时（客户端实时路由界面订阅）

用法：
  python3 gateway.py --config ../config/models.json
"""
import argparse
import http.client
import json
import queue
import sqlite3
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from itertools import cycle

# 长上下文阈值（估算 prompt tokens），可在配置 routing.longctx_tokens 覆盖
DEFAULT_LONGCTX_TOKENS = 24000


# ---------------------------------------------------------------- 配置
class Config:
    def __init__(self, path):
        with open(path, encoding="utf-8") as f:
            self.raw = json.load(f) or {}
        self.upstreams = self.raw.get("upstreams") or {}
        self.aliases = self.raw.get("aliases") or {}
        self.rules = self.raw.get("rules") or []
        self.default_alias = self.raw.get("default_alias") or "fast"
        self.api_key = self.raw.get("api_key") or ""
        self.timeouts = self.raw.get("timeouts") or {"connect": 5, "read": 600}
        routing = self.raw.get("routing") or {}
        self.longctx_tokens = int(routing.get("longctx_tokens") or DEFAULT_LONGCTX_TOKENS)
        self.tool_alias = routing.get("tool_alias") or "coder"
        self.longctx_alias = routing.get("longctx_alias") or "longctx"
        # 每个上游一个轮询器（多实例负载均衡）
        self._locks = {}
        self._cycles = {}
        for name, up in self.upstreams.items():
            urls = (up or {}).get("base_urls") or [(up or {}).get("base_url")]
            urls = [u for u in urls if u]
            self._locks[name] = threading.Lock()
            self._cycles[name] = cycle(urls or ["http://127.0.0.1:9/v1"])

    def next_url(self, upstream_name):
        with self._locks[upstream_name]:
            return next(self._cycles[upstream_name])


# ---------------------------------------------------------------- 实时事件
class EventBus:
    """进程内事件总线：/events 订阅者各拿一个队列，慢订阅者丢最旧事件。"""

    def __init__(self, history=50):
        self._lock = threading.Lock()
        self._subs = set()
        self._history = []
        self._history_max = history
        self._seq = 0

    def publish(self, event):
        with self._lock:
            self._seq += 1
            event = dict(event, seq=self._seq)
            self._history.append(event)
            del self._history[:-self._history_max]
            subs = list(self._subs)
        for q in subs:
            try:
                q.put_nowait(event)
            except queue.Full:
                try:
                    q.get_nowait()
                    q.put_nowait(event)
                except Exception:
                    pass
        return event

    def subscribe(self):
        q = queue.Queue(maxsize=200)
        with self._lock:
            history = list(self._history)
            self._subs.add(q)
        return q, history

    def unsubscribe(self, q):
        with self._lock:
            self._subs.discard(q)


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
            "SUM(prompt_tokens), SUM(completion_tokens), SUM(error!=''), "
            "SUM(total_ms) "
            "FROM req GROUP BY model"
        ).fetchall()
        out = {}
        for model, n, ttft, total, pt, ct, errs, total_sum in rows:
            ttfts = [r[0] for r in conn.execute(
                "SELECT ttft_ms FROM req WHERE model=? AND ttft_ms IS NOT NULL", (model,))]
            ttfts.sort()

            def pct(xs, p):
                if not xs:
                    return None
                i = min(len(xs) - 1, int(len(xs) * p))
                return round(xs[i], 1)
            # 累计 tokens 除以累计耗时，不能除平均耗时（会按请求数倍虚高）
            tok_s = round(ct / (total_sum / 1000), 1) if total_sum and ct else None
            out[model] = {
                "n": n, "ttft_avg_ms": round(ttft, 1) if ttft else None,
                "ttft_p50_ms": pct(ttfts, 0.5), "ttft_p95_ms": pct(ttfts, 0.95),
                "total_avg_ms": round(total, 1) if total else None,
                "completion_tokens": ct, "tok_s": tok_s, "errors": errs,
            }
        conn.close()
        return out


# ---------------------------------------------------------------- 路由
def message_text(body):
    parts = []
    for m in body.get("messages", []) or []:
        c = m.get("content", "")
        if isinstance(c, str):
            parts.append(c)
        elif isinstance(c, list):  # OpenAI 多模态 content 数组
            for item in c:
                if isinstance(item, dict) and isinstance(item.get("text"), str):
                    parts.append(item["text"])
    return "\n".join(parts)


def count_prompt_tokens(body):
    text = message_text(body)
    # 中文约 1 token/字，英文约 4 字符/token 的粗略估算
    cn = sum(1 for ch in text if "一" <= ch <= "鿿")
    en = len(text) - cn
    return cn + en // 4


def has_tool_call(body):
    if body.get("tools") or body.get("functions"):
        return True
    if body.get("tool_choice") not in (None, "none", "auto"):
        return True
    for m in body.get("messages", []) or []:
        if m.get("role") == "tool" or m.get("tool_calls") or m.get("function_call"):
            return True
    return False


def pick_alias(cfg, body):
    """返回 (alias, 命中说明)。corp/auto 依次判：长上下文 > 工具调用 > 关键词 > 默认。"""
    model = body.get("model", "") or ""
    alias = model.split("/")[-1]
    if alias != "auto":
        if alias in cfg.aliases:
            return alias, "直连别名 corp/" + alias
        return cfg.default_alias, "未知别名，走默认 " + cfg.default_alias

    pt = count_prompt_tokens(body)
    if pt >= cfg.longctx_tokens and cfg.longctx_alias in cfg.aliases:
        return cfg.longctx_alias, "长上下文 %d tokens ≥ %d" % (pt, cfg.longctx_tokens)
    if has_tool_call(body) and cfg.tool_alias in cfg.aliases:
        return cfg.tool_alias, "含工具调用"
    text = message_text(body).lower()
    for rule in cfg.rules or []:
        for pat in (rule or {}).get("patterns", []) or []:
            if pat and pat.lower() in text:
                return rule["alias"], "命中关键词「%s」" % pat
    return cfg.default_alias, "未命中规则，走默认 " + cfg.default_alias


class ConfigError(Exception):
    """配置无效（别名/默认上游不存在等），调用方应回 502 而不是断连。"""


def resolve_route(cfg, alias):
    """返回 (upstream_name, upstream_model)；配置无效抛 ConfigError。

    别名指向不存在的上游、或默认别名也解析不到上游时，不抛 KeyError
    崩请求，而是抛 ConfigError，由 _chat 回明确的 502 配置错误。
    """
    if alias in cfg.upstreams:
        return alias, (cfg.upstreams[alias] or {}).get("model") or ""
    target = cfg.aliases.get(alias)
    if target in cfg.upstreams:
        return target, (cfg.upstreams[target] or {}).get("model") or ""
    # 别名无效时尝试默认别名兜底（默认别名可以是别名名，也可以直接是上游名）
    default_target = cfg.aliases.get(cfg.default_alias, cfg.default_alias)
    if default_target in cfg.upstreams:
        return default_target, (cfg.upstreams[default_target] or {}).get("model") or ""
    raise ConfigError(
        "路由配置无效：别名「%s」和默认别名「%s」都找不到有效上游，"
        "请检查 models.json 的 aliases / default_alias / upstreams"
        % (alias, cfg.default_alias))


# ---------------------------------------------------------------- 上游调用
def parse_sse_token(line):
    """从 SSE 行提取 (content, usage_completion_tokens 或 None)。

    usage 里的 completion_tokens 是累计值，调用方应覆盖赋值而不是累加；
    没有 usage 时返回 None，调用方按 content 长度估算。
    """
    if not line.startswith("data:"):
        return None, None
    data = line[5:].strip()
    if not data or data == "[DONE]":
        return None, None
    try:
        obj = json.loads(data)
    except Exception:
        return None, None
    content = None
    for ch in obj.get("choices", []) or []:
        d = ch.get("delta", {}) or {}
        if d.get("content"):
            content = (content or "") + d["content"]
    usage_ct = None
    if obj.get("usage"):
        usage_ct = obj["usage"].get("completion_tokens")
    return content, usage_ct


def call_upstream(cfg, upstream_name, upstream_model, payload):
    """调用上游，返回 http.client.HTTPResponse（状态码由调用方透传判断）。

    连接超时与读超时分离：建连用 timeouts.connect，响应开始后切到 timeouts.read，
    长生成两次 token 间隔不超过 read 就不会被掐断。
    """
    base = cfg.next_url(upstream_name).rstrip("/")
    url = base + "/chat/completions"
    up = cfg.upstreams[upstream_name]
    body = dict(payload)
    body["model"] = upstream_model
    parsed = urllib.parse.urlparse(url)
    is_https = parsed.scheme == "https"
    conn_cls = http.client.HTTPSConnection if is_https else http.client.HTTPConnection
    port = parsed.port or (443 if is_https else 80)
    conn = conn_cls(parsed.hostname, port, timeout=cfg.timeouts.get("connect", 5))
    path = parsed.path or "/"
    if parsed.query:
        path += "?" + parsed.query
    conn.request("POST", path, body=json.dumps(body).encode("utf-8"),
                 headers={"Content-Type": "application/json",
                          "Authorization": "Bearer " + (up.get("api_key") or "")})
    resp = conn.getresponse()
    # 切到读超时：resp.fp 是 buffered reader，底层 socket 在 raw._sock
    try:
        sock = resp.fp.raw._sock
        sock.settimeout(cfg.timeouts.get("read", 600))
    except Exception:
        pass
    resp._conn = conn  # 保持引用，读完由调用方 close
    return resp


# ---------------------------------------------------------------- HTTP
class Handler(BaseHTTPRequestHandler):
    cfg = None  # type: Config
    stats = None  # type: Stats
    bus = None  # type: EventBus
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def _check_auth(self):
        if not self.cfg.api_key:
            return True
        auth = self.headers.get("Authorization", "")
        # EventSource 无法带请求头，/events 允许 ?key= 形式
        if auth == "Bearer " + self.cfg.api_key:
            return True
        qs = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
        return (qs.get("key") or [""])[0] == self.cfg.api_key

    def _json(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        path = urllib.parse.urlparse(self.path).path
        if not self._check_auth():
            return self._json(401, {"error": "unauthorized"})
        if path == "/health":
            return self._json(200, {"ok": True})
        if path == "/stats":
            return self._json(200, {"models": self.stats.summary()})
        if path == "/events":
            return self._events()
        if path == "/v1/models":
            models = [
                {"id": "corp/" + a, "object": "model", "owned_by": "corp"}
                for a in self.cfg.aliases
            ]
            return self._json(200, {"object": "list", "data": models})
        return self._json(404, {"error": "not found"})

    def _events(self):
        """SSE 实时事件流：先回放最近历史，再推新事件；15 秒一条心跳。"""
        q, history = self.bus.subscribe()
        try:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "keep-alive")
            self.end_headers()

            def send(event):
                data = json.dumps(event, ensure_ascii=False)
                self.wfile.write(("data: " + data + "\n\n").encode("utf-8"))
                self.wfile.flush()

            for ev in history:
                send(ev)
            while True:
                try:
                    ev = q.get(timeout=15)
                    send(ev)
                except queue.Empty:
                    self.wfile.write(b": ping\n\n")
                    self.wfile.flush()
        except (OSError, ConnectionError):
            pass
        finally:
            self.bus.unsubscribe(q)

    def do_POST(self):
        if not self._check_auth():
            return self._json(401, {"error": "unauthorized"})
        if self.path not in ("/v1/chat/completions", "/chat/completions"):
            return self._json(404, {"error": "not found"})
        try:
            length = int(self.headers.get("Content-Length", 0))
        except ValueError:
            return self._json(400, {"error": "bad content-length"})
        if length < 0 or length > 64 * 1024 * 1024:
            return self._json(413, {"error": "body too large"})
        raw = self.rfile.read(length)
        try:
            body = json.loads(raw)
        except Exception:
            return self._json(400, {"error": "bad json"})
        self._chat(body)

    def _chat(self, body):
        alias, reason = pick_alias(self.cfg, body)
        try:
            upstream_name, upstream_model = resolve_route(self.cfg, alias)
        except ConfigError as e:
            # 配置无效：回明确的 502，不抛异常断连；同时记统计和事件方便排查
            error = "配置错误: %s" % e
            self.stats.record(alias, "", None, 0, count_prompt_tokens(body), 0, 502, error)
            self.bus.publish({
                "type": "done", "ts": time.time(),
                "summary": message_text(body).replace("\n", " ").strip()[:60],
                "reason": reason, "alias": alias, "model": "", "upstream": "",
                "prompt_tokens": count_prompt_tokens(body), "completion_tokens": 0,
                "ttft_ms": None, "total_ms": 0, "tok_s": None,
                "status": 502, "error": error,
            })
            return self._json(502, {"error": {"message": error, "type": "config_error"}})
        stream = bool(body.get("stream", False))
        pt = count_prompt_tokens(body)
        summary = message_text(body).replace("\n", " ").strip()[:60]
        t0 = time.time()
        ttft = None
        ct = 0
        status = 200
        error = ""
        started = self.bus.publish({
            "type": "start", "ts": t0, "summary": summary, "reason": reason,
            "alias": alias, "model": upstream_model, "upstream": upstream_name,
            "prompt_tokens": pt, "stream": stream, "status": "running",
        })
        try:
            resp = call_upstream(self.cfg, upstream_name, upstream_model, body)
            try:
                status = resp.status
                if status != 200:
                    # 透传上游错误状态码与错误体，不再伪装成 200
                    data = resp.read()
                    error = "upstream http %d" % status
                    self.send_response(status)
                    self.send_header("Content-Type",
                                     resp.getheader("Content-Type") or "application/json")
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                elif stream:
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream")
                    self.send_header("Cache-Control", "no-cache")
                    self.send_header("Connection", "close")
                    self.close_connection = True
                    self.end_headers()
                    est_ct = 0
                    for raw_line in resp:
                        line = raw_line.decode("utf-8", "replace")
                        content, usage_ct = parse_sse_token(line)
                        if content:
                            if ttft is None:
                                ttft = (time.time() - t0) * 1000
                            est_ct += len(content)
                        if usage_ct is not None:
                            ct = usage_ct  # 累计值覆盖，不累加
                        try:
                            self.wfile.write(line.encode("utf-8"))
                            self.wfile.flush()
                        except OSError:
                            break
                        if line.strip() == "data: [DONE]":
                            break
                    if ct == 0:
                        ct = est_ct
                else:
                    data = json.load(resp)
                    ct = (data.get("usage") or {}).get("completion_tokens", 0)
                    ttft = (time.time() - t0) * 1000
                    self._json(200, data)
            finally:
                try:
                    resp.close()
                    resp._conn.close()
                except Exception:
                    pass
        except Exception as e:
            status = 502
            error = "%s: %s" % (type(e).__name__, e)
            try:
                self._json(502, {"error": error})
            except OSError:
                pass
        finally:
            total = (time.time() - t0) * 1000
            self.stats.record(alias, upstream_name, ttft, total, pt, ct, status, error)
            self.bus.publish({
                "type": "done", "id": started["seq"], "ts": time.time(),
                "summary": summary, "reason": reason, "alias": alias,
                "model": upstream_model, "upstream": upstream_name,
                "prompt_tokens": pt, "completion_tokens": ct,
                "ttft_ms": round(ttft, 1) if ttft is not None else None,
                "total_ms": round(total, 1),
                "tok_s": round(ct / (total / 1000), 1) if total and ct else None,
                "status": status, "error": error,
            })


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", default="../config/models.json")
    ap.add_argument("--host", default=None)
    ap.add_argument("--port", type=int, default=None)
    args = ap.parse_args()

    cfg = Config(args.config)
    listen = cfg.raw.get("listen") or {}
    # 默认只绑本机；要内网共享在配置 listen.host 显式改 0.0.0.0 并设 api_key
    host = args.host or listen.get("host") or "127.0.0.1"
    port = args.port or listen.get("port") or 8080

    Handler.cfg = cfg
    Handler.stats = Stats(cfg.raw.get("stats_db") or "stats.db")
    Handler.bus = EventBus()

    srv = ThreadingHTTPServer((host, port), Handler)
    srv.daemon_threads = True
    print("[gateway] listening on http://%s:%d  (stats: /stats, events: /events)" % (host, port))
    print("[gateway] aliases: " + ", ".join("corp/" + a for a in cfg.aliases))
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
