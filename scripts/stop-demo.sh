#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ -f logs/origin.pid ]]; then
  PID="$(cat logs/origin.pid)"
  if kill -0 "${PID}" 2>/dev/null; then
    kill "${PID}"
    for _ in $(seq 1 20); do
      kill -0 "${PID}" 2>/dev/null || break
      sleep 0.2
    done
    echo "已停止源站 PID=${PID}"
  else
    echo "PID=${PID} 已不存在"
  fi
  rm -f logs/origin.pid
else
  echo "没有找到 logs/origin.pid"
fi
