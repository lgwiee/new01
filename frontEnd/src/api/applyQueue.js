import request from './request'

/**
 * 慢接口专用超时（95s）：后端 CollectorApplyClient 的读超时是 90s。
 * 全局 request.js 只有 10s，直接复用会把"后端仍在处理"误报成前端超时 ——
 * 尤其是 send：后端可能已经真的发出去了，页面却显示失败，用户一重试就撞 24h 去重。
 * 只有 search / draft / send / inbound sync 四个会碰采集端或 AI 的接口带它，列表类仍走全局 10s。
 */
const SLOW_TIMEOUT = 95000

// ============================================================
// T221 透明投递队列「AI 找岗」
//
// 契约：E:\ds\交付\T221-透明投递队列-设计.md §2
// 身份走 Authorization 头（request.js 统一注入），没有接口需要传 userId。
//
// 发送只有一条路：sendApplyQueue(id) 固定带 confirm:true。
// 调用它之前，页面必须先弹窗展示完整文案并让用户点「确认发送这一条」。
// ============================================================

/** 触发一轮检索：{keyword, city, limit} → {batchId, found, newCount, items} */
export const searchApplyQueue = (payload) =>
  request.post('/apply/queue/search', payload, { timeout: SLOW_TIMEOUT })

/** 列表：已评分在前、未评分沉底，其后 score DESC；status / batchId / source 可选（source: SEARCH | INBOUND） */
export const getApplyQueue = (params = {}) =>
  request.get('/apply/queue', { params })

export const getApplyQueueItem = (id) => request.get(`/apply/queue/${id}`)

/**
 * T230：拉一次「谁来找我」（主动找上门的会话）并落进队列。
 *
 * 后端会调采集端逐个打开会话（每条约 1~2 秒），所以同样走慢超时。
 * 这个接口**只读会话、只写队列表**，不会发送任何消息；回复仍然只有 sendApplyQueue 一条路。
 * 返回 {found, created, updated, unchanged, skipped, at, items}。
 *
 * @param {number} [limit] 最多看几条会话（1~20，后端默认 10）
 */
export const syncApplyInbound = (limit) =>
  request.post('/apply/inbound/sync', undefined, { timeout: SLOW_TIMEOUT, params: limit ? { limit } : undefined })

export const addJobToApplyQueue = (jobId, resumeId) =>
  request.post(`/apply/queue/jobs/${jobId}`, undefined, { params: { resumeId } })

export const trackApplyQueueJob = (id, matchId) =>
  request.post(`/apply/queue/${id}/track`, undefined, { params: { matchId } })

/** 顶部统计卡 */
export const getApplyQueueStats = () =>
  request.get('/apply/queue/stats')

/** 通过 / 跳过：只改状态，不发消息 */
export const updateApplyQueueStatus = (id, status) =>
  request.patch(`/apply/queue/${id}`, { status })

/** 生成 / 重生成招呼语（命中系统内岗位时复用 T211） */
export const draftApplyGreeting = (id, resumeId) =>
  request.post(`/apply/queue/${id}/draft`, undefined, { timeout: SLOW_TIMEOUT, params: { resumeId } })

/** 用户在行内改写招呼语（≤120 字） */
export const updateApplyGreeting = (id, greeting) =>
  request.patch(`/apply/queue/${id}/greeting`, { greeting })

/**
 * 真实发送一条（T222 ②：三重绑定）。
 *
 * - {@code confirm:true}：用户点过确认，缺了后端直接拒；
 * - {@code greeting}：**弹窗里展示给用户的那份全文**（快照）；
 * - {@code greetingHash}：SHA-256(greeting) hex 小写。
 *
 * 后端拿 greeting 与库内当前文案**逐字比对**：不一致回 409「文案已更新，请重新确认」
 * 且**一条都不发**。所以这里绝不能改成"发之前再读一次库" —— 那等于把用户没看过的那份发出去。
 *
 * @param {number|string} id 队列记录 id
 * @param {string} greeting 弹窗快照文案
 * @param {string} greetingHash 快照文案的 SHA-256（hex 小写）
 */
export const sendApplyQueue = (id, greeting, greetingHash) =>
  request.post(
    `/apply/queue/${id}/send`,
    { confirm: true, greeting, greetingHash },
    { timeout: SLOW_TIMEOUT }
  )
