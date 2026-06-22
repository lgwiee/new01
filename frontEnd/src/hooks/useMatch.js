import { ref } from 'vue'

export function useMatch() {
  const matchResult = ref(null)
  return { matchResult }
}
