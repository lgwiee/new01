#!/usr/bin/env sh
# TSG MCP Server 免安装脚本（Linux / macOS）
#
# 用法：
#   chmod +x install-mcp.sh
#   ./install-mcp.sh                                  默认装到 ~/.local/share/tsg-mcp
#   ./install-mcp.sh --dir /opt/tsg-mcp --api http://192.168.1.10:8080
#   ./install-mcp.sh --uninstall
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
SERVER="$HERE/tsg_mcp_server.py"
INSTALL_DIR="${XDG_DATA_HOME:-$HOME/.local/share}/tsg-mcp"
API_BASE="http://127.0.0.1:8080"
PYTHON="${PYTHON:-python3}"

while [ $# -gt 0 ]; do
  case "$1" in
    --dir) INSTALL_DIR="$2"; shift 2 ;;
    --api) API_BASE="$2"; shift 2 ;;
    --python) PYTHON="$2"; shift 2 ;;
    --uninstall) INSTALL_DIR="${2:-$INSTALL_DIR}"; rm -rf "$INSTALL_DIR"; echo "已卸载：$INSTALL_DIR"; exit 0 ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "未知参数：$1" >&2; exit 2 ;;
  esac
done

[ -f "$SERVER" ] || { echo "找不到 tsg_mcp_server.py，请和安装脚本放在同一目录：$HERE" >&2; exit 2; }

command -v "$PYTHON" >/dev/null 2>&1 || { echo "没有找到 $PYTHON，请先安装 Python 3.9+" >&2; exit 2; }
if ! "$PYTHON" -c 'import sys; sys.exit(0 if sys.version_info >= (3,9) else 1)'; then
  echo "Python 版本过低，需要 3.9+" >&2; exit 2
fi
PY_ABS=$(command -v "$PYTHON")

mkdir -p "$INSTALL_DIR"
cp "$SERVER" "$INSTALL_DIR/tsg_mcp_server.py"
[ -f "$HERE/README.md" ] && cp "$HERE/README.md" "$INSTALL_DIR/README.md" || true

LAUNCHER="$INSTALL_DIR/tsg-mcp"
cat > "$LAUNCHER" <<EOF
#!/usr/bin/env sh
# TSG MCP Server 启动器（由 install-mcp.sh 生成）
: "\${TSG_API_BASE:=$API_BASE}"
export TSG_API_BASE
exec "$PY_ABS" "$INSTALL_DIR/tsg_mcp_server.py" "\$@"
EOF
chmod +x "$LAUNCHER"

echo
echo "安装完成：$INSTALL_DIR"
echo "Python：$(PY_ABS)"
echo
echo "把它接到 Claude Code（复制整行执行）："
echo "  claude mcp add tsg-job -- \"$LAUNCHER\""
echo
echo "其它宿主（Cursor / Continue / Cherry Studio）配置片段："
cat <<EOF
{
  "mcpServers": {
    "tsg-job": {
      "command": "$LAUNCHER",
      "args": [],
      "env": { "TSG_API_BASE": "$API_BASE" }
    }
  }
}
EOF
echo
echo "自检（不依赖宿主）："
echo "  echo '{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}' | \"$LAUNCHER\""
