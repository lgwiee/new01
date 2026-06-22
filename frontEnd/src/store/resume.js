import { defineStore } from 'pinia'

export const useResumeStore = defineStore('resume', {
  state: () => ({
    resumeList: [],
    parseProgress: 0,
    parseStatus: ''
  }),
  actions: {
    setParseProgress(progress) {
      this.parseProgress = progress
    }
  }
})
