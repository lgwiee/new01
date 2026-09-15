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

// T23/P1：重新采集（只出计划，不执行采集）
export const getRefreshCandidates = (reason, limit = 10) =>
  request.get('/job/refresh-candidates', { params: { reason, limit } })
export const buildRefreshPlan = (data) => request.post('/job/refresh', data)
export const syncJobStatus = (id) => request.post(`/job/${id}/status/sync`)
