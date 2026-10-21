import request from './request'

/**
 * 智能推荐：对指定简历与所有在招岗位批量匹配。
 * T90：perSourceLimit=20 —— 每个来源平台各返回自己的分数头部 20 条（不足 20 有多少给多少），
 * 智能匹配页的平台 tab 才不会出现「智联 0」；「全部」视图由前端在合并结果上取前 20。
 * （后端默认 0 = 全局前 20 的旧行为，评测口径不受影响。）
 */
export const getRecommend = (userId, resumeId) =>
  request.post('/match/recommend', { userId, resumeId, perSourceLimit: 20 })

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

/**
 * AI 增强解读（T16/P2）：匹配理由 / 面试准备建议 / 简历改进建议。
 *
 * 后端约定"永不失败"：AI 不可用时返回 aiAvailable:false + 原因，
 * 规则匹配结论照常返回，所以调用方只需判断 aiAvailable，不必处理异常分支。
 */
export const explainMatch = (resumeId, jobId) =>
  request.post('/match/explain', { resumeId, jobId })
