import request from './request'

// ============================================================
// 问题反馈（T78 ②）
//
// 身份纪律与通知一致：**不传 userId** —— 服务端从 token 解析提交者。
// 落库不是"新表"，而是往 notification 写一行，收件人是 role=1 的管理员，
// 所以后端在 match-service（与站内通知同源），网关为此新增了 /api/feedback 路由。
// ============================================================

/**
 * 提交一条问题反馈。提交后管理员会在「站内通知」里看到它。
 *
 * 后端口径（前端要照它给提示，不要自己猜）：
 * - 正文必填且 **≤500 字**，超限返回 400 + "最多 500 个字，当前 N 个"（**不静默截断**）；
 * - 类型必须在白名单内（功能建议 / 使用问题 / 数据问题 / 其他）；
 * - 系统里没有可接收的管理员账号时返回 500 + 明确说明（不假装提交成功）。
 *
 * @param {{type: string, content: string}} data
 * @returns {Promise<{code:number, message:string, data:{notified:number, notice:string}}>}
 */
export const submitFeedback = (data) => request.post('/feedback', data)
