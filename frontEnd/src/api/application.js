import request from './request'
import { postWithRequestId } from './idempotency'

// ============================================================
// 投递流水线（T16/P3）
//
// 身份走 Authorization 头（request.js 里统一注入），所以这里
// **没有一个接口需要传 userId** —— 后端从 token 解析当前登录用户。
// ============================================================

/** 我的投递列表；status 可选（英文码或中文标签都认） */
export const getApplications = (status) =>
  request.get('/application', { params: status ? { status } : {} })

/**
 * 把岗位加进投递流水线（同岗位已存在会被后端拒绝）。
 *
 * T215：带 requestId 发出。同一岗位的重试复用同一个 ID，成功后清空；
 * 不带/老调用方感知不到 —— 后端对 requestId 也是可选的。
 */
export const createApplication = (payload) =>
  postWithRequestId(
    `application:${payload && payload.jobId != null ? payload.jobId : 'unknown'}`,
    payload,
    (body) => request.post('/application', body)
  )

/** 用同一岗位打开已有记录，首次加入时从「待投递」开始。 */
export const trackApplication = (payload) => request.post('/application/track', payload)

/**
 * 状态切换。
 *
 * 后端会做状态机校验：非法迁移（如"已拒绝 → 面试中"）返回 code=400，
 * 且 message 写明原因，调用方把 message 直接显示出来即可。
 */
export const changeApplicationStatus = (applicationId, status, note) =>
  request.put(`/application/${applicationId}/status`, { status, note })

/** 删除一条投递 */
export const deleteApplication = (applicationId) =>
  request.delete(`/application/${applicationId}`)

/** 流水线健康检查：同岗位重复 / 状态非法值 / 超 14 天无更新 */
export const getApplicationHealth = () =>
  request.get('/application/health')

/**
 * 状态与来源字典。
 *
 * 状态机的定义在后端 ApplicationStatus 常量类里只有一处，前端拿这份数据
 * 渲染按钮与筛选项，就不会出现"前端以为还能改、后端拒绝"的两边不一致。
 */
export const getApplicationOptions = () =>
  request.get('/application/options')

// ============================================================
// 经历素材库（STAR）
// ============================================================

/** 我的素材列表；questionType 可选 */
export const getStories = (questionType) =>
  request.get('/story', { params: questionType ? { questionType } : {} })

/** 单条素材 */
export const getStory = (storyId) => request.get(`/story/${storyId}`)

/**
 * 确认入库一条素材。
 *
 * 注意 payload 必须带 `confirmed: true` —— 后端用它把"用户确认"这一步
 * 变成代码里的一道闸门，不带就直接拒绝入库。
 */
export const createStory = (payload) =>
  request.post('/story', { ...payload, confirmed: true })

/** 修改素材（同样带 confirmed） */
export const updateStory = (storyId, payload) =>
  request.put(`/story/${storyId}`, { ...payload, confirmed: true })

/** 删除素材 */
export const deleteStory = (storyId) => request.delete(`/story/${storyId}`)

/**
 * 生成 STAR 草稿（**不会入库**）。
 *
 * 后端约定永不失败：AI 不可用时返回 aiAvailable:false + reason，
 * 调用方只需判断 aiAvailable，手写通道永远可用。
 */
export const draftStories = (payload = {}) =>
  request.post('/story/draft', payload)

/** 问题类型字典 */
export const getStoryOptions = () => request.get('/story/options')
