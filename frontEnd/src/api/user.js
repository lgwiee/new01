import request from './request'

export const login = (data) => request.post('/user/login', data)
export const register = (data) => request.post('/user/register', data)
export const getUserInfo = () => request.get('/user/info')
export const giteeCallback = (code) => request.post('/user/oauth/gitee', { code })
export const sendResetLink = (data) => request.post('/user/reset/send', data)
export const verifyResetToken = (token) => request.get('/user/reset/verify', { params: { token } })
export const resetPasswordByToken = (data) => request.post('/user/reset/confirm', data)
// ── T174：验证码通道（与上面三条链接通道并存，不要互相替换）──────────────────────
// 三步走：发码 → 换票 → 用票改密码。票只在这三条调用之间流转，不落 localStorage。
export const sendResetCode = (data) => request.post('/user/reset/code', data)
export const verifyResetCode = (data) => request.post('/user/reset/verify-code', data)
export const resetPasswordByTicket = (data) => request.post('/user/reset/confirm-by-code', data)
export const checkOauthStatus = () => request.get('/user/oauth-status')
export const updateEmail = (email) => request.put('/user/email', { email })
export const updateUsername = (username) => request.put('/user/username', { username })
export const verifyPassword = (password) => request.post('/user/verify-password', { password })
export const changePassword = (data) => request.post('/user/changepwd', data)

// ==================== AI 设置（T16 / P2） ====================
// 每用户自带 DeepSeek API Key + 一次免费额度。
// 注意：后端只回脱敏后的 Key（形如 xxx****abcd），所以输入框永远不回填明文。

/** 读取当前用户的 AI 配置 */
export const getAiConfig = () => request.get('/user/ai-config')

/**
 * 保存 AI 配置。
 * apiKey 语义（后端约定）：空字符串=保持不变；null=清除；其它=覆盖。
 * 所以只想改模型时也要显式带上 apiKey: ''，否则会被当成"清除 Key"。
 */
export const saveAiConfig = (data) => request.put('/user/ai-config', data)

/** 测试连通性：可用未保存的 Key 先测，失败会如实回显 401/402/429 */
export const testAiConfig = (data = {}) => request.post('/user/ai-config/test', data)

/** 额度状态：前端据此决定要不要提示"请填写 API Key" */
export const getAiQuota = () => request.get('/user/ai-config/quota')

// ==================== 多 Provider 通道（T98） ====================
// DeepSeek / 智谱 / ChatGPT 三家各自一条通道，Key 分家存，默认通道可切换。
// 旧的 saveAiConfig / testAiConfig 保留可用（后端仍兼容），新界面用下面这四个。

/** 保存指定 provider：body = { provider, baseUrl, model, apiKey }（apiKey 留空=不改） */
export const saveAiProvider = (data) => request.put('/user/ai-config/provider', data)

/** 测试指定 provider：body = { provider, apiKey?, baseUrl?, model? }，失败也返回上游真实状态 */
export const testAiProvider = (data) => request.post('/user/ai-config/provider/test', data)

/** 清除某通道的 Key（保留通道行，baseUrl/model 不动） */
export const clearAiProviderKey = (provider) => request.delete(`/user/ai-config/provider/${provider}`)

/** 切换默认通道 */
export const setDefaultAiProvider = (provider) => request.put(`/user/ai-config/default/${provider}`)
