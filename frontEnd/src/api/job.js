import request from './request'

export const getJobList = (params) => request.get('/job/list', { params })
export const getJobDetail = (id) => request.get(`/job/${id}`)
