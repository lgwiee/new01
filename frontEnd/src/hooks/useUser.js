import { ref } from 'vue'

export function useUser() {
  const userInfo = ref(null)
  return { userInfo }
}
