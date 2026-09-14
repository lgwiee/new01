#!/usr/bin/env bash
# 启动 job-service（本地联调用）。
#
# 说明：
#   1. 必须显式传 --server.port=8083。沙箱/宿主环境注入了 SERVER__PORT=12120，
#      Spring Boot 的宽松绑定会把它当成 server.port，优先级高于 application.yaml。
#   2. 关闭 devtools 热重启，避免编译 class 时服务自己重启导致状态混乱。
#   3. classpath 里拼了 common/target/classes，因为 common 没打成 jar 装到本地仓库。
set -euo pipefail

cd "$(dirname "$0")"

CP="job-service/target/classes;common/target/classes;$(cat job-service/target/cp.txt)"

exec java -cp "$CP" \
  com.smartrecruit.job.JobApplication \
  --server.port=8083 \
  --spring.devtools.restart.enabled=false
