#!/usr/bin/env bash
# 启动 match-service（本地联调用）。由 DSH 2026-09-14 补齐（原先唯独缺这个脚本）。
#
# 说明：
#   1. 必须显式传 --server.port=8084：宿主环境注入了 SERVER__PORT，Spring Boot 宽松绑定会覆盖 yaml。
#   2. classpath 里拼了 common/target/classes，因为 common 没打成 jar 装进本地仓库
#      （mvn -pl match-service -am dependency:build-classpath 会报 Could not find artifact After:common:jar）。
#   3. cp.txt 由 D:\apache-maven-3.9.13\bin\mvn.cmd 生成，依赖取自 E:\m2\repository。
set -euo pipefail
cd "$(dirname "$0")"
CP="match-service/target/classes;common/target/classes;$(cat match-service/target/cp.txt)"
exec java -cp "$CP" \
  com.smartrecruit.match.MatchApplication \
  --server.port=8084 \
  --spring.devtools.restart.enabled=false