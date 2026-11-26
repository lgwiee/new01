export function isBossPosting (value) {
  if (typeof value !== 'string') return false
  return /^https:\/\/www\.zhipin\.com\/job_detail\/[A-Za-z0-9_~-]+\.html(?:[?#].*)?$/.test(value.trim())
}

export function planQueryId (value) {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value) ? value : undefined
}
