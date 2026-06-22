import { ref } from 'vue'

export function useJob() {
  const jobList = ref([])
  return { jobList }
}
