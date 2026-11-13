import router from './index'
import { getToken } from '@/utils/auth'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'

/**
 * 登录前必须能进的页。
 *
 * ⚠️ 2026-10-10 **口径回撤（T71 §A）**：T69 曾按「C 档」把**职位列表 `JobList`
 * 与职位详情 `JobDetail`** 也对游客放行。用户随后以**服务器负担**为由撤销了这次放行：
 *
 *   > 「职位页就不应该向游客展示，它如果在服务器上，会有很大的负担」
 *
 * 理由是实测出来的，不是感觉：**首页 `Home.vue` 里没有任何 `@/api` 引用**，
 * 真浏览器实测游客打开首页发出的 `/api` 请求数 = **0** —— 所以「首页公开」是
 * **零接口、零服务器负担**；而职位列表/详情**每次都是完整后端链路**（网关 → JVM → SQL），
 * 匿名开放时可被脚本无限刷。两者的成本差着几个数量级，所以本轮的名单是：
 *
 *   - **游客可看**：只有首页 `SeekerHome`（零接口的静态落地页，游客总得有个落脚点）；
 *   - **一律要登录**：职位列表 / 职位详情 / 投递 / 匹配 / 简历 / 题库 / 通知 / 素材 / 管理端。
 *
 * 名单里的 `Login / ForgotPassword / ResetPassword / OAuthCallback` 是**任何口径下都不能锁**的
 * —— 锁掉会把登录、找回密码与第三方登录链路弄断，它们不是"业务页"，是"进门的路"。
 *
 * ⚠️ **前端名单与后端白名单必须成对维护**：本单把这三个页的名字拿掉之后，
 * 后端 `job-service` 的 `LoginRequiredAuthFilter` 白名单也必须同步撤回成空
 * —— 否则接口还匿名可访问，等于"门锁了、窗还开着"。反之若将来又要放行某页，
 * 两侧必须同批改，缺一个就是"整页失效"（页面拿到 401 → 拦截器清 token + 弹回登录页）。
 */
export const publicRoutes = ['Login', 'ForgotPassword', 'ResetPassword', 'OAuthCallback',
                             'SeekerHome']

/**
 * 把 `?redirect=` 收敛成一个「只可能是站内路径」的字符串，否则返回 null。
 *
 * 为什么必须校验：redirect 来自 URL，任何人都能改。不校验就等于开了一个
 * **开放重定向** —— `/login?redirect=https://evil.example` 会在用户登录成功后
 * 把人送到站外，配合"登录成功"的心理预期很适合做钓鱼。
 * 所以只接受以单个 `/` 开头的站内路径，并显式拒绝：
 *   - `//evil.example`（协议相对 URL，浏览器会当成站外）
 *   - `/login...`（回登录页自己，会绕圈）
 *
 * 登录页与守卫共用这一个实现 —— 校验逻辑只留一份，将来不会两边漂移。
 */
export function safeRedirectTarget(value) {
  if (typeof value !== 'string') return null
  if (!value.startsWith('/') || value.startsWith('//')) return null
  if (value.startsWith('/login')) return null
  return value
}

export function setupRouterGuards() {
  router.beforeEach((to, from, next) => {
    const token = getToken()
    // 「别人把你送回来时」URL 上带的回跳目标（只有从登录页出发的跳转才会有）
    const incoming = safeRedirectTarget(to.query?.redirect)

    // 已登录用户访问登录页：直接送到原目标，没有就回首页
    if (to.name === 'Login' && token) {
      next(incoming || { name: 'SeekerHome' })
      return
    }

    // 未登录用户访问业务页 → 跳登录；带上原目标，登录成功后回跳
    if (!publicRoutes.includes(to.name) && !token) {
      // ⚠️ 2026-10-10 修（T68 遗留 bug，实测复现）：回跳目标必须取自**当前要去的地址**
      // `to.fullPath`，不能取自 `to.query.redirect` —— 业务页的 URL 上根本没有这个参数，
      // 旧写法等于「目标永远是 null」⇒ 回跳功能形同不存在（用户体感：有时行有时不行）。
      const target = safeRedirectTarget(to.fullPath)
      // 静默弹回会让人以为「点了没反应」⇒ 至少给一句话
      if (target) ElMessage.warning('请先登录')
      next(target ? { name: 'Login', query: { redirect: target } } : { name: 'Login' })
      return
    }

    next()
  })
}
