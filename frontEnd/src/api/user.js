import request from './request'

export const login = (data) => request.post('/user/login', data)
export const register = (data) => request.post('/user/register', data)
export const getUserInfo = () => request.get('/user/info')
export const giteeCallback = (code) => request.post('/user/oauth/gitee', { code })
export const sendResetLink = (data) => request.post('/user/reset/send', data)
export const verifyResetToken = (token) => request.get('/user/reset/verify', { params: { token } })
export const resetPasswordByToken = (data) => request.post('/user/reset/confirm', data)
export const checkOauthStatus = () => request.get('/user/oauth-status')
export const updateEmail = (email) => request.put('/user/email', { email })
export const updateUsername = (username) => request.put('/user/username', { username })
export const verifyPassword = (password) => request.post('/user/verify-password', { password })
export const changePassword = (data) => request.post('/user/changepwd', data)
