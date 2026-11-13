# T193 交付报告：标注 → 核实 → 通知 全链路 + 后台通知发放

> 工单：`E:\ds\_msg-t193-notification-chain.md`　备份：`.bak-t193/`（17 个文件，按原相对路径）
> 边界遵守情况：不重打包、不 commit、不动毕设 docx、不引新中间件/依赖、不装定时任务；
> 未重启任何服务进程。工作区里 T191 的未提交改动（`JobController.java`、`JobCacheService.java`、
> `JobServiceImpl.java`、`JobMapper.xml`、`frontEnd/src/views/seeker/JobList.vue` 等）**一行未动**。

---

## 0. 结论先说

| 项 | 状态 |
|---|---|
| A/B/C/D 代码 | 【已验证：实测】`mvn -pl common,job-service,match-service -am -DskipTests compile` → **BUILD SUCCESS** |
| DDL（`announcement` + `notification.link_url`） | 【已验证：实测】已落库，连跑两次 exit 0/0（幂等） |
| 读取侧口径（撤回/过期/未读数/横幅） | 【已验证：实测】事务内造数 + 回滚，全部断言通过 |
| 前端语法 | 【已验证：实测】5 个 `.vue` 过 `@vue/compiler-sfc`，3 个 `.js` 过 `node --check` |
| 工单验收 ①–⑤ 的**端到端 DB 行 + 截图** | 【未验证：需重启】当前 8082/8084 跑的是 **08:28:56 / 08:29:01 启动的旧 class**，编译产物是 10:46 生成的；5173 前端 dev server 未监听。服务由 DSH 重启，我不能动。 |

**根因不是代码没写完，是运行中的进程没加载新 class。** DSH 重启 8082（job-service）与 8084（match-service）、启动 5173 之后，第 6 节的验收脚本可以照跑，我可以接着把 DB 行与截图补齐。

---

## 1. C 的落库选型：`announcement` 主表 + 展开成 `notification` 行（不建 receipt 表）

| 对比 | 选中的方案 | 另一方案（`announcement` + `announcement_receipt`） |
|---|---|---|
| 回执 | `notification` 行本身就是回执：`type=ADMIN_ANNOUNCEMENT`、`biz_type=ANNOUNCEMENT`、`biz_id=announcement.id` | 要多一张表、一套已读/未读读写、一次跨表 join |
| 幂等 | 直接复用现成唯一索引 `uk_notify_idem (user_id,type,biz_type,biz_id)`，重复发放天然 0 行 | 需要自己再建唯一键 |
| 撤回 | 只 `UPDATE announcement` 一行 `status='REVOKED'`，读取侧统一过滤；**不批量改 N 行** | 要么批量改 receipt，要么继续 join |
| 旧 5 种类型 | 过滤条件只在 `type='ADMIN_ANNOUNCEMENT'` 时生效，旧类型 SQL 结果与改前逐字相同 | 查询链路要分叉，回归面更大 |
| 历史 | 撤回后通知行保留作历史（后台 `deliveredCount` 还能看见发过多少） | 同样可保留，但多一张表要维护 |

一句话：**少一张表、少一套已读逻辑、少一处口径分叉**， hardest 的"撤回后各处数字一致"由同一段 SQL 片段收在一处（`NotificationMapper.INVALID_ANNOUNCEMENT_IDS`），列表 / 未读数 / 首页横幅三处共用。

`announcement` 状态机：`SCHEDULED`（定时只存不发）→ `SENT`（管理员点「立即发送」）→ `REVOKED`。
**系统里没有任何调度器扫这张表**，工单明确"不要定时群发"。

---

## 2. `notification.link_url` 改造的后果清单（先说会坏什么）

工单 B 要「可点跳 `/seeker/jobs?open=<id>`」、C 要「可选跳转链接」，原表没有任何存链接的列，只能加。

| 五要素 | 说明 |
|---|---|
| 会坏什么 | 只新增一个 nullable 列；现有 5 种通知写入时该列为 NULL。旧调用点一行未改：`match` 的 `insertIfAbsent(Notification)` 仍是原来的 6 列 INSERT；`job` 的 `insertIfAbsent(...)` 原方法原样保留，新增 `insertWithLink(...)` 给新类型用 |
| 报错还是静默 | 漏同步实体字段会静默丢链接（不报错）；漏建列则会抛 SQL 异常导致标注提交失败（**响亮失败**，不会静默）。两处都已同步，DDL 已落库并验证 |
| 哪条回归能抓到 | 验收 ⑤（旧 5 类型写入 + 未读数）、验收 ②③（页面点「查看」跳转） |
| 要不要加依赖 | 无新依赖、无新中间件 |
| 可逆性 | `afterEnd/sql/t193_notification_chain_rollback.sql`：先删本单通知行 → 删 `announcement` 表 → 去掉列；代码回退用 `.bak-t193/` |

---

## 3. 改动清单

### A 标注 → 回执
- `common/NotificationType.java`：新增 5 个类型（`JOB_REPORT_RECEIVED` / `ACCEPTED` / `REJECTED` / `PENDING` / `ADMIN_ANNOUNCEMENT`），`options()` 自动带中文 label。
- `job-service/JobOfflineReportServiceImpl.report()`：标注落库的**同一事务**里给标注人写回执，正文带岗位标题、原因，`link_url=/seeker/jobs?open=<jobId>`。
- `job-service/NotificationMapper.java`：新增 `insertWithLink`、`selectAdminIds`、`countPendingReports`；老方法不动。

### B 管理端待办 + 核实结果
- 新标注时给所有 `role=1` 账号各写一条 `JOB_REPORT_PENDING`（标题「有 N 条岗位标注待核实」，`biz_id=report.id`，深链 `/admin/reports`）。**未读行数天然 = 上次查看后新增条数**：管理员打开 `/admin/reports` 时前端调 `PUT /notification/read-by-type?type=JOB_REPORT_PENDING` 清角标，不需要"上次查看时间"表。
- `confirmOffline()` → `JOB_REPORT_ACCEPTED`，`reject()` → `JOB_REPORT_REJECTED`；都带岗位标题、标注原因、核实说明、岗位深链。
- `OfflineReportAdminController` / 核实接口**未改**，新通知写在 service 里，复用既有事务。
- 管理端：`AdminLayout.vue` 「标注核实」菜单角标（服务端 `reportTodoCount`）+ 顶栏通知中心（含系统消息）+「通知发放」菜单；`router/index.js` 加 `/admin/notifications`。

### C 管理端「发通知」
- `match-service` 新增：`Announcement` / `AnnouncementMapper` / `AnnouncementRequest` / `AnnouncementView` / `AnnouncementService(+Impl)` / `AnnouncementAdminController`。
- 端点（全在 `/api/notification/admin/**`，网关已有 `/api/notification/** → match-service` 路由，**不用改网关**）：
  `GET /users`、`POST /announcements/preview`（只算人数不落库）、`POST /announcements`、`GET /announcements`、`POST /{id}/send`、`POST /{id}/revoke`。
- `match-service/SecurityConfig.java` 注册与 admin-service 同一把 `AdminOnlyAuthFilter`，覆盖 `/api/notification/admin/**`（无 token→401、role≠1→403）。
- `NotificationSend.vue`：范围（全部/按角色/指定用户）、标题、正文、可选跳转、有效期起止、立即或定时（只存不发）、列表含接收人数与实际落库行数、撤回、定时手动发出。**发送前 `ElMessageBox.confirm` 写明「本次将发送给 N 位用户」，N 来自 preview 接口**；链接只收站内相对路径（后端 `normalizeLink` 再校验一次）。

### D 用户端
- `Notifications.vue`：分类 Tab（全部/投递/标注/公告，服务端按 `biz_type` 过滤，分页 total 才准）、每 Tab 未读红点、类别图标、中文标签、`link_url` 的「查看 →」按钮；批量已读沿用既有 `/read-all`（行为未改）。
- `Home.vue`：**删掉** T86 P3 的硬编码 changelog 数组与 localStorage 记关闭，横幅改读 `GET /notification/announcements/unread`，无公告整块不渲染；关闭调 `PUT /notification/{id}/read` 写**服务端已读**；抽屉列后台未读公告。
- `Navbar.vue`：`targetOf()` 优先用 `n.linkUrl`（旧类型仍走静态映射，行为不变）。
- 读取侧三条路径统一过滤撤回 / 未发出 / 未生效 / 已过期公告。

---

## 4. 已验证：实测证据

**4.1 编译**（`mvn -f afterEnd/pom.xml -pl common,job-service,match-service -am -DskipTests compile`）
```
common ........ SUCCESS [ 5.0 s]   20 source files
job-service ... SUCCESS [11.7 s]  156 source files
match-service . SUCCESS [ 6.7 s]  101 source files
BUILD SUCCESS
```
仅一条既有的 `CrawlBudgetController` unchecked 警告，与本单无关。

**4.2 DDL 幂等**：`t193_notification_chain.sql` 连跑两次 exit 0/0；校验输出 `_t193_ddl_out.txt`：
`announcement` 表存在=1；`notification` 现有 `biz_id / link_url / type` 三列（`link_url varchar(255) NULL`）；旧通知行一条没动（`APPLICATION_STALE` 7、`FEEDBACK_SUBMITTED` 1、`JOB_REPORT_BANNED` 2、`JOB_REPORT_MALICIOUS` 1、`JOB_SUBMIT_RECEIVED` 1）。

**4.3 DB 口径校验**（`t193_verify_queries.sql`，`START TRANSACTION … ROLLBACK`，零持久变更；完整输出 `_t193_verify_out.txt`）

| 断言 | 实测结果 |
|---|---|
| ① 旧 5 类型：加过滤条件前后逐用户未读数差异 | **0 行差异** |
| ② 全员公告展开行数 / `sys_user` 数 | **55 / 55** |
| ②b 重复发放新增行数（唯一索引幂等） | **0** |
| ③ 已发出时 user=54 未读数 / 分组 / 公告 Tab / 首页横幅 | **3 / ANNOUNCEMENT 1 + APPLICATION 1 + FEEDBACK 1 / 1 行 / 1 行（linkUrl=`/seeker/home`）** |
| ④ 撤回后：未读公告 / 横幅 / 保留的历史行 | **0 / 0 / 55** |
| ⑤ 有效期过期后：未读公告 / 横幅 | **0 / 0** |
| ⑥ 回执行写入（`link_url` 非空、唯一键不冲突） | **1 行，`link_url=/seeker/jobs?open=318`** |
| 收尾：库里残留的公告行 / 回执行 / 公告档案 | **0 / 0 / 0** |

**4.4 前端**：`Notifications.vue`、`Home.vue`、`NotificationSend.vue`、`AdminLayout.vue`、`Navbar.vue` 全部通过 `@vue/compiler-sfc` 的 parse + compileScript + compileTemplate；`api/notification.js`、`api/admin.js`、`router/index.js` 通过 `node --check`。未执行 `vite build`（不重打包）。

**4.5 服务现状（只读探测）**：8080 网关 `/api/notification/options` 匿名返回 `{"code":401,"message":"未授权，请先登录"}`；8082/8084 在监听但进程创建时间是 **08:28:56 / 08:29:01**，早于 10:46 的编译 ⇒ 跑的是旧 class；5173 无监听（curl 502）。

---

## 5. 未验证：逐条对应工单验收（诚实标注）

| 验收 | 卡在哪 | 需要什么 |
|---|---|---|
| ① 标注 → `JOB_REPORT_RECEIVED` DB 行 + 用户通知页截图 | job-service 未重启，`report()` 是旧 class | 重启 8082 + 启动 5173 |
| ② 待核实角标 +1、`ACCEPTED` DB 行 + 截图 | 同上 | 同上 |
| ③ 全员公告 → N 行（贴 count）、通知页/首页横幅截图、撤回后不显示 | match-service 未重启，新端点不存在于运行中实例 | 重启 8084 + 启动 5173 |
| ④ 未读红点数字与服务端 `unread-count` 一致（贴两边数字） | 需要登录态 token + 新接口 | 重启后带 token 实跑 |
| ⑤ 现有 5 种通知类型回归不破 | **已做 DB 层实测**（差异 0 行）；接口级回归需重启 | 重启后点一遍旧通知 |

> 第 4 节的所有数字都是真跑出来的；但它们是 **DB 层 / SQL 层实测**，**不能冒充**"接口链路已跑通"。上面的 ①–④ 我不会写成通过。

---

## 6. 重启后照这个跑（SQL + 页面路径）

1. DSH 重启 8082（job-service）、8084（match-service），启动 5173 dev server；告诉我一声，我来跑剩下的验收与截图。
2. **① 回执**：用测试账号在 `/seeker/jobs` 标注一个在线岗位 →
   ```sql
   SELECT id,user_id,type,title,biz_type,biz_id,link_url,is_read,created_at
     FROM notification ORDER BY id DESC LIMIT 3;
   ```
   期望同时出现 `JOB_REPORT_RECEIVED`（标注人）与 2 条 `JOB_REPORT_PENDING`（管理员 54/71）。
3. **② 角标 + 结果**：管理端侧栏「标注核实」角标应 +1（进 `/admin/reports` 前截图）；点「确认下架」→
   ```sql
   SELECT user_id,type,title,content,link_url FROM notification
    WHERE type IN ('JOB_REPORT_ACCEPTED','JOB_REPORT_REJECTED') ORDER BY id DESC LIMIT 3;
   ```
4. **③ 公告**：`/admin/notifications` 发一条全员公告（确认框会写 `55 人`）→
   ```sql
   SELECT (SELECT COUNT(*) FROM sys_user) AS users,
          (SELECT COUNT(*) FROM notification WHERE type='ADMIN_ANNOUNCEMENT' AND biz_id=<公告ID>) AS rows_sent;
   ```
   截图：用户通知页「公告」Tab + 首页横幅；点撤回后刷新两处应不再显示，
   `SELECT COUNT(*) FROM notification WHERE type='ADMIN_ANNOUNCEMENT' AND biz_id=<公告ID>` 仍是 55（行保留，只是被过滤）。
5. **④ 红点**：`GET /api/notification/unread-count` 的 `unreadCount` 与铃铛徽标、通知页顶部数字逐一对齐；`unreadByCategory` 里 `all` 取的就是 `unreadCount`。
6. **⑤ 回归**：旧 5 类型各触发/查看一次，或至少核对
   ```sql
   SELECT type, COUNT(*) FROM notification
    WHERE type IN ('APPLICATION_STALE','JOB_SUBMIT_RECEIVED','JOB_SUBMIT_APPROVED','JOB_SUBMIT_REJECTED','JOB_REPORT_MALICIOUS','JOB_REPORT_BANNED','FEEDBACK_SUBMITTED')
    GROUP BY type;
   ```
   与改前的分类计数一致（`APPLICATION_STALE` 7 等，见 4.2）。

---

## 7. 取舍与坑点（答辩要能讲）

1. **管理员待办是「每新增一条标注一行」，不是一条聚合消息**：标题里带当时的待核实总数 N，未读行数天然等于"上次查看后新增条数"，角标 +1 可直接验收；不需要额外的"上次查看时间"表。若强行做成一条聚合消息，就得反复覆盖已读状态，反而说不清"哪些是新的"。
2. **回执/结果通知不 catch，与 T107 恶意通知的 catch 口径不同**：那是"附加告知"，这是链路的必需环节。通知写失败就让整个标注/核实事务回滚，绝不能回到「标注写进去了、notification 没行」这个本工单要修的静默断链。管理员待办仍 catch + ERROR 日志（它不影响用户标注这件事本身）。
3. **撤回不删 `notification` 行**：只改 `announcement.status`，保留历史；三处读取用同一段 SQL 片段过滤，实测撤回/过期后未读数、列表、横幅同时归零。
4. **分类只有 4 个 Tab**：`FEEDBACK_SUBMITTED` 是发给管理员的，用户端本来收不到，只在「全部」里出现，不单独占 Tab；`JOB_SUBMIT_*` 归入「投递」。红点「全部」显示的就是服务端总未读数，Tab 分项不要求加总等于总数。
5. **定时只存不发**：`scheduled_at` 仅记录，没有任何调度器；发出必须管理员在列表点「立即发送」，同样是二次确认 + 写明实时人数。
6. **校验脚本踩到的坑**：`INSERT ... SELECT ... ON DUPLICATE KEY UPDATE id = id` 会因 SELECT 输出列与表列同名报 `1052 Column 'id' ... is ambiguous`，脚本里写成 `notification.id = notification.id`；生产 `insertAnnouncement` 是 `INSERT ... VALUES`，没有这个歧义。
7. **权限**：新增写操作全在 `/api/notification/admin/**`（admin-only），用户端读接口仍然 `/api/notification/**`，userId 一律从 token 取；公告接收名单由服务端按 `sys_user` 实表解析，前端传的 userIds 只是选择条件。

---

## 8. 旁支问题（不自行修，交 DSH 拍板）

| 现象 | 影响 | 建议 |
|---|---|---|
| 工作区有 T191 一批未提交改动（`JobController.java`、`JobServiceImpl.java`、`JobMapper.xml`、`JobList.vue` 及若干新增 json/js） | 与本单无关，但同一次提交时容易混进来 | 保持原状，等你决定提交/回退 |
| `frontEnd/dist` 未重建（本单不重打包） | 若答辩走 5173 dev server 无影响；若走 nginx 静态包，新页面不会出现 | 需要部署时再单独拍板 |
| 管理端通知中心是顶栏 popover，不是独立页面 | 管理员没有分类 Tab / 分页 | 工单未要求，先不做 |
| `Home.vue` 仍有既存的 `isDark` 未定义引用（`toggleTheme`） | 与本单无关，且当前没有调用点 | 不碰 |

---

## 9. 交付文件

- DDL：`afterEnd/sql/t193_notification_chain.sql`（幂等）、`t193_notification_chain_rollback.sql`
- 校验：`afterEnd/sql/t193_verify_queries.sql`（事务内回滚）、`_t193_verify_out.txt`、`_t193_ddl_out.txt`
- 本报告：`afterEnd/sql/t193_report.md`
- 备份：`.bak-t193/`（17 个原文件）
- 新增代码：`match-service` 7 个 Java 文件、`frontEnd/src/views/admin/NotificationSend.vue`
- 修改代码：`common` 1、`job-service` 2、`match-service` 8、`frontEnd` 6（详见第 3 节）
