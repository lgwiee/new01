# T193 验收报告：标注 → 核实 → 通知 + 后台通知发放（服务重启后真跑）

> 执行时间：2026-11-09 11:09–11:40　执行：WorkBuddy　服务重启：DSH
> 工单：`E:\ds\_msg-t193-notification-chain.md`　交付报告（代码层）：`t193_report.md`
> 证据目录：`E:\ds\_t193\`（`e2e_log*.txt` 三段日志、`shots\` 16 张截图、3 个可复跑脚本）
> 边界：**未 commit、未重打包、未重建 dist、未装定时器、未重启 8080–8085**；T191/T192 未提交改动一行未碰。

---

## 0. 结论

| 验收 | 结果 | 一句话证据 |
|---|---|---|
| ① 标注 → `JOB_REPORT_RECEIVED` | **【已验证：实测】通过** | report 33 → notification `4541`，用户通知页真渲染可见 |
| ② 待核实角标 +1 → 确认下架 → `ACCEPTED` | **【已验证：实测】通过** | `reportTodoCount` 1→2（侧栏角标截图=2），核实后 `4555` |
| ③ 全员公告 55 行 + 用户页/首页横幅 + 撤回 | **【已验证：实测】通过** | 公告 id=6，`notification` 55 行 `4735–4789`；发出可见、撤回后 0/0 |
| ④ 未读红点 == 服务端 `unread-count` | **【已验证：实测】通过** | 铃铛/页面胶囊/「全部」Tab/列表 `unreadCount` 四处均为 5，服务端 5 |
| ⑤ 旧 5 类型接口级回归 | **【已验证：实测】通过（有边界）** | 12 类型字典、旧 5 类中文标签与读取均正常；反馈写入路径实测；惩罚类写入路径未触发（会真封号） |

最终一轮 **PASS=33 / FAIL=0**；①②④⑤ 在上一轮 **PASS=37**（其中 17 个 FAIL 全部集中在 ③，已由最终轮解决）。

---

## 1. 现场与基线

- 服务（我开工时 `netstat`）：8080 pid 85156、8081 pid 82936、8082 pid 111064、**8083 pid 116616**、**8084 pid 76544**、8085 pid 107580；与 DSH 给的新 jar PID 一致。
- `GET /api/notification/options` 带 token → **12 种类型**，5 个新类型（`JOB_REPORT_RECEIVED/ACCEPTED/REJECTED/PENDING/ADMIN_ANNOUNCEMENT`）全在，旧 5 类中文 label 未变。
- DDL：`announcement` 表存在、`notification.link_url` 存在。
- `sys_user` **55 个账号**（role=0 53、role=1 2：`54 admin` / `71 admin_demo`）；`preview` 返回 **55**。
- 开工前 `notification` **71 行 / max id=4529**、`announcement` 1 行（id=5）、`job_offline_report` 31 行 / max id=32。
  其中 **59 行 T193 测试行（4471–4529）在我开工前就已存在**，时间 11:08:50–11:10:32，公告 id=5 已 REVOKED —— 不是我造的，下面第 5 节单列，避免混账。

### 三轮才跑通，原因如实写在这里

| 轮次 | 卡点 | 处置 |
|---|---|---|
| pass1 | 浏览器 origin `127.0.0.1:5199` 不在网关 CORS 白名单 → **全部浏览器 API 403**，页面空白（Node 直连网关的接口全部 200，说明后端链路是好的） | 改走 Vite 自带的 `/api` 同源代理，不改网关 |
| pass2 | 同源后 GET 正常、`POST .../preview` 仍 403。探针证明：`changeOrigin:true` 把 Host 改成 `localhost:8080`，浏览器 Origin 仍是 `127.0.0.1:5199` ⇒ 网关判成跨源 POST | 临时配置把 `changeOrigin` 关掉；**没有改 `vite.config.js`**（待定项），没占 5173 |
| pass3 | 无卡点 | ③ 全绿 |

`Origin` 对照探针（`POST /api/notification/admin/announcements/preview`）：

```
direct-noOrigin      -> 200 {"recipientCount":55}
proxy + Origin 5199  -> 403   (changeOrigin=true 时)
proxy + Origin 8080  -> 200
proxy + 无 Origin    -> 200
changeOrigin=false 后：Origin 5199 -> 200
```

> 这是**验收环境问题，不是 T193 代码缺陷**：真实答辩走 `localhost:5173`（在 CORS 白名单里），POST 一直是通的。
> 临时文件 `frontEnd/vite.config.t193.tmp.mjs` 已删除、5199 进程已停，工作区无残留。

---

## 2. 逐条验收证据

### ① 标注 → 回执（真写库）

`POST /api/job/2113/offline-report`（demo1 / user 5，reason=`T193-WB 验收标注（可清理）`）→
`code=200, reportId=33, duplicate=false, remainingToday=9`。

```
id    user_id  type                  title           biz_type    biz_id  link_url                 is_read  created_at
4541  5        JOB_REPORT_RECEIVED  岗位标注已收到   JOB_REPORT  33      /seeker/jobs?open=2113  0        2026-11-09 11:21:48
4542  54       JOB_REPORT_PENDING   有 20 条岗位标注待核实  JOB_REPORT  33  /admin/reports  0  11:21:48
4543  71       JOB_REPORT_PENDING   有 20 条岗位标注待核实  JOB_REPORT  33  /admin/reports  0  11:21:48
```

回执正文：`已收到你对「诚招普工/操作工 月入7000（包住 空调）」的岗位标注（原因：T193-WB 验收标注（可清理）），管理员正在核实…`

**口径提醒（不粉饰）**：按 `ORDER BY id DESC` 的**全库最新一条**是 `4543 JOB_REPORT_PENDING`（同一事务里后写的管理员待办）；**标注人自己的最新一条**才是 `4541 JOB_REPORT_RECEIVED`。工单「notification 最新一条是 RECEIVED」按标注人视角成立，按全库 id 视角不成立，差别来自 B 的待办也在同一事务落库。

截图：`01-seeker-notifications-received.png`（4 个 Tab、红点 5、列表含「岗位标注已收到」）、`01b-received-card.png`。

### ② 待核实角标 +1 → 确认下架 → 结果通知

| 时刻 | `reportTodoCount` (admin 54) | 侧栏角标 DOM |
|---|---|---|
| 本轮标注前（已含 DSH 那条） | 1 | — |
| 新标注 report 33 之后 | **2** | **2**（`02-admin-todo-badge.png`） |

`POST /api/job/admin/offline-report/33/confirm-offline`（note=`T193-WB 验收：确认下架`）→
`code=200`，`jobStatus=0`、`jobOfflineReason=user_report`、`reviewedBy=54`。

```
id    user_id  type                 title                        biz_id  link_url                 created_at
4555  5        JOB_REPORT_ACCEPTED  你的标注已核实：该岗位已下架  33      /seeker/jobs?open=2113   2026-11-09 11:22:01
```

正文带岗位标题、标注原因、核实说明：`…（标注原因：T193-WB 验收标注（可清理）；核实说明：T193-WB 验收：确认下架）。感谢你的反馈，可点此查看该岗位。`

截图：`02-admin-todo-badge.png` / `02b-admin-sidebar-badge.png`（「标注核实」红色角标 2、顶栏铃铛 5）、`03-seeker-notifications-accepted.png` / `03b-accepted-card.png`。

### ③ 全员公告（55 个账号）→ 可见 → 撤回

**UI 真操作**：`/admin/notifications` 填范围=全部 / 标题 / 正文 / 跳转 `/seeker/notifications` → 点「预览人数并发送」→ 二次确认框：

> 发送前二次确认：本次将把公告「T193-WB 全员验收公告」立即发送给 **55 位用户**，发送后可在列表中撤回。
> 按钮：`再想想` / `确认发送给 55 人`　→ 截图 `04-admin-confirm-55.png`

点确认后发放记录行（`05-admin-announcement-list.png`）：

```
ID  标题                    范围      状态    接收人数  落库行数
6   T193-WB 全员验收公告    全部用户  已发出  55        55
```

DB（只读实测）：

```
announcement: id=6, scope=ALL, status SENT→REVOKED, recipient_count=55, delivered_count=55,
              created_by=54, created_at/sent_at 11:36:27, revoked_at 11:36:49
notification: type=ADMIN_ANNOUNCEMENT AND biz_id=6 → 55 行，id 4735–4789，user_id 1..72 覆盖全部账号
```

用户端：
- `GET /api/notification/announcements/unread` → 1 行（id `4739` 是 demo1 的那行）；
- `unread-count` **5 → 6**；
- `06-seeker-announcement-tab.png`：公告 Tab 显示「T193-WB 全员验收公告」+ 中文标签「系统公告」+ 未读红点 1；
- `07-home-banner-before-revoke.png`：首页横幅 `系统公告 T193-WB 全员验收公告 —— T193 验收用全员公告… 查看`（铃铛 6）。

撤回（UI 点「撤回」→ 确认框写明「已写入的 55 行通知会保留作历史记录」→ 确认，`08-admin-revoke-confirm.png` / `08b-admin-revoked-list.png`）：

```
announcement id=6 status=REVOKED
GET /announcements/unread          -> []            (0 条)
GET /notification?category=announcement -> total=0, unreadByCategory.announcement=0
unread-count 6 -> 5                              (回到发送前)
55 行 notification 全部保留（4735–4789，is_read=0），只是被读取侧过滤
首页横幅整块不渲染（09-home-banner-after-revoke.png）；公告 Tab 不再出现该公告（10-...png）
```

### ④ 未读红点 == 服务端 `unread-count`

| 来源 | 数字 |
|---|---|
| `GET /api/notification/unread-count` | **5** |
| Navbar 铃铛 `.el-badge__content` | **5** |
| 通知页顶部 `5 条未读` | **5** |
| 「全部」Tab 红点 / 各分类红点 | **5 / 5** |
| 列表响应 `unreadCount` / `unreadByCategory` | **5 / `{application:0, report:5, announcement:0}`** |

公告发出后同步变成 **6**（截图 06/07 的铃铛可见 6），撤回后回到 **5**，两处始终一致。截图 `11-unread-badge-consistency.png`。整个过程控制台 **0 error**、网络 **0 个 ≥400**。

### ⑤ 旧 5 种类型接口级回归

| 类型 | 中文标签（`/options`） | 读取 | 写入路径 |
|---|---|---|---|
| `APPLICATION_STALE` | 投递超期无进展 | 全部/投递 Tab 7 行 ✅ | 由 `unread-count` 的惰性生成触发，未新增行 ✅ |
| `JOB_SUBMIT_RECEIVED` | 岗位投稿已提交 | 全部/投递 Tab ✅ | 未触发（会真建一条投稿） |
| `JOB_REPORT_MALICIOUS` | 岗位标注被判无效 | 全部/标注 Tab ✅ | 未触发（会累加恶意天数） |
| `JOB_REPORT_BANNED` | 岗位标注功能已被限制 | 全部/标注 Tab ✅ | 未触发（会真封号） |
| `FEEDBACK_SUBMITTED` | 用户反馈 | 管理员列表 ✅ | **实测** `POST /api/feedback` → `notified=2`，新增 `4586`（admin 54）/ `4587`（admin 71） |

其余实测：`PUT /api/notification/1/read`（对已读旧行，幂等）→ `code=200`；`category=report` 同时含旧惩罚类与新正向类，互不覆盖；标注 Tab 与投递 Tab 分类口径正确（`JOB_SUBMIT_*` 归入「投递」是设计如此，不是漏改 —— 第一轮我按「只该有 APPLICATION」写了错断言，已修正）。

**计数对照**（开工前 → 现在）：`APPLICATION_STALE 7→7`、`JOB_REPORT_BANNED 2→2`、`JOB_REPORT_MALICIOUS 1→1`、`JOB_SUBMIT_RECEIVED 1→1`、`FEEDBACK_SUBMITTED 1→3`（+2 全是我这次回归提交的）。**旧类型零破坏**。

> 边界：惩罚类与投稿类的**写入**端点没有真触发（真跑会封禁测试账号 / 造投稿记录），只做了读取侧与字典回归，这一条如实标「未端到端实测写入」。

---

## 3. 本轮真写库的行（按 id 清理用）

| 类别 | id 范围 / 具体 id | 行数 |
|---|---|---|
| 标注链路 notification | `4541`、`4542`、`4543`、`4555` | 4 |
| 全员公告 notification | **`4735–4789`**（连续 55 行，`biz_id=6`） | 55 |
| 回归反馈 notification | `4586`、`4587` | 2 |
| `job_offline_report` | `33` | 1 |
| `announcement` | `6` | 1 |
| 合计 | notification **61 行** | |

清理脚本 **`t193_cleanup.sql` 已写好但未执行**（按你的要求留给你自己跑），含精确 `WHERE`、幂等、以及还原岗位 2113 与 `user_report_stat` 的语句。

### 另外两处副作用（不是 notification 行，别漏）

1. `job.id=2113` 被「确认下架」改成 `status=0 / offline_at=11:22:01 / offline_reason=user_report`。还原 SQL 在 `t193_cleanup.sql` 第 ⑤ 段。
2. `user_report_stat.user_id=5` 被 `syncCount` 从 `day=2026-10-24 / report_count=10` 刷成 `2026-11-09 / 1`。还原 SQL 在第 ⑥ 段。

---

## 4. 开工前就存在、非本轮的 T193 测试行（疑似 DSH 独立复验，含在清理脚本注释里）

| 类别 | 范围 | 行数 |
|---|---|---|
| 标注链路 | `4471` RECEIVED、`4472/4473` PENDING、`4474` ACCEPTED（`biz_id=32`，user 70，job 2114） | 4 |
| 全员公告 | `4475–4529`（`biz_id=5`，公告 id=5，标题「T193 验收公告」，已 REVOKED） | 55 |
| 标注记录 / 公告档案 | `job_offline_report id=32` / `announcement id=5` | 2 |

时间 11:08:50–11:10:32，早于我 11:11 的基线快照；岗位 2114 已被复原为 `status=1`（`updated_at=11:10:32`）。**我没有把这些算成我的验收证据，也没有重复跑它们。**

---

## 5. 边界与未验证项

- 未 commit、未 `vite build`、未重建 `dist`、未装任何定时任务（定时只存不发，没有调度器）。
- 未重启 8080–8085；只起停了我自己的 5199 dev server 与无头 Edge，均已关掉。
- 临时 Vite 配置 `vite.config.t193.tmp.mjs` 已删除；`vite.config.js`（待定项）一行未动；T191/T192 那批未提交改动（ProvinceOption/OfficialRegionCatalog/JobController/JobList.vue/officialRegions.* 等）保持原状。
- ⑤ 中惩罚类 / 投稿类的**写入**路径未端到端实测（理由见上）；定时公告 `SCHEDULED` 只存不发、手动「立即发送」也只做了代码与 DB 层校验，本轮未走 UI。
- 撤回后 `notification` 的 55 行仍是 `is_read=0`（设计如此，靠读取侧过滤），清理时按 `biz_id=6` 删即可。

---

## 6. 交付与证据文件

| 文件 | 内容 |
|---|---|
| `t193_acceptance_report.md` | 本报告 |
| `t193_final_db_evidence.sql` + `_t193_final_db_out.txt` | 最终 DB 行证据（只读查询与实测输出） |
| `t193_cleanup.sql` | 测试数据清理 + 副作用还原（**未执行**） |
| `t193_report.md` | 上一轮代码层交付报告（含 C 落库选型与后果清单） |
| `t193_notification_chain.sql` / `_rollback.sql` | 幂等 DDL 与回退 |
| `_t193_baseline.txt` / `_t193_existing_rows.txt` | 开工前基线与既有 T193 行快照 |
| `E:\ds\_t193\t193_e2e*.mjs`、`t193_diag.mjs` | 三轮验收脚本 + 定点诊断脚本（可复跑） |
| `E:\ds\_t193\e2e_log*.txt`、`diag_log.txt` | 逐步落盘的完整请求/响应/断言日志 |
| `E:\ds\_t193\shots\*.png` | 16 张真渲染截图（01–11 及局部放大、诊断图） |
