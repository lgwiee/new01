import { defineStore } from 'pinia'

export const useJobStore = defineStore('job', {
  state: () => ({
    jobList: [],
    currentPage: 1,
    total: 0
  }),
  actions: {
    setJobList(list) {
      this.jobList = list
    }
  }
})
