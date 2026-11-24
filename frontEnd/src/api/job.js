import request from './request'
import { postWithRequestId } from './idempotency'

/**
 * 岗位列表。T143 起支持 `signal`（AbortSignal）。
 *
 * <p><b>为什么需要它</b>：连点筛选时会有多个请求同时在飞，旧请求的响应可能比新请求更晚到达，
 * 把新结果盖掉（实测：标签写着「在校/应届」，分页却显示全量 160 页）。
 * 调用方拿到更晚的请求后 abort 掉前一个，既省一次响应，也不再依赖"到达顺序"。
 *
 * <p>除多了一个可选的 `signal` 之外什么都没变：不传它时行为与改造前完全一致，
 * 其它调用方（fetchGlobalTotal 等）一行都不用改。
 *
 * @param {object} params 查询参数
 * @param {AbortSignal} [signal] 可选；axios ≥0.22 原生支持
 */
export const getJobList = (params, signal) => request.get('/job/list', { params, signal })
export const getJobDetail = (id, signal) => request.get(`/job/detail/${id}`, { signal })
export const getFilterOptions = () => request.get('/job/filter-options')

/**
 * T78 ④：用户投稿岗位（登录即可，**不是** admin-only）。
 *
 * 为什么不复用 ingestJobs（admin.js 里那个 /job/ingest）：
 * 那条是采集端批量入库 + 直接上线，前端用的是**管理端** token；
 * 投稿是"任何登录用户提交一条待审岗位"，后端落 source=user_submit、status=0。
 *
 * 后端可能的返回：
 * - 200 + {jobId, status:0, source, notice}  受理成功（**受理≠上线**，要等审核）；
 * - 400 + "岗位名称不能为空 / 最多 N 个字 / 链接必须以 http(s):// 开头"；
 * - 429 + "投稿过于频繁：每 10 分钟最多 3 条…"（后端最小频控）；
 * - 401 未登录（网关前的过滤器就会挡）。
 *
 * @param {{title:string, companyName:string, city:string, salaryRange?:string,
 *          description:string, sourceUrl:string}} data
 */
export const submitJob = (data) => request.post('/job/submit', data)

// T19：招聘方身份与岗位可信度
export const getEmployerStats = () => request.get('/job/employer-stats')
export const getJobCredibility = (id) => request.get(`/job/${id}/credibility`)
export const getCredibilityStats = () => request.get('/job/credibility-stats')

/**
 * T96：一批岗位的可信度，一次拿全（后端上限 50 条）。
 *
 * 改之前「智能匹配」页要为 20 条推荐并发 20 个 /job/{id}/credibility ——
 * 每个请求都各自跑一遍可信度评估。这里改成一次批量请求，
 * 返回 { jobId: 报告 }；不存在的 id 对应 null（后端不会为缺失的一条让整批失败）。
 * 单条接口保留：岗位详情页还在用它，而且它每次实时计算。
 */
export const getJobCredibilityBatch = (ids) => request.post('/job/credibility/batch', { jobIds: ids })

// T23/P0：数据新鲜度
export const getFreshnessStats = () => request.get('/job/freshness-stats')

// ==================== T29：工商主体核验（混合方案） ====================
// 三件事的成本完全不同，所以是三个接口而不是三个参数：
//   ① 去官方公示系统 —— 纯前端开新窗口，零额度，不经过后端；
//   ② 用天眼AI核验   —— 可能消耗账号额度（有缓存则 0 次）；
//   ③ 额度说明       —— 只读、无副作用。
//
// 为什么核验用 POST 而不是 GET：它有副作用（调外部工具 + 扣额度 + 写缓存）。
// 用 GET 的话，浏览器预取、刷新页面都会变成扣额度的动作。

/**
 * 核验单个岗位所属公司的工商主体。**会消耗天眼AI 额度。**
 *
 * <p>force=false（默认）时命中缓存直接返回，0 次调用 —— 所以"看看之前查过什么"
 * 这种场景不该用 force。
 */
export const verifyJobCompany = (jobId, force = false) =>
  request.post(`/job/${jobId}/verify-company`, null, { params: { force } })

/**
 * 批量核验（≤10 家，超限后端返回 400）。
 *
 * <p>刻意没有"核验全部"入口，这里也不暴露 force：批量 + 强制重查是最容易
 * 一次性烧光额度的组合，不能让它成为一次点击的副产品。
 */
export const verifyCompanies = (names) => request.post('/job/verify-companies', { names })

/** 额度说明（单次上限 / 单家调用次数 / 官方公示系统地址与检查项）。 */
export const getVerifyQuotaNote = () => request.get('/job/verify-quota-note')

// T23/P1：重新采集（只出计划，不执行采集）
export const getRefreshCandidates = (reason, limit = 10) =>
  request.get('/job/refresh-candidates', { params: { reason, limit } })
export const buildRefreshPlan = (data) => request.post('/job/refresh', data)
export const syncJobStatus = (id) => request.post(`/job/${id}/status/sync`)

// ==================== T76 ③：链接危险调查（零 key / 零额度 / 可离线） ====================
// 与 T29 工商核验的成本模型完全不同，所以别把两者混着理解：
//   ① 它**不消耗任何额度**——数据源是两份公开批量 feed（URLhaus + StevenBlack hosts），
//      一次下载、本地比对，不是按次计费的查询 API；
//   ② 它**不出网**——检查动作全程在服务端本地内存里做，
//      用户粘贴的 URL 不会被发送给任何第三方（这条是本功能的硬要求）。
//
// 所以用 GET：纯读取、无副作用、幂等、可缓存。演示时能直接用浏览器打开验证。
//
// 三个字段要一起看才不会被误导（后端每次都返回，前端不许自己猜）：
//   riskLevel              safe / suspicious / malicious / unknown
//   blocklistAvailable     本次到底比对了没有（false ⇒ 未命中不能读成"安全"）
//   dataStale + blocklistVersion   数据有多新（过期 ≠ 不可用，但必须显式提示）

/** 检查一条链接（任意 URL）。 */
export const checkLink = (url) => request.get('/job/link-check', { params: { url } })

/** 黑名单数据状况：版本、条数、是否过期、上次刷新结果。 */
export const getLinkCheckStatus = () => request.get('/job/link-check/status')

/**
 * 手动刷新黑名单（**仅管理员**）。会让服务端出网下载两份公开 feed 并覆盖本地缓存。
 * 单次不花钱，但没理由让求职者触发，所以后端按管理员收口（见 SecurityConfig）。
 */
export const refreshLinkBlocklist = () => request.post('/job/link-check/refresh')

// ==================== T107：岗位下架标注（用户端） ====================
// 这条链路**不直接改岗位状态**：用户标注只进管理端核实队列，
// 管理员点「确认下架」才走 T102 的 PUT /job/{id}/status。
//
// 三个状态是分开的接口，不要合并：
//   ① 查状态（GET）—— 一进详情页就要知道"能不能点、点了会怎样"，纯读取；
//   ② 提交标注（POST）—— 会写库、消耗当天限额；
//   ③ （管理端那套在 api/admin.js 里，与求职端权限不同）

/**
 * 提交「这个岗位已下架」的标注。
 *
 * 后端可能的返回（都是 HTTP 200，看 body.code —— 与项目主口径一致）：
 * - 200 + {reportId, remainingToday, duplicate, status, message} 受理成功；
 * - 200 + code=200 且 duplicate=true：之前标过，返回的是既有记录（幂等，不重复计数）；
 * - 429 + "REPORT_LIMIT_EXCEEDED: 今日标注已达上限（10 条），明天再来"；
 * - 403 + "REPORT_BANNED: …"（连续恶意被限制，含永久）；
 * - 400 + "REPORT_REJECTED: 该岗位已下架，无需标注"。
 *
 * @param {number|string} jobId
 * @param {string} [reason] 原因码：page_unreachable / filled / cancelled / other（或自由文本）
 */
export const reportJobOffline = (jobId, reason) =>
  postWithRequestId(
    `offline-report:${jobId}`,
    { reason },
    (body) => request.post(`/job/${jobId}/offline-report`, body)
  )

/**
 * 查"我对这个岗位的标注状态"：已标注？今天还剩几次？是否被封禁？
 *
 * 为什么不让前端自己记：剩余次数与封禁状态都在服务端（换设备、清缓存、
 * 管理员手工解除封禁之后，前端本地存的值会立刻变成谎话）。
 */
export const getMyOfflineReport = (jobId) => request.get(`/job/${jobId}/offline-report`)
