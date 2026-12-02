import request from './request'

export const getDashboardData = () => request.get('/admin/dashboard')
export const startSpider = (data) => request.post('/admin/spider/start', data)
export const stopSpider = (id) => request.post(`/admin/spider/${id}/stop`)
export const getTaskList = () => request.get('/admin/tasks')

// ── T147：采集错误码字典 + 今日额度 ──────────────────────────────────
/**
 * 采集错误码字典（码 → {title, explanation, suggestedAction, retryable}）。
 *
 * <p>一次拉全表，前端缓存（见 `utils/collectError.js`）。字典的唯一来源是后端
 * `common` 模块的 `CollectErrorCodes` —— **前端不自己编文案**，
 * 否则同一个码在两个页面会显示成两句话，用户会以为是两个不同的问题。
 */
export const getCollectErrorDict = () => request.get('/admin/collect-errors')

/**
 * 今日采集额度：`{listPagesUsed, listPagesLimit, listPagesRemaining,
 * detailPagesUsed, detailPagesLimit, detailPagesRemaining, enforcementEnabled}`。
 *
 * <p>两个计数器分开返回，是因为列表页与详情页的风控风险差一个量级。
 */
export const getCrawlBudget = () => request.get('/admin/crawl-budget')
// 岗位管理
/**
 * 管理端岗位列表。
 *
 * <p>⚠️ T208：这里**必须**单独放宽 timeout，不能沿用 `request.js` 的 10s 全局默认值。
 *
 * <p>实测（2026-11-13，本机，经网关 / nginx / 直连 8083 三路一致）：**不带任何筛选条件**时
 * 这个接口要 <b>10.2～10.6 秒</b>才返回。慢的是那条 `SELECT COUNT(*) FROM job`（无 WHERE
 * ⇒ 全聚簇索引扫描 26.5 MB），而本机 `innodb_buffer_pool_size` 只有 <b>8 MB</b>，装不下
 * ⇒ 每次都得回磁盘读。对照：带上 keyword / status / source / hasReport 任一个条件时走二级索引，
 * 26～275 ms 就回来 —— 所以"点一下筛选就正常"不是筛选修好了什么，只是不再扫全表。
 *
 * <p>后果（T208 的空表现象）：axios 在 10 秒整 abort，XHR `readyState=4 / status=0`，
 * 错误对象 `code=ECONNABORTED`、`message="timeout of 10000ms exceeded"`、
 * <b>`e.response` 是 undefined</b> —— 于是 `JobManage.vue` 的 catch 只能弹一句
 * 「加载岗位列表失败」，`tableData` 一次都没被赋值，表格保持 0 行。
 * 同一个 URL 手动 `fetch` 却是 200 + records=10，因为 fetch 没有 10 秒超时：
 * 这就是"接口明明是好的、页面却永远空表"的全部原因。
 *
 * <p>为什么只改这一个接口、不改 `request.js` 的全局默认值：其它接口 10 秒绰绰有余，
 * 全局放宽只会把真正的挂死从 10 秒拖成 30 秒黑屏，属于用一处慢查询绑架全站。
 * 后端那条 count 该修（加条件/加索引/调缓冲池），但那是另一单的事 —— 本单不动后端。
 */
export const getJobManageList = (params) =>
  request.get('/job/admin/list', { params, timeout: 30000 })
export const deleteJob = (id) => request.delete(`/job/${id}`)
export const updateJobStatus = (id, status) => request.put(`/job/${id}/status`, { status })
export const getJobTypeDistribution = () => request.get('/job/type-distribution')
export const getIndustryDistribution = () => request.get('/job/admin/industry-distribution')
export const getUserManageList = (params) => request.get('/admin/users', { params })
// 注意第二个参数必须是对象：直接传数字会让 axios 把 body 序列化成裸的 0/1，
// 后端 @RequestBody 收不到 status 字段，接口会报解析失败。
export const updateUserStatus = (id, status) => request.put(`/admin/users/${id}`, { status })

// 求职者管理
export const getSeekerList = () => request.get('/user/list')
export const getAllResumes = () => request.get('/resume/admin/list')
// ── T222 ③：`PUT /user/{id}/blacklist` 的封装**已删除**（不要再加回来）─────────────
// 那个端点在 user-service 里是"仅管理员"但没有挂 @AuditAction，
// 走它改用户状态不会留下 admin_audit_log —— 与「D 级操作必须留痕」直接冲突。
// 改用户状态统一走上面的 updateUserStatus（PUT /admin/users/{id}，带审计，
// 失败会如实返回 404/FAIL）。后端那个老端点仍保留（不破坏既有契约），
// 但前端不再有第二条路可走。
export const deleteUser = (id) => request.delete(`/user/${id}`)

// 岗位导入（爬取数据清洗入库）
export const ingestJobs = (data) => request.post('/job/ingest', data)

// 解析统计（简历）
export const getParseSummary = () => request.get('/resume/parse-summary')
export const getParseStats = (days = 7) => request.get('/resume/parse-stats', { params: { days } })

// 采集统计（岗位）
export const getCrawlSummary = () => request.get('/job/crawl-summary')
export const getCrawlStats = (days = 7) => request.get('/job/crawl-stats', { params: { days } })

// T96：数据质量卡片（岗位完整度：JD / 技能覆盖率 + 可信度分布 + 新鲜度）。
// 数据由 job-service 计算并缓存 60 秒，admin-service 只做转发。
export const getDataQuality = () => request.get('/admin/data-quality')

// 投递漏斗（T60 后端已交付 / T63 接上前端）
// 三个端点都在 /api/admin/** 下，继承 AdminOnlyAuthFilter，只有管理员拿得到数据。
export const getApplicationFunnel = () => request.get('/admin/application-funnel')

// days / granularity 都是可选 @RequestParam，不传就用后端默认（days=7, granularity=day）。
// 后端对越界入参的处理是"压到上下限 + 在 paramNote 里说明"，不会报错，所以这里原样透传。
export const getApplicationFunnelTrend = (params) =>
  request.get('/admin/application-funnel/trend', { params })

export const getApplicationWeeklyDigest = () => request.get('/admin/application-funnel/weekly-digest')

// ── 采集端运维（T89）：环境检查 / 启动采集端 ─────────────────────────
// start 在采集端冷启动时后端要轮询 /health 最多 60s，
// axios 全局默认 10s 超时会把这个请求掐死 —— 这里单独放大到 90s。
export const checkCollectorHealth = () => request.get('/admin/collector/health')
export const startCollector = () => request.post('/admin/collector/start', {}, { timeout: 90000 })

// ── T107：标注核实队列 ───────────────────────────────────────────────
// 与岗位管理（getJobManageList）同一套直连方式：数据在 job-service，
// 接口挂在 /job/admin/offline-report/** 下，由 job-service 的 SecurityConfig
// 收成 admin-only（与 PUT /job/{id}/status 同权限等级）。
//
// 四个操作分开而不是一个"review?action="：
// action 做成字符串参数，前端某处拼错（'confirm' 拼成 'confirmed'）后端只能回 400，
// 而四个独立端点走的是四个方法名 —— 拼错就是编译期/网络层的错，不会静默做错事。

/** 队列（分页）。默认排序由后端 SQL 决定：被标注次数 desc、最早标注时间 asc。 */
export const getOfflineReportList = (params) =>
  request.get('/job/admin/offline-report/list', { params })

/** 顶部统计：待核实 / 今日新增 / 今日恶意。 */
export const getOfflineReportStats = () => request.get('/job/admin/offline-report/stats')
/**
 * 确认下架。后端复用 T102 的 updateStatus（offline_reason=user_report），
 * 并把同岗位其它待核实记录一并置为「重复忽略」。
 */
export const confirmOfflineReport = (id, note) =>
  request.post(`/job/admin/offline-report/${id}/confirm-offline`, { note })

/** 驳回（不下架）。malicious=true 会进入恶意计数，可能触发通知与封禁。 */
export const rejectOfflineReport = (id, { malicious = false, note = '' } = {}) =>
  request.post(`/job/admin/offline-report/${id}/reject`, { malicious, note })

/** 忽略重复：不改岗位状态，只把这条记录标成不用再处理。 */
export const ignoreOfflineReport = (id, note) =>
  request.post(`/job/admin/offline-report/${id}/ignore`, { note })

/**
 * 解除某个用户的标注封禁（清掉 banned_until）。
 * 工单明确：申诉不做，但管理员要能手工清 —— 这条就是那个按钮。
 */
export const unbanReportUser = (userId) =>
  request.post('/job/admin/offline-report/unban', null, { params: { userId } })

// ── T113：存量 JD 回填（异步受理 + 轮询）───────────────────────────────
// 与「新建采集任务」的区别：那个是采新岗位，这个是给**已有**岗位补正文。
//
// 为什么接口改成了两步：T112 那版是同步的，5 条实测 344 秒，而 axios 全局超时
// 只有 10 秒 —— 请求在第 10 秒就断了，服务端还在老实跑，页面只会显示"失败"。
//
// 提交返回 HTTP 202（已受理）+ {taskId, total}，状态码不是 200 但 axios 仍走成功分支
// （2xx 都算成功），所以这里不做特殊处理，只看 body.code。

/** 提交回填任务。data: {jobIds} 或 {source, limit, onlyMissing}；async 默认 true。 */
export const submitJdBackfill = (data) => request.post('/admin/jobs/backfill-jd', data)

/**
 * 查任务进度。返回 {taskId,status,total,done,updated,skipped,notFound,failed,items[]}。
 *
 * 任务不存在/已过期时后端回 HTTP 200 + body.code=404（本项目主口径），
 * 所以调用方要判 code，不能只看 HTTP 状态。
 */
export const getJdBackfillTask = (taskId) => request.get(`/admin/jobs/backfill-jd/${taskId}`)

// ── T128：发布管理（上传安装包 → 校验 → 重写 version.json）─────────────
// 三个端点都在 /api/admin/release/** 下，继承 AdminOnlyAuthFilter（无 token → 401、role≠1 → 403）。

/** 当前清单（version.json）+ dist 里的包列表 + 告警。只读。 */
export const getReleaseOverview = () => request.get('/admin/release')

/**
 * 上传一个发布包。
 *
 * <p>两个参数是 axios 层面**必须**单独给的，不能沿用全局默认：
 * <ul>
 *   <li>`timeout: 600000` —— 全局只有 10 秒。Runtime 包 255MB（上限 400MB），
 *       按 20MB/s 也要 13 秒，慢盘/杀毒软件扫一遍就更久。用默认值只会"上传必失败"，
 *       而服务端其实还在老实收包。</li>
 *   <li>`onUploadProgress` —— 进度条的数据来源。不传就只能显示一个转圈。</li>
 * </ul>
 * Content-Type 里不手写 boundary：浏览器会用 FormData 自动补，手写反而会丢 boundary。
 */
export const uploadReleasePackage = (formData, onUploadProgress) =>
  request.post('/admin/release/upload', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 600000,
    onUploadProgress
  })

/**
 * 重建 version.json（等价于 刷新发布清单.ps1 -Apply）。
 *
 * 后端要现算两个包的 sha256（Runtime 255MB）+ 备份 + 重写，几秒钟量级，
 * 120s 是给"磁盘正忙"留的余量。
 */
export const rebuildReleaseManifest = (notes) =>
  request.post('/admin/release/manifest', { notes }, { timeout: 120000 })

/**
 * T243：全量覆盖下载页「附加下载」（`/downloads/latest.json` 里的 `extras`）。
 *
 * <p>为什么传整表而不是逐条增删：这份列表是有序的（页面按数组顺序渲染），
 * 逐条接口在两个人同时编辑时会互相踩（各删一条，结果删了两条不同的）。
 * 页面本来也是"改完所有条再点一次保存"，整表覆盖没有中间态。
 *
 * <p>发 `{ extras }` 而不是裸数组：留出以后加开关（比如"同时刷新页面缓存"）的位置。
 * 后端两种形态都收。
 *
 * <p>校验失败是真 HTTP 400 + body.code=400，和 upload/manifest 一个口径。
 * 也就是说：响应拦截器对"HTTP≥400 但带数字 code"的响应会 resolve，
 * 调用方读 `res.message` 就能拿到那句具体原因（第几条、哪个字段）。
 */
export const saveReleaseExtras = (extras) =>
  request.post('/admin/release/extras', { extras }, { timeout: 30000 })

// ── T218：审计日志查询（对应 T217 的 GET /api/admin/audit-logs）─────────
/**
 * 查询危险操作留痕。
 *
 * <p>契约见 T217 工单第四节：`GET /admin/audit-logs?action=&operatorId=&from=&to=&page=1&size=20`，
 * 返回 `{records:[{id,operatorName,action,level,targetType,targetId,result,createdAt}],total,page,size}`。
 * 沿用 AdminOnlyAuthFilter：role=1 才 200，普通用户 403。
 *
 * <p>两个刻意的"不"：
 * <ul>
 *   <li>params 字段 T217 明确不返回（只存不读），前端也不请求它；</li>
 *   <li>契约里没有 error_msg。失败详情是页面展开行的兼容项，后端补上
 *       `errorMsg` 或 `error_msg` 任一命名就会显示，不补也不影响主流程。</li>
 * </ul>
 * 空值由调用方（AuditLogs.vue）剔除，不把 '' 当有效筛选条件传给后端。
 */
export const getAuditLogs = (params) => request.get('/admin/audit-logs', { params })
