import { defineStore } from 'pinia'
import { removeToken } from '@/utils/auth'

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
    logout() {
      this.token = ''
      this.userInfo = null
      this.role = ''
      removeToken()
    }
  }
})
