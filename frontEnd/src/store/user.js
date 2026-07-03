import { defineStore } from 'pinia'
import { removeToken, getToken } from '@/utils/auth'
import { getUserInfo } from '@/api/user'

export const useUserStore = defineStore('user', {
  state: () => ({
    token: '',
    userInfo: null,
    role: ''
  }),
  actions: {
    setToken(token) {
      this.token = token
    },
    setUserInfo(info) {
      this.userInfo = info
    },
    setRole(role) {
      this.role = role
    },
    async fetchUserInfo() {
      try {
        const res = await getUserInfo()
        if (res.code === 200 && res.data) {
          this.userInfo = res.data
        }
      } catch (e) {
        console.warn('获取用户信息失败:', e.message)
      }
    },
    logout() {
      this.token = ''
      this.userInfo = null
      this.role = ''
      removeToken()
    }
  }
})
