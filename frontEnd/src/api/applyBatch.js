import request from './request'

const root = '/apply/batches'
const searchPath = id => `${root}/searches/${encodeURIComponent(id)}`

export const startApplyBatch = criteria => request.post(`${root}/searches`, criteria)

export const searchApplyBatchPlatform = (id, platform) =>
  request.post(`${searchPath(id)}/platforms/${encodeURIComponent(platform)}`, undefined, { timeout: 100000 })

export const confirmApplyBatch = (id, selections) =>
  request.post(`${searchPath(id)}/confirm`, { selections })

export const getApplyBatch = id => request.get(`${root}/${encodeURIComponent(id)}`)
