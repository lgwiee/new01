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
