#!/usr/bin/env bash
# 启动 user-service（本地联调用）。
set -euo pipefail

cd "$(dirname "$0")"

CP="user-service/target/classes;common/target/classes;$(cat user-service/target/cp.txt)"

exec java -cp "$CP" \
  com.smartrecruit.user.UserApplication \
  --server.port=8081 \
  --spring.devtools.restart.enabled=false
