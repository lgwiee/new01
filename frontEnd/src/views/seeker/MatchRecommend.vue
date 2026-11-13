<script setup>
import { ref, computed, onMounted, onUnmounted, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import gsap from 'gsap'
import { ScrollTrigger } from 'gsap/ScrollTrigger'
import { Location, Money, TrendCharts, RefreshRight } from '@element-plus/icons-vue'
// 2026-10-21：收藏/忽略按钮的提示需要 ElMessage；本项目没配 unplugin 自动导入，
// 必须显式 import（与 JobList.vue 同款写法）。
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { useUserStore } from '@/store/user'
import { getRecommend, getMatchHistory, toggleFavorite, toggleIgnore } from '@/api/match'
import { getJobCredibilityBatch } from '@/api/job'
import { getAiQuota } from '@/api/user'
import { parseScoreDetail, bandMeta, bandOfScore } from '@/utils/matchScore'
// T104：信任度 L1–L5 解释悬窗（卡片那行可信度提示末尾，图标形态）
import CredibilityLegend from '@/components/business/CredibilityLegend.vue'
// T105：简历选择器（与经历素材库共用同一份组件）
import ResumePicker from '@/components/business/ResumePicker.vue'
// T190: 来源映射收进 utils/jobDisplay.js，alias 保持模板调用名不变
import { sourceLabelForMatch as sourceLabel } from '@/utils/jobDisplay'

gsap.registerPlugin(ScrollTrigger)

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const loading = ref(false)
const noResume = ref(false)
const matches = ref([])
const errorMsg = ref('')
const listRef = ref(null)
const ctx = ref(null)

// ── T105：先选简历，再匹配 ────────────────────────────────────────────
/**
 * 当前选中的简历 id。
 *
 * <p><b>改前是什么样</b>：进页面就 {@code getResumeList()} → 取 {@code resumes[0]}
 * （最新一份）→ 直接请求推荐。用户既不知道用的是哪份简历，也没法换一份试试 ——
 * 一个人有两份简历（比如"Java 后端"和"数据方向"），页面上永远只算最新那份。
 */
const selectedResumeId = ref(null)

/** ResumePicker 取回来的列表（页面只用来判空态，不参与渲染选项） */
const resumeList = ref([])

/** 有简历，但一份都没解析成功 —— 和"压根没有简历"是两回事，提示也不同 */
const noUsableResume = ref(false)

/** 用户是否已经发起过匹配（决定"未匹配"空态要不要显示引导） */
const started = ref(false)

/** 由 ResumePicker 的 loaded 事件回调：列表到齐后才知道该恢复缓存还是显示引导 */
async function onResumesLoaded (list) {
  resumeList.value = list || []
  noResume.value = resumeList.value.length === 0
  noUsableResume.value = !noResume.value && !resumeList.value.some((r) => r.parseStatus === 1)
  if (noResume.value || noUsableResume.value) return
  // 缓存键里带 userId（match-cache:<uid>），取不到 userId 就会读到 match-cache:anon。
  // 选择器的列表请求不依赖 store，userInfo 这时可能还没落 —— 所以先等它。
  await userStore.fetchUserInfo().catch(() => {})
  // 缓存恢复放在这里，而不是 onMounted：缓存里记了 resumeId，
  // 必须等"默认选中哪一份"确定之后再比 —— 否则会把 A 简历的结果显示在 B 简历下。
  if (restoreCache()) {
    nextTick(() => {
      initAnimation()
      animateRings()
    })
    loadCredibility()
  }
}

/**
 * 用户主动换了简历：清空旧结果、同步 URL、按新简历重算。
 *
 * <p>为什么"换简历"要自动重算、而"进页面"不自动重算：换简历本身就是一次明确的
 * "我想看这份简历的结果"；进页面则只是打开了一个页面。
 */
function onResumeChange (id) {
  selectedResumeId.value = id
  syncResumeQuery(id)
  matches.value = []
  stats.value = { totalMatches: 0, avgScore: 0 }
  credMap.value = {}
  errorMsg.value = ''
  clearCache()
  if (id) {
    started.value = true
    loadRecommend()
  }
}

/** 把选中的简历写进 URL（刷新 / 后退都不丢）。用 replace，避免污染浏览历史。 */
function syncResumeQuery (id) {
  const next = { ...route.query }
  if (id == null || id === '') {
    delete next.resumeId
  } else {
    next.resumeId = String(id)
  }
  if (String(next.resumeId || '') === String(route.query.resumeId || '')) return
  router.replace({ query: next }).catch(() => {})
}

/**
 * 选中的简历一变就同步 URL。
 *
 * <p>放在 watch 里而不是只在"用户切换"时调：默认选中（首屏自动选第一份可用简历）
 * 同样要写进 URL，否则"刷新后选择不丢"这条只在用户手动切过一次之后才成立。
 */
watch(selectedResumeId, (id) => syncResumeQuery(id))

/** 「开始匹配」按钮 */
function startMatch () {
  if (!selectedResumeId.value) {
    ElMessage.warning('请先选择一份简历')
    return
  }
  started.value = true
  loadRecommend()
}


// AI 增强的额度状态（T16/P2）。读不到就当作"不提示"，绝不影响规则匹配结果的展示。
const aiQuota = ref(null)

async function loadAiQuota () {
  try {
    const res = await getAiQuota()
    if (res?.code === 200) aiQuota.value = res.data
  } catch (e) {
    // 未登录/服务抖动都走这里：静默忽略，页面上不出现任何错误
    console.warn('读取 AI 额度失败（已静默降级）:', e)
  }
}

// 统计
const stats = ref({ totalMatches: 0, avgScore: 0 })

// 按分数降序
const sortedMatches = computed(() =>
  [...matches.value].sort((a, b) => b.matchScore - a.matchScore)
)

// ── 2026-10-21 用户要求 ────────────────────────────────────────────────
// ① 区分平台：卡片上标 BOSS / 智联 / 猎聘（source 由后端 RecommendItem 带过来）
// ② 仅查看具体公司：猎头/匿名岗位的公司名是「某XX公司」，名字本身没信息量，
//    给一个开关把它们从**列表视图**里过滤掉（不改数据、不改分数）
const onlyNamedCompany = ref(false)
// T190: 映射实现已搬到 utils/jobDisplay.js（文案 / 兜底逐字未改）。

// T90（2026-10-21）：平台覆盖不再靠前端交错（T89 的 interleave 已删），
// 改由后端分源限额保证 —— getRecommend 传 perSourceLimit=20，
// 每个来源各返回自己的分数头部 20 条；「全部」视图 = 三份合并后按分数取前 20
// （用户口径：「全部是 3 个合并后的前 20」）。
const PLATFORM_ORDER = ['boss', 'zhilian', 'liepin']

// 「全部」视图的展示条数上限。与后端单源限额（20）一致 —— 合并池最多 60 条，
// 这里切 20 是产品口径不是性能兜底，不能改成"全部展示"。
const ALL_VIEW_LIMIT = 20

// 先筛后切拆成两层：「已隐藏 N」标签只统计被**筛选条件**藏掉的条数 ——
// 「全部」视图的 20 条上限不是"隐藏"，混进去会把标签变成永远的"已隐藏 40+"。
const filteredMatches = computed(() => {
  let list = sortedMatches.value
  // 平台筛选（2026-10-21）
  if (sourceFilter.value !== 'all') {
    list = list.filter((m) => (m.source || '') === sourceFilter.value)
  }
  if (onlyNamedCompany.value) {
    list = list.filter((m) => !m.company.anonymous)
  }
  // 排除已收藏（2026-10-21）
  if (excludeFavorite.value) {
    list = list.filter((m) => !favJobIds.value.has(Number(m.jobId)))
  }
  return list
})

const displayedMatches = computed(() => {
  // T90：「全部」= 合并池（按分数降序）取前 20；先筛后切 ——
  // 开着"只看具体公司"时被滤掉的位置由后续名次补上，页面不至于只剩十几条。
  // 单平台 tab 不切：后端已保证每源 ≤20，有多少显示多少（不凑数）。
  if (sourceFilter.value === 'all') {
    return filteredMatches.value.slice(0, ALL_VIEW_LIMIT)
  }
  return filteredMatches.value
})
const hiddenByFilter = computed(() => sortedMatches.value.length - filteredMatches.value.length)

// -- 数据加载 --
/**
 * 按"当前选中的简历"跑一次推荐。
 *
 * <p><b>T105 改了什么</b>：这个函数不再自己取简历列表，也不再"取最新一份"——
 * 用哪份简历由页面顶部的 {@link ResumePicker} 决定，这里是纯执行方。
 * 于是"什么时候能发起"这件事只剩两个入口：「开始匹配」按钮、切换简历。
 * 进页面不会调它（onMounted 里已经没有调用了）。
 *
 * <p><b>请求参数一个字没改</b>：仍然是 {@code getRecommend(userId, resumeId)}，
 * 后端推荐接口不需要任何调整。
 */
async function loadRecommend() {
  loading.value = true
  errorMsg.value = ''
  noResume.value = false

  try {
    // 1. 确保用户信息已加载
    await userStore.fetchUserInfo()
    const userId = userStore.userInfo?.id
    if (!userId) {
      errorMsg.value = '请先登录'
      loading.value = false
      return
    }

    // 2. 选中了哪份简历就匹配哪份（没选就不发请求）
    if (!selectedResumeId.value) {
      errorMsg.value = '请先选择一份简历'
      loading.value = false
      return
    }
    const resumeId = selectedResumeId.value

    // 3. 调用推荐接口

    const resMatch = await getRecommend(userId, resumeId)
    const rawMatches = resMatch?.data || []

    // 4. 转换为页面格式
    //    scoreDetail 解析全部交给 utils/matchScore，兼容新（数组+档位）旧（扁平对象）两种结构
    matches.value = rawMatches.map(m => {
      const detail = parseScoreDetail(m.scoreDetail)
      const band = m.band || detail.band || bandOfScore(m.matchScore)
      const meta = bandMeta(band)
      return {
        jobId: m.jobId,
        resumeId,
        title: m.title,
        matchScore: m.matchScore,
        band,
        bandLabel: m.bandLabel || detail.bandLabel || meta.label,
        bandColor: meta.color,
        bandBg: meta.bg,
        bandBorder: meta.border,
        detail,
        company: {
          name: m.companyName,
          logo: (m.companyName || '?').charAt(0),
          color: '#f97316',
          // 猎头/匿名公司：列表里可以按"只看具体公司"过滤（2026-10-21）
          anonymous: !m.companyName || /某|猎头/.test(m.companyName)
        },
        // 来源平台（后端 2026-10-21 起带回）：boss / zhilian / liepin
        source: m.source || '',
        location: m.city || '',
        salary: m.salaryRange || '',
        welfare: m.welfare || '',
        skills: m.skills || [],
        // 五维明细（新结构为数组，旧结构由 normalizeDimensions 转换）
        reasons: detail.dimensions
      }
    })

    // 统计
    const total = matches.value.length
    const avg = total > 0
      ? Math.round(matches.value.reduce((s, m) => s + m.matchScore, 0) / total)
      : 0
    stats.value = { totalMatches: total, avgScore: avg }
    // 2026-10-21：把结果写进 sessionStorage —— 从详情页返回时直接复用，不再重算
    saveCache()

    // T19：补拉岗位可信度。刻意**放在匹配结果之后**单独拉：
    // 可信度是"岗位 vs 真实性"，与匹配分（岗位 vs 简历）是两件事，
    // 不参与五维总分，也不该拖慢匹配的出结果速度 —— 拉不到就整行不显示。
    loadCredibility()

    // 动画。T89：刷新路径也要 resetRings —— 上一次动画把 ringAnimated 置成了 true，
    // 不重置的话 animateRings 会 early-return，刷新后的新数据（尤其新 jobId）
    // 环会停在 0% 或残留旧值（8bce154 的遗留问题，与缓存恢复同根因）。
    resetRings()
    nextTick(initAnimation)
    nextTick(animateRings)
  } catch (e) {
    console.error('加载推荐失败:', e)
    errorMsg.value = '加载失败，请检查网络后重试'
  } finally {
    loading.value = false
  }
}

// ==================== T19：岗位可信度提示 ====================

/** jobId -> 可信度报告（拉不到的记 null，模板里整行不渲染） */
const credMap = ref({})

/** 与后端 JobController#MAX_CREDIBILITY_BATCH 对齐：一次最多 50 条。 */
const CRED_BATCH_LIMIT = 50

/**
 * T96：改前这里是 20 条推荐 = 20 个并发 /job/{id}/credibility，
 * 每个都要在服务端跑一遍可信度评估。现在一次批量请求拿全。
 *
 * 仍然分批而不是无脑一把梭：后端对超过 50 条会回 400，
 * 而"一屏推荐"理论上不会超过 20 条 —— 真超了也不能静默丢掉后面几条
 * （那表现为"下面几张卡莫名其妙没有可信度提示"，比报错难查得多）。
 */
async function loadCredibility() {
  const ids = [...new Set(matches.value.map(m => m.jobId))]
    .filter(id => id && credMap.value[id] === undefined)
  for (let i = 0; i < ids.length; i += CRED_BATCH_LIMIT) {
    const part = ids.slice(i, i + CRED_BATCH_LIMIT)
    try {
      const res = await getJobCredibilityBatch(part)
      const data = res.data || {}
      for (const id of part) {
        // 后端对不存在的 id 返回 null（不会为一条缺失让整批失败）；
        // credMap 的结构与改前一致：jobId -> 报告 | null，模板不用动。
        credMap.value[id] = data[id] ?? null
      }
    } catch (e) {
      // 整批失败才走到这里：与改前逐条 catch 的行为一致 —— 拉不到就整行不渲染。
      for (const id of part) {
        credMap.value[id] = null
      }
    }
  }
}

/**
 * 一行提示文案，如「该岗位可信度 L4·信号可疑：猎头代招、匿名公司名」。
 *
 * <p>刻意<b>只放一行、不改五维展示</b>：可信度不是匹配质量，
 * 它只是提示"这个岗位本身的信息是否齐备"，两者混在一起会让人误以为分数被扣过。
 */
function credTip(jobId) {
  const r = credMap.value[jobId]
  if (!r) return ''
  const negatives = (r.signals || []).filter(s => s.delta < 0)
  const head = `该岗位可信度 ${r.credibilityLevel}·${r.credibilityLabel}`
  if (!negatives.length) return head + '：未命中负面信号'
  const names = negatives.slice(0, 2).map(s => s.codeLabel).join('、')
  return head + '：' + names + (negatives.length > 2 ? ` 等 ${negatives.length} 条` : '')
}

// -- 配色 --
// 维度进度条按"完成比例"着色，与档位无关
function getBarColor(percent) {
  if (percent >= 85) return '#f97316'
  if (percent >= 55) return '#f59e0b'
  if (percent >= 40) return '#64748b'
  return '#94a3b8'
}

// 动画

function dashOffset(radius, percent) {
  const circumference = 2 * Math.PI * radius
  return circumference - (percent / 100) * circumference
}

// T89（2026-10-21）：进度环改按 jobId 索引。原实现按「列表序号」索引，
// 但动画按 matches 的序号填、模板按 displayedMatches 的序号读 —— 只要开了
// 任何筛选（平台 tab / 只看具体公司 / 排除已收藏），两张序号就对不上，
// 环里显示的会是「另一张卡」的分数。按 jobId 一对一，筛选怎么变都不会串卡。
const ringProgresses = ref({})
const ringAnimated = ref(false)

function resetRings() {
  ringProgresses.value = {}
  ringAnimated.value = false
}

function animateRings() {
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (prefersReduced) {
    const target = {}
    matches.value.forEach(m => { target[m.jobId] = m.matchScore })
    ringProgresses.value = target
    ringAnimated.value = true
    return
  }
  if (ringAnimated.value || matches.value.length === 0) return
  ringAnimated.value = true

  matches.value.forEach((match, i) => {
    const start = { val: 0 }
    gsap.to(start, {
      val: match.matchScore,
      duration: 1.4,
      // T90：合并池最多 60 条（分源各 20），错峰不封顶的话第 60 张要等 6s
      // 才动 —— 切到平台 tab 看起来就像环坏了。封顶 1.5s，视觉上仍是瀑布感。
      delay: Math.min(i * 0.1, 1.5),
      ease: 'power2.out',
      onUpdate() {
        ringProgresses.value[match.jobId] = Math.round(start.val)
      }
    })
  })
}

function initAnimation() {
  if (!listRef.value) return
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches

  ctx.value = gsap.context(() => {
    const cards = listRef.value.querySelectorAll('.match-card')
    gsap.fromTo(
      cards,
      { opacity: 0, y: 32 },
      {
        opacity: 1,
        y: 0,
        duration: 0.6,
        ease: 'power3.out',
        stagger: 0.08,
        scrollTrigger: {
          trigger: listRef.value,
          start: 'top 85%',
          once: true
        }
      }
    )
  }, listRef.value)
}

// 跳转匹配详情
function goJobDetail(jobId, resumeId) {
  router.push(`/seeker/match/${resumeId}/${jobId}`)
}

/**
 * 收藏 / 忽略（2026-10-21）：后端 PUT /api/match/favorite/{matchId} 与 /ignore/{matchId}
 * 早就存在，但界面只有徽标没有按钮。这里把按钮接上：成功后就地更新徽标，不重拉整表。
 */
async function toggleHistory(h, kind) {
  const id = h.matchId
  if (!id) return
  const field = kind === 'favorite' ? 'isFavorite' : 'isIgnored'
  try {
    const res = kind === 'favorite' ? await toggleFavorite(id) : await toggleIgnore(id)
    if (res && res.code === 200) {
      h[field] = h[field] === 1 ? 0 : 1
      ElMessage.success(h[field] === 1 ? (kind === 'favorite' ? '已收藏' : '已忽略') : '已取消')
    } else {
      ElMessage.warning((res && res.message) || '操作失败')
    }
  } catch (e) {
    ElMessage.error((e && e.response && e.response.data && e.response.data.message) || '操作失败')
  }
}

// ==================== T33：我的匹配历史 ====================
/**
 * 两个 Tab 的数据来源刻意不同，必须在界面上说清楚，否则容易被误认为是同一份数据算了两遍：
 *   智能推荐   -> getRecommend()，现算，每次进来都重跑一遍引擎；
 *   我的匹配历史 -> getMatchHistory()，读 match_record 表，是历史上保存下来的快照。
 * 历史里的岗位名/公司名来自 score_detail 里的 jobTitle/companyName（引擎算的时候写进去的），
 * 所以不需要再额外请求岗位接口。
 */
const activeTab = ref('recommend')
const history = ref([])
const historyLoading = ref(false)
const historyError = ref('')

async function loadHistory() {
  historyLoading.value = true
  historyError.value = ''
  try {
    await userStore.fetchUserInfo()
    const userId = userStore.userInfo?.id
    if (!userId) {
      historyError.value = '请先登录'
      return
    }
    const res = await getMatchHistory(userId)
    const raw = res?.data || []
    history.value = raw.map(m => {
      // 自己解一遍 JSON：parseScoreDetail 只负责五维/要求，不透传 jobTitle 这类顶层字段
      let sd = {}
      try {
        sd = typeof m.scoreDetail === 'string' ? JSON.parse(m.scoreDetail) : (m.scoreDetail || {})
      } catch (e) {
        sd = {}
      }
      const detail = parseScoreDetail(m.scoreDetail)
      const band = m.band || sd.band || detail.band || bandOfScore(m.matchScore)
      const meta = bandMeta(band)
      return {
        matchId: m.id,
        jobId: m.jobId,
        resumeId: m.resumeId || 1,
        title: sd.jobTitle || ('岗位 #' + m.jobId),
        companyName: sd.companyName || '',
        matchScore: m.matchScore,
        band,
        bandLabel: sd.bandLabel || meta.label,
        bandColor: meta.color,
        bandBg: meta.bg,
        bandBorder: meta.border,
        isFavorite: m.isFavorite,
        isIgnored: m.isIgnored,
        detail
      }
    }).sort((a, b) => b.matchScore - a.matchScore)
  } catch (e) {
    console.error('加载匹配历史失败:', e)
    historyError.value = '加载失败，请检查网络后重试'
  } finally {
    historyLoading.value = false
  }
}

function switchTab(tab) {
  if (activeTab.value === tab) return
  activeTab.value = tab
  if (tab === 'history' && history.value.length === 0) {
    loadHistory()
  }
  if (tab === 'recommend') {
    // 切回来时列表重新挂载，动画要重建一次，否则卡片停在 opacity:0
    nextTick(() => {
      initAnimation()
      animateRings()
    })
  }
}

// ── 结果缓存（2026-10-21）────────────────────────────────────────────
// 目的：从详情页返回时不自动重算（用户要求「复用刷新按钮」）。
// 只放 sessionStorage：关标签页即失效，不会让"昨天的结果"冒充今天。
const CACHE_KEY = () => 'match-cache:' + (useUserStore().userInfo?.id || 'anon')

function restoreCache() {
  try {
    const raw = sessionStorage.getItem(CACHE_KEY())
    if (!raw) return false
    const c = JSON.parse(raw)
    if (!c || !Array.isArray(c.matches) || c.matches.length === 0) return false
    // T105：缓存必须"属于当前选中的这份简历"才恢复。
    // 没有这一条的话：用户切到简历 B、结果还没回来就点进详情页再返回，
    // 恢复的会是简历 A 的结果，而顶部选择器写着 B —— 一个不能说谎的界面。
    if (String(c.resumeId ?? '') !== String(selectedResumeId.value ?? '')) return false
    matches.value = c.matches
    if (c.stats) stats.value = c.stats
    if (Array.isArray(c.favJobIds)) favJobIds.value = new Set(c.favJobIds)
    // T89 任务1：筛选状态一并恢复（平台 tab / 只看具体公司 / 排除已收藏），
    // 否则从详情页返回后选择会被打回默认值。取值做校验，脏缓存不采纳。
    if (c.filters) {
      const validSources = ['all', ...PLATFORM_ORDER]
      if (validSources.includes(c.filters.sourceFilter)) sourceFilter.value = c.filters.sourceFilter
      onlyNamedCompany.value = c.filters.onlyNamedCompany === true
      excludeFavorite.value = c.filters.excludeFavorite === true
    }
    return true
  } catch {
    return false
  }
}

function saveCache() {
  // T105：**没有匹配结果就不要写缓存**。
  // 改前 saveCache 不看 matches 是否为空，切换简历时"先清空再请求"会把一份空缓存
  // 直接落盘，于是从详情页返回时 restoreCache 认为"没缓存"→ 又自动算一遍。
  if (!matches.value.length) return
  try {
    sessionStorage.setItem(CACHE_KEY(), JSON.stringify({
      // T105：结果属于哪份简历。没有它就无法判断"回来时该恢复还是该重算"。
      resumeId: selectedResumeId.value,
      matches: matches.value,
      stats: stats.value,
      favJobIds: Array.from(favJobIds.value || []),
      // T89 任务1：筛选状态入缓存，返回时原样恢复
      filters: {
        sourceFilter: sourceFilter.value,
        onlyNamedCompany: onlyNamedCompany.value,
        excludeFavorite: excludeFavorite.value
      }
    }))
  } catch {
    /* 超配额/隐私模式：缓存失败不影响功能 */
  }
}

/** 切换简历时清掉缓存 —— 否则旧简历的结果会在下次进页面时"复活"。 */
function clearCache() {
  try {
    sessionStorage.removeItem(CACHE_KEY())
  } catch {
    /* 忽略 */
  }
}

// ── 平台筛选 + 排除已收藏（2026-10-21 用户要求）──────────────────────
// 平台：全部 / BOSS / 智联 / 猎聘（数据来自后端 RecommendItem.source）
// 排除已收藏：按 jobId 与「我的匹配历史」里 isFavorite=1 的记录比对
/** 平台筛选按钮（2026-10-21 用户要求：平台区分按钮放在智能匹配页）。 */
const platformOptions = [
  { label: '全部', value: 'all' },
  { label: 'BOSS', value: 'boss' },
  { label: '智联', value: 'zhilian' },
  { label: '猎聘', value: 'liepin' }
]
const sourceCount = (src) => matches.value.filter((m) => (m.source || '') === src).length
const sourceFilter = ref('all')
const excludeFavorite = ref(false)
const favJobIds = ref(new Set())

// T89 任务1：筛选状态一变就落缓存 —— saveCache 只在 loadRecommend /
// loadFavoriteIds 里调用的话，用户改完筛选再进详情页，返回时就被打回默认值了。
// （watch 在 setup 期立即求值，必须放在上面三个 ref 声明之后，否则 TDZ 报错）
watch([sourceFilter, onlyNamedCompany, excludeFavorite], () => saveCache())

async function loadFavoriteIds() {
  try {
    const uid = useUserStore().userInfo?.id
    if (!uid) return
    const res = await getMatchHistory(uid)
    const ids = (res?.data || []).filter((r) => r.isFavorite === 1).map((r) => Number(r.jobId))
    favJobIds.value = new Set(ids)
    saveCache()
  } catch {
    /* 拿不到就当作没有收藏 */
  }
}

onMounted(() => {
  resetRings()
  // ── T105：进页面**不再自动请求推荐** ──────────────────────────────
  // 改前这里是 loadRecommend()：一进来就拿最新那份简历跑一遍引擎（几千个岗位打分，
  // 一次几秒），用户既没法选简历、也不知道跑的是哪份。
  // 现在推荐只由两个动作触发：「开始匹配」按钮、切换简历。
  //
  // 唯一不动的是"从详情页返回"这条老要求（2026-10-21）：如果本会话缓存里
  // 正好是当前这份简历的结果，就恢复它，绝不重算 —— 恢复逻辑在
  // onResumesLoaded 里（要等选择器确定选中的是哪份简历才能比对）。
  loadAiQuota()
  // T89 任务1：「排除已收藏」依赖的 favJobIds 在 8bce154 里从没被加载过
  // （loadFavoriteIds 定义了但零调用点，勾了也不起作用）。恢复路径先用
  // 缓存值顶着（避免首帧闪动），这里再拉一次最新收藏 —— 用户刚在详情页
  // 收藏过的岗位，返回后就能被「排除已收藏」正确过滤。
  loadFavoriteIds()
})

onUnmounted(() => {
  ctx.value?.revert()
})
</script>

<template>
  <div class="match-page">
    <!-- Page Header -->
    <section class="page-header">
      <div class="container">
        <div class="page-header__content">
          <div class="page-icon">
            <TrendCharts style="width:28px;height:28px;color:#f97316;" />
          </div>
          <h1 class="page-title">智能匹配</h1>
          <p class="page-subtitle">基于你的简历与求职偏好，精选最合适的职位</p>
        </div>
      </div>
    </section>

    <!--
      T105：先选简历，再匹配。
      改前这块区域不存在 —— 页面一进来就自动拿"最新一份简历"跑引擎，用户既不知道
      用的是哪份，也没法换一份试试。现在匹配只由两个动作触发：
      这里的「开始匹配」，或者换一份简历。
    -->
    <section
      v-if="activeTab === 'recommend' && !noResume && !noUsableResume"
      class="resume-bar-section"
    >
      <div class="container">
        <div class="resume-bar">
          <label class="resume-bar__label">用哪份简历匹配</label>
          <ResumePicker
            v-model="selectedResumeId"
            :preferred-id="route.query.resumeId"
            placeholder="选择一份简历"
            @loaded="onResumesLoaded"
            @change="onResumeChange"
          />
          <el-button type="primary" :loading="loading" @click="startMatch">
            开始匹配
          </el-button>
          <span class="resume-bar__hint">
            只有「已解析」的简历可选；换简历会自动重新匹配。
          </span>
        </div>
      </div>
    </section>

    <!--
      T33：两个 Tab 的数据来源不同 ——
      「智能推荐」现算，「我的匹配历史」读 match_record 快照。理由见 switchTab() 上的注释。
    -->
    <section class="tab-section">
      <div class="container">
        <div class="tab-switch">
          <button
            class="tab-switch__item"
            :class="{ 'is-active': activeTab === 'recommend' }"
            @click="switchTab('recommend')">
            智能推荐
          </button>
          <button
            class="tab-switch__item"
            :class="{ 'is-active': activeTab === 'history' }"
            @click="switchTab('history')">
            我的匹配历史
          </button>
        </div>
      </div>
    </section>

    <!--
      AI 增强不可用时的温和提示（T16/P2）。
      注意这里是"提示"不是"报错"：下方规则匹配结果照常展示，
      页面其余部分完全不受影响。
    -->
    <section v-if="aiQuota && !aiQuota.canUseAI" class="ai-hint-section">
      <div class="container">
        <div class="ai-hint">
          <span class="ai-hint__text">
            AI 增强文案暂不可用：{{ aiQuota.reason }}
          </span>
          <button class="ai-hint__link" @click="$router.push('/seeker/profile')">
            去填写 API Key
          </button>
        </div>
      </div>
    </section>

    <template v-if="activeTab === 'recommend'">
    <!-- Loading -->
    <section v-if="loading" class="match-section">
      <div class="container" style="text-align:center;padding:48px 0;color:#a8a29e;">
        正在为你智能匹配...
      </div>
    </section>    <!-- 无简历 -->
    <section v-else-if="noResume" class="match-section">
      <div class="container" style="text-align:center;padding:48px 0;">
        <p style="color:#78716c;font-size:16px;margin-bottom:16px;">还没有上传简历，无法进行匹配</p>
        <button class="action-btn" @click="$router.push('/seeker/resume')">去上传简历</button>
      </div>
    </section>

    <!--
      T105：有简历，但一份都没解析成功。
      和"压根没有简历"分开说：这里的下一步不是"去上传"，而是"去简历管理看为什么没解析出来"
      （可能是传了非简历文件被标成未识别，也可能是解析服务/Key 的问题）。
    -->
    <section v-else-if="noUsableResume" class="match-section">
      <div class="container" style="text-align:center;padding:48px 0;">
        <p style="color:#78716c;font-size:16px;margin-bottom:8px;">还没有「已解析」的简历，暂时无法匹配</p>
        <p style="color:#a8a29e;font-size:13px;margin-bottom:16px;line-height:1.8;">
          匹配要用简历里的技能、经历、期望城市这些结构化数据，所以必须先解析成功。
          去简历管理看看那一份卡在"待解析 / 未识别 / 解析失败"的简历。
        </p>
        <button class="action-btn" @click="$router.push('/seeker/resume')">去简历管理</button>
      </div>
    </section>

    <!--
      T105：还没开始匹配。
      这是本单最核心的界面变化 —— 改前进页面就直接开算，现在必须先选简历、再点按钮。
      所以"空白"必须解释清楚，否则用户会以为页面坏了。
    -->
    <section v-else-if="!started && matches.length === 0 && !errorMsg" class="match-section">
      <div class="container" style="text-align:center;padding:48px 0;">
        <p style="color:#57534e;font-size:16px;margin:0 0 8px;">选好简历后，点上面的「开始匹配」</p>
        <p style="color:#a8a29e;font-size:13px;line-height:1.8;margin:0;">
          匹配是把<b>你选中的那份简历</b>和此刻所有在招岗位逐个打分，一次几秒钟。<br>
          换一份简历再匹配，结果会完全不同 —— 所以这一步交给你决定。
        </p>
      </div>
    </section>

    <!-- 错误 -->
    <section v-else-if="errorMsg" class="match-section">
      <div class="container" style="text-align:center;padding:48px 0;">
        <p style="color:#ef4444;font-size:16px;">{{ errorMsg }}</p>
        <button class="action-btn" style="margin-top:16px;" @click="loadRecommend">重试</button>
      </div>
    </section>

    <!--
      无匹配结果（T66）。
      口径取自后端现状，不写"最近 N 天"这类窗口 —— 推荐链路**没有时间窗口**：
      `MatchRecommend` → POST /api/match/recommend → `MatchServiceImpl#recommend`
      → `MatchServiceImpl#listOnSaleJobs` → job-service `GET /api/job/list`
      （该端点内部固定 status = 1），是对**当前全部在招岗位**现算一遍。
      所以空结果只可能是下面两种，都不是"页面坏了"，如实说明并给出下一步。
    -->
    <section v-else-if="matches.length === 0" class="match-section">
      <div class="container" style="text-align:center;padding:48px 0;">
        <p style="color:#57534e;font-size:16px;margin:0 0 10px;">当前没有可推荐的在招岗位</p>
        <p style="color:#a8a29e;font-size:13px;line-height:1.8;margin:0 auto;max-width:640px;">
          匹配的算法是：拿你的简历，对<b>此刻所有在招岗位</b>逐个打分，再取分数最高的若干条。
          它<b>不是</b>"最近多少天"的窗口查询 —— 所以这里空着只有两种可能：
          ① 岗位库里此刻没有已上线的岗位（下一次采集入库后就会恢复）；
          ② 岗位列表这一次没取到（服务之间的调用偶发抖动）。
          两种都<b>不是接口出错</b>，也不是你的操作有问题。
        </p>
        <button class="action-btn" style="margin-top:16px;" @click="loadRecommend">重新匹配</button>
      </div>
    </section>

    <template v-else>
      <!-- Stats Bar -->
      <section class="stats-section">
        <div class="container">
          <div class="stats-bar">
            <div class="stat-item">
              <div class="stat-value">{{ stats.totalMatches }}</div>
              <div class="stat-label">为你匹配</div>
            </div>
            <div class="stat-divider" />
            <div class="stat-item">
              <div class="stat-value">{{ stats.avgScore }}%</div>
              <div class="stat-label">平均匹配度</div>
            </div>
            <div class="stat-divider" />
            <div class="stat-item">
              <div class="stat-value stat-value--accent">Top 3</div>
              <div class="stat-label">推荐优先查看</div>
            </div>
            <div class="stat-right">
              <!-- 2026-10-21：平台筛选（用户要的「平台区分按钮」） -->
              <div class="platform-tabs">
                <button
                  v-for="opt in platformOptions"
                  :key="opt.value"
                  class="platform-tabs__item"
                  :class="{ 'is-active': sourceFilter === opt.value }"
                  @click="sourceFilter = opt.value"
                >{{ opt.label }}<span v-if="opt.value !== 'all'" class="platform-tabs__count">{{ sourceCount(opt.value) }}</span></button>
              </div>
              <!-- 2026-10-21：仅查看具体公司（猎头/匿名岗位公司名是「某XX公司」） -->
              <label class="only-named-toggle" title="猎头/匿名岗位的公司名是「某XX公司」，打开后只在列表里隐藏它们">
                <input v-model="onlyNamedCompany" type="checkbox" />
                <span>只看具体公司</span>
              </label>
              <!-- 2026-10-21：排除已收藏 -->
              <label class="only-named-toggle" title="隐藏你在「匹配历史」里已收藏的岗位">
                <input v-model="excludeFavorite" type="checkbox" />
                <span>排除已收藏</span>
              </label>
              <span v-if="hiddenByFilter > 0" class="only-named-toggle__count">已隐藏 {{ hiddenByFilter }}</span>
              <button class="refresh-btn" @click="loadRecommend">
                <el-icon><RefreshRight /></el-icon>
                刷新
              </button>
            </div>
          </div>
        </div>
      </section>

      <!-- Match Cards -->
      <section class="match-section">
        <div class="container">
          <div ref="listRef" class="match-list">
            <article
              v-for="(match, index) in displayedMatches"
              :key="match.jobId"
              class="match-card"
            >
              <!-- Ring -->
              <div class="match-ring-wrap">
                <svg class="match-ring" viewBox="0 0 100 100" width="100" height="100">
                  <circle
                    cx="50" cy="50" r="40"
                    fill="none"
                    stroke="#f5f5f4"
                    stroke-width="8"
                  />
                  <circle
                    cx="50" cy="50" r="40"
                    fill="none"
                    :stroke="match.bandColor"
                    stroke-width="8"
                    stroke-linecap="round"
                    :stroke-dasharray="2 * Math.PI * 40"
                    :stroke-dashoffset="dashOffset(40, ringProgresses[match.jobId] || 0)"
                    transform="rotate(-90 50 50)"
                    style="transition: stroke-dashoffset 0.05s linear;"
                  />
                </svg>
                <div class="match-ring__inner">
                  <div class="match-ring__scoreRow">
                    <span
                      class="match-ring__score"
                      :style="{ color: match.bandColor }"
                    >{{ ringProgresses[match.jobId] || 0 }}</span>
                    <span class="match-ring__pct">%</span>
                  </div>
                </div>
              </div>

              <!-- Info -->
              <div class="match-info">
                <div class="match-info__top">
                  <div class="match-rank" v-if="index < 3">TOP {{ index + 1 }}</div>
                  <div
                    class="match-badge"
                    :style="{
                      background: match.bandBg,
                      color: match.bandColor,
                      borderColor: match.bandBorder
                    }"
                  >{{ match.bandLabel }}</div>
                  <!-- 2026-10-21：来源平台（boss / zhilian / liepin） -->
                  <div v-if="match.source" class="match-source" :class="'match-source--' + match.source">
                    {{ sourceLabel(match.source) }}
                  </div>
                  <div
                    v-if="match.detail.promptInjectionDetected"
                    class="match-warn"
                    title="岗位描述中检测到疑似提示词注入，仅记录、不执行其指令"
                  >已忽略异常指令</div>
                </div>

                <h3 class="match-title">{{ match.title }}</h3>

                <div class="match-company">
                  <span
                    class="company-logo"
                    :style="{ background: match.company.color }"
                  >{{ match.company.logo }}</span>
                  <span class="company-name">{{ match.company.name }}</span>
                </div>

                <div class="match-meta">
                  <span class="match-meta__item">
                    <el-icon><Location /></el-icon>
                    {{ match.location }}
                  </span>
                  <span class="match-meta__item">
                    <el-icon><Money /></el-icon>
                    {{ match.salary }}
                  </span>
                </div>

                <!-- T19：可信度提示。独立于五维匹配展示，不参与匹配分。
                     T104：行末挂 ⓘ 图标 —— 用户看得到「L4·信号可疑」却不知道等级含义。 -->
                <p v-if="credTip(match.jobId)" class="match-cred">
                  <span class="match-cred__text">{{ credTip(match.jobId) }}</span>
                  <CredibilityLegend variant="icon" />
                </p>
              </div>

              <!-- Reasons (维度评分) -->
              <div class="match-reasons">
                <div class="reasons-title">匹配维度</div>
                <ul class="reasons-list">
                  <li v-if="!match.reasons.length" class="reason-empty">暂无维度明细</li>
                  <li
                    v-for="reason in match.reasons"
                    :key="reason.label"
                    class="reason-item"
                    :title="reason.reason"
                  >
                    <div class="reason-header">
                      <span class="reason-label">{{ reason.label }}</span>
                      <span class="reason-score">{{ reason.score }}<span class="reason-max">/{{ reason.max }}</span></span>
                    </div>
                    <div class="reason-bar-wrap">
                      <div
                        class="reason-bar"
                        :style="{
                          width: (reason.score / reason.max * 100) + '%',
                          background: getBarColor(reason.score / reason.max * 100)
                        }"
                      />
                    </div>
                  </li>
                </ul>
              </div>

              <!-- Action -->
              <div class="match-action">
                <button class="action-btn" @click="goJobDetail(match.jobId, match.resumeId)">查看详情</button>
              </div>
            </article>
          </div>
        </div>
      </section>
    </template>
    </template>

    <!-- T33：我的匹配历史（读 match_record 快照） -->
    <template v-else>
      <section class="match-section">
        <div class="container">
          <p class="history-note">
            以下 {{ history.length }} 条是保存在 match_record 里的历史匹配快照，
            与「智能推荐」Tab 的现算结果相互独立 —— 这里展示的是历史保存下来的结论。
          </p>

          <div v-if="historyLoading" style="text-align:center;padding:48px 0;color:#a8a29e;">
            正在加载匹配历史...
          </div>
          <p v-else-if="historyError" style="text-align:center;padding:48px 0;color:#ef4444;">
            {{ historyError }}
          </p>
          <div v-else-if="history.length === 0" style="text-align:center;padding:48px 0;color:#a8a29e;">
            还没有保存过匹配记录
          </div>

          <div v-else class="history-list">
            <article v-for="h in history" :key="h.matchId" class="history-card">
              <div
                class="history-card__score"
                :style="{ background: h.bandBg, color: h.bandColor, borderColor: h.bandBorder }">
                <span class="history-card__num">{{ h.matchScore }}</span>
                <span class="history-card__band">{{ h.band }} · {{ h.bandLabel }}</span>
              </div>
              <div class="history-card__main">
                <h3 class="history-card__title">{{ h.title }}</h3>
                <p class="history-card__meta">
                  {{ h.companyName }} · 岗位 #{{ h.jobId }}
                  <span v-if="h.isFavorite === 1" class="history-tag">已收藏</span>
                  <span v-if="h.isIgnored === 1" class="history-tag history-tag--muted">已忽略</span>
                </p>
              </div>
              <div class="history-card__action">
                <!-- 2026-10-21：后端早就有 /favorite、/ignore 两个接口，但界面只有徽标没有按钮。
                     现在把按钮接上（徽标仍由接口返回的字段驱动）。
                     T90：三个按钮统一白底黑边胶囊（原来 --ghost 类挂了但样式区从没定义过，
                     三个全是纯黑实心块）。 -->
                <button
                  class="action-btn"
                  :class="{ 'is-on': h.isFavorite === 1 }"
                  @click="toggleHistory(h, 'favorite')"
                >{{ h.isFavorite === 1 ? '取消收藏' : '收藏' }}</button>
                <button
                  class="action-btn"
                  :class="{ 'is-on': h.isIgnored === 1 }"
                  @click="toggleHistory(h, 'ignore')"
                >{{ h.isIgnored === 1 ? '取消忽略' : '忽略' }}</button>
                <button class="action-btn" @click="goJobDetail(h.jobId, h.resumeId)">查看详情</button>
              </div>
            </article>
          </div>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.match-page {
  min-height: 100vh;
  background: #fafaf9;
}

/* Header */
.page-header {
  padding: 96px 0 40px;
  background: #fafaf9;
}

.container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 0 24px;
}

.page-header__content {
  max-width: 520px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.page-icon {
  width: 56px;
  height: 56px;
  background: #fff7ed;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
}

.page-title {
  font-size: 2.25rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  line-height: 1.1;
  margin: 0;
}

.page-subtitle {
  font-size: 1.0625rem;
  color: #78716c;
  margin: 0;
  line-height: 1.5;
}

/* AI 增强不可用提示（温和，不阻断） */
.ai-hint-section {
  padding: 0 0 20px;
}

.ai-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  background: #fffbeb;
  border: 1px dashed #fde68a;
  border-radius: 12px;
  padding: 12px 16px;
}

.ai-hint__text {
  font-size: 13px;
  color: #b45309;
  line-height: 1.6;
}

.ai-hint__link {
  background: none;
  border: none;
  padding: 0;
  font-size: 13px;
  font-weight: 600;
  color: #f97316;
  cursor: pointer;
  font-family: inherit;
  white-space: nowrap;
}

.ai-hint__link:hover {
  text-decoration: underline;
}

/* Stats */
.stats-section {
  padding: 0 0 24px;
}

.stats-bar {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 28px;
  display: flex;
  align-items: center;
  gap: 0;
  box-shadow: 0 1px 3px rgba(0,0,0,0.04);
}

.stat-item {
  flex: 1;
  text-align: center;
}

.stat-value {
  font-size: 1.75rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  line-height: 1.1;
}

.stat-value--accent {
  color: #f97316;
}

.stat-label {
  font-size: 13px;
  color: #a8a29e;
  margin-top: 4px;
  font-weight: 500;
}

.stat-divider {
  width: 1px;
  height: 40px;
  background: #e7e5e4;
  margin: 0 24px;
  flex-shrink: 0;
}

.stat-right {
  margin-left: auto;
}

.refresh-btn {
  display: flex;
  align-items: center;
  gap: 4px;
  background: none;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  padding: 6px 14px;
  font-size: 13px;
  color: #78716c;
  cursor: pointer;
  font-family: inherit;
  transition: all 0.2s;
}

.refresh-btn:hover {
  background: #f5f5f4;
  color: #57534e;
}

/* Match List */
.match-section {
  padding: 8px 0 80px;
}

.match-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.match-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 24px;
  display: grid;
  grid-template-columns: 100px 1fr 1fr auto;
  gap: 24px;
  align-items: center;
  transition: all 0.25s cubic-bezier(0.16, 1, 0.3, 1);
}

.match-card:hover {
  border-color: #fdba74;
  box-shadow: 0 8px 28px rgba(249,115,22,0.08), 0 2px 8px rgba(0,0,0,0.05);
  transform: translateY(-2px);
}

/* Ring */
.match-ring-wrap {
  position: relative;
  width: 100px;
  height: 100px;
  flex-shrink: 0;
}

.match-ring {
  display: block;
}

.match-ring__inner {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
}

.match-ring__scoreRow {
  display: flex;
  align-items: flex-end;
  line-height: 1;
  gap: 1px;
}

.match-ring__score {
  font-size: 1.5rem;
  font-weight: 700;
  letter-spacing: -0.04em;
  line-height: 1;
}

.match-ring__pct {
  font-size: 0.75rem;
  font-weight: 600;
  color: #a8a29e;
  margin-bottom: 2px;
}

/* Info */
.match-info {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.match-info__top {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.match-rank {
  font-size: 10px;
  font-weight: 700;
  color: #ffffff;
  background: #f97316;
  padding: 2px 8px;
  border-radius: 4px;
  letter-spacing: 0.05em;
}

.match-source {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border-radius: 6px;
  font-size: 0.75rem;
  font-weight: 600;
  background: #f5f5f4;
  color: #57534e;
  border: 1px solid #e7e5e4;
}

.match-source--liepin { background: #f5f3ff; color: #6d28d9; border-color: #ddd6fe; }
.match-source--zhilian { background: #eff6ff; color: #1d4ed8; border-color: #dbeafe; }
.match-source--boss { background: #f0fdf4; color: #15803d; border-color: #dcfce7; }

.platform-tabs {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  background: #f5f5f4;
  border-radius: 999px;
}

.platform-tabs__item {
  padding: 4px 12px;
  font-size: 0.8125rem;
  color: #57534e;
  background: transparent;
  border: none;
  border-radius: 999px;
  cursor: pointer;
}

.platform-tabs__item.is-active {
  background: #fff;
  color: #c2410c;
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(0,0,0,.06);
}

.platform-tabs__count {
  margin-left: 4px;
  color: #a8a29e;
  font-size: 0.75rem;
}

.only-named-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 0.8125rem;
  color: #57534e;
  cursor: pointer;
  user-select: none;
}

.only-named-toggle input { cursor: pointer; }

.only-named-toggle__count {
  color: #a8a29e;
  font-size: 0.75rem;
}

.match-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
  border: 1px solid transparent;
}

/* 提示词注入告警：采集来的 JD 里出现针对评审者的祈使句时只提示、不执行 */
.match-warn {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
  color: #b91c1c;
  background: #fef2f2;
  border: 1px dashed #fca5a5;
}

.reason-empty {
  font-size: 12px;
  color: #a8a29e;
}

.match-title {
  font-size: 1.0625rem;
  font-weight: 600;
  color: #18181b;
  letter-spacing: -0.01em;
  margin: 0;
  line-height: 1.3;
  cursor: pointer;
}

.match-title:hover {
  color: #f97316;
}

.match-company {
  display: flex;
  align-items: center;
  gap: 8px;
}

.company-logo {
  width: 24px;
  height: 24px;
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
  font-size: 10px;
  font-weight: 700;
}

.company-name {
  font-size: 14px;
  color: #57534e;
  font-weight: 500;
}

.match-meta {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-top: 4px;
}

/* T19：可信度提示。用中性灰而非红色 —— 它是提示，不是警告，
   配色一旦太抢眼就会被读成"这个岗位有问题"。 */
/* T104：可信度提示行改成"文案 + ⓘ 图标"两段。图标固定 16px、不参与伸缩，
   行盒高度仍由 12px/1.6 的文字决定 —— 不会把卡片多撑出一行。 */
.match-cred {
  margin: 8px 0 0;
  font-size: 12px;
  color: #78716c;
  line-height: 1.6;
  display: flex;
  align-items: center;
  gap: 4px;
}

.match-cred__text {
  flex: 1 1 auto;
  min-width: 0;
}

.match-cred .cred-legend {
  flex: none;
}

.match-meta__item {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 13px;
  color: #78716c;
}

/* Reasons */
.match-reasons {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.reasons-title {
  font-size: 12px;
  font-weight: 600;
  color: #a8a29e;
  text-transform: uppercase;
  letter-spacing: 0.08em;
  margin-bottom: 4px;
}

.reasons-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.reason-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.reason-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.reason-label {
  font-size: 13px;
  color: #57534e;
  font-weight: 500;
}

.reason-score {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
}

.reason-max {
  font-size: 11px;
  font-weight: 400;
  color: #a8a29e;
  margin-left: 1px;
}

.reason-bar-wrap {
  width: 100%;
  height: 6px;
  background: #f5f5f4;
  border-radius: 3px;
  overflow: hidden;
}

.reason-bar {
  height: 100%;
  border-radius: 3px;
  transition: width 0.6s cubic-bezier(0.16, 1, 0.3, 1);
}

/* Action */
.match-action {
  flex-shrink: 0;
}

/* Action —— T90：白底 + 黑描边 + 胶囊圆角 + 加粗（用户参考 SUBMIT 徽标定的调性），
   收藏 / 忽略 / 查看详情三个按钮共用同一套，不再有"谁比谁更黑"。 */
.action-btn {
  padding: 8px 22px;
  background: #ffffff;
  color: #18181b;
  border: 1.5px solid #18181b;
  border-radius: 999px;
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 0.02em;
  line-height: 1.2;
  cursor: pointer;
  transition: background 0.18s ease, color 0.18s ease, transform 0.18s ease;
  font-family: inherit;
  white-space: nowrap;
}

.action-btn:hover {
  background: #18181b;
  color: #ffffff;
  transform: translateY(-1px);
}

.action-btn:active {
  transform: scale(0.97);
}

/* 选中态（已收藏/已忽略）：浅色底 + 深色字，黑边保留 ——
   与白底统一，hover 时同样轻微反色。 */
.action-btn.is-on {
  background: #fff7ed;
  color: #c2410c;
}

.action-btn.is-on:hover {
  background: #18181b;
  color: #ffffff;
}

/* Responsive */
@media (max-width: 1024px) {
  .match-card {
    grid-template-columns: 80px 1fr;
    grid-template-rows: auto auto;
  }

  .match-ring-wrap {
    width: 80px;
    height: 80px;
    grid-row: 1;
    grid-column: 1;
  }

  .match-info {
    grid-row: 1;
    grid-column: 2;
  }

  .match-reasons {
    grid-row: 2;
    grid-column: 1 / -1;
  }

  .match-action {
    display: none;
  }
}

@media (max-width: 768px) {
  .page-header {
    padding: 80px 0 24px;
  }

  .page-title {
    font-size: 1.75rem;
  }

  .stats-bar {
    flex-wrap: wrap;
    gap: 16px;
    padding: 16px;
  }

  .stat-divider {
    display: none;
  }

  .stat-item {
    flex: 0 0 calc(50% - 8px);
  }

  .stat-right {
    flex: 0 0 100%;
  }

  .match-card {
    grid-template-columns: 64px 1fr;
    padding: 16px;
    gap: 16px;
  }

  .match-ring-wrap {
    width: 64px;
    height: 64px;
  }

  .match-ring__score {
    font-size: 1.25rem;
  }
}

/* ===== T33：Tab 切换器 + 我的匹配历史 ===== */
/* T105：简历选择条 —— 智能推荐 Tab 专有，放在页头和 Tab 之间 */
.resume-bar-section {
  padding: 14px 0 0;
}

.resume-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  padding: 12px 16px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
}

.resume-bar__label {
  font-size: 13px;
  font-weight: 600;
  color: #57534e;
  flex-shrink: 0;
}

.resume-bar__hint {
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

@media (max-width: 640px) {
  .resume-bar {
    gap: 8px;
  }
  .resume-bar__hint {
    width: 100%;
  }
}

.tab-section {
  padding: 16px 0 0;
}
.tab-switch {
  display: flex;
  gap: 8px;
  border-bottom: 1px solid #e7e5e4;
}
.tab-switch__item {
  padding: 10px 18px;
  border: none;
  background: transparent;
  color: #78716c;
  font-size: 15px;
  cursor: pointer;
  border-bottom: 2px solid transparent;
  transition: color .15s, border-color .15s;
}
.tab-switch__item:hover {
  color: #f97316;
}
.tab-switch__item.is-active {
  color: #f97316;
  border-bottom-color: #f97316;
  font-weight: 600;
}
.history-note {
  margin: 16px 0 20px;
  padding: 10px 14px;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  border-radius: 8px;
  color: #9a3412;
  font-size: 13px;
  line-height: 1.6;
}
.history-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.history-card {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 14px 18px;
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  transition: box-shadow .15s;
}
.history-card:hover {
  box-shadow: 0 4px 16px rgba(0, 0, 0, .06);
}
.history-card__score {
  flex: 0 0 96px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 0;
  border: 1px solid;
  border-radius: 10px;
}
.history-card__num {
  font-size: 20px;
  font-weight: 700;
}
.history-card__band {
  font-size: 12px;
}
.history-card__main {
  flex: 1;
  min-width: 0;
}
.history-card__title {
  margin: 0 0 4px;
  font-size: 16px;
  font-weight: 600;
  color: #292524;
}
.history-card__meta {
  margin: 0;
  font-size: 13px;
  color: #78716c;
}
.history-tag {
  display: inline-block;
  margin-left: 8px;
  padding: 1px 8px;
  border-radius: 10px;
  background: #fff7ed;
  color: #c2410c;
  font-size: 12px;
}
.history-tag--muted {
  background: #f5f5f4;
  color: #78716c;
}
.history-card__action {
  flex: 0 0 auto;
  /* T90：三个胶囊按钮统一间距（原来靠模板里的空白字符分隔，宽窄不一） */
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
