<script setup>
import { computed, onMounted, ref } from 'vue'

// T159：版本号 / 体积 / sha256 **不再硬编码**，改为运行时读 nginx 直出的静态清单
//   /downloads/latest.json（同目录还有两个 zip，见 E:\ds\downloads）。
//   ⇒ 发新版只做两件事：换 zip、改 latest.json；**前端不改代码、不重新构建**。
//
// ⚠️ 刻意**不保留任何兜底常量**：清单读不到就明确报错（"下载清单不可用"），
//   绝不回退到写死的旧版本号 —— 那正是 T159 的缺陷 B：页面说 1.1.0、服务器上却是
//   1.2.4，而且只给 App 不给 Runtime，用户装不起来。
const MANIFEST_URL = '/downloads/latest.json'

const manifest = ref(null)
const errorMsg = ref('')
const loading = ref(true)
const copiedKey = ref('')

const files = computed(() =>
  manifest.value && Array.isArray(manifest.value.files) ? manifest.value.files : []
)
const appFile = computed(() => files.value.find((f) => f && f.kind === 'app') || null)
const runtimeFile = computed(() => files.value.find((f) => f && f.kind === 'runtime') || null)

// 清单里 minRuntime 是可选的；缺了就退回"从 Runtime 文件名里取版本"，取不到就不显示这一句，
// 绝不写死一个数字。（正则只认 x.y.z，认不出返回空串 ⇒ 模板里 v-if 兜住）
const runtimeVersionText = computed(() => {
  const fromManifest = manifest.value && manifest.value.minRuntime
  if (typeof fromManifest === 'string' && fromManifest) return fromManifest
  const matched = ((runtimeFile.value && runtimeFile.value.name) || '').match(/(\d+\.\d+\.\d+)/)
  return matched ? matched[1] : ''
})

// 清单字段的有效性判定：缺任一必需字段就当作"清单不可用"，绝不猜默认值。
const isUsableFile = (f) =>
  !!f &&
  typeof f.name === 'string' && f.name.length > 0 &&
  typeof f.url === 'string' && f.url.length > 0 &&
  Number.isFinite(Number(f.size)) && Number(f.size) > 0 &&
  typeof f.sha256 === 'string' && /^[0-9a-f]{64}$/i.test(f.sha256)

const formatSize = (bytes) => {
  const n = Number(bytes)
  if (!Number.isFinite(n) || n <= 0) return ''
  if (n >= 1024 * 1024 * 1024) return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`
  return `${(n / 1024 / 1024).toFixed(1)} MB`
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
    manifest.value = data
  } catch (e) {
    // 失败即失败：清空清单 + 给明确文案，页面不渲染任何下载按钮（避免给错版本）
    // 这里只放**技术原因**，人话标题交给模板（否则会出现"…请联系管理员。…请联系管理员"重复两遍）
    manifest.value = null
    errorMsg.value = `拉取 ${MANIFEST_URL} 失败：${(e && e.message) || '未知错误'}`
  } finally {
    loading.value = false
  }
}

onMounted(loadManifest)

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
</script>

<template>
  <div class="tool-dl">
    <!-- ① 这是什么 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">这是什么</h3>
      <p class="tool-dl__text">
        <b>岗位采集 / 投稿工具</b>的 Windows 安装包。装好后可以在本机采集招聘网站的岗位，
        并一键投稿到本平台（对应「投稿岗位」）。数据只存在你自己电脑上。
      </p>
      <p class="tool-dl__text">
        它由<b>两个包</b>组成，缺一个都跑不起来：<b>运行环境（Runtime）</b>是内嵌 Python + Chromium +
        浏览器扩展，<b>应用（App）</b>是采集器源码与启动器。
        <b>先装 Runtime，再装 App</b>。
      </p>
      <ul class="tool-dl__list">
        <li>适用系统：Windows 10 及以上（64 位）</li>
        <li>磁盘剩余建议 ≥ 3 GB（Runtime 解压后约 700 MB，另需采集数据空间）</li>
        <li>
          包大小：运行环境约 {{ runtimeFile ? formatSize(runtimeFile.size) : '—' }}、
          应用约 {{ appFile ? formatSize(appFile.size) : '—' }}
        </li>
        <li>不需要自己装 Python、不需要自己装 Chrome（Runtime 里都带了）</li>
      </ul>
    </section>

    <!-- ② 下载 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">下载</h3>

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
        <p class="tool-dl__text">
          当前版本 <b>v{{ manifest.version }}</b><template v-if="runtimeVersionText">，最低要求运行环境
          <b>v{{ runtimeVersionText }}</b></template>。
        </p>
        <div class="tool-dl__actions">
          <a class="tool-dl__btn tool-dl__btn--rt" :href="runtimeFile.url" :download="runtimeFile.name">
            ① 下载运行环境 Runtime（{{ formatSize(runtimeFile.size) }}）
          </a>
          <a class="tool-dl__btn" :href="appFile.url" :download="appFile.name">
            ② 下载应用 App（{{ formatSize(appFile.size) }}）
          </a>
        </div>
        <p class="tool-dl__hint">
          文件名：<code>{{ runtimeFile.name }}</code>、<code>{{ appFile.name }}</code>。
          如果浏览器没有开始下载，请检查网络后重试；安装包由本站服务器直接提供。
        </p>
      </template>
    </section>

    <!-- ③ 怎么校验 sha256 -->
    <section v-if="!loading && !errorMsg" class="tool-dl__card">
      <h3 class="tool-dl__title">怎么校验文件完整性（sha256）</h3>
      <p class="tool-dl__text">
        下载完成后，建议先校验文件没被篡改或截断，再解压。打开 PowerShell（按 Win 键输入 powershell），
        进入下载目录执行下面命令，把输出的哈希与对应值<b>逐字符比对</b>，完全一致才继续：
      </p>

      <div v-for="f in [runtimeFile, appFile]" :key="f.kind" class="tool-dl__hashBlock">
        <div class="tool-dl__hashLabel">
          {{ f.kind === 'runtime' ? '运行环境 Runtime' : '应用 App' }}（{{ f.name }}）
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

    <!-- ④ 怎么安装（四步，先 Runtime 再 App） -->
    <section v-if="!loading && !errorMsg" class="tool-dl__card">
      <h3 class="tool-dl__title">怎么安装（四步，先 Runtime 再 App）</h3>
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
    </section>
  </div>
</template>

<style scoped>
.tool-dl {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.tool-dl__card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 18px 20px;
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

/* Runtime 是必装的第一步，视觉上更高一级（深色），App 用主色 */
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
</style>
