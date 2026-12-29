#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
模拟 OpenAI 兼容模型服务：用假延迟和假吞吐模拟不同档次的模型，
用于在内网演练网关路由、压测脚本和 opencode 接入链路。

用法：
  python3 mock_llm.py --name qwen2.5-turbo --latency 0.2 --speed 40  --port 9001
  python3 mock_llm.py --name deepseek-coder --latency 0.8 --speed 25  --port 9002

参数：
  --latency  首字前固定延迟（秒）
  --speed    生成速度（token/秒）
"""
import argparse
import json
import time
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

NAME = "mock-model"
LATENCY = 0.2
SPEED = 40.0

FILLER = ("这是一个用于链路演练的模拟输出。模型会按照设定的延迟和速度逐段生成文本，"
          "用来验证网关路由、流式转发、压测统计以及多智能体调度的正确性。"
          "代码示例：def hello(): return 'world'。指标记录：ttft、tokens、耗时。"
          "你可以修改启动参数来模拟不同性能档位的模型。")

GLOBAL = {"in_flight": 0}


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def _json(self, code, obj):
        data = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/v1/models":
            return self._json(200, {"object": "list", "data": [
                {"id": NAME, "object": "model", "owned_by": "mock"}]})
        if self.path == "/health":
            return self._json(200, {"ok": True, "in_flight": GLOBAL["in_flight"]})
        return self._json(404, {"error": "not found"})

    def do_POST(self):
        if not self.path.endswith("/chat/completions"):
            return self._json(404, {"error": "not found"})
        n = int(self.headers.get("Content-Length", 0))
        body = json.loads(self.rfile.read(n))
        stream = bool(body.get("stream"))
        max_tokens = int(body.get("max_tokens", 256))

        # 模拟生成
        words = FILLER.split()
        out = []
        tokens = 0
        while tokens < max_tokens:
            w = words[tokens % len(words)]
            out.append(w)
            tokens += len(w)
        text = " ".join(out)[: max_tokens * 2]

        GLOBAL["in_flight"] += 1
        try:
            time.sleep(LATENCY)  # 首字延迟
            interval = 1.0 / SPEED
            prompt_tokens = 20
            if stream:
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream")
                self.end_headers()
                t0 = time.time()
                sent = 0
                chunks = [text[i:i + 8] for i in range(0, len(text), 8)]
                for c in chunks:
                    if sent > 0:
                        time.sleep(max(0.0, interval * len(c) - (time.time() - t0 - sent * interval)))
                    chunk = {"id": "mock-1", "object": "chat.completion.chunk",
                             "model": NAME, "choices": [{"index": 0, "delta": {"content": c}}]}
                    self.wfile.write(("data: " + json.dumps(chunk, ensure_ascii=False) + "\n\n").encode())
                    self.wfile.flush()
                    sent += 1
                done = {"id": "mock-1", "object": "chat.completion.chunk", "model": NAME,
                        "choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}],
                        "usage": {"prompt_tokens": prompt_tokens,
                                  "completion_tokens": max_tokens, "total_tokens": prompt_tokens + max_tokens}}
                self.wfile.write(("data: " + json.dumps(done) + "\n\n").encode())
                self.wfile.write(b"data: [DONE]\n\n")
                self.wfile.flush()
            else:
                out = {"id": "mock-1", "object": "chat.completion", "model": NAME,
                       "choices": [{"index": 0, "message": {"role": "assistant", "content": text},
                                    "finish_reason": "stop"}],
                       "usage": {"prompt_tokens": prompt_tokens,
                                 "completion_tokens": max_tokens,
                                 "total_tokens": prompt_tokens + max_tokens}}
                self._json(200, out)
        finally:
            GLOBAL["in_flight"] -= 1


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--name", default="mock-model")
    ap.add_argument("--latency", type=float, default=0.2)
    ap.add_argument("--speed", type=float, default=40.0)
    ap.add_argument("--port", type=int, default=9001)
    args = ap.parse_args()

    global NAME, LATENCY, SPEED
    NAME, LATENCY, SPEED = args.name, args.latency, args.speed

    srv = ThreadingHTTPServer(("0.0.0.0", args.port), H)
    print("[mock] %s on :%d  latency=%.2fs speed=%.0f tok/s" % (NAME, args.port, LATENCY, SPEED))
    srv.serve_forever()


if __name__ == "__main__":
    main()
