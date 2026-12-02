# TSG MCP Server 容器镜像（stdio JSON-RPC，零依赖）
#
#   docker build -t tsg-mcp:1.0.0 .
#   docker run -i --rm -e TSG_API_BASE=http://host.docker.internal:8080 tsg-mcp:1.0.0
#
# 注意：stdio 服务必须带 -i（保持 stdin 打开），不要加 -d。
FROM python:3.12-slim

LABEL org.opencontainers.image.title="tsg-mcp" \
      org.opencontainers.image.description="TSG 智能招聘系统 MCP Server（只读工具）" \
      org.opencontainers.image.version="1.0.0"

WORKDIR /app
COPY tsg_mcp_server.py /app/tsg_mcp_server.py
COPY README.md /app/README.md

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    TSG_API_BASE=http://host.docker.internal:8080

ENTRYPOINT ["python", "/app/tsg_mcp_server.py"]
