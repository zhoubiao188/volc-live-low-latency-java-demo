#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ -z "${JAVA_HOME:-}" ]]; then
  export JAVA_HOME="$(/usr/libexec/java_home 2>/dev/null || true)"
fi

BASE_URL="${1:-http://127.0.0.1:18090}"
RUN_SECONDS="${2:-20}"

if ! curl -fsS "${BASE_URL}/api/stream-info" >/dev/null 2>&1; then
  echo "源站未运行，请先执行 ./scripts/run-demo.sh" >&2
  exit 1
fi

echo "编译 player ..."
mvn -q -pl player -am package -DskipTests

mkdir -p benchmark
java -jar player/target/player-1.0.0.jar "${BASE_URL}" "${RUN_SECONDS}" | tee benchmark/result.md
