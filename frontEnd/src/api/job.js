import request from './request'

export const getJobList = (params) => request.get('/job/list', { params })
export const getJobDetail = (id) => request.get(`/job/detail/${id}`)
export const getFilterOptions = () => request.get('/job/filter-options')

// T19：招聘方身份与岗位可信度
export const getEmployerStats = () => request.get('/job/employer-stats')
export const getJobCredibility = (id) => request.get(`/job/${id}/credibility`)
export const getCredibilityStats = () => request.get('/job/credibility-stats')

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
