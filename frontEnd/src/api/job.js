import request from './request'

export const getJobList = (params) => request.get('/job/list', { params })
export const getJobDetail = (id) => request.get(`/job/detail/${id}`)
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
