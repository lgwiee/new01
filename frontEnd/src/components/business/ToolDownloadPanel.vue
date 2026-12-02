<script setup>
import { computed, onMounted, ref } from 'vue'

// T159：版本号 / 体积 / sha256 **不再硬编码**，改为运行时读 nginx 直出的静态清单
//   /downloads/latest.json（同目录还有安装包，见 E:\ds\downloads）。
//   ⇒ 发新版只做两件事：换文件、改 latest.json；**前端不改代码、不重新构建**。
//
// ⚠️ 刻意**不保留任何兜底常量**：清单读不到就明确报错（"下载清单不可用"），
//   绝不回退到写死的旧版本号 —— 那正是 T159 的缺陷 B：页面说 1.1.0、服务器上却是
//   1.2.4，而且只给 App 不给 Runtime，用户装不起来。
//
// T185：清单里新增了 kind="setup"（单文件安装版，T183 打出来的 .exe）。本组件此前只认
//   app / runtime，于是"双击即装"的产物在页面上**根本不可见**，用户还是走两个 zip 的老流程。
//   现在：setup 存在 → 顶部渲染「推荐：一键安装」主卡；两个 zip 降级进可折叠的「手动安装」区。
//   setup 缺失 / 字段不全 → 整张主卡不渲染（**绝不渲染空白卡**），页面退化成老样子。
//   setup 是**可选**条目：它缺失不构成"清单不可用"，只有 app/runtime 缺失才报错（老规矩不变）。
// T243：清单里多了可选的 extras[]（例如 MCP Server 安装包）。
//   规则与 setup 一致：属于**可选**条目 —— 缺失/为空整块不渲染（绝不出现空卡片），
//   条目字段不全就跳过并 console.warn，不能让一条脏数据把整页打成"清单不可用"。
const MANIFEST_URL = '/downloads/latest.json'

const manifest = ref(null)
const errorMsg = ref('')
const loading = ref(true)
const copiedKey = ref('')
const extraList = ref([])
const copiedExtra = ref('')

// T215：本机采集端协议握手。只判断"够不够新"，不读 /api/session/status
// 那一大坨登录态字段（里面有 cookie 名、账号昵称，握手根本用不上）。
const PROTOCOL_URL = 'http://127.0.0.1:8000/api/protocol'
const LOCAL_PROTOCOL = 2
const protocolState = ref('checking') // checking / ready / outdated
const protocolDetail = ref('')

const checkProtocol = async () => {
  protocolState.value = 'checking'
  protocolDetail.value = ''
  // 本机没装采集端时连接会立刻失败；真跑了但卡住时不能让页面一直转，3 秒后掐断。
  const ctrl = new AbortController()
  const timer = setTimeout(() => ctrl.abort(), 3000)
  try {
    const res = await fetch(PROTOCOL_URL, { cache: 'no-store', signal: ctrl.signal })
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    const data = await res.json()
    if (data?.protocol !== LOCAL_PROTOCOL) throw new Error(`protocol=${data?.protocol}`)
    protocolState.value = 'ready'
    protocolDetail.value = `appVersion ${data.appVersion || '—'} · apiVersion ${data.apiVersion || '—'}`
  } catch (e) {
    protocolState.value = 'outdated'
    protocolDetail.value = (e && e.message) || '未知错误'
  } finally {
    clearTimeout(timer)
  }
}

const files = computed(() =>
  manifest.value && Array.isArray(manifest.value.files) ? manifest.value.files : []
)

// 清单字段的有效性判定：缺任一必需字段就当作"这条不可用"，绝不猜默认值。
const isUsableFile = (f) =>
  !!f &&
  typeof f.name === 'string' && f.name.length > 0 &&
  typeof f.url === 'string' && f.url.length > 0 &&
  Number.isFinite(Number(f.size)) && Number(f.size) > 0 &&
  typeof f.sha256 === 'string' && /^[0-9a-f]{64}$/i.test(f.sha256)

const pickFile = (kind) => {
  const hit = files.value.find((f) => f && f.kind === kind)
  return isUsableFile(hit) ? hit : null
}

const setupFile = computed(() => pickFile('setup'))
const appFile = computed(() => pickFile('app'))
const runtimeFile = computed(() => pickFile('runtime'))

// ── T243：附加下载 ────────────────────────────────────────────────
//
// 只认 {name,url} 有效的数据：url 要么是 /downloads/ 下的站内路径，要么是 http(s):// 绝对地址
// （后端存之前已经这么校验过；这里是第二道，防的是有人手改 latest.json）。
// 坏条目**跳过并 warn**，不抛错 —— 一条脏数据不该把整个下载页打掉。
const isUsableExtra = (item) => {
  if (!item || typeof item !== 'object') return false
  if (typeof item.name !== 'string' || !item.name.trim()) return false
  if (typeof item.url !== 'string' || !item.url.trim()) return false
  return item.url.startsWith('/downloads/') || /^https?:\/\//i.test(item.url)
}

const extraBytes = (item) => {
  const n = Number(item && item.size)
  return Number.isFinite(n) && n > 0 ? n : 0
}

// 小文件用 KB 才有意义（20155 B 显示成 "0.0 MB" 等于没显示）
const formatHumanSize = (bytes) => {
  const n = Number(bytes)
  if (!Number.isFinite(n) || n <= 0) return ''
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(1)} MB`
  return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`
}

const extraHash = (item) =>
  (item && typeof item.sha256 === 'string' && /^[0-9a-f]{64}$/i.test(item.sha256) ? item.sha256 : '')

// 用独立前缀，避免和 app/runtime/setup 的 copiedKey 撞车（kind 是同一个命名空间）
const extraKeyOf = (item) => `extra:${item.kind || item.name}`

const copyExtraHash = async (item) => {
  if (!item) return
  try {
    await navigator.clipboard.writeText(item.sha256)
    copiedExtra.value = extraKeyOf(item)
    setTimeout(() => { copiedExtra.value = '' }, 2000)
  } catch (e) {
    // 剪贴板被拒时降级：哈希已经明文展示不出来，用户可以去清单里查
  }
}

// 体积：优先 size（后端最早约定的字段，runtime 条目只有它），没有再退 bytes。
// 两个字段不一致时**用 size**：它对应服务器上真正会被下载的那个文件
// （例：app 条目 bytes=355501 是尚未上传的 1.3.1，而 url 指向的仍是 1.2.4 的 317991 字节）。
const fileBytes = (f) => {
  if (!f) return 0
  const s = Number(f.size)
  if (Number.isFinite(s) && s > 0) return s
  const b = Number(f.bytes)
  return Number.isFinite(b) && b > 0 ? b : 0
}

const setupBytes = computed(() => fileBytes(setupFile.value))

// 版本号：条目自带 version 优先，缺了才用清单顶层的 version（都不写死）
const setupVersion = computed(() => {
  const fromFile = setupFile.value && setupFile.value.version
  if (typeof fromFile === 'string' && fromFile) return fromFile
  return (manifest.value && manifest.value.version) || ''
})

// 清单里 minRuntime 是可选的；缺了就退回"从 Runtime 文件名里取版本"，取不到就不显示这一句，
// 绝不写死一个数字。（正则只认 x.y.z，认不出返回空串 ⇒ 模板里 v-if 兜住）
const runtimeVersionText = computed(() => {
  const fromManifest = manifest.value && manifest.value.minRuntime
  if (typeof fromManifest === 'string' && fromManifest) return fromManifest
  const matched = ((runtimeFile.value && runtimeFile.value.name) || '').match(/(\d+\.\d+\.\d+)/)
  return matched ? matched[1] : ''
})

// 下载地址：清单给了 /downloads/ 下的 url 就用它（文件名是中文，url 里已百分号编码）；
// 没给才用 /downloads/<name> 现拼，同样过一遍 encodeURIComponent。
const downloadHref = (f) => {
  if (!f) return ''
  const u = typeof f.url === 'string' ? f.url : ''
  if (u.startsWith('/downloads/')) return u
  return `/downloads/${encodeURIComponent(f.name)}`
}

const formatSize = (bytes) => {
  const n = Number(bytes)
  if (!Number.isFinite(n) || n <= 0) return ''
  if (n >= 1024 * 1024 * 1024) return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`
  return `${(n / 1024 / 1024).toFixed(1)} MB`
}

// 按钮上用整数（"约 244 MB"）：1 位小数的 243.7 放在按钮上像在报精确值，反而不像"约"。
const formatSizeRounded = (bytes) => {
  const n = Number(bytes)
  if (!Number.isFinite(n) || n <= 0) return ''
  if (n >= 1024 * 1024 * 1024) return `${(n / 1024 / 1024 / 1024).toFixed(1)} GB`
  return `${Math.round(n / 1024 / 1024)} MB`
}

const formatBytesExact = (bytes) => {
  const n = Number(bytes)
  if (!Number.isFinite(n) || n <= 0) return ''
  return `${n.toLocaleString('en-US')} 字节`
}

const loadManifest = async () => {
  loading.value = true
  errorMsg.value = ''
  try {
    // no-store：清单必须"改了就生效"。被缓存住 = 用户还看到旧版本号 = T159 老毛病换个马甲。
    const res = await fetch(MANIFEST_URL, { cache: 'no-store' })
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    const data = await res.json()
    if (!data || typeof data.version !== 'string' || !data.version) throw new Error('缺少 version')
    const list = Array.isArray(data.files) ? data.files : []
    if (!isUsableFile(list.find((f) => f && f.kind === 'app'))) throw new Error('缺少可用的 app 条目')
    if (!isUsableFile(list.find((f) => f && f.kind === 'runtime'))) throw new Error('缺少可用的 runtime 条目')
    // 注意：**不校验 setup / extras** —— 它们是可选条目。缺了/坏了只是不渲染那一块，页面照常给 zip。
    manifest.value = data

    // T243：附加下载。extras 缺失 / 不是数组 → 空列表（模板整块 v-if 掉）。
    // 过滤只做一次（在这里而不是 computed 里）：否则每次重渲染都会重复 warn。
    const rawExtras = Array.isArray(data.extras) ? data.extras : []
    extraList.value = rawExtras.filter((item, index) => {
      if (isUsableExtra(item)) return true
      console.warn(`[ToolDownloadPanel] 跳过第 ${index + 1} 条无效的 extras（需要 name 与 url）`, item)
      return false
    })
  } catch (e) {
    // 失败即失败：清空清单 + 给明确文案，页面不渲染任何下载按钮（避免给错版本）
    // 这里只放**技术原因**，人话标题交给模板（否则会出现"…请联系管理员。…请联系管理员"重复两遍）
    manifest.value = null
    extraList.value = []
    errorMsg.value = `拉取 ${MANIFEST_URL} 失败：${(e && e.message) || '未知错误'}`
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadManifest()
  checkProtocol()
})

const copyHash = async (file) => {
  if (!file) return
  try {
    await navigator.clipboard.writeText(file.sha256)
    copiedKey.value = file.kind
    setTimeout(() => { copiedKey.value = '' }, 2000)
  } catch (e) {
    // 剪贴板权限被拒时降级：让用户手动选中复制（哈希已经明文展示在下面）
  }
}

// 校验卡里要列哪些文件：有 setup 就以它打头（用户装的就是它）
const hashFiles = computed(() =>
  [setupFile.value, runtimeFile.value, appFile.value].filter(Boolean)
)

const kindLabel = (f) => {
  if (!f) return ''
  if (f.kind === 'setup') return '一键安装包（推荐）'
  if (f.kind === 'runtime') return '运行环境 Runtime'
  if (f.kind === 'app') return '应用 App'
  return f.kind
}
</script>

<template>
  <div class="tool-dl">
    <!-- T215：本机采集端协议握手。准备状态与过旧状态文案固定，不随下载清单变化 -->
    <div class="tool-dl__protocol" :class="`tool-dl__protocol--${protocolState}`" role="status">
      <template v-if="protocolState === 'ready'">
        <b>采集端已就绪</b>
        <span class="tool-dl__protocolDetail">{{ protocolDetail }}</span>
      </template>
      <template v-else-if="protocolState === 'outdated'">
        <b>本机采集工具版本过旧，请重新下载安装包</b>
        <span class="tool-dl__protocolDetail">检查 {{ PROTOCOL_URL }} 失败：{{ protocolDetail }}</span>
      </template>
      <template v-else>
        <b>正在检查本机采集端…</b>
      </template>
    </div>

    <!-- ① T185：推荐「一键安装」（单文件 setup）—— 放最上面、视觉最突出 -->
    <!--    整卡 v-if：setup 条目缺失/字段不全时**什么都不渲染**，不留空白卡 -->
    <section v-if="!loading && setupFile" class="tool-dl__card tool-dl__card--hero">
      <div class="tool-dl__heroHead">
        <span class="tool-dl__tag">推荐</span>
        <h3 class="tool-dl__heroTitle">一键安装（单文件，双击即装）</h3>
      </div>
      <p class="tool-dl__heroMeta">
        <code class="tool-dl__name">{{ setupFile.name }}</code>
        <span class="tool-dl__sep">·</span>
        <span>版本 <b>v{{ setupVersion }}</b></span>
        <span class="tool-dl__sep">·</span>
        <span>{{ formatBytesExact(setupBytes) }}（{{ formatSize(setupBytes) }}）</span>
      </p>

      <a
        class="tool-dl__btn tool-dl__btn--hero"
        :href="downloadHref(setupFile)"
        :download="setupFile.name"
      >
        立即下载（约 {{ formatSizeRounded(setupBytes) }}）
      </a>

      <ul class="tool-dl__perks">
        <li>无需管理员权限</li>
        <li>不需装 Python（运行时已内置）</li>
        <li>装完桌面就有「TSG采集工具」快捷方式</li>
      </ul>

      <p class="tool-dl__warn">
        ⚠️ 首次双击若被 SmartScreen 拦，点「更多信息 → 仍要运行」（安装包未签名）。
      </p>

      <details class="tool-dl__fold tool-dl__fold--slim">
        <summary>校验 SHA256（可选，下载后比对）</summary>
        <pre class="tool-dl__code">Get-FileHash .\{{ setupFile.name }} -Algorithm SHA256</pre>
        <div class="tool-dl__hashRow">
          <code class="tool-dl__hash">{{ setupFile.sha256 }}</code>
          <button class="tool-dl__copy" type="button" @click="copyHash(setupFile)">
            {{ copiedKey === setupFile.kind ? '已复制' : '复制' }}
          </button>
        </div>
      </details>
    </section>

    <!-- ② 这是什么 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">这是什么</h3>
      <p class="tool-dl__text">
        <b>岗位采集 / 投稿工具</b>的 Windows 安装包。装好后可以在本机采集招聘网站的岗位，
        并一键投稿到本平台（对应「投稿岗位」）。数据只存在你自己电脑上。
      </p>
      <p v-if="setupFile" class="tool-dl__text">
        现在有<b>两种装法</b>：<b>一键安装</b>（推荐，就是上面那个单文件 .exe，双击装完桌面就有快捷方式），
        或者下面的<b>手动安装</b>（两个 zip：<b>运行环境 Runtime</b> + <b>应用 App</b>，
        要自己解压、还要把 App 解压进同一目录 —— 适合想自己控制安装位置或排查问题的人）。
      </p>
      <p v-else class="tool-dl__text">
        它由<b>两个包</b>组成，缺一个都跑不起来：<b>运行环境（Runtime）</b>是内嵌 Python + Chromium +
        浏览器扩展，<b>应用（App）</b>是采集器源码与启动器。
        <b>先装 Runtime，再装 App</b>。
      </p>
      <ul class="tool-dl__list">
        <li>适用系统：Windows 10 及以上（64 位）</li>
        <li>磁盘剩余建议 ≥ 3 GB（运行环境解压后约 700 MB，另需采集数据空间）</li>
        <li v-if="setupFile">
          安装包大小：约 {{ formatSize(setupBytes) }}（{{ formatBytesExact(setupBytes) }}）
        </li>
        <li v-else>
          包大小：运行环境约 {{ runtimeFile ? formatSize(fileBytes(runtimeFile)) : '—' }}、
          应用约 {{ appFile ? formatSize(fileBytes(appFile)) : '—' }}
        </li>
        <li>不需要自己装 Python、不需要自己装 Chrome（都内置了）</li>
      </ul>
    </section>

    <!-- ③ 手动安装（进阶）：老的两个 zip 收进可折叠区 -->
    <section class="tool-dl__card">
      <!-- 加载中：只显示占位，不给任何版本号 -->
      <p v-if="loading" class="tool-dl__hint">正在读取下载清单…</p>

      <!-- 失败：明确报错，不给按钮、不回退旧版本 -->
      <div v-else-if="errorMsg" class="tool-dl__error" role="alert">
        <b>下载清单不可用，请联系管理员。</b>
        <span class="tool-dl__errorDetail">{{ errorMsg }}</span>
        <span class="tool-dl__errorHint">
          本页面不会提供任何下载链接，以免你拿到与服务器不一致的旧版本。
        </span>
      </div>

      <template v-else>
        <!-- setup 在的时候：折叠（默认收起）；setup 不在的时候：默认展开 —— 那时它就是唯一可用路径 -->
        <details class="tool-dl__fold" :open="!setupFile">
          <summary class="tool-dl__foldSummary">
            手动安装（进阶）：完整包 + App 补丁包两个 zip
          </summary>

          <p class="tool-dl__text">
            当前版本 <b>v{{ manifest.version }}</b><template v-if="runtimeVersionText">，最低要求运行环境
            <b>v{{ runtimeVersionText }}</b></template>。
          </p>
          <div class="tool-dl__actions">
            <a
              class="tool-dl__btn tool-dl__btn--rt"
              :href="downloadHref(runtimeFile)"
              :download="runtimeFile.name"
            >
              ① 下载运行环境 Runtime（{{ formatSize(fileBytes(runtimeFile)) }}）
            </a>
            <a
              class="tool-dl__btn"
              :href="downloadHref(appFile)"
              :download="appFile.name"
            >
              ② 下载应用 App（{{ formatSize(fileBytes(appFile)) }}）
            </a>
          </div>
          <p class="tool-dl__hint">
            文件名：<code>{{ runtimeFile.name }}</code>、<code>{{ appFile.name }}</code>。
            如果浏览器没有开始下载，请检查网络后重试；安装包由本站服务器直接提供。
          </p>

          <!-- 原来的安装步骤（三步 + 验证），原样保留在折叠区里 -->
          <h4 class="tool-dl__subTitle">手动安装步骤（先 Runtime 再 App）</h4>
          <ol class="tool-dl__steps">
            <li>
              <b>先解压运行环境</b>：把 {{ runtimeFile.name }} 解压到<b>不含中文和空格</b>的目录
              （例如 <code>D:\tsg\</code>），会得到一个 <code>TSG-UserTool-Runtime-…</code> 文件夹，
              下面把它叫<b>「工具目录」</b>。它里面有 <code>python</code>、<code>browsers</code>、<code>extension</code>。
            </li>
            <li>
              <b>再解压应用</b>：把 {{ appFile.name }} 解压，<b>把里面的文件全部放进「工具目录」</b>
              —— 要和 <code>python</code>、<code>browsers</code> <b>同级</b>（会多出 <code>启动.bat</code>、<code>app</code> 等），
              <b>不要</b>在工具目录里再建一层子文件夹。
            </li>
            <li>
              <b>双击工具目录里的 <code>启动.bat</code></b>。启动器会自动起 bridge 守护进程、
              用自带的 Chromium 带扩展打开浏览器、起接口服务（127.0.0.1:8000），最后打开采集控制台。
              <b>首次使用要先在那个浏览器窗口里正常登录一次</b>（扫码或账号密码），登录态会存在
              <code>工具目录\profile</code> 里，之后不用再登。
            </li>
            <li>
              <b>验证能用</b>：控制台能打开、选平台/关键词/城市点采集有进度条即成功。
              用完直接关窗口，或双击 <code>停止.bat</code>。
              ⚠️ 看到 <code>启动.bat</code> 提示扩展没启用时，去 <code>chrome://extensions</code>
              确认扩展是「已启用」状态（开发者模式被关掉会连带禁用扩展）。
            </li>
          </ol>
          <p class="tool-dl__hint">
            命令行用法完全保留：在工具目录里跑 <code>boss --json --platform boss search Java --city 长沙</code>。
            卸载：删除整个「工具目录」即可（个人数据在 <code>profile</code> 与采集输出目录里，删前自行备份）。
            更多细节见包内 <code>README.md</code>；采集失败时把控制台的错误码发开发者最快
            （如 <code>code 35</code> 是 IP 级风控，当天别再试）。
          </p>
        </details>
      </template>
    </section>

    <!-- ③b T243：附加下载（MCP Server 等可选组件）。
         extraList 为空 / 缺失时**整块 v-if 掉** —— 不留空卡片；坏条目已在脚本里跳过。 -->
    <section v-if="!loading && !errorMsg && extraList.length" class="tool-dl__card">
      <h3 class="tool-dl__title">附加下载</h3>
      <p class="tool-dl__text">
        这些是<b>可选</b>的附加组件，不属于上面的采集工具本体，按需单独下载安装。
      </p>
      <ul class="tool-dl__extras">
        <li
          v-for="(item, idx) in extraList"
          :key="item.kind || item.url || idx"
          class="tool-dl__extra"
        >
          <div class="tool-dl__extraMain">
            <span class="tool-dl__extraName">{{ item.name }}</span>
            <span v-if="item.note" class="tool-dl__extraNote">{{ item.note }}</span>
          </div>
          <div class="tool-dl__extraSide">
            <span v-if="extraBytes(item)" class="tool-dl__extraSize">
              {{ formatHumanSize(extraBytes(item)) }}
            </span>
            <button
              v-if="extraHash(item)"
              type="button"
              class="tool-dl__copy"
              @click="copyExtraHash(item)"
            >
              {{ copiedExtra === extraKeyOf(item) ? '已复制' : '复制 sha256' }}
            </button>
            <!-- 刻意**不写 download 属性**：extras 的 name 是给人看的标题（"TSG MCP Server 免安装包…"），
                 不是文件名。写了 download 会让浏览器把它当落盘文件名，下出来一个没有 .zip 后缀的文件
                 （T243 实测：suggestedFilename 变成"…（含 Windows_macOS 安装脚本）"）。
                 不给 download，浏览器就用 URL 最后一段的真实文件名。 -->
            <a class="tool-dl__btn tool-dl__btn--sm" :href="item.url">
              下载
            </a>
          </div>
        </li>
      </ul>
    </section>

    <!-- ④ 怎么校验 sha256（有 setup 就把它排在最前） -->
    <section v-if="!loading && !errorMsg" class="tool-dl__card">
      <h3 class="tool-dl__title">怎么校验文件完整性（sha256）</h3>
      <p class="tool-dl__text">
        下载完成后，建议先校验文件没被篡改或截断，再运行。打开 PowerShell（按 Win 键输入 powershell），
        进入下载目录执行下面命令，把输出的哈希与对应值<b>逐字符比对</b>，完全一致才继续：
      </p>

      <div v-for="f in hashFiles" :key="f.kind" class="tool-dl__hashBlock">
        <div class="tool-dl__hashLabel">
          {{ kindLabel(f) }}（{{ f.name }}）
        </div>
        <pre class="tool-dl__code">Get-FileHash .\{{ f.name }} -Algorithm SHA256</pre>
        <div class="tool-dl__hashRow">
          <code class="tool-dl__hash">{{ f.sha256 }}</code>
          <button class="tool-dl__copy" type="button" @click="copyHash(f)">
            {{ copiedKey === f.kind ? '已复制' : '复制' }}
          </button>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.tool-dl {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* T215：协议握手状态条，三种状态用边框+底色区分，浅色主题下文字始终可读 */
.tool-dl__protocol {
  display: flex;
  flex-direction: column;
  gap: 2px;
  border: 1px solid #e7e5e4;
  background: #ffffff;
  border-radius: 10px;
  padding: 10px 14px;
  font-size: 13px;
  line-height: 1.6;
  color: #57534e;
}

.tool-dl__protocol--ready {
  border-color: #bbf7d0;
  background: #f0fdf4;
  color: #15803d;
}

.tool-dl__protocol--outdated {
  border-color: #fecaca;
  background: #fef2f2;
  color: #b91c1c;
}

.tool-dl__protocolDetail {
  font-size: 12px;
  opacity: 0.85;
  font-family: Consolas, Monaco, monospace;
  word-break: break-all;
}

.tool-dl__card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 18px 20px;
}

/* 推荐卡：橙色描边 + 极浅底色，和下面三张白卡区分开（不靠动效，答辩截图也能看出来） */
.tool-dl__card--hero {
  position: relative;
  border: 1px solid #fdba74;
  background: linear-gradient(180deg, #fff7ed 0%, #ffffff 68%);
  box-shadow: 0 6px 20px rgba(249, 115, 22, 0.1);
  padding: 20px 22px;
}

.tool-dl__heroHead {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}

.tool-dl__tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  background: linear-gradient(135deg, #f97316 0%, #ea580c 100%);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.tool-dl__heroTitle {
  font-size: 16px;
  font-weight: 700;
  color: #18181b;
  margin: 0;
}

.tool-dl__heroMeta {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 12px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 12px;
}

.tool-dl__name {
  font-family: Consolas, Monaco, monospace;
  font-size: 12px;
  color: #44403c;
  word-break: break-all;
}

.tool-dl__sep {
  color: #d6d3d1;
}

.tool-dl__perks {
  margin: 12px 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 13px;
  color: #57534e;
  line-height: 1.6;
}

.tool-dl__perks li::before {
  content: '✓';
  color: #16a34a;
  font-weight: 700;
  margin-right: 6px;
}

.tool-dl__warn {
  margin: 10px 0 0;
  padding: 8px 10px;
  border: 1px solid #fde68a;
  background: #fffbeb;
  border-radius: 8px;
  font-size: 12px;
  color: #92400e;
  line-height: 1.6;
}

.tool-dl__subTitle {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  margin: 14px 0 6px;
}

.tool-dl__fold {
  border-top: 1px dashed #e7e5e4;
  padding-top: 10px;
}

/* 推荐卡里的校验折叠区没有上边框（它跟着主按钮走） */
.tool-dl__fold--slim {
  border-top: 1px solid #fde68a;
  margin-top: 12px;
  padding-top: 8px;
}

.tool-dl__fold > summary,
.tool-dl__foldSummary {
  cursor: pointer;
  font-size: 12px;
  color: #78716c;
  line-height: 1.6;
  user-select: none;
}

.tool-dl__fold > summary:hover {
  color: #ea580c;
}

.tool-dl__fold[open] > summary {
  margin-bottom: 10px;
}

.tool-dl__fold > summary::-webkit-details-marker {
  color: #a8a29e;
}

.tool-dl__title {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 8px;
}

.tool-dl__text {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 8px;
}

.tool-dl__list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  color: #78716c;
  line-height: 1.9;
}

.tool-dl__actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  margin: 4px 0 8px;
}

.tool-dl__btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 18px;
  border-radius: 10px;
  background: linear-gradient(135deg, #f97316 0%, #ea580c 100%);
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  text-decoration: none;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
  box-shadow: 0 2px 8px rgba(249, 115, 22, 0.25);
}

.tool-dl__btn:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 14px rgba(249, 115, 22, 0.35);
  color: #fff;
}

/* 主按钮：比其它按钮更大更厚，一屏之内只有它是"该点的那个" */
.tool-dl__btn--hero {
  padding: 13px 32px;
  font-size: 15px;
  border-radius: 12px;
  box-shadow: 0 6px 18px rgba(234, 88, 12, 0.32);
}

.tool-dl__btn--hero:hover {
  box-shadow: 0 10px 26px rgba(234, 88, 12, 0.42);
}

/* Runtime 是手动路径的必装第一步，视觉上更高一级（深色） */
.tool-dl__btn--rt {
  background: linear-gradient(135deg, #1c1917 0%, #44403c 100%);
  box-shadow: 0 2px 8px rgba(28, 25, 23, 0.2);
}

.tool-dl__btn--rt:hover {
  box-shadow: 0 4px 14px rgba(28, 25, 23, 0.28);
}

.tool-dl__error {
  display: flex;
  flex-direction: column;
  gap: 4px;
  border: 1px solid #fecaca;
  background: #fef2f2;
  border-radius: 10px;
  padding: 12px 14px;
  font-size: 13px;
  color: #b91c1c;
  line-height: 1.6;
}

.tool-dl__errorDetail {
  font-size: 12px;
  color: #dc2626;
  font-family: Consolas, Monaco, monospace;
  word-break: break-all;
}

.tool-dl__errorHint {
  font-size: 12px;
  color: #b91c1c;
  opacity: 0.85;
}

.tool-dl__hashBlock {
  margin: 0 0 14px;
}

.tool-dl__hashLabel {
  font-size: 12px;
  font-weight: 600;
  color: #57534e;
  margin: 0 0 4px;
}

.tool-dl__code {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  padding: 10px 12px;
  font-size: 12px;
  color: #44403c;
  line-height: 1.7;
  overflow-x: auto;
  margin: 6px 0;
  font-family: Consolas, Monaco, monospace;
}

.tool-dl__hashRow {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tool-dl__hash {
  flex: 1;
  min-width: 0;
  background: #fafaf9;
  border: 1px dashed #d6d3d1;
  border-radius: 8px;
  padding: 8px 10px;
  font-size: 12px;
  color: #44403c;
  word-break: break-all;
  font-family: Consolas, Monaco, monospace;
}

.tool-dl__copy {
  flex-shrink: 0;
  border: 1px solid #e7e5e4;
  background: #fff;
  border-radius: 8px;
  padding: 7px 14px;
  font-size: 12px;
  color: #57534e;
  cursor: pointer;
  transition: all 0.15s ease;
}

.tool-dl__copy:hover {
  border-color: #f97316;
  color: #f97316;
}

/* T243：附加下载 —— 一行一条，左侧名称+说明，右侧体积/复制/下载。
   手机上（≤560px）右侧自动换行到下一行，不做横向滚动。 */
.tool-dl__extras {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tool-dl__extra {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 14px;
  border: 1px solid #f5f5f4;
  background: #fafaf9;
  border-radius: 10px;
}

.tool-dl__extraMain {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 200px;
  flex: 1;
}

.tool-dl__extraName {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  line-height: 1.5;
}

.tool-dl__extraNote {
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

.tool-dl__extraSide {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tool-dl__extraSize {
  font-size: 12px;
  color: #78716c;
  font-variant-numeric: tabular-nums;
}

/* 附加下载的按钮比主按钮小一号：它是可选路径，不该跟「立即下载」抢注意力 */
.tool-dl__btn--sm {
  padding: 6px 14px;
  font-size: 12px;
  border-radius: 8px;
  box-shadow: none;
}

.tool-dl__btn--sm:hover {
  box-shadow: 0 3px 10px rgba(249, 115, 22, 0.25);
}

.tool-dl__steps {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  color: #57534e;
  line-height: 1.8;
}

.tool-dl__steps li {
  margin-bottom: 6px;
}

.tool-dl__hint {
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
  margin: 8px 0 0;
}

@media (max-width: 560px) {
  .tool-dl__btn--hero {
    width: 100%;
    justify-content: center;
  }
}
</style>
