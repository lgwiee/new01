import { defineStore } from 'pinia'

export const useAppStore = defineStore('app', {
  state: () => ({
    menuConfig: [],
    errorInfo: null
  }),
  actions: {
    setMenuConfig(config) {
      this.menuConfig = config
    }
  }
})
