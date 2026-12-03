# 智能招聘系统（SmartRecruit）

> Java 微服务 + Vue3 前端 + Python 采集端的完整招聘平台：岗位采集 → 数据清洗 → 结构化 → 简历解析 → 智能匹配/推荐 → 投递与面试准备。
> 本项目为**毕业设计/技能竞赛**用途的工程实现，含可复现的评测口径与运维脚本。

---

## 1. 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 17 · Spring Boot **3.2.11** · Spring Cloud Alibaba（Nacos 注册/配置）· OpenFeign · MyBatis-Plus · MySQL 8 |
| 前端 | Vue **3.4** · Vite 5 · Element Plus 2.5 · Pinia · Vue Router 4 · ECharts 5 |
| 采集端 | Python 3.12 · FastAPI（`uvicorn`）· requests/httpx · BeautifulSoup/lxml · 浏览器扩展 + CDP |
| 基础设施 | Nacos 2.3.2 · Redis 5 · MySQL 5.7+/8 · Nginx（容器 + 宿主各一） |
| 算法 | 规则打分 + BM25 检索 · 大模型抽取（DeepSeek）· sklearn（题库/匹配辅助） |

## 2. 架构

```
                            ┌────────────────────────┐
   浏览器 (8088)  ─────────▶ │ nginx 容器 :80 (dist)  │
                            └───────────┬────────────┘
                                        │ /api/**
                            ┌───────────▼────────────┐
                            │  gateway :8080         │  路由 + 鉴权头透传
                            └─┬────┬────┬────┬────┬──┘
              ┌───────────────┘    │    │    │    └───────────────┐
      ┌───────▼──────┐ ┌──────────▼─┐ ┌▼─────────────┐ ┌──────────▼───────┐
      │ user  :8081  │ │resume :8082│ │ job  :8083   │ │ match  :8084     │
      │ 账号/鉴权     │ │ 简历解析    │ │ 岗位/采集/额度 │ │ 匹配/题库/通知/投递│
      └───────┬──────┘ └──────┬─────┘ └──┬────────┬──┘ └────────┬─────────┘
              │               │          │        │             │
              │               │          │        └──▶ collector :8000 (Python, FastAPI)
              │               │          │                  │
              │               │          │                  └──▶ Chrome CDP :9444 + 浏览器扩展 :19826
      ┌───────▼───────────────▼──────────▼─────────────────────────────────┐
      │  MySQL :3306 (smart_resume，40 张表)   Redis :6379    Nacos :8848   │
      └────────────────────────────────────────────────────────────────────┘
              ▲
      ┌───────┴────────┐
      │ admin :8085    │ 管理端：采集控制/额度/发布/下架扫描/回填
      └────────────────┘
```

**服务与端口**

| 服务 | 端口 | 职责 |
|---|---|---|
| gateway | **8080** | 统一入口、路由、CORS、鉴权头透传 |
| user-service | **8081** | 注册/登录、JWT、邮箱验证码、AI Key 配置、密码重置 |
| resume-service | **8082** | 简历上传/解析（PDF/Word/图片 OCR）、非简历识别 |
| job-service | **8083** | 岗位 CRUD、采集任务与额度、JD 回填、下架扫描内部接口 |
| match-service | **8084** | 匹配打分、推荐、投递、面试题库、经历素材、通知 |
| admin-service | **8085** | 管理端接口、定时任务（下架扫描）、发布管理 |
| collector（Python） | **8000** | 采集 API（BOSS/猎聘/智联），bridge 走扩展 |
| 宿主 nginx | **8088** | 静态前端（`frontEnd/dist`） |
| 容器 nginx | **80** | 同前端 + `/downloads/` 工具下载 |

## 3. 目录结构

```
final-project-training/
├── afterEnd/                 # Java 后端（Maven 多模块，7 个 module）
│   ├── common/               # 统一 Result / 异常 / 鉴权 / JWT / 状态码映射
│   ├── gateway/  user-service/  resume-service/
│   ├── job-service/  match-service/  admin-service/
│   ├── sql/                  # 迁移 + 配套回滚（tNNN_*.sql / *_rollback.sql）
│   ├── scripts/              # 演示种子与修复脚本（t16/t32/t33、skill_relation 等）
│   └── data/                 # 数据快照（tech-tags-allowlist.json）
├── frontEnd/                 # Vue3 + Vite（24 个页面 / 17 个组件）
│   ├── src/views/{seeker,admin,login}/ ...
│   └── dist/                 # 构建产物（nginx 挂载的就是它）
├── docs/                     # 项目文档（本目录）
│   ├── 01-系统架构与设计.md
│   ├── 02-本地部署与运维.md
│   └── 03-接口清单.md         # 160 个接口，自动生成
├── smart_resume.sql          # 2026-09-14 核心结构和种子数据（T222 修过，部署用）
├── tools/mcp_server/         # MCP Server（含 dist/ 安装包：zip + wheel）
└── .env.example              # 环境变量样例（真实值不入库）
```

## 4. 快速启动（Windows）

```powershell
# ① 在已配置的开发机上启动，默认要求 13 项检查全部通过
E:\ds\start-all.ps1

# ② 前端（二选一）
cd frontEnd; npm ci; npm run build          # 构建到 dist，nginx(8088) 直接可访问
cd frontEnd; npm run dev                    # 或走 Vite 开发端口 5173

# ③ 采集通道（需要采集时才起）
E:\ds\start-chrome.ps1          # Chrome for Testing，CDP :9444
E:\ds\start-bridge-daemon.ps1   # 浏览器扩展守护，:19826
E:\ds\boss-preflight.ps1        # 采集前硬门：cookie 四件套 / bridge 连接
```

访问：前端 <http://127.0.0.1:8088>　接口 <http://127.0.0.1:8080/api/**>

## 5. 必需的环境变量

| 变量 | 必需 | 说明 |
|---|---|---|
| `APP_JWT_SECRET` | ✅ | JWT 签名密钥（≥32 字节，缺失则服务启动失败） |
| `APP_CRYPTO_KEY` | ⚠️ | 加密用户 AI Key；留空会用源码兜底密钥（**生产必须设**） |
| `DEEPSEEK_API_KEY` | 可选 | 简历解析/匹配解释；缺失时相关功能降级 |
| `PASSWORD_RESET_FRONTEND_URL` | 可选 | 重置邮件里的前端地址，默认 `http://127.0.0.1:8088` |

数据库/邮箱等本机配置在 `afterEnd/*/src/main/resources/application.yaml`（**已被 gitignore**，模板见同名 `.example.yaml`）。

## 6. 文档索引

| 文档 | 内容 |
|---|---|
| [docs/01-系统架构与设计.md](docs/01-系统架构与设计.md) | 模块职责、关键链路、评测口径、设计取舍 |
| [docs/02-本地部署与运维.md](docs/02-本地部署与运维.md) | 依赖、启动、配置、**8 个高频故障与修法** |
| [docs/03-接口清单.md](docs/03-接口清单.md) | 接口方法、路径与鉴权，自动生成（`python tools/gen_api_doc.py`） |
| [docs/05-部署必配项.md](docs/05-部署必配项.md) | 部署前必须配好的环境变量与外部依赖（JWT / 采集令牌 / DeepSeek / 邮件） |
| [docs/prompts/](docs/prompts/README.md) | AI 提示词资产（结构门 / 结构化解析 / 简历诊断 / 匹配理由 / 招呼语草稿） |
| [tools/mcp_server/](tools/mcp_server/README.md) | MCP Server（3 个只读工具，零依赖 stdio）。**别人怎么装**：`install-mcp.ps1` / `install-mcp.sh` 一键装并打印接入命令；或 `pip install dist/tsg_mcp-1.0.0-py3-none-any.whl`；或 `dist/tsg-mcp-1.0.0.zip` 解压即用（离线）；或 Dockerfile 构建镜像 |

### 求职端入口

| 路由 | 说明 |
|---|---|
| `/seeker/plan` | 计划，包含投递记录、AI 投递与求职规划。投递记录展示同一岗位的 AI 队列状态。 |
| `/seeker/plan/ai-apply` | 逐条审阅和准备招呼语。由匹配详情进入时携带当前简历，可返回同一岗位的匹配或打开投递记录。 |
| `/seeker/plan/career` | 求职时间线，12 条路径 × 9 个阶段。 |
| `/seeker/tools` | 采集工具、链接安全检查和 MCP 清单。MCP 可以通过 `?tab=mcp` 直达。 |
| 岗位与匹配详情 | 按岗位 ID 加入投递计划。可用的 BOSS 岗位可以进入 AI 投递，已有记录会复用。 |

## 7. 评测口径（只认这一套）

- **GT = v3 全量 rubric**（`v3-full-label-s1tristate`）：应推 **41** 条（resume20 35 / resume1 6）
- 检索指标（**采样池内两段口径**）：`@5 4/41`、`@10 9/41`、`@20 18/41`
- 全库口径（只作对照）：`@5 3/41`、`@10 6/41`、`@20 13/41`
- ⚠️ 另有 fixture 口径（4 画像 / 应推 53 / @20 32/53），**禁止与真实 GT 混报**
- **后端复验（2026-11-25，有两套口径，别混报）**：
  · **本机全量**（真实 MySQL + Redis 都在跑）：`mvn -o clean test` → **720 用例（716 通过 / 4 跳过 / 0 失败）**，
    110 个测试类，8 个模块全 SUCCESS；
  · **隔离环境**（无真实库）：**575 用例（566 通过 / 9 跳过 / 0 失败）** —— 差的 12 条是需要真实数据库的用例被跳过；
  · 对外报数默认用**本机全量 720**；做「干净环境复现」时才用 708，并说明跳过原因。
  · `RecallEvaluator`（GT 评测）与 `T161HybridSpike`（已废弃 spike）类名不匹配 surefire 默认规则，**不计入**以上口径；
    评测需服务在跑，单独 `-Dtest=RecallEvaluator` 执行。

## 8. 开发约定

- 提交信息带任务号（如 `fix(user): … (T173)`）
- 改 `.ps1` **必须保留 UTF-8 BOM**（桌面启动器走 PowerShell 5.1）
- 改 `application.yaml` 后**必须重新打包 jar**（配置是打进 jar 的）
- 数据库变更必须同时提交 `_rollback.sql`
