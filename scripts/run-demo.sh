#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ -z "${JAVA_HOME:-}" ]]; then
  export JAVA_HOME="$(/usr/libexec/java_home 2>/dev/null || true)"
fi
mkdir -p logs

if [[ -f logs/origin.pid ]] && kill -0 "$(cat logs/origin.pid)" 2>/dev/null; then
  echo "源站已在运行，PID=$(cat logs/origin.pid)"
  exit 0
fi

echo "编译 live-origin ..."
mvn -q -pl live-origin -am package -DskipTests

echo "启动源站 ..."
nohup java -jar live-origin/target/live-origin-1.0.0.jar > logs/origin.log 2>&1 &
echo $! > logs/origin.pid

for _ in $(seq 1 60); do
  if curl -fsS http://127.0.0.1:18090/api/stream-info >/dev/null 2>&1; then
    echo "源站已启动: http://127.0.0.1:18090  (PID=$(cat logs/origin.pid))"
    exit 0
  fi
  sleep 0.5
done

echo "源站启动失败，日志如下：" >&2
tail -80 logs/origin.log >&2
exit 1
