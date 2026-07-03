import { defineStore } from 'pinia'
import { getResumeList } from '@/api/resume'

export const useResumeStore = defineStore('resume', {
  state: () => ({
    resumeList: [],
    parseProgress: 0,
    parseStatus: ''
  }),
  actions: {
    setParseProgress(progress) {
      this.parseProgress = progress
    },
    async fetchResumeList() {
      const res = await getResumeList()
      this.resumeList = Array.isArray(res) ? res : []
      return this.resumeList
    }
  }
})
