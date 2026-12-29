#!/usr/bin/env bash
# llmstack 模拟模型批量启停脚本
# 用法: ./run_mock.sh start|stop|restart|status|logs

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BENCH_DIR="${SCRIPT_DIR}/bench"
PID_DIR="${BENCH_DIR}/.pids"
LOG_DIR="${BENCH_DIR}/.logs"

mkdir -p "$PID_DIR" "$LOG_DIR"

# 模拟模型定义: name latency speed port
MOCKS=(
    "qwen2.5-turbo 0.1 80 9001"
    "deepseek-coder 0.4 40 9002"
    "qwen3-r1 0.8 25 9003"
    "glm-4-long 0.3 50 9004"
)

is_running() {
    local port=$1
    [[ -f "${PID_DIR}/mock_${port}.pid" ]] && kill -0 "$(cat "${PID_DIR}/mock_${port}.pid")" 2>/dev/null
}

wait_for_health() {
    local port=$1
    local timeout=8
    local start=$(date +%s)
    while (( $(date +%s) - start < timeout )); do
        if curl -sf "http://127.0.0.1:${port}/v1/models" >/dev/null 2>&1; then
            return 0
        fi
        sleep 0.2
    done
    return 1
}

cmd_start() {
    local all_ok=1
    for spec in "${MOCKS[@]}"; do
        read -r name latency speed port <<<"$spec"
        if is_running "$port"; then
            echo "⚠ mock:$name (port $port) 已运行"
            continue
        fi
        echo "🚀 启动 mock:$name  port=$port  latency=${latency}s  speed=${speed}tok/s"
        cd "$BENCH_DIR"
        nohup python3 mock_llm.py --name "$name" --latency "$latency" --speed "$speed" --port "$port" \
            >"${LOG_DIR}/mock_${port}.log" 2>&1 &
        echo $! > "${PID_DIR}/mock_${port}.pid"
        if wait_for_health "$port"; then
            echo "   ✅ 就绪: http://127.0.0.1:${port}/v1/models"
        else
            echo "   ❌ 启动超时"
            all_ok=0
        fi
    done
    if (( all_ok )); then
        echo "✅ 所有模拟模型已就绪"
    else
        echo "⚠ 部分启动失败，查看日志: tail -f ${LOG_DIR}/mock_*.log"
    fi
}

cmd_stop() {
    for spec in "${MOCKS[@]}"; do
        read -r name latency speed port <<<"$spec"
        if ! is_running "$port"; then
            continue
        fi
        local pid=$(cat "${PID_DIR}/mock_${port}.pid")
        echo "🛑 停止 mock:$name (PID: $pid)..."
        kill "$pid" 2>/dev/null
        rm -f "${PID_DIR}/mock_${port}.pid"
    done
    echo "✅ 全部已停止"
}

cmd_status() {
    for spec in "${MOCKS[@]}"; do
        read -r name latency speed port <<<"$spec"
        if is_running "$port"; then
            echo "🟢 mock:$name  port=$port  (PID: $(cat "${PID_DIR}/mock_${port}.pid"))"
        else
            echo "🔴 mock:$name  port=$port  未运行"
        fi
    done
}

cmd_logs() {
    local port=${2:-}
    if [[ -n "$port" ]]; then
        tail -f "${LOG_DIR}/mock_${port}.log"
    else
        tail -f "${LOG_DIR}"/mock_*.log
    fi
}

case "${1:-}" in
    start)   cmd_start ;;
    stop)    cmd_stop ;;
    restart) cmd_stop; cmd_start ;;
    status)  cmd_status ;;
    logs)    cmd_logs "$@" ;;
    *)       echo "用法: $0 {start|stop|restart|status|logs [port]}"; exit 1 ;;
esac