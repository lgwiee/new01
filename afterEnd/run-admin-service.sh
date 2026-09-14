#!/usr/bin/env bash
# 启动 admin-service（本地联调用）。
#
# 说明：
#   1. 必须显式传 --server.port=8085。宿主环境注入了 SERVER__PORT=12120，
#      Spring Boot 的宽松绑定会把它当成 server.port，优先级高于 application.yaml。
#   2. classpath 里拼了 common/target/classes，因为 common 没打成 jar 装到本地仓库。
#   3. 依赖 Python 采集端（默认 http://127.0.0.1:8000）以及 job-service 的入库接口。
set -euo pipefail

cd "$(dirname "$0")"

CP="admin-service/target/classes;common/target/classes;$(cat admin-service/target/cp.txt)"

exec java -cp "$CP" \
  com.smartrecruit.admin.AdminApplication \
  --server.port=8085 \
  --spring.devtools.restart.enabled=false
