#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

if [[ -z "${JAVA_HOME:-}" ]]; then
  export JAVA_HOME="$(/usr/libexec/java_home 2>/dev/null || true)"
fi

for name in VOLC_ACCESSKEY VOLC_SECRETKEY VOLC_LIVE_PUSH_DOMAIN VOLC_LIVE_PLAY_DOMAIN; do
  if [[ -z "${!name:-}" ]]; then
    echo "缺少环境变量 ${name}" >&2
    echo "示例：VOLC_ACCESSKEY=xxx VOLC_SECRETKEY=xxx VOLC_LIVE_PUSH_DOMAIN=push.example.com VOLC_LIVE_PLAY_DOMAIN=pull.example.com $0" >&2
    exit 1
  fi
done

echo "编译 cloud ..."
mvn -q -pl cloud -am package -DskipTests

java -jar cloud/target/cloud-1.0.0.jar
