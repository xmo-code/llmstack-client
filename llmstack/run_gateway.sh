#!/usr/bin/env bash
# llmstack 网关统一启停脚本
# 用法: ./run_gateway.sh start|stop|restart|status|logs

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GATEWAY_DIR="${SCRIPT_DIR}/gateway"
CONFIG_FILE="${SCRIPT_DIR}/config/models.json"
PID_FILE="${GATEWAY_DIR}/gateway.pid"
LOG_FILE="${GATEWAY_DIR}/gateway.log"
HOST="127.0.0.1"
PORT=8080

# 从配置读取端口（如果配置里有）
if [[ -f "$CONFIG_FILE" ]]; then
    PORT=$(grep -o '"port"[[:space:]]*:[[:space:]]*[0-9]*' "$CONFIG_FILE" | head -1 | sed 's/.*://' | tr -d ' ')
    HOST=$(grep -o '"host"[[:space:]]*:[[:space:]]*"[^"]*"' "$CONFIG_FILE" | head -1 | sed 's/.*"//' | sed 's/".*//')
    PORT=${PORT:-8080}
    HOST=${HOST:-127.0.0.1}
fi

is_running() {
    [[ -f "$PID_FILE" ]] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null
}

wait_for_health() {
    local timeout=10
    local start=$(date +%s)
    while (( $(date +%s) - start < timeout )); do
        if curl -sf "http://${HOST}:${PORT}/health" >/dev/null 2>&1; then
            return 0
        fi
        sleep 0.3
    done
    return 1
}

cmd_start() {
    if is_running; then
        echo "⚠ 网关已在运行 (PID: $(cat "$PID_FILE"))"
        return 0
    fi
    cd "$GATEWAY_DIR"
    echo "🚀 启动网关: http://${HOST}:${PORT}"
    nohup python3 gateway.py --config "$CONFIG_FILE" >>"$LOG_FILE" 2>&1 &
    echo $! > "$PID_FILE"
    if wait_for_health; then
        echo "✅ 网关就绪 (PID: $(cat "$PID_FILE"))"
        echo "   健康检查: curl http://${HOST}:${PORT}/health"
        echo "   模型列表: curl http://${HOST}:${PORT}/v1/models"
        echo "   实时统计: curl http://${HOST}:${PORT}/stats"
    else
        echo "❌ 启动超时，查看日志: tail -f $LOG_FILE"
        cmd_stop
        return 1
    fi
}

cmd_stop() {
    if ! is_running; then
        echo "ℹ 网关未运行"
        return 0
    fi
    local pid=$(cat "$PID_FILE")
    echo "🛑 停止网关 (PID: $pid)..."
    kill "$pid" 2>/dev/null
    local i=0
    while is_running && (( i < 10 )); do
        sleep 0.5
        ((i++))
    done
    if is_running; then
        kill -9 "$pid" 2>/dev/null
        echo "⚠ 强制杀死"
    fi
    rm -f "$PID_FILE"
    echo "✅ 已停止"
}

cmd_status() {
    if is_running; then
        echo "🟢 运行中 (PID: $(cat "$PID_FILE"))"
        curl -sf "http://${HOST}:${PORT}/health" && echo "   健康检查: 通过" || echo "   健康检查: 失败"
    else
        echo "🔴 未运行"
    fi
}

cmd_logs() {
    if [[ -f "$LOG_FILE" ]]; then
        tail -f "$LOG_FILE"
    else
        echo "日志文件不存在: $LOG_FILE"
    fi
}

case "${1:-}" in
    start)   cmd_start ;;
    stop)    cmd_stop ;;
    restart) cmd_stop; cmd_start ;;
    status)  cmd_status ;;
    logs)    cmd_logs ;;
    *)       echo "用法: $0 {start|stop|restart|status|logs}"; exit 1 ;;
esac