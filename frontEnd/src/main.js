import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import { setupRouterGuards } from './router/guards'
import pinia from './store'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import './assets/styles/global.scss'

// ───────────────────────────────────────────────────────────────────────────
// T180：重新 build 后，正在用的旧页面要能自己感知"某个 chunk 已经没了"
//
// 场景：重新 build 后 assets/ 下所有 chunk 的哈希都变了（MatchRecommend-D9rQR7pU.js
// → …-D0IkG6dP.js），而用户浏览器里还开着上次那个 index.html，点懒加载路由时
// 去取一个已经不存在的旧文件 → 404 → 控制台停在
// "Failed to fetch dynamically imported module"，页面白着。
//
// 做法分两半：
//   1) vite:preloadError —— Vite 在 import() 预加载失败时派发，这里接住并安排一次重载；
//   2) router.onError     —— 比上面晚一拍，但能拿到"用户本来要去哪个路由"。
//      重载时直接跳到那个地址，用户就不用"刷新完再点一次"。
//
// 防死循环用「时间戳 + 冷却窗口」，不用布尔标记：布尔标记需要一个 100% 可靠的清除
// 时机，万一某个 chunk 是真的永久 404，就会 reload → 挂载 → 清标记 → 再 reload 地
// 来回刷屏。时间戳会自己过期，既能救下一次 rebuild，又不会死循环。
// （App.vue 在挂载成功 3 秒后主动清掉它，让"下一次 rebuild"能立刻生效 —— 两处是配合
//   关系，不是重复，见 App.vue 注释。）
// ───────────────────────────────────────────────────────────────────────────
const CHUNK_RELOAD_KEY = '__chunk_reload_at__'
const CHUNK_RELOAD_COOLDOWN_MS = 10000

/** 一次失败只会安排一次重载：同一个 import 的 js 与 css 会各派发一次事件，别重载两遍 */
let reloadScheduled = false
/** 用户本来要去的路由（由 router.onError 补上），重载时优先落到这里 */
let pendingRoute = null

function readChunkReloadAt () {
  try {
    return Number(sessionStorage.getItem(CHUNK_RELOAD_KEY) || 0)
  } catch {
    return 0
  }
}

function writeChunkReloadAt (value) {
  try {
    sessionStorage.setItem(CHUNK_RELOAD_KEY, String(value))
  } catch {
    // 隐私模式等极端环境下 sessionStorage 不可用：退化成"没有冷却保护"，
    // 但仍允许重载（总比让用户对着白屏强）。
  }
}

function isDynamicImportError (error) {
  const msg = String(error?.message || error || '')
  return /Failed to fetch dynamically imported module|Importing a module script failed|error loading dynamically imported module/i.test(msg)
}

/** 返回 true 表示"已经安排了重载" */
function scheduleChunkReload (reason) {
  if (reloadScheduled) return true
  const now = Date.now()
  const last = readChunkReloadAt()
  if (last && now - last < CHUNK_RELOAD_COOLDOWN_MS) {
    // 刚重载过又失败 ⇒ 这次多半不是"构建产物换了"，而是 chunk 真的取不到，
    // 再重载只会刷屏，把真实错误留在控制台让用户/开发看见。
    console.error('[chunk-reload] 冷却窗口内再次失败，不再自动重载', reason)
    return false
  }
  reloadScheduled = true
  writeChunkReloadAt(now)
  // 延后一拍再跳：给 vue-router 一点时间把"目标路由"补上，
  // 这样重载后直接进用户想去的页面，而不是退回上一页让他再点一次。
  setTimeout(() => {
    const current = location.pathname + location.search + location.hash
    const next = pendingRoute && pendingRoute !== current ? pendingRoute : current
    console.warn(`[chunk-reload] 旧 chunk 已不存在（多半是前端重新构建过），自动重载：${current} → ${next}`, reason)
    if (next !== current) location.replace(next)
    else location.reload()
  }, 150)
  return true
}

// 记录"用户本来要去哪"。这里必须包住 push/replace 本身，而不是只依赖路由守卫：
// 目标组件的懒加载发生在导航过程中，chunk 404 可能比守卫更早暴露出来，
// 等到那时再问"用户要去哪"就已经晚了。
for (const method of ['push', 'replace']) {
  const original = router[method].bind(router)
  router[method] = (to, ...rest) => {
    try {
      pendingRoute = router.resolve(to).fullPath
    } catch {
      // 解析失败就当没有目标，退化成"重载当前页"
    }
    return original(to, ...rest)
  }
}

router.onError((error, to) => {
  if (isDynamicImportError(error)) pendingRoute = to?.fullPath || null
})

// 兜底：浏览器前进/后退等不经过 push/replace 的导航
router.beforeEach((to) => {
  pendingRoute = to.fullPath
  return true
})

window.addEventListener('vite:preloadError', (event) => {
  // 只有真的安排了重载才 preventDefault：否则把 Vite 默认的抛错留着，
  // 免得"拦下了又不重载"把真实错误也一起吞掉。
  if (scheduleChunkReload(event?.payload)) event.preventDefault?.()
})

const app = createApp(App)

// 注册所有图标
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.use(pinia)
app.use(router)
app.use(ElementPlus)

setupRouterGuards()

app.mount('#app')
