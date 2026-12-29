#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
零依赖模型压测工具：测 TTFT（首字延迟）、吞吐、并发表现。

用法：
  # 对网关的所有别名压测
  python3 bench.py --url http://127.0.0.1:8080/v1 --models fast,coder,reasoner
  # 直连某个内网模型端点
  python3 bench.py --url http://LLM_HOST:8000/v1 --models qwen3-r1 \
      --key sk-xxx --questions ../config/questions.jsonl --conc 1,4,16

输出：控制台表格 + results/bench.json + results/report.md
"""
import argparse
import json
import re
import statistics
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from itertools import cycle

RESULTS = {}


def chat_once(url, key, model, prompt, max_tokens, stream=True, timeout=300):
    """单次请求。返回 (ttft_ms, total_ms, completion_tokens, error)。"""
    body = {
        "model": model,
        "stream": stream,
        "messages": [{"role": "user", "content": prompt}],
        "max_tokens": max_tokens,
        "temperature": 0.3,
        "stream_options": {"include_usage": True},
    }
    req = urllib.request.Request(
        url.rstrip("/") + "/chat/completions",
        data=json.dumps(body).encode("utf-8"),
        headers={
            "Content-Type": "application/json",
            "Authorization": "Bearer " + (key or ""),
        },
        method="POST",
    )
    t0 = time.time()
    ttft = None
    ct = 0
    try:
        resp = urllib.request.urlopen(req, timeout=timeout)
        if stream:
            for line in resp:
                line = line.decode("utf-8", "replace")
                if not line.startswith("data:"):
                    continue
                data = line[5:].strip()
                if not data or data == "[DONE]":
                    continue
                try:
                    obj = json.loads(data)
                except Exception:
                    continue
                for ch in obj.get("choices", []):
                    d = ch.get("delta", {})
                    if d.get("content"):
                        if ttft is None:
                            ttft = (time.time() - t0) * 1000
                        ct += len(d["content"])
                if obj.get("usage"):
                    ct = obj["usage"].get("completion_tokens", ct)
        else:
            data = json.load(resp)
            ct = (data.get("usage") or {}).get("completion_tokens", 0)
            ttft = (time.time() - t0) * 1000
        total = (time.time() - t0) * 1000
        if ttft is None:
            ttft = total
        return ttft, total, ct, ""
    except urllib.error.HTTPError as e:
        return None, None, 0, "http %d: %s" % (e.code, e.read()[:120].decode("utf-8", "replace"))
    except Exception as e:
        return None, None, 0, "%s: %s" % (type(e).__name__, e)


def run_combo(url, key, model, questions, conc, per_worker):
    """一个 模型×并发 组合：conc 个 worker 各发 per_worker 个请求。"""
    pool = cycle(questions)
    results = []
    lock = threading.Lock()

    def worker():
        for _ in range(per_worker):
            q = next(pool)
            r = chat_once(url, key, model, q["prompt"], q.get("max_tokens", 512))
            with lock:
                results.append(r)

    t0 = time.time()
    with ThreadPoolExecutor(max_workers=conc) as ex:
        futs = [ex.submit(worker) for _ in range(conc)]
        for f in as_completed(futs):
            f.result()
    wall = time.time() - t0

    ok = [r for r in results if r[3] == ""]
    errs = [r for r in results if r[3] != ""]
    if not ok:
        return {"model": model, "concurrency": conc, "n": len(results),
                "errors": len(errs), "sample_error": errs[0][3] if errs else ""}
    ttfts = sorted(r[0] for r in ok)
    totals = [r[1] for r in ok]
    ct_total = sum(r[2] for r in ok)

    def pct(xs, p):
        return round(xs[min(len(xs) - 1, int(len(xs) * p))], 1)

    return {
        "model": model,
        "concurrency": conc,
        "n": len(ok),
        "errors": len(errs),
        "ttft_avg_ms": round(statistics.mean(ttfts), 1),
        "ttft_p50_ms": pct(ttfts, 0.5),
        "ttft_p95_ms": pct(ttfts, 0.95),
        "total_avg_ms": round(statistics.mean(totals), 1),
        "throughput_tok_s": round(ct_total / wall, 1),
        "requests_s": round(len(ok) / wall, 2),
        "sample_error": errs[0][3] if errs else "",
    }


def fmt_table(rows):
    cols = ["model", "conc", "ttft_p50", "ttft_p95", "total_avg", "tok/s", "req/s", "err"]
    header = "%-14s %-5s %-9s %-9s %-10s %-8s %-6s %-4s" % tuple(cols)
    lines = [header, "-" * len(header)]
    for r in rows:
        if "ttft_avg_ms" not in r:
            lines.append("%-14s %-5s %-9s %-9s %-10s %-8s %-6s %-4s  %s" % (
                r["model"], r["concurrency"], "-", "-", "-", "-", "-",
                r["errors"], r.get("sample_error", "")[:40]))
            continue
        lines.append("%-14s %-5s %-7sms %-7sms %-8sms %-8s %-6s %-4s" % (
            r["model"], r["concurrency"], r["ttft_p50_ms"], r["ttft_p95_ms"],
            r["total_avg_ms"], r["throughput_tok_s"], r["requests_s"], r["errors"]))
    return "\n".join(lines)


def rank(rows, key, reverse=False):
    """按某指标排名（错误数>0 的排最后）。"""
    good = [r for r in rows if key in r and r.get("errors", 0) == 0]
    bad = [r for r in rows if key not in r or r.get("errors", 0) > 0]
    good.sort(key=lambda r: r[key], reverse=reverse)
    return good + bad


def write_report(rows, out_md):
    lines = ["# 模型压测报告", "", "生成时间: %s" % time.strftime("%Y-%m-%d %H:%M:%S"), ""]
    lines += ["## 1. 首字延迟 TTFT 排名（并发=1，越低越好）", ""]
    c1 = [r for r in rows if r.get("concurrency") == 1]
    for i, r in enumerate(rank(c1, "ttft_avg_ms"), 1):
        if "ttft_avg_ms" not in r:
            lines.append("%d. **%s** — 全部失败: %s" % (i, r["model"], r.get("sample_error", "")))
        else:
            lines.append("%d. **%s** — p50 %sms / p95 %sms" % (
                i, r["model"], r["ttft_p50_ms"], r["ttft_p95_ms"]))
    lines += ["", "## 2. 吞吐排名（取各模型最高 tok/s，越高越好）", ""]
    best = {}
    for r in rows:
        if "throughput_tok_s" in r:
            if r["model"] not in best or r["throughput_tok_s"] > best[r["model"]]["throughput_tok_s"]:
                best[r["model"]] = r
    for i, (m, r) in enumerate(sorted(best.items(), key=lambda kv: -kv[1]["throughput_tok_s"]), 1):
        lines.append("%d. **%s** — %s tok/s @并发%s (TTFT p50 %sms)" % (
            i, m, r["throughput_tok_s"], r["concurrency"], r["ttft_p50_ms"]))
    lines += ["", "## 3. 并发扩展性（TTFT p50 随并发变化）", ""]
    for m in sorted({r["model"] for r in rows}):
        seg = [r for r in rows if r["model"] == m]
        seg.sort(key=lambda r: r["concurrency"])
        parts = []
        for r in seg:
            if "ttft_p50_ms" in r:
                parts.append("c%s→%sms" % (r["concurrency"], r["ttft_p50_ms"]))
            else:
                parts.append("c%s→失败" % r["concurrency"])
        lines.append("- **%s**: %s" % (m, "  ".join(parts)))
    lines += ["", "## 4. 分工建议", "",
              "| 角色 | 选型依据 | 建议 |",
              "|---|---|---|",
              "| 路由/闲聊 | TTFT 最低 | 见排名第 1 |",
              "| 主力编码 | 吞吐高 + 代码质量 | 选 coder 类模型 |",
              "| 复杂推理 | 质量优先，速度其次 | 选 reasoning 类模型 |",
              "| 文档理解 | 上下文窗口 > 128k | 选 longctx 类模型 |"]
    with open(out_md, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", required=True, help="OpenAI 兼容端点，如 http://127.0.0.1:8080/v1")
    ap.add_argument("--key", default="")
    ap.add_argument("--models", default="fast,coder", help="逗号分隔的模型名")
    ap.add_argument("--questions", default="../config/questions.jsonl")
    ap.add_argument("--conc", default="1,4,8,16", help="逗号分隔的并发档位")
    ap.add_argument("--per-worker", type=int, default=5, help="每并发档每 worker 的请求数")
    ap.add_argument("--out", default="results/bench.json")
    args = ap.parse_args()

    with open(args.questions, encoding="utf-8") as f:
        questions = [json.loads(l) for l in f if l.strip()]

    models = [m.strip() for m in args.models.split(",") if m.strip()]
    concs = [int(c) for c in args.conc.split(",") if c.strip()]
    rows = []
    for model in models:
        for c in concs:
            print("== %s @ 并发 %d ==" % (model, c))
            r = run_combo(args.url, args.key, model, questions, c, args.per_worker)
            rows.append(r)
            print(fmt_table([r]))
            print()

    print("=" * 66)
    print(fmt_table(rows))

    import os
    os.makedirs(os.path.dirname(args.out) or ".", exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump({"rows": rows, "url": args.url, "models": models}, f,
                  ensure_ascii=False, indent=2)
    report = args.out.replace(".json", ".md")
    write_report(rows, report)
    print("\n已写入: %s\n报告:   %s" % (args.out, report))


if __name__ == "__main__":
    main()
