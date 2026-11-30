import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import { setupRouterGuards } from './router/guards'
import pinia from './store'
// ───────────────────────────────────────────────────────────────────────────
// T207：Element Plus 由「全量 install」改成「按需注册」
//
// 改前：`import ElementPlus from 'element-plus'` + `app.use(ElementPlus)`，
// 打出来的 element-*.js = 924kB（gzip 284kB），且它在 index.html 里被 modulepreload，
// 登录页/首页就要整包下载。入口 index-*.js 只有 10kB —— 首屏大头从来不是业务代码，是这个包。
//
// 改后：只 import 本仓库模板里真用到的 31 个组件，逐个 app.component 注册。
// 保留 element-plus/dist/index.css（CSS 是独立文件，按需样式要额外插件，本单不引入新依赖）。
//
// ⚠️ 为什么是「模块级深路径」而不是 `import { ElButton } from 'element-plus'`：
//    先按官方那种写法（从包名根导入具名成员）改过一版，build 出来 element-*.js
//    只从 924kB 降到 814kB（gzip 284→256）—— 省下的只有图标那 110kB，组件一个没少。
//    查产物证实：145 个 `name:"El..."` 组件定义还在（ElColorPicker / ElCascader / ElMenu
//    这些本仓库根本没注册的都在）。根因在 element-plus 自己的入口结构：
//      es/index.mjs → es/defaults.mjs → `makeInstaller([...component.mjs, ...plugin.mjs])`
//    这个顶层函数调用把「全部组件数组」拉进依赖图，Rollup 判定它不能被丢弃，
//    于是整包常驻。深路径 `element-plus/es/components/xxx/index.mjs` 绕开 defaults/component，
//    已验证组件模块内部不会再回指根入口（grep 无命中）。
//
// 三条不能删的东西，删了会静默坏：
//   1) v-loading 用 14 处（11 个文件）→ 必须注册指令 ElLoading.directive；
//   2) ElMessage / ElMessageBox 是函数式调用，全部 29+8 个文件都显式 import，
//      不依赖全局注册，也不依赖 app.use 挂 $message —— 但样式在上面那份 index.css 里；
//   3) 图标仍走全局注册（见下方 ICONS），只收模板里出现过的 43 个，不是全量 293 个。
//
// ⚠️ 以后模板里新写 `<el-xxx>`，必须同时在这个 import 列表里加一行，否则控制台会报
//    "Failed to resolve component: el-xxx" 并且那个位置直接不渲染（不报错、不白屏整页）。
// ───────────────────────────────────────────────────────────────────────────
// 命令式 API 的宿主指令（v-loading）
import { ElLoading } from 'element-plus/es/components/loading/index.mjs'

// 31 个组件按「模块」导入：一个模块常顺带给出同族子组件
// （button→ElButtonGroup、select→ElOption、dropdown→Menu/Item、form→FormItem、
//   radio→RadioGroup、table→TableColumn），所以 24 行覆盖 31 个。
import { ElAlert } from 'element-plus/es/components/alert/index.mjs'
import { ElAvatar } from 'element-plus/es/components/avatar/index.mjs'
import { ElBadge } from 'element-plus/es/components/badge/index.mjs'
import { ElButton, ElButtonGroup } from 'element-plus/es/components/button/index.mjs'
import { ElCard } from 'element-plus/es/components/card/index.mjs'
import { ElCheckbox } from 'element-plus/es/components/checkbox/index.mjs'
import { ElDatePicker } from 'element-plus/es/components/date-picker/index.mjs'
import { ElDialog } from 'element-plus/es/components/dialog/index.mjs'
import { ElDrawer } from 'element-plus/es/components/drawer/index.mjs'
import { ElDropdown, ElDropdownItem, ElDropdownMenu } from 'element-plus/es/components/dropdown/index.mjs'
import { ElForm, ElFormItem } from 'element-plus/es/components/form/index.mjs'
import { ElIcon } from 'element-plus/es/components/icon/index.mjs'
import { ElInput } from 'element-plus/es/components/input/index.mjs'
import { ElInputNumber } from 'element-plus/es/components/input-number/index.mjs'
import { ElOption, ElSelect } from 'element-plus/es/components/select/index.mjs'
import { ElPagination } from 'element-plus/es/components/pagination/index.mjs'
import { ElPopover } from 'element-plus/es/components/popover/index.mjs'
import { ElProgress } from 'element-plus/es/components/progress/index.mjs'
import { ElRadio, ElRadioGroup } from 'element-plus/es/components/radio/index.mjs'
import { ElSwitch } from 'element-plus/es/components/switch/index.mjs'
import { ElTable, ElTableColumn } from 'element-plus/es/components/table/index.mjs'
import { ElTag } from 'element-plus/es/components/tag/index.mjs'
import { ElTooltip } from 'element-plus/es/components/tooltip/index.mjs'
import { ElUpload } from 'element-plus/es/components/upload/index.mjs'
import 'element-plus/dist/index.css'
// 图标：只取模板里真出现的（脚本枚举见 T207 工单验收；全量是 293 个约 171kB）。
// 为什么不禁掉全局注册、全改成本地 import：模板里 43 处图标虽然都已在各自 .vue 里 import，
// 但页面有 20+ 个、逐页人工核对成本高且漏一个只表现为"图标空白 + 一条警告"，
// 留全局注册这一层兜底。43 个 ≈ 8kB gzip，代价可接受。
import {
  ArrowDown,
  ArrowLeft,
  ArrowRight,
  Bell,
  BellFilled,
  Box,
  Briefcase,
  Check,
  CircleCheckFilled,
  CircleCloseFilled,
  Clock,
  Connection,
  DataAnalysis,
  Delete,
  Document,
  Download,
  Edit,
  Expand,
  Hide,
  Loading,
  Location,
  Lock,
  Message,
  Money,
  Monitor,
  Operation,
  Plus,
  Promotion,
  Refresh,
  RefreshRight,
  Search,
  Setting,
  SwitchButton,
  Tickets,
  TopRight,
  TrendCharts,
  Upload,
  UploadFilled,
  User,
  UserFilled,
  View,
  Warning,
  WarningFilled
} from '@element-plus/icons-vue'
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
  // 后台未登录跳转已经由 setupRouterGuards()（router/guards.js）统一处理：
  // 未登录访问任何非 publicRoutes 的页面 → Login + redirect。这里不再重复一份，
  // 免得两处口径漂移（T231 验收 A01 就是按 guards.js 的行为判定的）。
  return true
})

window.addEventListener('vite:preloadError', (event) => {
  // 只有真的安排了重载才 preventDefault：否则把 Vite 默认的抛错留着，
  // 免得"拦下了又不重载"把真实错误也一起吞掉。
  if (scheduleChunkReload(event?.payload)) event.preventDefault?.()
})

const app = createApp(App)

// ───────────────────────────────────────────────────────────────────────────
// T207：按需注册（替代 app.use(ElementPlus)）
//
// 注册名刻意写成 Element Plus 的**组件名**（ElTableColumn 等），不是模板标签名。
// 这样 `<el-table-column>` 能被解析：Vue 的 resolveAsset 会依次试
// 原样 → camelize（elTableColumn）→ capitalize（ElTableColumn），第三步命中。
// （另一种写法 app.component('el-table-column', ElTableColumn) 也能用，
//   两种都实测过；这里选组件名，是因为和源码里的变量名一致、少一层"两个名字"的心智负担。）
//
// 注意：这里遍历的是显式对象，不用 comp.name —— Element Plus 里个别组件的 name
// 和导出名不一致或缺失，靠 comp.name 注册会漏。
// ───────────────────────────────────────────────────────────────────────────
const EP_COMPONENTS = {
  ElAlert,
  ElAvatar,
  ElBadge,
  ElButton,
  ElButtonGroup,
  ElCard,
  ElCheckbox,
  ElDatePicker,
  ElDialog,
  ElDrawer,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElOption,
  ElPagination,
  ElPopover,
  ElProgress,
  ElRadio,
  ElRadioGroup,
  ElSelect,
  ElSwitch,
  ElTable,
  ElTableColumn,
  ElTag,
  ElTooltip,
  ElUpload
}

for (const [name, component] of Object.entries(EP_COMPONENTS)) {
  app.component(name, component)
}

// v-loading：MyApplications / Notifications / QuestionBank / JobManage 等 11 个文件在用。
// 不注册这条，`v-loading="x"` 会被 Vue 当成未知指令静默忽略 —— 页面照常显示，
// 只是加载时没有遮罩，看起来像"没做 loading"。
app.directive('loading', ElLoading.directive)

// 图标：43 个（清单与来源见文件顶部 import 处注释）
const ICONS = {
  ArrowDown, ArrowLeft, ArrowRight, Bell, BellFilled, Box, Briefcase, Check,
  CircleCheckFilled, CircleCloseFilled, Clock, Connection, DataAnalysis, Delete,
  Document, Download, Edit, Expand, Hide, Loading, Location, Lock, Message, Money,
  Monitor, Operation, Plus, Promotion, Refresh, RefreshRight, Search, Setting,
  SwitchButton, Tickets, TopRight, TrendCharts, Upload, UploadFilled, User,
  UserFilled, View, Warning, WarningFilled
}

for (const [name, component] of Object.entries(ICONS)) {
  app.component(name, component)
}

app.use(pinia)
app.use(router)

setupRouterGuards()

app.mount('#app')
