import request from './request'

// ============================================================
// 站内通知（T67 §C）
//
// 身份纪律：**没有一个接口需要传 userId** —— 后端一律从 token 解析当前登录用户。
// 这是刻意的：通知是"给谁看的"，只能由"你是谁"决定；一旦允许前端传 userId，
// 就等于允许 A 读 B 的通知（谁投了哪家公司、卡了多久）。
// ============================================================

/**
 * 我的通知列表（分页，新的在前）。
 *
 * 响应里同时带 `unreadCount`（全部未读数）—— 铃铛徽标与列表页共用同一个数，
 * 不会出现"徽标 3、页面说 2"这种自相矛盾的画面。
 *
 * 附带说明：这个接口进入时后端会先做一次**幂等**的提醒生成（惰性兜底），
 * 所以不必等定时任务就能看到提醒；重复调用不会产生重复数据。
 *
 * @param {{page?:number, size?:number}} params
 */
export const getNotifications = (params = {}) => request.get('/notification', { params })

/** 未读数（铃铛徽标专用，只要一个整数，不拉整页列表）。 */
export const getUnreadCount = () => request.get('/notification/unread-count')

/**
 * 标记单条已读。
 *
 * 后端口径：不存在 / 不属于当前用户 → 同一个 404（不泄露存在性）；
 * 已经读过再点 → 成功（幂等）。
 */
export const markNotificationRead = (id) => request.put(`/notification/${id}/read`)

/** 全部标记已读；data 里回 `markedCount`（本次消化了几条）与 `unreadCount`（操作后的未读数）。 */
export const markAllNotificationsRead = () => request.put('/notification/read-all')

/** 通知类型字典 + 超期阈值（页面上要显示"超过 N 天没更新"，N 从后端取，不写死）。 */
export const getNotificationOptions = () => request.get('/notification/options')
