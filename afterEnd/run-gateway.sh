#!/usr/bin/env bash
# 启动 gateway（本地联调用）。
#
# 网关是 WebFlux 响应式的，不分发到业务服务之前只做路由与 CORS，
# 本身不连数据库。
set -euo pipefail

cd "$(dirname "$0")"

CP="gateway/target/classes;common/target/classes;$(cat gateway/target/cp.txt)"

exec java -cp "$CP" \
  com.smartrecruit.gateway.GatewayApplication \
  --server.port=8080 \
  --spring.devtools.restart.enabled=false
