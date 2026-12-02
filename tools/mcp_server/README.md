# TSG MCP Server 安装与接入

给「智能招聘系统」配一个 MCP 服务：宿主（Claude Code、Cursor、Continue、Cherry Studio 等）
通过 **stdio JSON-RPC** 调用三个只读工具——`job_search`、`resume_diagnose`、`question_pick`。

- 单文件、**零第三方依赖**（只用 Python 标准库），Python ≥ 3.9 即可；
- 只读写你自己的后端 HTTP 接口，默认 `TSG_API_BASE=http://127.0.0.1:8080`；
- 日志全部走 stderr，stdout 只输出 JSON-RPC，不会污染协议。

## 别人拿到手，怎么装（三种方式，任选）

### 方式一：免安装脚本（推荐，离线可用）

把 `install-mcp.ps1`（Windows）或 `install-mcp.sh`（Linux/macOS）和 `tsg_mcp_server.py`
放在同一个目录，然后：

```powershell
# Windows（PowerShell）
.\install-mcp.ps1                       # 默认装到 %LOCALAPPDATA%\tsg-mcp
.\install-mcp.ps1 -ApiBase http://192.168.1.10:8080
```

```bash
# Linux / macOS
chmod +x install-mcp.sh
./install-mcp.sh                        # 默认装到 ~/.local/share/tsg-mcp
```

脚本会：检查 Python 版本 → 复制服务端脚本 → 生成 `tsg-mcp.cmd` / `tsg-mcp` 包装器
（内置 `TSG_API_BASE` 默认值）→ **打印可直接粘贴的接入命令**，例如：

```bash
claude mcp add tsg-job -- "C:\Users\you\AppData\Local\tsg-mcp\tsg-mcp.cmd"
```

卸载：`.\install-mcp.ps1 -Uninstall` / `./install-mcp.sh --uninstall`。

### 方式二：pip 安装（已有 Python 环境）

仓库里 `tools/mcp_server/` 目录就是标准的 Python 项目（`pyproject.toml`）：

```bash
cd tools/mcp_server
python -m pip install .
tsg-mcp            # 控制台命令，等价于 python tsg_mcp_server.py
```

也可以先在本机构建 wheel 再分发（另一个人拿到 `.whl` 后 `pip install tsg_mcp-1.0.0-py3-none-any.whl`）：

```bash
python -m pip wheel . --no-deps -w dist
```

接入命令：

```bash
claude mcp add tsg-job -- tsg-mcp
```

### 方式三：Docker（后端在宿主机时用 host 网络）

```bash
docker build -t tsg-mcp:1.0.0 .
docker run -i --rm --network host -e TSG_API_BASE=http://127.0.0.1:8080 tsg-mcp:1.0.0
```

Windows 上 `--network host` 不生效，用：

```bash
docker run -i --rm -e TSG_API_BASE=http://host.docker.internal:8080 tsg-mcp:1.0.0
```

接入命令：

```bash
claude mcp add tsg-job -- docker run -i --rm -e TSG_API_BASE=http://host.docker.internal:8080 tsg-mcp:1.0.0
```

## 环境变量

| 变量 | 默认值 | 说明 |
|---|---|---|
| `TSG_API_BASE` | `http://127.0.0.1:8080` | 后端网关地址（带不带末尾 `/` 都行） |
| `TSG_MCP_EMAIL` | `admin_demo@example.com` | 换取 JWT 用的账号 |
| `TSG_MCP_PASSWORD` | `Demo12345` | 账号密码（演示环境默认值） |
| `TSG_MCP_READONLY` | `1` | 预留：设为 `0` 才允许将来挂写工具（当前全部只读） |

> 生产/答辩环境请改掉默认演示账号，或把它设成只读演示账号。

## 其它宿主的配置片段

不经过 `claude mcp add` 的宿主（Cursor / Continue / Cherry Studio 等），在它们的
MCP 配置文件里加一段即可（路径换成你机器上的实际位置）：

```json
{
  "mcpServers": {
    "tsg-job": {
      "command": "C:\\Users\\you\\AppData\\Local\\tsg-mcp\\tsg-mcp.cmd",
      "args": [],
      "env": { "TSG_API_BASE": "http://127.0.0.1:8080" }
    }
  }
}
```

Linux/macOS 把 `command` 换成本机安装目录下的 `tsg-mcp`。

## 自检（不依赖宿主）

```bash
echo '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}' | tsg-mcp
```

应返回 `result.serverInfo.name = "tsg-job-mcp"`；再发 `tools/list` 能看到三个工具。
仓库里的 `mcp_smoke.py` / `verify_capabilities.py` 是更完整的冒烟脚本（需要后端在跑）。

## 打包分发

在仓库根目录执行：

```powershell
powershell -ExecutionPolicy Bypass -File tools/mcp_server/build-package.ps1
```

产物在 `tools/mcp_server/dist/`：

```
tsg_mcp-1.0.0-py3-none-any.whl     # pip 安装用
tsg-mcp-1.0.0.zip                  # 免安装包（脚本 + 包装器 + README + Dockerfile + wheel）
SHA256SUMS.txt                     # 校验和
```

把 zip 发给别人，解压后按「方式一」执行即可；对方**不需要**仓库，也不需要外网。

## 常见问题

- **`claude mcp add` 之后宿主报 `spawn ENOENT`**：路径里有空格没加引号，用上面打印的命令原样粘贴；
- **工具调用报 401/403**：`TSG_MCP_EMAIL/TSG_MCP_PASSWORD` 账号不对，或后端没起（`TSG_API_BASE` 指错）；
- **Windows 双击 `.cmd` 一闪而过**：stdio 服务本来就要宿主来拉起，手动跑请重定向输入，见「自检」。
