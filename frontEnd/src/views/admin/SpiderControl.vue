<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { Promotion, VideoPause, RefreshRight, Monitor, VideoPlay, DataAnalysis } from '@element-plus/icons-vue'
import { startSpider, stopSpider, getTaskList, checkCollectorHealth, startCollector, getDataQuality, submitJdBackfill, getJdBackfillTask, getCrawlBudget } from '@/api/admin'
import { loadCollectErrorDict, resolveCollectError } from '@/utils/collectError'
// T190: 来源显示名统一到 utils/jobDisplay.js
import { sourceLabelForSpider as sourceLabel } from '@/utils/jobDisplay'

const form = ref({
  query: 'Java开发',
  city: '长沙',
  // T101：入参从「页数」改成「条数」。30 是后端约定
  // （两个都不传时的默认值），这里显式给上，避免"页面默认值"和"服务端默认值"两套。
  count: 30,
  platform: 'zhipin',
  // T108：带 JD 采集。默认关 —— BOSS 列表页不带 JD，补正文要逐条打详情，
  // 每页 15 条约多花 1–2 分钟，而且多一次详情就多一次撞风控的机会。
  withDetail: false
})

/**
 * T108：只有 BOSS 能带 JD。
 * 智联的检索响应自带正文（不用补），猎聘走原始 JSON 兜底 —— 给它们开这个开关，
 * 采集端会回 aborted，后端也会直接 400 拒掉。所以切到非 BOSS 平台时自动关掉，
 * 而不是让用户带着一个已经失效的开关去点"启动采集"。
 */
watch(
  () => form.value.platform,
  (platform) => {
    if (platform !== 'zhipin') form.value.withDetail = false
  }
)

/** 开关是否可用（仅 BOSS 平台） */
const jdSwitchEnabled = computed(() => form.value.platform === 'zhipin')

/**
 * 各平台单页条数 —— **必须与后端 CrawlTaskServiceImpl#PLATFORM_PAGE_SIZE 保持一致**。
 *
 * 来历（不是估的）：BOSS 列表页固定 15 条；智联 zhilian_client.py:297 默认 20；
 * 猎聘 liepin_client.py:137 默认 40。
 *
 * 前端之所以要复制一份：换算提示要在输入框下面就跟着变（用户切平台立刻看到"≈ 2 页"），
 * 为这一句话单开一个接口不划算。改后端那张表时记得回来改这里。
 */
const PAGE_SIZE_BY_PLATFORM = { zhipin: 15, zhilian: 20, liepin: 40 }
const PAGE_SIZE_FALLBACK = 15
const MAX_PAGES = 5
const MAX_COUNT = 100

// T88-J：采集平台下拉。value 与采集端 /api/jobs/search?platform= 对齐，
// 默认 zhipin（BOSS 直聘），保持旧行为。
const platformOptions = [
  { label: 'BOSS 直聘', value: 'zhipin' },
  { label: '智联招聘', value: 'zhilian' },
  { label: '猎聘', value: 'liepin' }
]

const starting = ref(false)
const loading = ref(false)
const tasks = ref([])
let timer = null

const runningTasks = computed(() => tasks.value.filter(t => t.status === 0))

const STATUS_MAP = {
  0: { text: '运行中', type: 'warning' },
  1: { text: '成功', type: 'success' },
  2: { text: '失败', type: 'danger' },
  3: { text: '已停止', type: 'info' }
}

const statusOf = (status) => STATUS_MAP[status] || { text: '未知', type: 'info' }

/** 平台文案（2026-10-21：任务列表要能看出抓的是哪个站）。 */
const platformLabel = (p) => ({ zhipin: 'BOSS', zhilian: '智联', liepin: '猎聘' }[p] || p || '-')

// ── T101：条数 ↔ 页数 的实时换算 ─────────────────────────────────────
/** 当前选中平台的单页条数 */
const currentPageSize = computed(
  () => PAGE_SIZE_BY_PLATFORM[form.value.platform] || PAGE_SIZE_FALLBACK
)

/**
 * 目标条数会跑几页。
 * 算法与后端 pagesFor 一致：向上取整、上限 5 页。
 * 这里算出来的值同时用于两处：输入框下方的换算提示、提交时带的兼容字段 pages。
 */
const plannedPages = computed(() => {
  const target = Number(form.value.count) || 1
  const need = Math.ceil(target / currentPageSize.value)
  return Math.max(1, Math.min(need, MAX_PAGES))
})

/** 输入框下方的换算提示：`≈ 3 页 · 猎聘 单页 40 条 · 每页间隔 3–5 秒` */
const countHint = computed(
  () => `≈ ${plannedPages.value} 页 · ${platformLabel(form.value.platform)} 单页 ${currentPageSize.value} 条 · 每页间隔 3–5 秒`
)

/** 「单次最多 5 页」折算成各平台条数，写进说明里，让"上限从哪来"可核对 */
const maxByPlatformText = computed(() =>
  platformOptions
    .map((opt) => `${platformLabel(opt.value)}约 ${MAX_PAGES * (PAGE_SIZE_BY_PLATFORM[opt.value] || PAGE_SIZE_FALLBACK)} 条`)
    .join(' / ')
)

const fmtTime = (value) => (value ? String(value).replace('T', ' ').substring(0, 19) : '-')

const pickError = (e, fallback) => e?.response?.data?.message || e?.message || fallback

// ── T89：采集端环境检查 / 启动采集端 ──────────────────────────────────
// 背景：task 47 因采集端 8000 没起而失败，页面上只有一个"失败"红标，
// 管理员无从知道该先把采集端拉起来。这两个按钮把"探测 + 拉起"搬进页面。
const healthLoading = ref(false)
const startLoading = ref(false)
/** 最近一次探测/启动的结果：{up, version, platforms, reason, note, logFile...} */
const collectorHealth = ref(null)

const PLATFORM_CN = { zhipin: 'BOSS', zhilian: '智联', liepin: '猎聘', boss: 'BOSS' }

const healthPlatformsText = computed(() => {
  const list = collectorHealth.value?.platforms
  if (!Array.isArray(list) || !list.length) return ''
  return list.map((p) => PLATFORM_CN[p] || p).join(' / ')
})

const handleHealthCheck = async () => {
  healthLoading.value = true
  try {
    const res = await checkCollectorHealth()
    if (res.code === 200) {
      collectorHealth.value = res.data
    } else {
      ElMessage.error(res.message || '环境检查失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '环境检查失败'))
  } finally {
    healthLoading.value = false
  }
}

const handleStartCollector = async () => {
  startLoading.value = true
  try {
    // 后端最长轮询 60s（admin.js 里这个请求的超时已放大到 90s），按钮全程 loading
    const res = await startCollector()
    if (res.code === 200) {
      collectorHealth.value = res.data
      if (res.data?.up) {
        ElMessage.success('采集端已上线')
      } else {
        ElMessage.warning(res.data?.note || '采集端未能上线，请检查启动日志')
      }
    } else {
      ElMessage.error(res.message || '启动采集端失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '启动采集端失败'))
  } finally {
    startLoading.value = false
  }
}

/**
 * T89：失败原因是"采集端根本没起"时，在列表里直接给行动指引，
 * 而不是只留一个悬停才能看到原因的红"失败"。
 * 采集端未启动时错误信息里带 "Connection refused" 或指向 8000 端口。
 */
const looksLikeCollectorDown = (row) =>
  row.status === 2 && /connection refused|:8000|\b8000\b/i.test(row.errorMessage || '')

/**
 * T147：状态标签的悬浮文案。
 *
 * <p>能认出码时给"标题 ｜ 解释 ｜ 建议动作 ｜ 原始码"四段：
 * 前三段是给用户看的，最后一段是排查时要拿去对采集端日志的 —— 少哪一段都不行。
 * 认不出码时退回原文（改造前的行为），绝不显示空白。
 */
const errorTip = (row) => {
  const entry = row._err
  if (!entry) {
    // 决策 2：无错误码时，除了回显原文，再补一句通用建议（与 UNKNOWN 兜底同一句话），
    // 否则用户只看到一句看不懂的原文。
    if (!row.errorMessage) return ''
    return '这条任务没有错误码（可能是网关/网络层错误）。先重试一次；仍失败请把下面的原文发给开发者。'
      + '\n原文：' + row.errorMessage
  }
  const parts = [entry.title]
  if (entry.explanation) parts.push(entry.explanation)
  parts.push('建议：' + entry.suggestedAction)
  parts.push('原始码：' + entry.code)
  return parts.join(' ｜ ')
}

const loadTasks = async () => {
  loading.value = true
  try {
    // T147：先拉错误码字典再映射 `_err`，否则第一批任务会被翻成"未知采集错误"
    // （字典还没到 = 所有码都认不出）——那比不翻译更误导人。
    await loadCollectErrorDict()
    const res = await getTaskList()
    const list = (res.code === 200 && Array.isArray(res.data)) ? res.data : []
    tasks.value = list.map((row) => ({ ...row, _err: resolveCollectError(row.errorMessage) }))
  } catch (e) {
    // 轮询失败不弹提示，避免每 3 秒刷一条报错；只在首次加载时提示
    if (!timer) ElMessage.error('获取采集任务失败')
  } finally {
    loading.value = false
  }
}

/**
 * 今日额度（T147；T168 起<b>按平台各一份</b>）。
 *
 * <p>为什么要显示：额度是<b>预占制</b> —— 提交那一刻就扣掉了，跑完才退差额。
 * 不显示的话，用户只会看到"提交被拒：今日【BOSS直聘】详情页已用 132/150"，
 * 却不知道这 132 是怎么来的（大部分是正在跑的任务预占的）。
 *
 * <p>T168 为什么必须拆成三条：上限是<b>平台属性</b>（BOSS 60/150 是风控红线、
 * 猎聘 120/300、智联 120/150），三本账互不占用。只显示一条总数的话，
 * 用户看到"详情 150/150"会以为三个平台都不能采了 —— 而实际上可能只是 BOSS 满了，
 * 猎聘和智联还有大把额度。
 */
const budget = ref(null)

/**
 * 要渲染的额度条目。
 *
 * <p>兼容两种响应形状：新后端给 {@code platforms[]}（T168），老后端只有顶层扁平字段。
 * 老形状时合成一条 boss —— 这与后端的兼容口径一致（顶层字段本来就取 boss），
 * 于是"前端先上线、后端还没重启"这种中间状态不会白屏。
 */
const budgetPlatforms = computed(() => {
  const data = budget.value
  if (!data) return []
  if (Array.isArray(data.platforms) && data.platforms.length) return data.platforms
  return [{
    platform: 'boss',
    platformLabel: 'BOSS直聘',
    listPagesLimit: data.listPagesLimit,
    detailPagesLimit: data.detailPagesLimit,
    listPagesUsed: data.listPagesUsed,
    detailPagesUsed: data.detailPagesUsed,
    listPagesRemaining: data.listPagesRemaining,
    detailPagesRemaining: data.detailPagesRemaining
  }]
})

const loadBudget = async () => {
  try {
    const res = await getCrawlBudget()
    budget.value = (res.code === 200) ? res.data : null
  } catch (e) {
    // 额度只是辅助信息，拿不到就不显示，不打断主流程
    budget.value = null
  }
}

const handleStart = async () => {
  if (!form.value.query || !form.value.query.trim()) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  // ── T222 ④：D 级操作先确认（动作 + 影响范围 + 后果）────────────────────────────
  // 启动采集会**立即预占今日额度**（T168），并且会真的去打招聘平台 ——
  // 改前点一下就走，用户在"点错了"和"额度已经扣了"之间没有任何缓冲。
  // 这里把这次要跑的东西逐项摊开，让他看着参数点确认（与 T221「确认发送这一条」同一风格）。
  const city = String(form.value.city || '').trim()
  const withDetail = jdSwitchEnabled.value && form.value.withDetail === true
  try {
    await ElMessageBox.confirm(
      `将启动采集：关键词「${form.value.query.trim()}」，`
      + `城市「${city || '不限'}」，目标 ${Number(form.value.count) || 1} 条（约 ${plannedPages.value} 页），`
      + `平台 ${platformLabel(form.value.platform)}，携带 JD 详情：${withDetail ? '是' : '否'}。`
      + '启动后会立即预占今日采集额度，并真实访问招聘平台。确定执行？',
      '确认启动采集任务',
      {
        type: 'warning',
        confirmButtonText: '确认启动',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger'
      }
    )
  } catch {
    return // 用户取消：不发请求、不动额度
  }
  starting.value = true
  try {
    const res = await startSpider({
      query: form.value.query.trim(),
      city: form.value.city,
      // T101：count 是新口径（目标条数）。
      // pages 继续带上：一是给还没升级的后端兜底，二是万一 count 被旧后端忽略，
      // 按页数跑也能得到相近的量（换算规则两边一致）。
      count: form.value.count,
      pages: plannedPages.value,
      platform: form.value.platform,
      // T108：只在 BOSS + 开关打开时才为 true。
      // 显式传 false 而不是省略：后端的默认值也是 false，写出来是为了让
      // "这次任务没带 JD"在请求体里就是可核对的，不依赖两边的默认值恰好一致。
      withDetail: jdSwitchEnabled.value && form.value.withDetail === true
    })
    if (res.code === 200) {
      ElMessage.success('采集任务已启动')
      await loadTasks()
      // T168：启动会立刻预占额度，额度条必须跟着变 ——
      // 否则用户看到的是"还剩 150"，点两下又被告知"已用 90/150"，两句话互相打脸。
      loadBudget()
    } else {
      ElMessage.error(res.message || '启动采集失败')
      // 被拒（额度不足/参数错）也刷一次：这次拒绝恰恰说明账变了（或者本来就快满了），
      // 不刷新的话额度条会继续显示一个"看起来还能跑"的数字。
      loadBudget()
    }
  } catch (e) {
    ElMessage.error(pickError(e, '启动采集失败'))
  } finally {
    starting.value = false
  }
}

const handleStop = async (task) => {
  try {
    await ElMessageBox.confirm(
      `确定停止任务「${task.query}」的采集？当前页处理完后才会真正停下。`,
      '停止采集',
      // T223 ④：同类缺字段（原先走默认 locale，按钮是 Cancel/OK）
      { type: 'warning', confirmButtonText: '确认停止', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }

  try {
    const res = await stopSpider(task.id)
    if (res.code === 200) {
      ElMessage.success('已请求停止，当前页处理完即结束')
      await loadTasks()
      // T168：停止后任务会结算并退回差额，额度条要能看到"额度回来了"。
      loadBudget()
    } else {
      ElMessage.error(res.message || '停止失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '停止失败'))
  }
}

// ==================== T96：数据质量卡片 ====================

/**
 * 库里这 1306 条岗位"有多完整"，此前只能靠人去查数据库。
 * 这张卡把它变成一眼能读完的数字，并且**连缺口一起显示** ——
 * 哪个来源的 JD 覆盖率低、多少条超过 30 天没重采，都摆在明面上。
 */
const quality = ref(null)
const qualityLoading = ref(false)
const qualityError = ref('')

const loadQuality = async () => {
  // 只在首次加载时显示 loading：任务是 3 秒一轮刷新的，
  // 每轮闪一下"加载中"会让这块一直抖。
  if (!quality.value) qualityLoading.value = true
  try {
    const res = await getDataQuality()
    quality.value = res.data || null
    qualityError.value = ''
  } catch (e) {
    // 卡片是"锦上添花"的信息，加载失败只在本卡内提示，
    // 不弹全局消息、也不影响采集控制台的主流程。
    qualityError.value = '数据质量加载失败'
  } finally {
    qualityLoading.value = false
  }
}

// T190: 映射实现已搬到 utils/jobDisplay.js（文案 / 兜底逐字未改）。

/** 整体覆盖率：后端只给了每个来源的分子分母，全库口径在这里按"总量"重算。 */
const overallRate = (field) => {
  const q = quality.value
  if (!q || !q.total) return '0.0'
  const sum = (q.bySource || []).reduce((acc, r) => acc + (Number(r[field]) || 0), 0)
  return (sum * 100 / q.total).toFixed(1)
}

const jdRateOverall = computed(() => overallRate('withJd'))
const skillRateOverall = computed(() => overallRate('withSkills'))

/** 「7 天内采集」占比。三桶互斥，分母就是 total。 */
const freshRateOverall = computed(() => {
  const q = quality.value
  if (!q || !q.total) return '0.0'
  return ((Number(q.fresh?.last7d) || 0) * 100 / q.total).toFixed(1)
})

/** 等级分布拍平成一串 "L1 767" —— 卡片上只放一行，不占地方。 */
const credibilityText = computed(() => {
  const c = quality.value?.credibility || {}
  return Object.keys(c).map(k => `${k} ${c[k]}`).join(' · ')
})

/**
 * T102：已下架的原因构成，如「详情 404 4 / 7 天未出现 2 / 手动下架 1」。
 *
 * 为什么要把原因摊开：只显示一个总数，管理员看到"已下架 7 条"没法判断
 * 是平台大面积失效还是自己手动下过几条 —— 这两种情况的应对完全不同。
 */
const offlineReasonText = computed(() => {
  const rows = quality.value?.offlineByReason || []
  if (!rows.length) return ''
  const label = { detail_404: '详情 404', not_in_list_7d: '7 天未出现', manual: '手动下架' }
  return rows.map(r => `${label[r.reason] || r.reason} ${r.cnt}`).join(' / ')
})

// ── T113：存量 JD 回填（异步受理 + 2 秒轮询）──────────────────────────
//
// 为什么不直接等接口返回：T112 那版是同步的，5 条实测 344 秒，
// 而 axios 全局超时只有 10 秒 —— 第 10 秒请求就断了，服务端还在跑，
// 页面只会显示"失败"。现在提交立刻拿到 taskId，用轮询看进度。
const backfillForm = ref({ source: 'boss', limit: 5, onlyMissing: true })
const backfillSubmitting = ref(false)
/** 当前任务：{taskId,total,status,done,updated,skipped,notFound,failed,markedOffline,items[],elapsedMs,note,searchCalls,detailCalls} */
const backfillTask = ref(null)
/** 轮询句柄。2 秒一次：批次的每一条都要等 15~25 秒，2 秒的粒度足够细。 */
let backfillTimer = null

const backfillRunning = computed(
  () => !!backfillTask.value && backfillTask.value.status === 'running'
)

const backfillPercent = computed(() => {
  const task = backfillTask.value
  if (!task || !task.total) return 0
  return Math.min(100, Math.round(((task.done || 0) / task.total) * 100))
})

/**
 * 「已完成 2/5 · 成功 1 · 未找到 1 · 失败 0」。
 *
 * 「未找到」单独一栏而不是并进失败：它的含义是"标题与公司名各搜 1 页都没有，
 * 大概率已下架"，重跑一百次也一样。混进失败会让人去查采集端日志，
 * 而那边什么都没有。
 */
const backfillSummary = computed(() => {
  const task = backfillTask.value
  if (!task) return ''
  return `已完成 ${task.done ?? 0}/${task.total ?? 0} · 成功 ${task.updated ?? 0}`
    + ` · 未找到 ${task.notFound ?? 0} · 已下架 ${task.markedOffline ?? 0}`
    + ` · 失败 ${task.failed ?? 0}`
})

/** 逐条明细的四态文案与颜色（与后端 Detail.result 一一对应）。 */
const BACKFILL_TAG = {
  updated: { text: '已补入', type: 'success' },
  skipped: { text: '已跳过', type: 'info' },
  // 用 info 不用 danger：未找到通常是岗位下架，不是系统出错。
  notFound: { text: '未找到', type: 'info' },
  // T123：已判定过期并落库下架（status=0 + offline_reason=job_expired）。
  // 与「未找到」必须分开显示：那个是"没取到、原因未知"，这个是"确定了、并且已经改库"。
  // 用 info 不用 danger —— 它同样不是故障。
  offline: { text: '已下架', type: 'info' },
  failed: { text: '失败', type: 'danger' }
}
const backfillTagOf = (item) => BACKFILL_TAG[item?.result] || { text: item?.result || '-', type: 'info' }

/**
 * T114：单条明细走的是哪条详情路径。
 *
 * ⚠️ 后端实际值是 `per_id`（JobIngestServiceImpl 的 DETAIL_MODE_PER_ID + T113 测试断言），
 * 而工单里写的是 `direct`。这里两个都收，映射到同一句文案 —— 不改后端枚举是因为
 * 那个值已经被 T113 的验收和单测锁住了，改它等于拿一个已验收的结论去换一个字面一致。
 */
const DETAIL_MODE_TEXT = {
  per_id: '单条直取',
  direct: '单条直取',
  // T120：猎聘按库里的 platform job_id 直取（一条搜索都不发），与 per_id 的区别是
  // "ID 从库里来，不是从搜索结果来"，所以文案分开写，别让人以为还是搜过一遍。
  direct_platform_id: '单条直取',
  batch_prefix: '前缀补',
  none: '未用详情'
}
const detailModeTextOf = (item) => DETAIL_MODE_TEXT[item?.detailMode] || '未用详情'

/**
 * 单条耗时。口径是"从上一处理完到本条处理完"，含详情前的节流等待，
 * 所以 20 秒上下是正常的 —— 别把它读成请求耗时。
 */
const formatElapsed = (ms) => {
  if (ms === null || ms === undefined) return '—'
  return ms < 1000 ? `${ms}ms` : `${(ms / 1000).toFixed(1)}s`
}

const stopBackfillPolling = () => {
  if (backfillTimer) {
    clearInterval(backfillTimer)
    backfillTimer = null
  }
}

const pollBackfill = async () => {
  const taskId = backfillTask.value?.taskId
  if (!taskId) return
  try {
    const res = await getJdBackfillTask(taskId)
    if (res.code !== 200) {
      // 任务过期（服务重启 / 超过 20 个被淘汰）：停轮询并说清原因，不要静默空转。
      stopBackfillPolling()
      ElMessage.warning(res.message || '回填任务已过期')
      return
    }
    backfillTask.value = res.data
    if (res.data.status !== 'running') {
      stopBackfillPolling()
      if (res.data.status === 'done') {
        ElMessage.success(`回填完成：成功 ${res.data.updated ?? 0} 条，未找到 ${res.data.notFound ?? 0} 条`
          + `，已下架 ${res.data.markedOffline ?? 0} 条`)
      } else {
        ElMessage.warning(`回填中止：${res.data.note || '详见任务明细'}`)
      }
      // 补完就刷新数据质量卡片 —— 用户关心的是 JD 覆盖率有没有涨。
      loadQuality()
    }
  } catch (e) {
    // 单次轮询失败不中断：下一次还会再问。网络抖一下不该让进度条停在半路。
  }
}

const handleBackfill = async () => {
  // ── T222 ④：D 级操作先确认（动作 + 影响范围 + 后果）────────────────────────────
  // 批量补 JD 是"串行、每条间隔 15–25 秒、会访问平台详情页并消耗额度"的长任务，
  // 一旦点错要等它跑完或手动中止；影响面（多少条、是否覆盖已有 JD）必须先说清。
  try {
    await ElMessageBox.confirm(
      `将批量补 JD：来源 ${sourceLabel(backfillForm.value.source)}，最多 ${Number(backfillForm.value.limit) || 5} 条，`
      + `${backfillForm.value.onlyMissing ? '只补缺失 JD 的岗位（不覆盖已有正文）' : '包含已有 JD 的岗位（会覆盖正文）'}。`
      + '任务会逐条访问平台详情页、消耗今日详情额度，耗时可能较长。确定执行？',
      '确认批量补 JD',
      {
        type: 'warning',
        confirmButtonText: '确认开始回填',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger'
      }
    )
  } catch {
    return // 用户取消：不提交任务、不消耗额度
  }
  backfillSubmitting.value = true
  stopBackfillPolling()
  try {
    const res = await submitJdBackfill({
      source: backfillForm.value.source,
      limit: Number(backfillForm.value.limit) || 5,
      onlyMissing: backfillForm.value.onlyMissing
    })
    // 受理回执是 HTTP 202 + body.code=200，这里判业务码。
    if (res.code !== 200) {
      ElMessage.error(res.message || '提交回填任务失败')
      return
    }
    // done=0 先补上：后端回执里没有 done 字段，但进度条要立刻能算百分比。
    backfillTask.value = { ...res.data, done: 0, items: [] }
    if (res.data.note) ElMessage.info(res.data.note)
    backfillTimer = setInterval(pollBackfill, 2000)
  } catch (e) {
    ElMessage.error(pickError(e, '提交回填任务失败'))
  } finally {
    backfillSubmitting.value = false
  }
}

onMounted(() => {
  loadTasks()
  loadQuality()
  loadBudget()
  timer = setInterval(loadTasks, 3000)
})

onBeforeUnmount(() => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
  // T113：离开页面必须停掉回填轮询，否则切走后还在每 2 秒打一次接口。
  stopBackfillPolling()
})
</script>

<template>
  <div class="spider-control">
    <div class="spider-control__header">
      <div>
        <h1 class="spider-control__title">采集控制台</h1>
        <p class="spider-control__subtitle">调度招聘平台岗位采集（BOSS 直聘 / 智联招聘 / 猎聘），实时查看抓取进度</p>
      </div>
      <div class="spider-control__headerRight">
        <!-- T89：环境检查 / 启动采集端。采集端没起时采集任务只会"失败"，
             这两个按钮把"先看状态、再拉起来"变成页面上的显式操作。 -->
        <div class="spider-control__opsBtns">
          <el-button size="small" :icon="Monitor" :loading="healthLoading" @click="handleHealthCheck">
            环境检查
          </el-button>
          <el-button
            size="small"
            type="primary"
            plain
            :icon="VideoPlay"
            :loading="startLoading"
            @click="handleStartCollector"
          >
            启动采集端
          </el-button>
        </div>
        <div class="spider-control__stat">
          运行中 <strong>{{ runningTasks.length }}</strong> 个任务
        </div>
      </div>
    </div>

    <!-- T89：最近一次环境检查 / 启动的结果。没点过按钮就不显示，不占位。 -->
    <div
      v-if="collectorHealth"
      class="spider-control__healthBar"
      :class="collectorHealth.up ? 'is-up' : 'is-down'"
    >
      <span class="healthBar-dot" />
      <template v-if="collectorHealth.up">
        采集端运行中<template v-if="collectorHealth.version"> · 版本 {{ collectorHealth.version }}</template><template v-if="healthPlatformsText"> · 平台：{{ healthPlatformsText }}</template>
      </template>
      <template v-else>
        采集端未启动<template v-if="collectorHealth.reason">（{{ collectorHealth.reason }}）</template>，点上方「启动采集端」拉起后再发起采集<template v-if="collectorHealth.note"> · {{ collectorHealth.note }}</template>
      </template>
    </div>

    <!-- T96：数据质量 —— 库里的岗位「有多完整」。
         放在最上面是因为它是"我该不该再采一批"的依据：
         JD 覆盖率低说明采集源返回的字段不全，不是系统算错。 -->
    <div class="spider-control__card">
      <div class="spider-control__cardTitle">
        <el-icon class="spider-control__cardIcon"><DataAnalysis /></el-icon>
        数据质量
        <span v-if="quality" class="quality-subtitle">
          共 {{ quality.total }} 条在线岗位 · 「有 JD」按 JD 正文（jd_text）≥ {{ quality.jdMinLength }} 字计
        </span>
      </div>

      <div v-if="qualityLoading" class="quality-hint">加载中…</div>
      <div v-else-if="qualityError" class="quality-hint is-error">{{ qualityError }}</div>
      <template v-else-if="quality">
        <div class="quality-metrics">
          <div class="quality-metric">
            <span class="quality-metric__value">{{ quality.total }}</span>
            <span class="quality-metric__label">在线岗位</span>
          </div>
          <div class="quality-metric">
            <span class="quality-metric__value">{{ jdRateOverall }}%</span>
            <span class="quality-metric__label">JD 覆盖率</span>
          </div>
          <div class="quality-metric">
            <span class="quality-metric__value">{{ skillRateOverall }}%</span>
            <span class="quality-metric__label">技能覆盖率</span>
          </div>
          <div class="quality-metric">
            <span class="quality-metric__value">{{ freshRateOverall }}%</span>
            <span class="quality-metric__label">7 天内采集</span>
          </div>
        </div>

        <!-- 每源一行：JD / 技能两条覆盖率进度条 -->
        <div class="quality-rows">
          <div v-for="row in quality.bySource" :key="row.source" class="quality-row">
            <span class="quality-row__name">{{ sourceLabel(row.source) }}</span>
            <span class="quality-row__num">{{ row.jobs }} 条</span>
            <span class="quality-row__bar">
              <span class="quality-row__barTitle">JD</span>
              <span class="quality-row__track">
                <span class="quality-row__fill" :style="{ width: row.jdRate + '%' }" />
              </span>
              <span class="quality-row__pct">{{ row.jdRate }}%</span>
            </span>
            <span class="quality-row__bar">
              <span class="quality-row__barTitle">技能</span>
              <span class="quality-row__track">
                <span class="quality-row__fill is-skill" :style="{ width: row.skillRate + '%' }" />
              </span>
              <span class="quality-row__pct">{{ row.skillRate }}%</span>
            </span>
          </div>
        </div>

        <div class="quality-foot">
          <span>可信度：{{ credibilityText }}</span>
          <span>
            新鲜度：7 天内 {{ quality.fresh?.last7d }} · 8–30 天 {{ quality.fresh?.last30d }} · 30 天以上 {{ quality.fresh?.older }}
          </span>
          <!-- T102：已下架条数。放在"在线岗位"旁边成对出现 ——
               "在线 1234 / 已下架 56"比单看其中一个数有用得多。 -->
          <span class="quality-offline">
            已下架：<b>{{ quality.offlineCount ?? 0 }}</b> 条
            <template v-if="offlineReasonText">（{{ offlineReasonText }}）</template>
          </span>
        </div>
        <p class="quality-note">{{ quality.note }}</p>
      </template>
    </div>

    <!-- 控制卡 -->
    <div class="spider-control__card">
      <div class="spider-control__cardTitle">
        <el-icon class="spider-control__cardIcon"><Promotion /></el-icon>
        新建采集任务
      </div>
      <div class="spider-control__form">
        <div class="spider-control__field">
          <label class="spider-control__label">关键词</label>
          <el-input v-model="form.query" placeholder="如：Java开发" clearable />
        </div>
        <div class="spider-control__field">
          <label class="spider-control__label">城市</label>
          <el-input v-model="form.city" placeholder="如：长沙 / 武汉 / 广州" clearable />
        </div>
        <div class="spider-control__field">
          <label class="spider-control__label">平台</label>
          <el-select v-model="form.platform" placeholder="选择平台" style="width: 100%">
            <el-option
              v-for="opt in platformOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </div>
        <div class="spider-control__field spider-control__field--count">
          <label class="spider-control__label">条数</label>
          <el-input-number
            v-model="form.count"
            :min="1"
            :max="MAX_COUNT"
            :step="10"
            controls-position="right"
          />
          <p class="spider-control__convert">{{ countHint }}</p>
        </div>
        <!-- T108：带 JD 采集开关。默认关 —— 它不是"更完整的选项"，
             而是"慢 5 倍、风控风险更高"的代价，必须由人明确选择。 -->
        <div class="spider-control__field spider-control__field--jd">
          <label class="spider-control__label">同时抓取职位描述（JD，BOSS 专用，较慢）</label>
          <el-switch v-model="form.withDetail" :disabled="!jdSwitchEnabled" />
          <p v-if="form.withDetail" class="spider-control__jdHint">
            每页约多花 1–2 分钟；连续 2 条失败会自动停
          </p>
          <p v-else-if="!jdSwitchEnabled" class="spider-control__convert">
            仅 BOSS 直聘支持（智联自带正文、猎聘走原始 JSON）
          </p>
        </div>
        <div class="spider-control__field spider-control__field--action">
          <el-button
            type="primary"
            :icon="Promotion"
            :loading="starting"
            @click="handleStart"
          >
            启动采集
          </el-button>
        </div>
      </div>
      <div class="spider-control__hint spider-control__hint--detail">
        <p><b>条数是目标上限</b>：实际能拿到多少取决于该城市该关键词的岗位库存与平台风控。</p>
        <p>单次最多 5 页（{{ maxByPlatformText }}）。</p>
        <p>任务会<b>逐页入库</b>，进度在下方表格实时刷新，无需等全部跑完。</p>
        <p class="spider-control__hint--warn">页间隔固定 3–5 秒，频率过高会触发平台风控，请勿短时间内重复采集同一关键词。</p>
      </div>
    </div>

    <!-- T113：存量 JD 回填。与上面的「新建采集任务」刻意分成两张卡：
         那个是采**新**岗位（页间隔 3–5 秒），这个是给**已有**岗位补正文
         （详情每条间隔 15–25 秒）。两者的风控成本差一个数量级，
         混在一个按钮里迟早会有人在直播演示时点错。 -->
    <div class="spider-control__card">
      <div class="spider-control__cardTitle">
        <el-icon class="spider-control__cardIcon"><RefreshRight /></el-icon>
        存量 JD 回填
        <span class="quality-subtitle">
          挑一批「没有 JD」的老岗位去平台补正文 · 详情每条间隔 15–25 秒，串行不并发
        </span>
      </div>

      <div class="spider-control__form">
        <div class="spider-control__field spider-control__field--narrow">
          <label class="spider-control__label">来源</label>
          <el-select v-model="backfillForm.source" style="width: 100%">
            <el-option label="BOSS 直聘" value="boss" />
            <el-option label="智联招聘" value="zhilian" />
            <el-option label="猎聘" value="liepin" />
          </el-select>
        </div>
        <div class="spider-control__field spider-control__field--narrow">
          <label class="spider-control__label">条数</label>
          <el-input-number
            v-model="backfillForm.limit"
            :min="1"
            :max="50"
            :step="5"
            controls-position="right"
          />
        </div>
        <div class="spider-control__field">
          <label class="spider-control__label">只补缺的（不覆盖已有 JD）</label>
          <el-switch v-model="backfillForm.onlyMissing" />
        </div>
        <div class="spider-control__field spider-control__field--action">
          <el-button
            type="primary"
            :icon="RefreshRight"
            :loading="backfillSubmitting"
            :disabled="backfillRunning"
            @click="handleBackfill"
          >
            开始回填
          </el-button>
        </div>
      </div>

      <!-- 进度区：提交后立刻出现，此后每 2 秒刷新一次 -->
      <div v-if="backfillTask" class="jdback">
        <div class="jdback__summary">
          <span class="jdback__text">{{ backfillSummary }}</span>
          <el-tag
            size="small"
            effect="plain"
            :type="backfillTask.status === 'running' ? 'warning' : (backfillTask.status === 'done' ? 'success' : 'danger')"
          >
            {{ backfillTask.status === 'running' ? '进行中' : (backfillTask.status === 'done' ? '已完成' : '已中止') }}
          </el-tag>
          <span class="jdback__meta">
            已用时 {{ Math.round((backfillTask.elapsedMs || 0) / 1000) }} 秒
            · 共搜索 {{ backfillTask.searchCalls ?? 0 }} 次
            / 详情 {{ backfillTask.detailCalls ?? 0 }} 次
          </span>
        </div>

        <el-progress
          :percentage="backfillPercent"
          :stroke-width="10"
          :status="backfillTask.status === 'done' ? 'success' : undefined"
        />

        <div class="jdback__items">
          <div v-for="item in backfillTask.items" :key="item.id" class="jdback__item">
            <span class="jdback__id">#{{ item.id }}</span>
            <el-tag size="small" effect="plain" :type="backfillTagOf(item).type">
              {{ backfillTagOf(item).text }}
            </el-tag>
            <span v-if="item.jdLen" class="jdback__len">{{ item.jdLen }} 字</span>
            <!-- T114：模式与耗时。这两列是判断"有没有白打详情"的唯一依据：
                 模式显示 batch_prefix 说明采集端没升级、正在为无关岗位陪跑；
                 耗时分布能看出慢在节流还是慢在请求。 -->
            <span class="jdback__mode">模式：{{ detailModeTextOf(item) }}</span>
            <span class="jdback__elapsed">用时 {{ formatElapsed(item.elapsedMs) }}</span>
            <span v-if="item.error" class="jdback__err">{{ item.error }}</span>
          </div>
          <div v-if="!backfillTask.items || !backfillTask.items.length" class="jdback__empty">
            还没有处理结果，第一条通常要等十几秒（正在搜索定位）…
          </div>
        </div>

        <p class="spider-control__hint">
          <b>「未找到」不算失败</b>：它表示按标题与公司名各搜 1 页都没有该岗位，
          大概率<b>已下架</b> —— 重跑也不会变，不用去查采集端日志。
          <template v-if="backfillTask.note">（{{ backfillTask.note }}）</template>
        </p>
      </div>
    </div>

    <!-- 运行中任务 -->
    <div v-if="runningTasks.length" class="spider-control__card">
      <div class="spider-control__cardTitle">
        <span class="spider-control__dot" />
        运行中任务
      </div>
      <div class="running-list">
        <div v-for="task in runningTasks" :key="task.id" class="running-item">
          <div class="running-item__head">
            <div class="running-item__title">
              <span class="running-item__query">{{ task.query }}</span>
              <span class="running-item__meta">{{ task.city || '默认城市' }} · 计划 {{ task.targetCount ?? 0 }} 条 · 已抓 {{ task.fetched ?? 0 }} 条</span>
              <!-- T108：运行中也要能看出这次在补 JD，否则"怎么这么慢"永远解释不清 -->
              <el-tag v-if="task.withDetail === 1" size="small" type="warning" effect="plain">带 JD</el-tag>
            </div>
            <el-button
              type="danger"
              plain
              size="small"
              :icon="VideoPause"
              @click="handleStop(task)"
            >
              停止采集
            </el-button>
          </div>
          <div class="running-item__progress" :class="{ 'is-jd': task.withDetail === 1 }">
            <div class="progress-cell">
              <span class="progress-cell__num">{{ task.fetched ?? 0 }}</span>
              <span class="progress-cell__label">已抓取</span>
            </div>
            <div class="progress-cell">
              <span class="progress-cell__num progress-cell__num--success">{{ task.inserted ?? 0 }}</span>
              <span class="progress-cell__label">新增</span>
            </div>
            <div class="progress-cell">
              <span class="progress-cell__num progress-cell__num--muted">{{ task.duplicated ?? 0 }}</span>
              <span class="progress-cell__label">重复</span>
            </div>
            <div class="progress-cell">
              <span class="progress-cell__num progress-cell__num--danger">{{ task.failed ?? 0 }}</span>
              <span class="progress-cell__label">失败</span>
            </div>
            <!-- T108：只有开了带 JD 的任务才多这一格 -->
            <div v-if="task.withDetail === 1" class="progress-cell">
              <span
                class="progress-cell__num progress-cell__num--jd"
                :title="`新增带 JD ${task.withJdCount ?? 0} 条 / 回填已有岗位 ${task.backfilledJdCount ?? 0} 条`"
              >{{ task.withJdCount ?? 0 }} <small class="progress-cell__sub">/ 回填 {{ task.backfilledJdCount ?? 0 }}</small></span>
              <span class="progress-cell__label">带 JD（新增 / 回填）</span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 采集记录 -->
    <div class="spider-control__card spider-control__card--table">
      <div class="spider-control__cardTitle">
        采集记录
        <!-- T147：今日额度。两个数字必须分开显示 —— 列表页与详情页的风控风险差一个量级，
             合成一个"今天还剩 40 页"会让人以为再打 40 条详情也没事。
             T168：再按平台分成三条 —— 上限是平台属性（BOSS 60/150 是风控红线、
             猎聘 120/300、智联 120/150），三本账互不占用。只显示一条总数的话，
             "详情 150/150"会让人以为三个平台都停了，实际可能只是 BOSS 满了。 -->
        <span v-if="budgetPlatforms.length" class="spider-control__budget">
          <span class="spider-control__budgetTitle">今日额度</span>
          <span
            v-for="p in budgetPlatforms"
            :key="p.platform"
            class="spider-control__budgetChip"
            :class="{ 'spider-control__budgetChip--tight': p.detailPagesRemaining <= 0 || p.listPagesRemaining <= 0 }"
            :title="`${p.platformLabel}：列表已用 ${p.listPagesUsed}/${p.listPagesLimit}，详情已用 ${p.detailPagesUsed}/${p.detailPagesLimit}`"
          >
            <span class="spider-control__budgetChipName">{{ p.platformLabel }}</span>
            列表 {{ p.listPagesUsed }}/{{ p.listPagesLimit }}
            · 详情 {{ p.detailPagesUsed }}/{{ p.detailPagesLimit }}
            <span class="spider-control__budgetChipLeft">剩 {{ p.listPagesRemaining }}/{{ p.detailPagesRemaining }}</span>
          </span>
          <span v-if="budget && budget.enforcementEnabled === false" class="spider-control__budget--off">（额度校验已关闭）</span>
        </span>
        <el-button text :icon="RefreshRight" class="spider-control__refresh" @click="loadTasks">刷新</el-button>
      </div>
      <el-table
        v-loading="loading"
        :data="tasks"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
      >
        <el-table-column prop="id" label="任务ID" width="90" align="center" />
        <el-table-column prop="query" label="关键词" min-width="140" show-overflow-tooltip />
        <el-table-column prop="city" label="城市" width="110">
          <template #default="{ row }">{{ row.city || '-' }}</template>
        </el-table-column>
        <!-- 2026-10-21：任务列表区分平台（原来看不出这条任务抓的是哪个站） -->
        <el-table-column label="平台" width="100" align="center">
          <template #default="{ row }">{{ platformLabel(row.platform) }}</template>
        </el-table-column>
        <!-- T101：页数 → 目标条数 + 已抓（页数仍然落库，但那是手段，不是用户关心的量） -->
        <el-table-column label="目标条数" width="100" align="center">
          <template #default="{ row }">{{ row.targetCount ?? '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <!-- 2026-10-21：失败任务必须能看原因（悬停显示 errorMessage），
                 之前只显示一个"失败"红标，用户完全不知道为什么失败。
                 T108：判定条件从 status===2 放宽成"有 errorMessage 就显示" ——
                 带 JD 采集被安全阀中止时，任务状态仍是"成功"（数据已入库），
                 但中止原因写在 errorMessage 里，条件写死 2 会把它藏掉。 -->
            <el-tooltip
              :disabled="!row.errorMessage"
              :content="errorTip(row)"
              placement="top"
            >
              <el-tag size="small" :type="statusOf(row.status).type" effect="light">
                {{ statusOf(row.status).text }}
              </el-tag>
            </el-tooltip>
            <!-- T89：失败原因是采集端没起时，直接给行动指引（错误信息含
                 Connection refused / 8000 即判定），不用悬停也能看懂。 -->
            <div v-if="looksLikeCollectorDown(row)" class="collector-down-hint">
              采集端未启动，点上方「启动采集端」
            </div>
            <!-- T147：能认出错误码时**直接显示人话标题**（悬停看建议动作与原始码）。
                 改造前这里只有一句"采集提前中止，悬停看原因"，用户点开悬浮窗看到的是
                 "详情接口返回 HTTP 502：..."，仍然不知道该怎么办。 -->
            <div v-if="row._err" class="collector-abort-hint">
              {{ row._err.title }}
            </div>
            <!-- T108：成功但带备注 = 带 JD 采集被安全阀中止（数据已入库、JD 没补全）。
                 绿色"成功"配上这句话，才不会让人以为 JD 也抓全了。 -->
            <div v-else-if="row.status === 1 && row.errorMessage" class="collector-abort-hint">
              采集提前中止，悬停看原因
            </div>
            <!-- 决策 2：无错误码的历史任务（errorMessage 有内容但认不出码）。
                 只显示原文 + tooltip 不够，给一句通用建议（与 UNKNOWN 兜底同一句话），
                 让用户知道"先重试、不行就把原文发给开发者"，而不是对着一句看不懂的原文发呆。
                 不新增码、不改历史数据，纯文案。 -->
            <div v-else-if="!row._err && row.errorMessage" class="collector-abort-hint collector-abort-hint--unknown">
              这条任务没有错误码（可能是网关/网络层错误）。先重试一次；仍失败请把下面的原文发给开发者。
            </div>
          </template>
        </el-table-column>
        <el-table-column label="已抓" width="80" align="center">
          <template #default="{ row }">{{ row.fetched ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="新增" width="80" align="center">
          <template #default="{ row }">
            <span class="num-success">{{ row.inserted ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="重复" width="80" align="center">
          <template #default="{ row }">{{ row.duplicated ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="失败" width="80" align="center">
          <template #default="{ row }">
            <span :class="{ 'num-danger': (row.failed ?? 0) > 0 }">{{ row.failed ?? 0 }}</span>
          </template>
        </el-table-column>
        <!-- T108：带 JD 标记 + 本轮补到的条数。
             为什么要单独一列：开了带 JD 之后，只看"新增"是看不出成效的 ——
             详情全失败时岗位照样入库，新增照样是 15，但 JD 一条没补上。 -->
        <el-table-column label="带 JD" width="104" align="center">
          <template #default="{ row }">
            <template v-if="row.withDetail === 1">
              <el-tag size="small" type="warning" effect="plain">带 JD</el-tag>
              <div v-if="row.status !== 0" class="jd-count">
                补到 {{ row.withJdCount ?? 0 }} 条
              </div>
            </template>
            <span v-else class="op-done">—</span>
          </template>
        </el-table-column>
        <el-table-column label="开始时间" width="170">
          <template #default="{ row }">{{ fmtTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right" align="center">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 0"
              text
              size="small"
              type="danger"
              :icon="VideoPause"
              @click="handleStop(row)"
            >
              停止
            </el-button>
            <span v-else class="op-done">—</span>
          </template>
        </el-table-column>

        <template #empty>
          <div class="table-empty">
            <el-icon :size="36" color="#d4d4d4"><Promotion /></el-icon>
            <p>还没有采集记录</p>
          </div>
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.spider-control {
  max-width: 1200px;
}

.spider-control__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.spider-control__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.spider-control__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.spider-control__stat {
  font-size: 14px;
  color: #78716c;
  padding-top: 4px;
}

/* T89：标题行右侧 = 运维按钮 + 运行中统计 */
.spider-control__headerRight {
  display: flex;
  align-items: center;
  gap: 16px;
}

.spider-control__opsBtns {
  display: flex;
  gap: 8px;
}

/* T89：环境检查 / 启动结果条。UP 用绿色、DOWN 用红色 ——
   这是"服务在不在"的客观状态，不是采集业务成败。 */
.spider-control__healthBar {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  line-height: 1.6;
  border-radius: 8px;
  padding: 10px 14px;
  margin-bottom: 20px;
}

.spider-control__healthBar.is-up {
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
  color: #166534;
}

.spider-control__healthBar.is-down {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #991b1b;
}

.healthBar-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}

.is-up .healthBar-dot {
  background: #16a34a;
  box-shadow: 0 0 0 3px rgba(22, 163, 74, 0.15);
}

.is-down .healthBar-dot {
  background: #ef4444;
  box-shadow: 0 0 0 3px rgba(239, 68, 68, 0.15);
}

/* T89：状态列里"采集端没起"的行动指引 */
.collector-down-hint {
  margin-top: 4px;
  font-size: 12px;
  color: #ef4444;
  line-height: 1.4;
}

/* T108：成功但带备注（带 JD 采集被安全阀中止）时的提示，用警示色而非报错红 */
.collector-abort-hint {
  margin-top: 4px;
  font-size: 12px;
  color: #b45309;
  line-height: 1.4;
}

/* T108：「带 JD」列下方补到的条数 */
.jd-count {
  margin-top: 2px;
  font-size: 12px;
  color: #78716c;
  white-space: nowrap;
}

.spider-control__stat strong {
  color: #f97316;
  font-size: 16px;
}

.spider-control__card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 20px;
  margin-bottom: 20px;
}

/* T96：数据质量卡片。沿用现有卡片容器，只补这一块的内部排版 ——
   没有新引组件，进度条就是两根 div（卡片上不需要交互）。 */
.quality-subtitle {
  margin-left: auto;
  font-size: 12px;
  font-weight: 400;
  color: #a8a29e;
}

.quality-metrics {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.quality-metric {
  flex: 1 1 120px;
  background: #fafaf9;
  border: 1px solid #f5f5f4;
  border-radius: 8px;
  padding: 10px 12px;
}

.quality-metric__value {
  display: block;
  font-size: 20px;
  font-weight: 700;
  color: #18181b;
}

.quality-metric__label {
  display: block;
  font-size: 12px;
  color: #78716c;
  margin-top: 2px;
}

.quality-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.quality-row {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 13px;
  color: #44403c;
  flex-wrap: wrap;
}

.quality-row__name {
  width: 84px;
  flex-shrink: 0;
}

.quality-row__num {
  width: 56px;
  flex-shrink: 0;
  color: #78716c;
}

.quality-row__bar {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1 1 180px;
  min-width: 170px;
}

.quality-row__barTitle {
  font-size: 12px;
  color: #a8a29e;
  width: 28px;
}

.quality-row__track {
  flex: 1;
  height: 6px;
  background: #f5f5f4;
  border-radius: 3px;
  overflow: hidden;
}

.quality-row__fill {
  display: block;
  height: 100%;
  background: #f97316;
  border-radius: 3px;
}

.quality-row__fill.is-skill {
  background: #0ea5e9;
}

.quality-row__pct {
  width: 48px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.quality-foot {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 12px;
  font-size: 12px;
  color: #78716c;
}

.quality-note {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: #a8a29e;
}

.quality-hint {
  font-size: 13px;
  color: #a8a29e;
}

.quality-hint.is-error {
  color: #991b1b;
}

.spider-control__card--table {
  padding: 20px 0 0;
  overflow: hidden;
}

.spider-control__card--table :deep(.el-table) {
  --el-table-border-color: #f5f5f4;
}

.spider-control__cardTitle {
  display: flex;
  /* T168：额度条从一条变成三条（boss/liepin/zhilian），窄屏时必须能换行，
     否则 chip 会被挤出卡片、或者把"刷新"按钮顶到看不见的地方。 */
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
  margin-bottom: 16px;
}

.spider-control__card--table .spider-control__cardTitle {
  padding: 0 20px;
}

.spider-control__refresh {
  margin-left: auto;
  color: #78716c;
}

/* T147：今日额度提示。放在卡片标题里而不是新开一张卡 —— 它是一句状态说明，
   不值得占一整块版面；但也不能省，否则"提交被拒"时用户不知道额度去哪了。
   T168：一条变三条（boss/liepin/zhilian），用 chip 排开；标题栏是 flex，会自动换行。 */
.spider-control__budget {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-left: 12px;
  font-size: 12px;
  font-weight: 400;
  color: #78716c;
}

.spider-control__budgetTitle {
  color: #a8a29e;
}

/* 每个平台一枚 chip。"已用/上限"是给人算的，"剩"是给人直接用的 ——
   两者都给，是因为"150/150"要脑子转一下才知道是没额度了，而"剩 0"不用。 */
.spider-control__budgetChip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 8px;
  border-radius: 999px;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
  white-space: nowrap;
}

.spider-control__budgetChipName {
  font-weight: 600;
  color: #57534e;
}

.spider-control__budgetChipLeft {
  color: #a8a29e;
}

/* 触顶（任一计数器剩 0）：标红 —— 红色只给"这个平台现在一条都跑不了"，
   不做成"用了 80% 就变黄"的渐进色，那种告警看久了会麻木。 */
.spider-control__budgetChip--tight {
  background: #fef2f2;
  border-color: #fecaca;
  color: #b91c1c;
}

.spider-control__budgetChip--tight .spider-control__budgetChipName,
.spider-control__budgetChip--tight .spider-control__budgetChipLeft {
  color: #b91c1c;
}

.spider-control__budget--off {
  color: #b45309;
}

.spider-control__cardIcon {
  color: #f97316;
}

.spider-control__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #f97316;
  box-shadow: 0 0 0 3px rgba(249, 115, 22, 0.15);
}

.spider-control__form {
  display: flex;
  align-items: flex-end;
  gap: 16px;
  flex-wrap: wrap;
}

.spider-control__field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
  min-width: 180px;
}

.spider-control__field--narrow {
  flex: 0 0 150px;
  min-width: 150px;
}

/* T101：条数字段要额外放一行「≈ N 页」换算提示，比 --narrow 宽一档；
   提示允许换行 —— 硬撑一行在 1024px 下会把三个字段挤成一团。 */
.spider-control__field--count {
  flex: 0 0 250px;
  min-width: 250px;
}

/* T108：带 JD 开关。标签本身就是一句完整的话（含"较慢"的代价提示），
   所以给到 280px，否则在 1024px 下会被压成两行、和 switch 错位。 */
.spider-control__field--jd {
  flex: 0 0 280px;
  min-width: 280px;
}

/* 开启后的代价提示：用警示色（#b45309），和普通灰色说明区分开 ——
   这句话是在提醒"会变慢 + 会自动停"，不是中性信息。 */
.spider-control__jdHint {
  margin: 0;
  font-size: 12px;
  color: #b45309;
  line-height: 1.5;
}

.spider-control__convert {
  margin: 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

.spider-control__field--action {
  flex: 0 0 auto;
  min-width: auto;
}

.spider-control__label {
  font-size: 13px;
  color: #57534e;
  font-weight: 500;
}

.spider-control__hint {
  margin: 14px 0 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}

/* T101：说明从一行变成四句，段间距要收住，否则一块提示占掉半屏 */
.spider-control__hint--detail p {
  margin: 0 0 4px;
}

.spider-control__hint--detail p:last-child {
  margin-bottom: 0;
}

.spider-control__hint--warn {
  color: #b45309;
}

/* 运行中任务 */
.running-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.running-item {
  border: 1px solid #f5f5f4;
  border-radius: 10px;
  padding: 14px 16px;
  background: #fffbf7;
}

.running-item__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

.running-item__title {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.running-item__query {
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
}

.running-item__meta {
  font-size: 12px;
  color: #a8a29e;
}

.running-item__progress {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 8px;
}

/* T108：开了带 JD 的任务多一格「已补 JD」，列数跟着变 */
.running-item__progress.is-jd {
  grid-template-columns: repeat(5, 1fr);
}

.progress-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 0;
  background: #ffffff;
  border-radius: 8px;
  border: 1px solid #f5f5f4;
}

.progress-cell__num {
  font-size: 18px;
  font-weight: 700;
  color: #18181b;
  font-variant-numeric: tabular-nums;
}

.progress-cell__num--success {
  color: #16a34a;
}

.progress-cell__num--muted {
  color: #a8a29e;
}

.progress-cell__num--danger {
  color: #ef4444;
}

/* T108：已补 JD 用橙色（数据质量卡片的 JD 就是这个色，保持同一套语义） */
.progress-cell__sub {
  font-size: 11px;
  font-weight: 500;
  opacity: 0.7;
  margin-left: 2px;
}

.progress-cell__num--jd {
  color: #f97316;
}

.progress-cell__label {
  font-size: 12px;
  color: #a8a29e;
}

/* 表格辅助 */
.num-success {
  color: #16a34a;
  font-weight: 600;
}

.num-danger {
  color: #ef4444;
  font-weight: 600;
}

.op-done {
  color: #d4d4d4;
}

.table-empty {
  padding: 40px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: #a8a29e;
}

/* ── T113：存量 JD 回填进度区 ─────────────────────────────────────── */
.jdback {
  margin-top: 4px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.jdback__summary {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.jdback__text {
  font-size: 14px;
  font-weight: 600;
  color: #292524;
}

.jdback__meta {
  font-size: 12px;
  color: #78716c;
}

/* 明细列表限高滚动：「50 条全展开」会把下面的采集任务列表顶出屏幕。 */
.jdback__items {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 220px;
  overflow-y: auto;
}

.jdback__item {
  display: flex;
  align-items: center;
  gap: 8px;
  /* T114：一行里从 3 个字段涨到 5 个，窄屏必须能换行，否则 #id 会被挤变形 */
  flex-wrap: wrap;
  font-size: 12px;
}

.jdback__id {
  min-width: 48px;
  color: #57534e;
}

.jdback__len {
  color: #78716c;
}

/* T114：模式与耗时。用更淡的一档，让它们读起来像"注解"而不是结论，
   视线仍然先落在左侧的结果标签上。 */
.jdback__mode {
  color: var(--sr-text-muted);
}

.jdback__elapsed {
  color: var(--sr-text-muted);
  font-variant-numeric: tabular-nums;
}

/* 失败原因往往很长（采集端原始报错），独占一行，别去挤前面的字段 */
.jdback__err {
  flex: 1 1 100%;
  color: #b91c1c;
}

.jdback__empty {
  font-size: 12px;
  color: #a8a29e;
}
</style>
