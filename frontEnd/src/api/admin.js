import request from './request'

export const getDashboardData = () => request.get('/admin/dashboard')
export const startSpider = (data) => request.post('/admin/spider/start', data)
export const stopSpider = (id) => request.post(`/admin/spider/${id}/stop`)
export const getTaskList = () => request.get('/admin/tasks')
// 岗位管理
export const getJobManageList = (params) => request.get('/job/admin/list', { params })
export const deleteJob = (id) => request.delete(`/job/${id}`)
export const updateJobStatus = (id, status) => request.put(`/job/${id}/status`, { status })
export const getJobTypeDistribution = () => request.get('/job/type-distribution')
export const getUserManageList = (params) => request.get('/admin/users', { params })
// 注意第二个参数必须是对象：直接传数字会让 axios 把 body 序列化成裸的 0/1，
// 后端 @RequestBody 收不到 status 字段，接口会报解析失败。
export const updateUserStatus = (id, status) => request.put(`/admin/users/${id}`, { status })

// 求职者管理
export const getSeekerList = () => request.get('/user/list')
export const getAllResumes = () => request.get('/resume/admin/list')
export const blacklistUser = (id, status) => request.put(`/user/${id}/blacklist`, { status })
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
