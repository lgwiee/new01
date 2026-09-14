#!/usr/bin/env bash
# 启动 resume-service（本地联调用）。
#
# 说明：
#   1. 必须显式传 --server.port=8082。宿主环境注入了 SERVER__PORT=12120，
#      Spring Boot 的宽松绑定会把它当成 server.port，优先级高于 application.yaml。
#   2. classpath 里拼了 common/target/classes，因为 common 没打成 jar 装到本地仓库。
#   3. DeepSeek 的 key 走环境变量 DEEPSEEK_API_KEY，不要写死在这里。
#      临时指定： DEEPSEEK_API_KEY=sk-xxxx ./run-resume-service.sh
#      永久生效（PowerShell）：
#        setx DEEPSEEK_API_KEY sk-xxxx      # 重开终端后生效
set -euo pipefail

cd "$(dirname "$0")"

CP="resume-service/target/classes;common/target/classes;$(cat resume-service/target/cp.txt)"

if [[ -z "${DEEPSEEK_API_KEY:-}" ]]; then
  echo "警告：环境变量 DEEPSEEK_API_KEY 未设置，简历会解析失败（parse_status=2）。"
fi

exec java -cp "$CP" \
  com.smartrecruit.resume.ResumeApplication \
  --server.port=8082 \
  --spring.devtools.restart.enabled=false
