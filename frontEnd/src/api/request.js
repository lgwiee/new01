import axios from 'axios'
import { ElMessage } from 'element-plus'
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
 * 401 / 403 的可见提示（T66 / T62 遗留2）。
 *
 * <p>后端有**两种**鉴权失败口径（见后端 common 模块 `TokenAuth` 的类注释）：
 *   ① Filter 层：真 HTTP 401/403，响应体里的 code 同值 —— 例如 `/api/admin/**`；
 *   ② Controller 层：HTTP 200 + 响应体 `code` = 401/403 —— 例如 `/api/match/recommend`。
 * 所以下面“成功”和“失败”两个分支都要看，只看 HTTP 状态会漏掉 ② 那一半。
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
    // Filter 层口径：真 HTTP 401/403。
    const status = error.response?.status
    if (status === 401) {
      handleUnauthorized()
    } else if (status === 403) {
      tipAuthOnce('403', 'warning', '当前身份无权访问该功能（403）')
    }
    return Promise.reject(error)
  }
)

export default request
