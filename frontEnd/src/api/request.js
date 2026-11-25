import axios from 'axios'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import router from '@/router'

const request = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL,
  timeout: 10000
})

request.interceptors.request.use((config) => {
  const token = localStorage.getItem('token')
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

/**
 * 401 / 403 的可见提示（T66 / T62 遗留2；T170 之后仍按这两条路走）。
 *
 * <p>改前后端有**两种**鉴权失败口径（见后端 common 模块 `TokenAuth` 的类注释）：
 *   ① Filter 层：真 HTTP 401/403，响应体里的 code 同值 —— 例如 `/api/admin/**`；
 *   ② Controller 层：HTTP 200 + 响应体 `code` = 401/403 —— 例如 `/api/match/recommend`。
 * 所以下面“成功”和“失败”两个分支都要看，只看 HTTP 状态会漏掉 ② 那一半。
 *
 * <p><b>T170 之后</b>：② 那一半也变成了真 HTTP 401/403（后端用 `ResultStatusAdvice`
 * 让 body.code 决定 HTTP 状态），于是这两种口径在传输层合并成了一种。
 * 两个分支**都保留**：老服务实例/`/api/internal/**` 仍是 200+code，删掉任何一支都会漏判。
 *
 * <p><b>为什么提示要去重</b>：页面一进来往往并发打十几个接口（管理端大盘就是），
 * 身份不对时它们会一口气全部失败 —— 逐个弹窗会把屏幕刷满，
 * 反而盖住页面自己的降级提示。同一状态 3 秒内只提示一次。
 * 去重只影响“提示出现几次”，**不改任何调用方的控制流**。
 */
const TIP_GAP_MS = 3000
let lastTip = { key: '', at: 0 }

function tipAuthOnce (key, level, message) {
  const now = Date.now()
  if (lastTip.key === key && now - lastTip.at < TIP_GAP_MS) return
  lastTip = { key, at: now }
  ElMessage[level](message)
}

/**
 * 401 才回登录页；**403 不回**。
 *
 * 403 是“已有身份但无权访问”，页面自己会降级成
 * 「暂无数据：接口未返回数据，或当前身份无权访问 /api/admin/**」——
 * 这时把人跳走，降级提示就变成了一片空白，等于把观测诚实性弄丢了。
 */
let redirectingToLogin = false

function redirectToLogin () {
  if (redirectingToLogin) return
  if (router.currentRoute.value.name === 'Login') return
  redirectingToLogin = true
  Promise.resolve(router.push({ name: 'Login' }))
    .catch(() => {})
    .finally(() => { redirectingToLogin = false })
}

/** 收到 401 的统一动作：清掉已失效的 token → 提示 → 回登录页。 */
function handleUnauthorized () {
  localStorage.removeItem('token')
  tipAuthOnce('401', 'error', '未登录或登录状态已失效，请重新登录')
  redirectToLogin()
}

request.interceptors.response.use(
  (response) => {
    // Controller 层口径：HTTP 200，但响应体 code 是 401/403。
    // 这里**只补提示**，返回结果原样透传 —— 各页面现有的 code 判断与降级逻辑一行都不用改。
    const code = response.data?.code
    if (code === 401) {
      handleUnauthorized()
    } else if (code === 403) {
      tipAuthOnce('403', 'warning', '当前身份无权访问该功能（业务码 403）')
    }
    return response.data
  },
  (error) => {
    // Filter 层口径：真 HTTP 401/403（T170 之后 Controller 层也归到这里）。
    const status = error.response?.status
    const payload = error.response?.data

    // ── T171：业务码 602（密码错误）也映射成 401，但它**不是**"登录态失效" ────────────
    // T171 起后端按「业务码 → HTTP 语义」表翻译状态：602 密码错误 → 401。
    // 若这里照旧无条件走 handleUnauthorized()，会出现两个可见的错误行为：
    //   ① 登录页输错密码 → 额外弹一句"未登录或登录状态已失效，请重新登录"（用户在登录页，
    //      却被告知要重新登录）；② 个人中心"修改密码"打错一次旧密码 → token 被清空 +
    //      强制跳回登录页，等于因为一个错字被踢下线。
    // 所以只对"真·会话失效"走那套动作。602 单独放行（继续往下走到 resolve，页面自己显示文案）。
    // 为什么不用 `code >= 600` 这种范围判断：603/604（Token 过期/无效）同样是 6xx，
    // 但它们**确实**意味着登录态没了，必须继续执行 handleUnauthorized。
    const isWrongPassword = payload?.code === 602
    // ── T222：业务码 606（账号已被禁用）也是 403，但它**不是**"这个功能不给你用" ──────
    // 606 只出现在登录接口上，文案由后端给出（"账号已被禁用，请联系管理员"），
    // 登录页自己会把 res.message 显示出来。若不排掉，用户会额外看到一句
    // "当前身份无权访问该功能（403）"—— 与真实原因无关，纯属误导。
    const isAccountDisabled = payload?.code === 606
    if (status === 401 && !isWrongPassword) {
      handleUnauthorized()
    } else if (status === 403 && !isAccountDisabled) {
      tipAuthOnce('403', 'warning', '当前身份无权访问该功能（403）')
    }

    // ── T170 兼容层：HTTP 状态码和 body.code 对齐了，调用方一行都不用改 ────────────
    // 后端改前是「HTTP 恒为 200 + body.code 表达成败」，全站 82 处调用点因此都写成
    //   const res = await xxx(); if (res?.code === 200) { ... } else { 用 res.message 降级 }
    // 现在失败请求的 HTTP 状态变成真 400/404/405/409/429/500，axios 默认会 reject ——
    // 于是这 82 处**全部**掉进各自的 catch，`res.message` 里那句人话连同降级分支一起失效。
    //
    // 做法：只要响应体里带着业务码（`{code:number,...}` 这个项目的统一信封），
    // 就照改前的口径把它 resolve 出去。**控制流不变，变的只有网线上的状态码**。
    // 这不是"吞异常"：真正需要 catch 的失败（网关 404 默认体、Nginx 502、断网、超时）
    // 没有 `body.code`，下一行照样 reject。
    if (payload && typeof payload === 'object' && typeof payload.code === 'number') {
      return payload
    }
    return Promise.reject(error)
  }
)

export default request
