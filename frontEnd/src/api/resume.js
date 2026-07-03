import request from './request'

export const uploadResume = (formData) =>
  request.post('/resume/upload', formData, {
    headers: { 'Content-Type': 'multipart/form-data' }
  })
export const parseResume = (id) => request.post(`/resume/${id}/parse`)
export const getResumeList = () => request.get('/resume/list')
export const getResumeDetail = (id) => request.get(`/resume/${id}`)
export const updateResume = (id, data) => request.put(`/resume/${id}`, data)
export const deleteResume = (id) => request.delete(`/resume/${id}`)
