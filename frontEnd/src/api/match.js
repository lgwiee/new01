import request from './request'

export const matchResume = (resumeId, jobId) => request.post('/match', { resumeId, jobId })
export const getMatchResult = (id) => request.get(`/match/${id}`)
export const getMatchHistory = () => request.get('/match/history')
