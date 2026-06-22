import { ref } from 'vue'

export function useResume() {
  const resumeList = ref([])
  return { resumeList }
}
