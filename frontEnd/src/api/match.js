import request from './request'

/**
 * 智能推荐：对指定简历与所有在招岗位批量匹配
 */
export const getRecommend = (userId, resumeId) =>
  request.post('/match/recommend', { userId, resumeId })

/** 单次匹配计算（不保存） */
export const calculateMatch = (resumeId, jobId) =>
  request.post('/match/calculate', { resumeId, jobId })

/** 推荐详情：指定简历+岗位的单项匹配分析 */
export const getRecommendDetail = (resumeId, jobId) =>
  request.get(`/match/recommend/${resumeId}/${jobId}`)

/** 保存匹配记录 */
export const saveMatch = (userId, resumeId, jobId) =>
  request.post('/match/save', { userId, resumeId, jobId })

/** 获取用户匹配历史 */
export const getMatchHistory = (userId) =>
  request.get(`/match/user/${userId}`)

/** 匹配详情 */
export const getMatchDetail = (matchId) =>
  request.get(`/match/${matchId}`)

/** 切换收藏 */
export const toggleFavorite = (matchId) =>
  request.put(`/match/favorite/${matchId}`)

/** 切换忽略 */
export const toggleIgnore = (matchId) =>
  request.put(`/match/ignore/${matchId}`)
