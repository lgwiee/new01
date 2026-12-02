<script setup>
/**
 * T128 后台「发布管理」：丢一个 zip 就更新安装包。
 *
 * 这一页存在的理由（用户原话）："在前端的后台做个窗口，我根本不会这个，
 * 到时候放个文件就更新安装包"。所以页面刻意做成"三个动作"：
 *   ① 拖包 → 自动上传（服务端校验 + 算 sha256 + 落盘）
 *   ② 写一句这次改了什么 → 点「重建清单」
 *   ③ 看历史表格确认新包在上面
 *
 * 页面**只负责把服务端那句原因原样显示成红条**（zip 能不能打开、包内 app-info
 * 有没有 version/minRuntime、版本有没有降级 —— 这些仍然只有服务端说了算）。
 *
 * <p>T145 起在**发请求之前**多加一道便宜的本地校验：文件名不符合规范 / 体积超限 /
 * 拖错了框，就地红字拦住，不再把 243MB 传完才等一个 400。
 * 它不构成"第二套规则"：正则由服务端 `/api/admin/release` 的 `limits.patterns`
 * 下发（就是 `ReleaseService` 里那两个 Pattern 的原文），前端只负责执行，
 * 见 `@/constants/release`。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { UploadFilled, Refresh, DocumentCopy, Box, Tickets } from '@element-plus/icons-vue'
import { getReleaseOverview, uploadReleasePackage, rebuildReleaseManifest, saveReleaseExtras } from '@/api/admin'
import { checkPackageFile } from '@/constants/release'

const loading = ref(false)
const overview = ref(null)
const loadError = ref('')

/** 允许版本降级（回滚）。默认关 —— 降级会让客户端更新到旧代码，必须是想清楚才勾。 */
const allowDowngrade = ref(false)

const notes = ref('')
const rebuilding = ref(false)
const rebuildError = ref('')
const rebuildResult = ref(null)

// ── T243：附加下载（写进下载页的 latest.json，不是 dist 里的 version.json）─────
//
// 为什么这一块是「先改草稿、最后一次保存」，而不是每动一下就发请求：
// 这份列表是有序的，整表覆盖是最不容易出错的语义（见 api/admin.js 的说明）。
// 草稿态还有个好处 —— 删错了不用去翻备份，点「放弃未保存改动」就回来了。
const extraDraft = ref([])
const extraDirty = ref(false)
const extraSaving = ref(false)
const extraError = ref('')

const emptyExtraForm = () => ({
  kind: '', name: '', url: '/downloads/', size: '', sha256: '', note: ''
})

const extraDialog = reactive({
  visible: false,
  index: -1, // -1 = 新增
  form: emptyExtraForm(),
  error: ''
})

/** 后端返回的行 → 草稿行（size 统一成字符串，避免 input 里出现 null / 0 的歧义）。 */
const toDraftRow = (row) => ({
  kind: row?.kind || '',
  name: row?.name || '',
  url: row?.url || '',
  size: row?.size === null || row?.size === undefined ? '' : String(row.size),
  sha256: row?.sha256 || '',
  note: row?.note || ''
})

/** 与后端同一套校验（后端才是权威；这里只是让错误在弹窗里当场出现，不用等一次往返）。 */
function validateExtra (row) {
  const kind = String(row.kind || '').trim()
  if (!kind) return 'kind 不能为空（唯一标识，如 mcp / mcp-wheel）'
  if (kind.length > 32) return 'kind 太长，上限 32 个字符'
  const name = String(row.name || '').trim()
  if (!name) return '名称不能为空'
  if (name.length > 200) return '名称太长，上限 200 个字符'
  const url = String(row.url || '').trim()
  if (!url) return '链接不能为空'
  if (url.startsWith('/downloads/')) {
    if (url.includes('..')) return '站内链接不能包含 ..（不能跳出 /downloads/）'
  } else if (!/^https?:\/\/[^\s]+$/i.test(url)) {
    return '链接必须是 /downloads/ 开头的站内路径，或 http(s):// 绝对地址'
  }
  const sha = String(row.sha256 || '').trim()
  if (sha && !/^[0-9a-f]{64}$/i.test(sha)) return 'sha256 必须是 64 位十六进制（可不填）'
  const size = String(row.size ?? '').trim()
  if (size && !/^\d+$/.test(size)) return '体积必须是非负整数（单位：字节，可不填）'
  return ''
}

function openExtraDialog (index) {
  extraDialog.index = typeof index === 'number' ? index : -1
  extraDialog.form = index >= 0 && extraDraft.value[index]
    ? { ...extraDraft.value[index] }
    : emptyExtraForm()
  extraDialog.error = ''
  extraDialog.visible = true
}

function submitExtraDialog () {
  const form = extraDialog.form
  const problem = validateExtra(form)
  if (problem) {
    extraDialog.error = problem
    return
  }
  // 同一份草稿里 kind 不许重复 —— 后端也会拒，但在这里说清"跟哪一条撞了"更有用
  const clash = extraDraft.value.findIndex((row, i) =>
    i !== extraDialog.index && String(row.kind || '').trim() === String(form.kind || '').trim())
  if (clash >= 0) {
    extraDialog.error = `kind「${String(form.kind).trim()}」已经用在第 ${clash + 1} 条上了，换一个`
    return
  }

  const next = toDraftRow({
    ...form,
    kind: String(form.kind).trim(),
    name: String(form.name).trim(),
    url: String(form.url).trim(),
    sha256: String(form.sha256 || '').trim().toLowerCase(),
    size: String(form.size ?? '').trim(),
    note: String(form.note || '').trim()
  })
  const rows = [...extraDraft.value]
  if (extraDialog.index >= 0) {
    rows[extraDialog.index] = next
  } else {
    rows.push(next)
  }
  extraDraft.value = rows
  extraDirty.value = true
  extraDialog.visible = false
}

function removeExtra (index) {
  const row = extraDraft.value[index]
  extraDraft.value = extraDraft.value.filter((_, i) => i !== index)
  extraDirty.value = true
  ElMessage.info(`已从草稿里移除「${row?.name || row?.kind || '未命名'}」，点「保存并生效」才真正写入`)
}

function resetExtraDraft () {
  extraDraft.value = (overview.value?.extras || []).map(toDraftRow)
  extraDirty.value = false
  extraError.value = ''
}

/** 草稿 → 请求体：空字段**不传**（后端把空字符串当"没给"，不传比传空更干净）。 */
function extraPayload () {
  return extraDraft.value.map((row) => {
    const item = {
      kind: String(row.kind).trim(),
      name: String(row.name).trim(),
      url: String(row.url).trim()
    }
    const size = String(row.size ?? '').trim()
    if (size) item.size = Number(size)
    const sha = String(row.sha256 || '').trim()
    if (sha) item.sha256 = sha.toLowerCase()
    const note = String(row.note || '').trim()
    if (note) item.note = note
    return item
  })
}

async function saveExtras () {
  extraSaving.value = true
  extraError.value = ''
  try {
    const rows = extraDraft.value
    for (let i = 0; i < rows.length; i++) {
      const problem = validateExtra(rows[i])
      if (problem) {
        extraError.value = `第 ${i + 1} 条：${problem}`
        ElMessage.error(extraError.value)
        return
      }
    }
    const res = await saveReleaseExtras(extraPayload())
    if (res && res.code === 200) {
      extraDirty.value = false
      ElMessage.success(res.data?.message || '附加下载已保存')
      // 用服务端回显覆盖草稿：它已经把 kind/name 去空格、sha256 转小写、空字段剔掉了，
      // 让页面显示的和磁盘上的一致，避免"页面看着是这样、curl 出来是那样"。
      extraDraft.value = (res.data?.extras || []).map(toDraftRow)
      await load()
    } else {
      extraError.value = res?.message || '保存失败（服务端未给出原因）'
      ElMessage.error(extraError.value)
    }
  } catch (e) {
    extraError.value = e?.response?.data?.message || e?.message || '保存失败'
    ElMessage.error(extraError.value)
  } finally {
    extraSaving.value = false
  }
}

const emptyUploadState = () => ({
  file: null, uploading: false, percent: 0, result: null, error: '', errorTitle: ''
})
const uploads = reactive({ app: emptyUploadState(), runtime: emptyUploadState() })

const manifest = computed(() => overview.value?.manifest || null)
const packages = computed(() => overview.value?.packages || [])
const pageWarnings = computed(() => overview.value?.warnings || [])
const limits = computed(() => overview.value?.limits || { maxAppSizeMb: 20, maxRuntimeSizeMb: 400 })

/** sha256 只显示前 12 位（和 version.json 里的写法对齐），完整值点复制拿。 */
const shortSha = (value) => (value ? String(value).slice(0, 12) : '-')

/**
 * T130：一次「上传 200」有两种结局，页面必须分开讲清楚。
 *
 * <p>T129 之后服务端会做同内容短路：dist 里那个包<b>一个字节都不动</b>（连 mtime 都不变），
 * 返回体里 written=false / unchanged=true。这时候再弹「已入库」是撒谎 ——
 * 用户会以为新版已经躺在那儿可以发了。「上传请求成功」和「真的写了文件」是两件事。
 *
 * <p>判据刻意不在这里复算：unchanged 的成立条件是「存在 + 大小相同 + sha256 相同」，
 * 那是服务端的事（见 ReleaseService 上传落盘那段）。前端一旦也写一套
 * （比如拿 replaced 或 warnings 反推），两边口径迟早对不上，而这是真要发出去的包。
 *
 * <p>兜底：老后端没有这两个字段时一律按「已写入」显示 —— 宁可回到旧文案，
 * 也不能把一次真的写入说成"没写"。
 *
 * @param result /api/admin/release/upload 返回的 data（可能为 null）
 * @returns {{ type: string, title: string, description: string } | null}
 */
function resultProps (result) {
  if (!result) return null
  // 后端 message 始终是那句人话结论（「已写入 xxx」/「内容一致，已跳过写入」），照抄显示，
  // 不在这里另写一套措辞 —— 文案改一处够改了，别逼自己在两个工程里同步改。
  const tail = result.message ? ` · ${result.message}` : ''
  if (result.unchanged === true) {
    return {
      type: 'info',
      title: `${result.fileName} 内容一致，未写入`,
      description: `dist 里已有相同内容的包（sha256 相同），本次没有改动任何文件`
        + ` · version ${result.version} · sha256 ${result.sha256Prefix}…${tail}`
    }
  }
  return {
    type: 'success',
    title: `${result.fileName} 已写入`,
    description: `version ${result.version} · ${result.sizeText} · sha256 ${result.sha256Prefix}…${tail}`
  }
}

/** 两个上传区各算一份结果：避免在模板里把同一个函数对着一个对象调三次。 */
const uploadResults = computed(() => ({
  app: resultProps(uploads.app.result),
  runtime: resultProps(uploads.runtime.result)
}))

const manifestRows = computed(() => {
  const m = manifest.value
  if (!m) return []
  return [
    { label: '版本 version', value: m.version || '-', copy: false },
    { label: '最低 Runtime minRuntime', value: m.minRuntime || '-', copy: false },
    { label: 'App 包 sha256', value: shortSha(m.appSha256), full: m.appSha256, copy: true },
    { label: 'Runtime 包 sha256', value: shortSha(m.runtimeSha256), full: m.runtimeSha256, copy: true }
  ]
})

const formatSize = (bytes) => {
  if (bytes === null || bytes === undefined || bytes < 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

const formatTime = (iso) => {
  if (!iso) return '-'
  // 后端给的是带时区的 ISO 串（2026-10-26T21:45:21+08:00），直接切出来给人看即可，
  // 不 new Date() 再格式化 —— 那会按浏览器时区重新换算，跨时区调试时看起来像"时间不对"。
  return String(iso).replace('T', ' ').slice(0, 19)
}

async function load () {
  loading.value = true
  loadError.value = ''
  try {
    const res = await getReleaseOverview()
    if (res && res.code === 200) {
      overview.value = res.data
      // 有未保存的改动就别拿服务端数据盖掉它 —— 点一下「刷新」把手打的几条冲没了，
      // 是这类页面最招人骂的行为。想重新拉，先点「放弃未保存改动」。
      if (!extraDirty.value) {
        extraDraft.value = (res.data?.extras || []).map(toDraftRow)
      }
    } else {
      loadError.value = res?.message || '接口未返回数据，或当前身份无权访问 /api/admin/release'
    }
  } catch (e) {
    loadError.value = e?.response?.data?.message || e?.message || '加载发布信息失败'
  } finally {
    loading.value = false
  }
}

/** 复制：优先 Clipboard API（127.0.0.1 / https 才算安全上下文），否则退回 execCommand。 */
async function copyText (text, label) {
  const value = String(text || '')
  if (!value) return
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(value)
    } else {
      const area = document.createElement('textarea')
      area.value = value
      area.style.position = 'fixed'
      area.style.opacity = '0'
      document.body.appendChild(area)
      area.select()
      document.execCommand('copy')
      document.body.removeChild(area)
    }
    ElMessage.success(`${label} 已复制`)
  } catch (e) {
    ElMessage.warning('复制失败，请手动选中复制')
  }
}

/**
 * 选中文件 → **先本地校验，通过了才上传**。
 *
 * <p>T145：上一版只有"是不是 .zip"这一道，于是把 243.7MB 的 Runtime 包拖进 App 框时，
 * 页面老老实实把整包传完，才由服务端回 400（大小超限）/版本校验失败。
 * 用户看到的是"传到 99% 然后红了" —— 慢，而且提示是服务端视角的。
 *
 * <p>现在 drop / 点选的一瞬间就判定：名字不合规、体积超限、拖错框 → 直接在那框里
 * 显示红字，`doUpload` 根本不会被调用（网络面板里没有 upload 请求）。
 * 判定用的正则来自服务端下发的 `limits.patterns`，见 `@/constants/release`。
 */
function onPick (kind, uploadFile) {
  const raw = uploadFile?.raw
  if (!raw) return
  const state = uploads[kind]
  // 新一轮选择先清干净：否则"上一轮成功"的绿条会和"这一轮被拒"的红条同时挂在页面上
  state.file = raw
  state.result = null
  state.error = ''
  state.errorTitle = ''
  state.percent = 0

  const verdict = checkPackageFile(kind, raw, limits.value)
  if (!verdict.ok) {
    // ★ 这里**不调用 doUpload**：被拦下的文件一个字节都不发出去
    state.error = verdict.message
    state.errorTitle = '文件没通过前置校验（没有上传）'
    ElMessage.error(verdict.message)
    return
  }
  doUpload(kind)
}

async function doUpload (kind) {
  const state = uploads[kind]
  if (!state.file || state.uploading) return

  const form = new FormData()
  form.append('kind', kind)
  form.append('file', state.file)
  form.append('allowDowngrade', String(allowDowngrade.value))

  state.uploading = true
  state.percent = 0
  state.error = ''
  try {
    const res = await uploadReleasePackage(form, (event) => {
      if (event.total) {
        // 留 1% 给服务端算 sha256 + 原子改名，避免"100% 了怎么还没好"
        state.percent = Math.min(99, Math.round((event.loaded / event.total) * 100))
      }
    })
    if (res && res.code === 200) {
      // 先收进度条再谈结果：written 还是 unchanged，上传这一步都是真的走完了，
      // 停在 99% 会让人以为请求还在飞。
      state.percent = 100
      state.result = res.data
      // 右上角那句提示也跟着分态 —— 否则正文是蓝条「未写入」，角标还写着「已入库」
      const outcome = resultProps(res.data)
      if (outcome.type === 'info') {
        ElMessage.info(outcome.title)
      } else {
        ElMessage.success(outcome.title)
      }
      await load()
    } else {
      // T145：被拒时把进度条收掉（percent 归 0），别让它停在 99% 让人以为"还在传"
      state.percent = 0
      state.errorTitle = '上传被拒绝'
      state.error = res?.message || '上传失败（服务端未给出原因）'
    }
  } catch (e) {
    // 校验失败（App 包超 20MB、版本号不是数字…）在服务端是**真 HTTP 400**，
    // body 里同时带 code=400 + 那句原因 —— 改前它一定落进这个 catch。
    //
    // ⚠️ T170 之后这条路径变了：api/request.js 的响应拦截器对"HTTP ≥400 但响应体带
    // code:number"的响应会 resolve 出去（保持 82 处 code===200 的调用方不用改），
    // 所以 400 现在走上面那个 else 分支（读 res.message），**进不了这里**。
    // 这个 catch 保留给"响应体里根本没有 code"的失败：nginx 502、断网、超时、
    // 以及 Tomcat 层直接掐断/返回 413 的那类。删掉它会把这些情况变成静默无提示。
    state.percent = 0
    state.errorTitle = '上传被拒绝'
    state.error = e?.response?.data?.message || e?.message || '上传失败'
  } finally {
    state.uploading = false
  }
}

async function rebuild () {
  rebuilding.value = true
  rebuildError.value = ''
  rebuildResult.value = null
  try {
    const res = await rebuildReleaseManifest(notes.value)
    if (res && res.code === 200) {
      rebuildResult.value = res.data
      notes.value = ''
      ElMessage.success(`清单已重建：version ${res.data?.manifest?.version || '-'}`)
      await load()
    } else {
      rebuildError.value = res?.message || '重建清单失败'
    }
  } catch (e) {
    rebuildError.value = e?.response?.data?.message || e?.message || '重建清单失败'
  } finally {
    rebuilding.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="release-manager">
    <div class="release-manager__header">
      <div>
        <h1 class="release-manager__title">发布管理</h1>
        <p class="release-manager__subtitle">
          把 App / Runtime 的 zip 拖进对应的框，服务端会校验、算 sha256、落盘；写完说明再点「重建清单」，
          客户端下次启动就能收到更新
        </p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
    </div>

    <!-- 页面级告警：目录不存在 / 缺 version.json / minRuntime 与 Runtime 版本不一致 … -->
    <div v-if="loadError" class="release-manager__alerts">
      <el-alert type="error" :closable="false" show-icon :title="loadError"
        description="先确认 admin-service（8085）在线、当前账号是管理员；接口是 /api/admin/release" />
    </div>
    <div v-else-if="pageWarnings.length" class="release-manager__alerts">
      <el-alert
        v-for="(warn, idx) in pageWarnings"
        :key="`warn-${idx}`"
        type="warning"
        :closable="false"
        show-icon
        :title="warn"
      />
    </div>

    <!-- ① 当前清单 -->
    <div class="release-manager__card">
      <div class="release-manager__cardTitle">
        <el-icon><Tickets /></el-icon>
        当前清单 version.json
        <span v-if="overview?.distDir" class="release-manager__cardHint">{{ overview.distDir }}</span>
      </div>

      <div v-if="loading && !overview" class="release-manager__empty">加载中…</div>
      <div v-else-if="!manifest" class="release-manager__empty">
        还没有清单。落完两个包之后点下面的「重建清单」就会生成。
      </div>
      <template v-else>
        <div class="release-manager__metrics">
          <div v-for="row in manifestRows" :key="row.label" class="release-manager__metric">
            <span class="release-manager__metricLabel">{{ row.label }}</span>
            <span class="release-manager__metricValue">
              <code>{{ row.value }}</code>
              <el-button
                v-if="row.copy"
                text
                size="small"
                :icon="DocumentCopy"
                @click="copyText(row.full, row.label)"
              />
            </span>
          </div>
        </div>
        <div class="release-manager__meta">
          <span>channel <code>{{ manifest.channel || '-' }}</code></span>
          <span>api_version <code>{{ manifest.api_version || '-' }}</code></span>
          <span>生成于 <code>{{ formatTime(manifest.built_at) }}</code></span>
          <span>说明 <code>{{ (manifest.notes || []).length }}</code> 条</span>
        </div>
      </template>
    </div>

    <!-- ② 上传 -->
    <div class="release-manager__card">
      <div class="release-manager__cardTitle">
        <el-icon><Box /></el-icon>
        上传安装包
        <span class="release-manager__cardHint">
          上限：App ≤ {{ limits.maxAppSizeMb }} MB，Runtime ≤ {{ limits.maxRuntimeSizeMb }} MB
        </span>
      </div>

      <div class="release-manager__downgrade">
        <el-checkbox v-model="allowDowngrade">
          允许降级版本（回滚用；勾上才会接受比现有版本低的包）
        </el-checkbox>
      </div>

      <div class="release-manager__drops">
        <div v-for="zone in [
          { kind: 'app', title: 'App 包', pattern: 'TSG-UserTool-App-<x.y.z>.zip', max: limits.maxAppSizeMb },
          { kind: 'runtime', title: 'Runtime 包', pattern: 'TSG-UserTool-Runtime-<x.y.z>.zip', max: limits.maxRuntimeSizeMb }
        ]" :key="zone.kind" class="release-manager__drop">
          <div class="release-manager__dropTitle">{{ zone.title }}</div>
          <el-upload
            class="release-upload"
            drag
            action="#"
            accept=".zip"
            :auto-upload="false"
            :show-file-list="false"
            :disabled="uploads[zone.kind].uploading"
            :on-change="(file) => onPick(zone.kind, file)"
          >
            <el-icon class="release-upload__icon"><UploadFilled /></el-icon>
            <div class="release-upload__text">把 zip 拖到这里，或<em>点击选择</em></div>
            <div class="release-upload__hint">{{ zone.pattern }}，≤ {{ zone.max }} MB</div>
          </el-upload>

          <div v-if="uploads[zone.kind].file" class="release-manager__file">
            <span class="release-manager__fileName">{{ uploads[zone.kind].file.name }}</span>
            <span class="release-manager__fileSize">{{ formatSize(uploads[zone.kind].file.size) }}</span>
          </div>
          <!-- 进度条三种态：上传中(蓝) / 成功(绿) / 被拒(红)。
               T145：被拒时 percent 直接归 0（进度条整条收起），不再停在 99% 装作"还在传"。
               红色说明由下面那条 el-alert 负责，比一条卡住的进度条更清楚。 -->
          <el-progress
            v-if="uploads[zone.kind].uploading || uploads[zone.kind].percent > 0"
            :percentage="uploads[zone.kind].percent"
            :status="uploads[zone.kind].result ? 'success' : (uploads[zone.kind].error ? 'exception' : undefined)"
            :stroke-width="8"
            class="release-manager__progress"
          />

          <!-- 上传结果三态：真写入(绿) / 内容一致未写入(蓝) / 被拒(红)。
               蓝条是 T130 加的：T129 起「上传成功」不再等于「写进了 dist」，
               把这两种结局都染成绿的，用户没法从页面上判断自己那份包到底有没有落地。
               这里的 type / 标题 / 正文全部来自后端的 written、unchanged、message，页面不自作主张。 -->
          <el-alert
            v-if="uploadResults[zone.kind]"
            class="release-manager__result"
            :type="uploadResults[zone.kind].type"
            :closable="false"
            show-icon
            :title="uploadResults[zone.kind].title"
            :description="uploadResults[zone.kind].description"
          />
          <el-alert
            v-for="(warn, idx) in (uploads[zone.kind].result?.warnings || [])"
            :key="`up-warn-${zone.kind}-${idx}`"
            class="release-manager__result"
            type="warning"
            :closable="false"
            show-icon
            :title="warn"
          />
          <el-alert
            v-if="uploads[zone.kind].error"
            class="release-manager__result"
            type="error"
            :closable="false"
            show-icon
            :title="uploads[zone.kind].errorTitle || '上传被拒绝'"
            :description="uploads[zone.kind].error"
          />
        </div>
      </div>
    </div>

    <!-- ③ 重建清单 -->
    <div class="release-manager__card">
      <div class="release-manager__cardTitle">
        <el-icon><Refresh /></el-icon>
        重建清单
        <span class="release-manager__cardHint">
          与 <code>刷新发布清单.ps1 -Apply</code> 同一套逻辑：按 dist 里最新的 App / Runtime 重写 version.json
        </span>
      </div>

      <el-input
        v-model="notes"
        type="textarea"
        :rows="3"
        maxlength="500"
        show-word-limit
        placeholder="这次改了什么（可空）。会作为第 1 条写进 version.json 的 notes，旧说明不会丢"
      />
      <div class="release-manager__actions">
        <el-button type="primary" :icon="Refresh" :loading="rebuilding" @click="rebuild">
          重建清单
        </el-button>
        <span class="release-manager__hint">重建前会自动把旧清单备份成 version.json.bak-时间戳</span>
      </div>

      <el-alert
        v-if="rebuildResult"
        class="release-manager__result"
        type="success"
        :closable="false"
        show-icon
        :title="`已写入 version.json：version ${rebuildResult.manifest?.version || '-'}，说明共 ${rebuildResult.notesTotal} 条`"
        :description="`新增 ${(rebuildResult.notesAdded || []).length} 条；备份 ${rebuildResult.backupName || '（原来没有清单，未备份）'}`"
      />
      <el-alert
        v-for="(warn, idx) in (rebuildResult?.warnings || [])"
        :key="`rb-warn-${idx}`"
        class="release-manager__result"
        type="warning"
        :closable="false"
        show-icon
        :title="warn"
      />
      <el-alert
        v-if="rebuildError"
        class="release-manager__result"
        type="error"
        :closable="false"
        show-icon
        title="重建清单失败"
        :description="rebuildError"
      />
    </div>

    <!-- ③b T243：附加下载（写进下载页的 latest.json，不是 dist 里的 version.json） -->
    <div class="release-manager__card">
      <div class="release-manager__cardTitle">
        <el-icon><DocumentCopy /></el-icon>
        附加下载
        <span class="release-manager__cardHint">
          写进 <code>{{ overview?.webManifest || 'latest.json' }}</code>
        </span>
      </div>

      <p class="release-manager__note">
        MCP Server 这类<b>不属于 App / Runtime / Setup</b> 的安装包放这里，会显示在用户端下载页的
        「附加下载」区块。
        <b>换版本只改这里的链接，不用重新构建前端</b>——下载页每次打开都重新拉这份清单。
      </p>

      <el-table
        :data="extraDraft"
        size="small"
        :border="false"
        empty-text="还没有附加下载。点下面的「新增一条」"
      >
        <el-table-column prop="name" label="名称" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.name || '（未命名）' }}
            <div v-if="row.note" class="release-manager__extraNote">{{ row.note }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="kind" label="kind" width="110">
          <template #default="{ row }">
            <code class="release-manager__shaCell">{{ row.kind || '-' }}</code>
          </template>
        </el-table-column>
        <el-table-column prop="url" label="链接" min-width="240" show-overflow-tooltip>
          <template #default="{ row }">
            <code class="release-manager__shaCell">{{ row.url || '-' }}</code>
          </template>
        </el-table-column>
        <el-table-column label="体积" width="100">
          <template #default="{ row }">
            {{ row.size === '' || row.size === null ? '-' : formatSize(Number(row.size)) }}
          </template>
        </el-table-column>
        <el-table-column label="sha256" width="140">
          <template #default="{ row }">
            <code class="release-manager__shaCell">{{ row.sha256 ? shortSha(row.sha256) : '-' }}</code>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ $index }">
            <el-button text size="small" @click="openExtraDialog($index)">编辑</el-button>
            <el-button text size="small" type="danger" @click="removeExtra($index)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="release-manager__actions">
        <el-button :icon="DocumentCopy" @click="openExtraDialog(-1)">新增一条</el-button>
        <el-button
          type="primary"
          :loading="extraSaving"
          :disabled="!extraDirty"
          @click="saveExtras"
        >
          保存并生效
        </el-button>
        <el-button v-if="extraDirty" text @click="resetExtraDraft">放弃未保存改动</el-button>
        <span v-if="extraDirty" class="release-manager__dirty">有未保存的改动（还没写进清单）</span>
        <span v-else class="release-manager__hint">
          保存时会先把旧清单备份成 <code>latest.json.bak-时间戳</code>
        </span>
      </div>

      <el-alert
        v-if="extraError"
        class="release-manager__result"
        type="error"
        :closable="false"
        show-icon
        title="保存失败"
        :description="extraError"
      />

      <el-dialog
        v-model="extraDialog.visible"
        :title="extraDialog.index >= 0 ? '编辑附加下载' : '新增附加下载'"
        width="600px"
        append-to-body
      >
        <el-form label-width="86px" label-position="right">
          <el-form-item label="kind" required>
            <el-input v-model="extraDialog.form.kind" placeholder="唯一标识，如 mcp / mcp-wheel" />
          </el-form-item>
          <el-form-item label="名称" required>
            <el-input v-model="extraDialog.form.name" placeholder="下载页上显示的名字" />
          </el-form-item>
          <el-form-item label="链接" required>
            <el-input
              v-model="extraDialog.form.url"
              placeholder="/downloads/xxx.zip 或 https://example.com/xxx.zip"
            />
            <div class="release-manager__fieldHint">
              只接受 <code>/downloads/</code> 下的站内路径，或 <code>http(s)://</code> 绝对地址
            </div>
          </el-form-item>
          <el-form-item label="体积">
            <el-input v-model="extraDialog.form.size" placeholder="字节数，可空" />
            <div class="release-manager__fieldHint">可空。填了就显示在下载页上（例：20155）</div>
          </el-form-item>
          <el-form-item label="sha256">
            <el-input v-model="extraDialog.form.sha256" placeholder="64 位十六进制，可空" />
            <div class="release-manager__fieldHint">可空。给了就必须是 64 位十六进制，下载页会显示复制按钮</div>
          </el-form-item>
          <el-form-item label="说明">
            <el-input
              v-model="extraDialog.form.note"
              type="textarea"
              :rows="2"
              maxlength="200"
              show-word-limit
              placeholder="一句话说明，可空（例：解压后跑 install-mcp.ps1）"
            />
          </el-form-item>
        </el-form>
        <el-alert
          v-if="extraDialog.error"
          type="error"
          :closable="false"
          show-icon
          :title="extraDialog.error"
        />
        <template #footer>
          <el-button @click="extraDialog.visible = false">取消</el-button>
          <el-button type="primary" @click="submitExtraDialog">
            {{ extraDialog.index >= 0 ? '保存到草稿' : '添加到草稿' }}
          </el-button>
        </template>
      </el-dialog>
    </div>

    <!-- ④ 历史记录 -->
    <div class="release-manager__card release-manager__card--table">
      <div class="release-manager__cardTitle">
        <el-icon><Box /></el-icon>
        dist 里的包
        <span class="release-manager__cardHint">按修改时间倒序 · 共 {{ packages.length }} 个</span>
      </div>
      <el-table :data="packages" size="small" :border="false" empty-text="dist 里还没有包">
        <el-table-column prop="name" label="包名" min-width="260" show-overflow-tooltip />
        <el-table-column prop="kind" label="类型" width="90">
          <template #default="{ row }">
            <el-tag :type="row.kind === 'app' ? 'warning' : 'info'" size="small" effect="plain">
              {{ row.kind === 'app' ? 'App' : 'Runtime' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="version" label="版本" width="90" />
        <el-table-column prop="sizeText" label="大小" width="110" />
        <el-table-column label="修改时间" width="180">
          <template #default="{ row }">{{ formatTime(row.lastModified) }}</template>
        </el-table-column>
        <el-table-column label="sha256" width="150">
          <template #default="{ row }">
            <code class="release-manager__shaCell">{{ row.sha256Prefix }}</code>
          </template>
        </el-table-column>
        <el-table-column prop="sha256Source" label="指纹来源" width="110">
          <template #default="{ row }">
            <span class="release-manager__source">{{ row.sha256Source }}</span>
          </template>
        </el-table-column>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.release-manager {
  max-width: 1180px;
}

.release-manager__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}

.release-manager__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.release-manager__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
  max-width: 720px;
  line-height: 1.6;
}

.release-manager__alerts {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 20px;
}

.release-manager__card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 20px;
  margin-bottom: 20px;
}

.release-manager__card--table {
  padding: 20px 0 0;
  overflow: hidden;
}

.release-manager__card--table .release-manager__cardTitle {
  padding: 0 20px;
}

.release-manager__cardTitle {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
  margin-bottom: 16px;
}

.release-manager__cardHint {
  margin-left: auto;
  font-size: 12px;
  font-weight: 400;
  color: #a8a29e;
}

.release-manager__cardHint code {
  background: #f5f5f4;
  border-radius: 4px;
  padding: 1px 5px;
  font-size: 12px;
  color: #57534e;
}

.release-manager__empty {
  font-size: 13px;
  color: #a8a29e;
  padding: 8px 0;
}

.release-manager__metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
}

.release-manager__metric {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px 14px;
  background: #fafaf9;
  border: 1px solid #f5f5f4;
  border-radius: 10px;
}

.release-manager__metricLabel {
  font-size: 12px;
  color: #a8a29e;
}

.release-manager__metricValue {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
}

.release-manager__metricValue code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 14px;
}

.release-manager__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 18px;
  margin-top: 14px;
  font-size: 12px;
  color: #78716c;
}

.release-manager__meta code {
  color: #57534e;
}

.release-manager__downgrade {
  margin-bottom: 14px;
}

.release-manager__drops {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 16px;
}

.release-manager__dropTitle {
  font-size: 13px;
  font-weight: 600;
  color: #57534e;
  margin-bottom: 8px;
}

.release-upload :deep(.el-upload-dragger) {
  padding: 26px 16px;
  border-radius: 10px;
  border-color: #e7e5e4;
  background: #fafaf9;
}

.release-upload :deep(.el-upload-dragger:hover) {
  border-color: #f97316;
}

.release-upload__icon {
  font-size: 30px;
  color: #d6d3d1;
  margin-bottom: 6px;
}

.release-upload__text {
  font-size: 13px;
  color: #57534e;
}

.release-upload__text em {
  color: #ea580c;
  font-style: normal;
}

.release-upload__hint {
  margin-top: 4px;
  font-size: 12px;
  color: #a8a29e;
}

.release-manager__file {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 10px;
  font-size: 13px;
  color: #57534e;
}

.release-manager__fileName {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.release-manager__fileSize {
  color: #a8a29e;
  flex-shrink: 0;
}

.release-manager__progress {
  margin-top: 10px;
}

.release-manager__result {
  margin-top: 10px;
}

.release-manager__actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 14px;
}

.release-manager__hint {
  font-size: 12px;
  color: #a8a29e;
}

.release-manager__hint code,
.release-manager__note code,
.release-manager__fieldHint code {
  background: #f5f5f4;
  border-radius: 4px;
  padding: 1px 5px;
  font-size: 12px;
  color: #57534e;
}

/* T243：附加下载区块的说明文字 —— 这段是工单要求的"换版本只改链接"，要看得清 */
.release-manager__note {
  margin: -4px 0 14px;
  padding: 10px 12px;
  background: #fafaf9;
  border: 1px solid #f5f5f4;
  border-radius: 8px;
  font-size: 12px;
  color: #57534e;
  line-height: 1.7;
}

.release-manager__extraNote {
  margin-top: 2px;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

.release-manager__dirty {
  font-size: 12px;
  font-weight: 600;
  color: #ea580c;
}

.release-manager__fieldHint {
  margin-top: 4px;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

.release-manager__shaCell {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  color: #57534e;
}

.release-manager__source {
  font-size: 12px;
  color: #a8a29e;
}
</style>
