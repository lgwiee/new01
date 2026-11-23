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

// ============================================================
// T211：简历诊断 + 招呼语草稿
// ============================================================

/**
 * 简历诊断（JD 覆盖率）。
 *
 * 后端返回 `{coverage, hitSkills[], missingSkills[], reason, advice[], disclaimer}`：
 *  - `reason === 'no_job_skill'` 表示岗位没有技能标签，覆盖率**算不出来**（此时 coverage 为 null），
 *    不是"你 0 分"，页面必须分开显示这两件事；
 *  - `advice` 为空数组表示本次没有建议（v1 不调模型），页面不渲染建议区。
 */
export const diagnoseResume = (resumeId, jobId) =>
  request.get('/match/diagnose', { params: { resumeId, jobId } })

/**
 * 打招呼语草稿（**只生成，不发送**）。
 *
 * 后端承诺永不失败：模型不可用 / 输出被拦截 / 技能完全不重合 → `fallback: true` + `note`，
 * 文案照样返回。所以调用方只需要区分 fallback，不需要 try/catch 出错误态。
 * 本函数不会、也不应该触发任何招聘平台的发送动作。
 */
export const draftGreeting = (resumeId, jobId) =>
  request.post('/match/greeting-draft', { resumeId, jobId })
