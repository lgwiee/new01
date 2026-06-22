import request from './request'

export const login = (data) => request.post('/user/login', data)
export const register = (data) => request.post('/user/register', data)
export const getUserInfo = () => request.get('/user/info')
export const giteeCallback = (code) => request.post('/user/oauth/gitee', { code })
export const sendResetLink = (data) => request.post('/user/reset/send', data)
export const verifyResetToken = (token) => request.get('/user/reset/verify', { params: { token } })
export const resetPasswordByToken = (data) => request.post('/user/reset/confirm', data)
