import request from './request'

export const getDashboardData = () => request.get('/admin/dashboard')
export const startSpider = (data) => request.post('/admin/spider/start', data)
export const stopSpider = (id) => request.post(`/admin/spider/${id}/stop`)
export const getTaskList = () => request.get('/admin/tasks')
export const getJobManageList = (params) => request.get('/admin/jobs', { params })
export const deleteJob = (id) => request.delete(`/admin/jobs/${id}`)
export const getUserManageList = (params) => request.get('/admin/users', { params })
export const updateUserStatus = (id, status) => request.put(`/admin/users/${id}`, { status })
