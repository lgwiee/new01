// T215：写请求的 requestId 生命周期管理。
//
// 规则（工单原话）：提交前生成一次，失败重试复用同一个，成功后清空。
// 放在 api 层而不是各个 .vue 里：调用点只管传业务参数，不会因为某个页面
// 忘记清理而把 requestId 一直复用下去（那会让"重新投递另一个岗位"回放旧结果）。
//
// 不引任何依赖：Node / 浏览器都只用 Web Crypto。

/** 同一 key（接口 + 业务对象）在请求生命周期内挂着的 requestId。 */
const pending = new Map()

const newRequestId = () => {
  const c = globalThis.crypto
  if (c && typeof c.randomUUID === 'function') return c.randomUUID()
  // 非安全上下文（http 局域网域名）下 randomUUID 可能不存在，用同规格 v4 兜底。
  const bytes = new Uint8Array(16)
  if (c && typeof c.getRandomValues === 'function') c.getRandomValues(bytes)
  else for (let i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256)
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

/**
 * 发一个带 requestId 的 POST。
 *
 * @param {string} key      同一业务动作的标识，如 `application:123`
 * @param {object} payload  业务请求体（不会修改原对象）
 * @param {(body:object) => Promise} post 实际发起请求的函数
 */
export const postWithRequestId = (key, payload, post) => {
  const explicit = payload && payload.requestId
  const requestId = explicit || pending.get(key) || newRequestId()
  pending.set(key, requestId)

  const clearIfSuccess = (res) => {
    // 项目主口径：业务失败也是 HTTP 200 + body.code != 200。
    // 只有真正成功才清空；失败/异常都留着，下一次点重试复用同一个 ID。
    if (res && res.code === 200 && pending.get(key) === requestId) pending.delete(key)
    return res
  }

  return post({ ...(payload || {}), requestId }).then(clearIfSuccess, (err) => {
    throw err // 失败不清 pending：重试必须复用同一个 requestId
  })
}

/** 仅供测试/排障：当前还挂着的 requestId 数量。 */
export const pendingRequestIdCount = () => pending.size
