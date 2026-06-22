import request from './request'

export const uploadResume = (data) => request.post('/resume/upload', data)
export const parseResume = (id) => request.post(`/resume/${id}/parse`)
export const getResumeList = () => request.get('/resume/list')
export const getResumeDetail = (id) => request.get(`/resume/${id}`)
export const updateResume = (id, data) => request.put(`/resume/${id}`, data)
