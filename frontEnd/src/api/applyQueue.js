import request from './request'

/**
 * 慢接口专用超时（95s）：后端 CollectorApplyClient 的读超时是 90s。
 * 全局 request.js 只有 10s，直接复用会把"后端仍在处理"误报成前端超时 ——
 * 尤其是 send：后端可能已经真的发出去了，页面却显示失败，用户一重试就撞 24h 去重。
 * 只有 search / draft / send 三个会碰采集端或 AI 的接口带它，列表类仍走全局 10s。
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

/** 列表：按 score DESC；status / batchId 可选 */
export const getApplyQueue = (params = {}) =>
  request.get('/apply/queue', { params })

/** 顶部统计卡 */
export const getApplyQueueStats = () =>
  request.get('/apply/queue/stats')

/** 通过 / 跳过：只改状态，不发消息 */
export const updateApplyQueueStatus = (id, status) =>
  request.patch(`/apply/queue/${id}`, { status })

/** 生成 / 重生成招呼语（命中系统内岗位时复用 T211） */
export const draftApplyGreeting = (id) =>
  request.post(`/apply/queue/${id}/draft`, undefined, { timeout: SLOW_TIMEOUT })

/** 用户在行内改写招呼语（≤120 字） */
export const updateApplyGreeting = (id, greeting) =>
  request.patch(`/apply/queue/${id}/greeting`, { greeting })

/**
 * 真实发送一条 —— confirm:true 是后端闸门，缺了会被拒。
 * 只允许在确认弹窗里点「确认发送这一条」之后调用。
 */
export const sendApplyQueue = (id) =>
  request.post(`/apply/queue/${id}/send`, { confirm: true }, { timeout: SLOW_TIMEOUT })
