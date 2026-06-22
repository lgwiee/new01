let abortController = null

export function createAbortController() {
  abortController = new AbortController()
  return abortController.signal
}

export function cancelRequest() {
  if (abortController) {
    abortController.abort()
    abortController = null
  }
}
