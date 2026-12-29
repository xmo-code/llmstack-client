#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
LLMStack 模型评测引擎（任务适配 + 智商基线 + 速度）。

对每个候选模型运行同一套评测题，按维度统计通过率，并给出 4 个角色
（路由/闲聊、主力编码、架构/推理、长上下文/文档）的选型建议。
仅依赖 Python 标准库。

用法：
  python eval.py --url http://127.0.0.1:8080/v1 --models corp/fast,corp/coder \
      --dimensions logic,math,code,instruction,chinese,longctx --mode quick \
      --out eval-report.md

输出：每行一个 JSON 事件（plan / start / item / progress / summary / error）。
"""
import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

DIMENSIONS = [
    ("logic", "逻辑推理"),
    ("math", "数学"),
    ("code", "代码"),
    ("instruction", "指令/JSON"),
    ("chinese", "中文理解"),
    ("longctx", "长上下文"),
]


def emit(obj):
    print(json.dumps(obj, ensure_ascii=False), flush=True)


def load_bank(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


# ------------------------------------------------------------------ 长上下文题目

def build_prompt(q):
    target = int(q.get("context_chars") or 0)
    if target <= 0:
        return q.get("prompt", "")
    para = ("项目周报记录：本周完成常规巡检与系统维护，各项指标运行平稳，未发现异常事件，"
            "后续将继续按计划推进相关工作，并做好值班交接与记录归档。")
    parts = []
    n = 0
    i = 1
    while n < target:
        s = "第%d段。%s" % (i, para)
        parts.append(s)
        n += len(s)
        i += 1
    pos = max(1, min(len(parts) - 1, int(len(parts) * 0.66)))
    parts.insert(pos, q.get("needle", ""))
    ctx = "\n".join(parts)
    return ("下面是一份很长的资料，请仔细阅读后回答问题。\n\n" + ctx +
            "\n\n问题：" + q.get("question", "") + "\n只输出最终答案本身，不要解释。")


# ------------------------------------------------------------------ 与模型对话（SSE 流式，量 TTFT / 吞吐）

def chat_once(url, key, model, prompt, max_tokens, timeout):
    body = {
        "model": model,
        "messages": [{"role": "user", "content": prompt}],
        "max_tokens": max_tokens,
        "temperature": 0,
        "stream": True,
        "stream_options": {"include_usage": True},
    }
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json", "Accept": "text/event-stream"}
    if key:
        headers["Authorization"] = "Bearer " + key
    req = urllib.request.Request(
        url.rstrip("/") + "/chat/completions", data=data, headers=headers, method="POST")

    t0 = time.time()
    ttft = None
    chunks = []
    usage = None
    try:
        resp = urllib.request.urlopen(req, timeout=timeout)
        for raw in resp:
            line = raw.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            payload = line[5:].strip()
            if payload == "[DONE]":
                break
            try:
                obj = json.loads(payload)
            except Exception:
                continue
            err = obj.get("error")
            if err:
                raise RuntimeError(str(err)[:200])
            for ch in obj.get("choices", []) or []:
                d = ch.get("delta") or {}
                txt = d.get("content")
                if txt:
                    if ttft is None:
                        ttft = (time.time() - t0) * 1000.0
                    chunks.append(txt)
            if obj.get("usage"):
                usage = obj["usage"]
    except urllib.error.HTTPError as e:
        try:
            detail = e.read().decode("utf-8", "replace")[:300]
        except Exception:
            detail = ""
        return {"ok": False, "error": "HTTP %d: %s" % (e.code, detail)}
    except Exception as e:  # noqa: BLE001
        return {"ok": False, "error": "%s: %s" % (type(e).__name__, e)}

    total = (time.time() - t0) * 1000.0
    text = "".join(chunks)
    if ttft is None:
        ttft = total
    usage = usage or {}
    ct = int(usage.get("completion_tokens") or 0)
    pt = int(usage.get("prompt_tokens") or 0)
    if ct <= 0:
        ct = len(text)  # 粗略估计（按字符）
    return {
        "ok": True,
        "text": text,
        "ttft_ms": round(ttft, 1),
        "total_ms": round(total, 1),
        "prompt_tokens": pt,
        "completion_tokens": ct,
    }


# ------------------------------------------------------------------ 判分

def extract_code(text):
    m = re.search(r"```(?:python|py)?\s*(.*?)```", text or "", re.S | re.I)
    if m:
        return m.group(1).strip()
    m = re.search(r"```\w*\s*(.*?)```", text or "", re.S)
    if m:
        return m.group(1).strip()
    return (text or "").strip()


def normalize_answer(text):
    s = (text or "").strip()
    m = re.search(r"```\w*\s*(.*?)```", s, re.S)
    if m:
        s = m.group(1).strip()
    s = s.strip().strip("`").strip()
    s = s.strip(" \t\r\n\"'“”‘’")
    s = re.sub(r"[。.!！?？,，;；:：\s]+$", "", s)
    return s.lower()


def check_code(text, check, py):
    code = extract_code(text)
    if not code.strip():
        return False, "empty code"
    tests = check.get("tests", "")
    try:
        with tempfile.TemporaryDirectory(prefix="llmstack_eval_") as d:
            path = os.path.join(d, "solution.py")
            with open(path, "w", encoding="utf-8") as f:
                f.write(code + "\n\n" + tests + "\n")
            try:
                r = subprocess.run([py, path], cwd=d, capture_output=True, text=True, timeout=6)
            except subprocess.TimeoutExpired:
                return False, "code timeout"
            if r.returncode == 0:
                return True, ""
            return False, ((r.stderr or r.stdout or "")[-200:]).strip()
    except Exception as e:  # noqa: BLE001
        return False, "code run error: %s" % e


def check_json(text, check):
    raw = (text or "").strip()
    m = re.search(r"```(?:json)?\s*(.*?)```", raw, re.S | re.I)
    if m:
        raw = m.group(1).strip()
    obj = None
    try:
        obj = json.loads(raw)
    except Exception:
        pass
    if obj is None:
        starts = [i for i in (raw.find("{"), raw.find("[")) if i >= 0]
        if starts:
            s0 = min(starts)
            try:
                obj, _ = json.JSONDecoder().raw_decode(raw[s0:])
            except Exception:
                obj = None
    if obj is None:
        return False, "invalid json"
    if "equals" in check:
        if obj == check["equals"]:
            return True, ""
        return False, "json mismatch"
    for k, v in (check.get("expect") or {}).items():
        if not isinstance(obj, dict) or obj.get(k) != v:
            return False, "json field mismatch"
    return True, ""


def check_answer(text, check, py):
    t = check.get("type", "exact")
    if t == "code":
        return check_code(text, check, py)
    if t == "json":
        return check_json(text, check)
    if t == "exact":
        n = normalize_answer(text)
        answers = [str(a) for a in check.get("answers", [])]
        for a in answers:
            an = normalize_answer(a)
            if n == an:
                return True, ""
            if an and re.search(r"(?<![0-9a-z])" + re.escape(an) + r"(?![0-9a-z])", n):
                return True, ""
        try:
            x = float(n)
            for a in answers:
                try:
                    if abs(float(a) - x) < 1e-6:
                        return True, ""
                except Exception:
                    pass
        except Exception:
            pass
        return False, "expected: " + "/".join(answers)
    if t == "regex":
        ok = re.search(check.get("pattern", ""), text or "", re.S | re.I) is not None
        return ok, "" if ok else "regex not matched"
    if t == "contains":
        n = normalize_answer(text)
        ok_all = all(normalize_answer(x) in n for x in check.get("all", []))
        any_list = check.get("any", [])
        ok_any = True if not any_list else any(normalize_answer(x) in n for x in any_list)
        ok = ok_all and ok_any
        return ok, "" if ok else "missing keyword"
    return False, "unknown checker " + str(t)


# ------------------------------------------------------------------ 汇总与推荐

def dim_score(summary, dim):
    v = (summary.get("dimensions") or {}).get(dim)
    if not v or v.get("score") is None:
        return None
    return v.get("score")


def dim_ratio(summary, dim):
    v = (summary.get("dimensions") or {}).get(dim)
    if not v:
        return 0, 0
    return v.get("passed", 0), v.get("total", 0)


def rec_router(items):
    pool = [s for s in items if dim_score(s, "instruction") is not None] or items
    pool.sort(key=lambda s: (-(dim_score(s, "instruction") if dim_score(s, "instruction") is not None else -1),
                             s.get("avg_ttft_ms") if s.get("avg_ttft_ms") is not None else 1e9,
                             -s.get("overall", 0)))
    s = pool[0]
    p, t = dim_ratio(s, "instruction")
    reason = ("指令/JSON %d/%d" % (p, t)) if t else "未测指令/JSON，按综合分与延迟推荐"
    if s.get("avg_ttft_ms") is not None:
        reason += "，平均首字延迟 %.0f ms" % s["avg_ttft_ms"]
    return {"model": s["model"], "reason": reason}


def rec_coder(items):
    pool = [s for s in items if dim_score(s, "code") is not None] or items
    pool.sort(key=lambda s: (-(dim_score(s, "code") if dim_score(s, "code") is not None else -1),
                             -(s.get("tok_s") or 0),
                             -s.get("overall", 0)))
    s = pool[0]
    p, t = dim_ratio(s, "code")
    reason = ("代码 %d/%d" % (p, t)) if t else "未测代码，按综合分与吞吐推荐"
    if s.get("tok_s") is not None:
        reason += "，吞吐约 %.1f tok/s" % s["tok_s"]
    return {"model": s["model"], "reason": reason}


def rec_reasoner(items):
    def key(s):
        vals = [dim_score(s, d) for d in ("logic", "math") if dim_score(s, d) is not None]
        m = sum(vals) / len(vals) if vals else -1
        return (-m, -s.get("overall", 0))

    s = sorted(items, key=key)[0]
    lp, lt = dim_ratio(s, "logic")
    mp, mt = dim_ratio(s, "math")
    if lt or mt:
        reason = "逻辑 %d/%d，数学 %d/%d" % (lp, lt, mp, mt)
    else:
        reason = "未测逻辑/数学，按综合分推荐"
    return {"model": s["model"], "reason": reason}


def rec_longctx(items):
    pool = [s for s in items if dim_score(s, "longctx") is not None] or items
    pool.sort(key=lambda s: (-(dim_score(s, "longctx") if dim_score(s, "longctx") is not None else -1),
                             -s.get("overall", 0)))
    s = pool[0]
    p, t = dim_ratio(s, "longctx")
    reason = ("长上下文 %d/%d" % (p, t)) if t else "未测长上下文，按综合分推荐"
    if s.get("dimensions", {}).get("chinese"):
        cp, ct = dim_ratio(s, "chinese")
        if ct:
            reason += "，中文理解 %d/%d" % (cp, ct)
    return {"model": s["model"], "reason": reason}


def write_report(path, summary, results, questions):
    d = os.path.dirname(os.path.abspath(path))
    if d:
        os.makedirs(d, exist_ok=True)
    names = dict(DIMENSIONS)
    dims = [x["id"] for x in summary.get("dimensions", [])]
    lines = []
    lines.append("# 模型评测报告")
    lines.append("")
    lines.append("生成时间: %s" % summary.get("generated_at", ""))
    lines.append("")
    lines.append("模式: %s · 模型数: %d · 题目数: %d" % (
        summary.get("mode", ""), len(summary.get("models", [])), len(questions)))
    lines.append("")
    lines.append("## 1. 能力评分（通过率 %）")
    lines.append("")
    head = ["模型", "综合"] + [names.get(d, d) for d in dims]
    lines.append("| " + " | ".join(head) + " |")
    lines.append("|" + "---|" * len(head))
    for s in summary.get("models", []):
        row = [s["model"], "%.1f" % s.get("overall", 0)]
        for d in dims:
            v = (s.get("dimensions") or {}).get(d) or {}
            row.append("—" if v.get("score") is None else "%.1f (%d/%d)" % (v["score"], v.get("passed", 0), v.get("total", 0)))
        lines.append("| " + " | ".join(row) + " |")
    lines.append("")
    lines.append("## 2. 速度")
    lines.append("")
    lines.append("| 模型 | 平均 TTFT (ms) | 平均耗时 (ms) | 吞吐 (tok/s) | 错误数 |")
    lines.append("|---|---|---|---|---|")
    for s in summary.get("models", []):
        def fmt(v):
            return "—" if v is None else ("%.1f" % v)
        lines.append("| %s | %s | %s | %s | %d |" % (
            s["model"], fmt(s.get("avg_ttft_ms")), fmt(s.get("avg_total_ms")),
            fmt(s.get("tok_s")), s.get("errors", 0)))
    lines.append("")
    lines.append("## 3. 角色推荐")
    lines.append("")
    roles = [("router", "路由/闲聊"), ("coder", "主力编码"), ("reasoner", "架构/推理"), ("longctx", "长上下文/文档")]
    recs = summary.get("recommendations", {})
    for k, label in roles:
        r = recs.get(k) or {}
        lines.append("- **%s**: %s — %s" % (label, r.get("model", "—"), r.get("reason", "")))
    lines.append("")
    lines.append("## 4. 未通过题目")
    lines.append("")
    any_fail = False
    for model, acc in results.items():
        for item in acc.get("items", []):
            if not item.get("passed"):
                any_fail = True
                ans = (item.get("answer") or "").replace("\n", " ")[:140]
                lines.append("- `%s` · `%s` (%s): %s | 回答: %s" % (
                    model, item.get("id"), names.get(item.get("dimension"), item.get("dimension")),
                    item.get("detail", ""), ans))
    if not any_fail:
        lines.append("（无）")
    lines.append("")
    lines.append("> 说明：题量有限，分数仅用于同一批模型之间的相对比较；建议结合标准模式复测与真实任务试用。")
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))


def main():
    ap = argparse.ArgumentParser(description="LLMStack 模型评测（任务适配 + 智商基线 + 速度）")
    ap.add_argument("--url", default="http://127.0.0.1:8080/v1", help="OpenAI 兼容端点（含 /v1）")
    ap.add_argument("--key", default="", help="网关 key（可选）")
    ap.add_argument("--models", default="corp/fast,corp/coder,corp/reasoner,corp/longctx",
                    help="逗号分隔的待测模型名")
    ap.add_argument("--dimensions", default="logic,math,code,instruction,chinese,longctx",
                    help="逗号分隔的评测维度")
    ap.add_argument("--questions", default="", help="题库 JSON 路径（默认 ../config/eval_questions.json）")
    ap.add_argument("--mode", choices=["quick", "standard"], default="quick")
    ap.add_argument("--timeout", type=int, default=90, help="单题超时（秒）")
    ap.add_argument("--max-tokens", type=int, default=512, help="单题最大输出 token（题目可覆盖）")
    ap.add_argument("--out", default="", help="Markdown 报告输出路径（可选）")
    args = ap.parse_args()

    bank_path = args.questions
    if not bank_path:
        here = os.path.dirname(os.path.abspath(__file__))
        bank_path = os.path.join(here, "..", "config", "eval_questions.json")
    try:
        bank = load_bank(bank_path)
    except Exception as e:  # noqa: BLE001
        emit({"type": "error", "message": "无法加载题库: %s" % e})
        return 1

    models = [m.strip() for m in args.models.split(",") if m.strip()]
    dims = [d.strip() for d in args.dimensions.split(",") if d.strip()]
    questions = [
        q for q in bank.get("questions", [])
        if q.get("dimension") in dims
        and (args.mode == "standard" or q.get("tier", "quick") == "quick")
    ]
    if not models or not questions:
        emit({"type": "error", "message": "没有可评测的模型或题目"})
        return 1

    total = len(models) * len(questions)
    emit({"type": "plan", "models": models, "dimensions": dims, "questions": total, "mode": args.mode})

    results = {}
    done = 0
    for model in models:
        acc = {
            "dimensions": {d: [0, 0] for d in dims},
            "items": [],
            "errors": 0,
            "ttft": [],
            "total_ms": [],
            "tok": 0,
            "sec": 0.0,
        }
        results[model] = acc
        for q in questions:
            emit({"type": "start", "model": model, "id": q["id"], "dimension": q["dimension"]})
            prompt = build_prompt(q)
            q_max_tokens = min(int(q.get("max_tokens", args.max_tokens)), args.max_tokens)
            r = chat_once(args.url, args.key, model, prompt,
                          max(16, q_max_tokens), args.timeout)
            passed = False
            detail = ""
            if r.get("ok"):
                passed, detail = check_answer(r.get("text", ""), q.get("check", {}), sys.executable)
                acc["ttft"].append(r["ttft_ms"])
                acc["total_ms"].append(r["total_ms"])
                acc["tok"] += int(r.get("completion_tokens", 0))
                acc["sec"] += r["total_ms"] / 1000.0
            else:
                acc["errors"] += 1
                detail = r.get("error", "error")
            d = q["dimension"]
            if d in acc["dimensions"]:
                acc["dimensions"][d][1] += 1
                if passed:
                    acc["dimensions"][d][0] += 1
            item = {
                "type": "item",
                "model": model,
                "id": q["id"],
                "dimension": d,
                "passed": passed,
                "detail": (detail or "")[:300],
                "answer": (r.get("text", "") if r.get("ok") else r.get("error", ""))[:400],
                "ttft_ms": r.get("ttft_ms"),
                "total_ms": r.get("total_ms"),
                "error": r.get("error", ""),
            }
            acc["items"].append(item)
            done += 1
            emit(item)
            emit({"type": "progress", "done": done, "total": total,
                  "model": model, "id": q["id"]})

    summaries = []
    for model in models:
        acc = results[model]
        dims_out = {}
        for d in dims:
            p, t = acc["dimensions"][d]
            dims_out[d] = {"passed": p, "total": t,
                           "score": round(100.0 * p / t, 1) if t else None}
        scores = [v["score"] for v in dims_out.values() if v["score"] is not None]
        overall = round(sum(scores) / len(scores), 1) if scores else 0.0
        summaries.append({
            "model": model,
            "overall": overall,
            "dimensions": dims_out,
            "avg_ttft_ms": round(sum(acc["ttft"]) / len(acc["ttft"]), 1) if acc["ttft"] else None,
            "avg_total_ms": round(sum(acc["total_ms"]) / len(acc["total_ms"]), 1) if acc["total_ms"] else None,
            "tok_s": round(acc["tok"] / acc["sec"], 1) if acc["sec"] > 0 else None,
            "errors": acc["errors"],
            "n": len(acc["items"]),
        })

    recommendations = {
        "router": rec_router(summaries),
        "coder": rec_coder(summaries),
        "reasoner": rec_reasoner(summaries),
        "longctx": rec_longctx(summaries),
    }
    summary = {
        "type": "summary",
        "generated_at": time.strftime("%Y-%m-%d %H:%M:%S"),
        "mode": args.mode,
        "models": summaries,
        "recommendations": recommendations,
        "dimensions": [{"id": d, "name": dict(DIMENSIONS).get(d, d)} for d in dims],
    }

    if args.out:
        try:
            write_report(args.out, summary, results, questions)
        except Exception as e:  # noqa: BLE001
            emit({"type": "error", "message": "写报告失败: %s" % e})

    emit(summary)
    return 0


if __name__ == "__main__":
    sys.exit(main())
