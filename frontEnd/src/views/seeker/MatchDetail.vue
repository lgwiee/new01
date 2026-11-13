<script setup>
import { ref, onMounted, computed, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { Location, Money, ArrowLeft, TopRight } from '@element-plus/icons-vue'
import { getRecommendDetail, explainMatch, getMatchHistory, saveMatch, toggleFavorite, toggleIgnore } from '@/api/match'
import { useUserStore } from '@/store/user'
import { getJobCredibility } from '@/api/job'
// T104：信任度 L1–L5 解释悬窗（那行可信度提示末尾，图标形态）
import CredibilityLegend from '@/components/business/CredibilityLegend.vue'
import { createApplication } from '@/api/application'
// T190: sourceFullLabel 统一到 utils/jobDisplay.js（原与整页那份逐字相同）
import { sourceFullLabel } from '@/utils/jobDisplay'
import {
  parseScoreDetail,
  normalizeDimensions,
  bandMeta,
  bandOfScore,
  IMPORTANCE_META,
  EVIDENCE_META,
  MATCH_META
} from '@/utils/matchScore'

const route = useRoute()
const router = useRouter()

const resumeId = Number(route.params.resumeId)
const jobId = Number(route.params.jobId)

const loading = ref(true)
const errorMsg = ref('')
const detail = ref(null)

// 维度说明：新结构 key(skill/city/...) 与旧结构 key(skillScore/...) 都给，保证旧数据也有提示
const dimensionTips = {
  skill: '岗位要求技能的覆盖程度：精确命中，加上 skill_relation 中的相近技能按权重折算的部分分',
  skillScore: '你的技能与岗位要求的匹配程度（旧版口径）',
  city: '期望城市与岗位所在城市。岗位存的是"城市+区县"，按前缀/包含命中算同城',
  cityScore: '期望城市与岗位所在地的一致程度',
  salary: '期望薪资与岗位薪资区间的重叠情况，只看是否冲突，不奖励"越高越好"',
  salaryScore: '你的期望薪资与岗位薪资范围的重合度',
  experience: '累计工作年限与岗位经验要求比对',
  experienceScore: '累计工作年限与岗位经验要求的匹配程度',
  education: '最高学历是否满足岗位要求（按序数比例给部分分）',
  educationScore: '最高学历是否满足岗位要求',
  titleScore: '岗位标题中的技术词在你的技能中出现的次数（旧版口径）'
}

/** 兼容解析后的完整明细（新结构 / 旧结构都吃） */
const parsed = computed(() => parseScoreDetail(detail.value?.scoreDetail))

const dimensions = computed(() =>
  normalizeDimensions(parsed.value.dimensions).map(d => ({
    ...d,
    percent: Math.round((d.score / (d.max || 1)) * 100),
    tip: dimensionTips[d.key] || ''
  }))
)

/** 档位：优先取后端的 band；旧数据没有时按分数推算，保证五档始终存在 */
const band = computed(() => parsed.value.band || detail.value?.band || bandOfScore(detail.value?.matchScore))
const bandLabel = computed(
  () => detail.value?.bandLabel || parsed.value.bandLabel || bandMeta(band.value).label
)
const bandTheme = computed(() => bandMeta(band.value))
const bandStyle = computed(() => {
  const m = bandTheme.value
  return { background: m.bg, color: m.color, borderColor: m.border }
})

/**
 * T60 / E5：薪资差距。
 *
 * 数据来自后端的结构化字段 salaryGap（同一个 SalaryGapAnalyzer 产出，
 * /recommend/{resumeId}/{jobId} 与 /api/match/explain 两份响应里都有）。
 * 这里刻意读 recommend-detail 那一份：它进页面就加载、不调 AI、不花额度 ——
 * 薪资差距是**规则算出来的结论**，不该被绑在「生成 AI 解读」按钮上。
 */
const salaryGap = computed(() => detail.value?.salaryGap || null)

/**
 * 展示色调：有缺口=橙，不冲突/更高=绿，信息不全=灰。
 *
 * 「信息不全」必须是**灰色中性**，不能用绿 —— 它说的是"数据不够、所以没扣分"，
 * 不是"薪资很合适"。用绿会把数据缺口渲染成优点。
 */
const salaryTone = computed(() => {
  const d = salaryGap.value?.direction
  if (d === 'JOB_BELOW_EXPECTATION') return 'warn'
  if (d === 'INSUFFICIENT_DATA') return 'neutral'
  return 'good'
})

/** 差距幅度：0.00 显示成 0，10.70 显示成 10.7；信息不全时返回 null（不猜）。 */
const salaryGapAmount = computed(() => {
  const v = salaryGap.value?.gapAmount
  if (v === null || v === undefined) return null
  return String(Number(v))
})

/** 单向闸门被触发时的说明（critical 缺失封顶 C / high 缺失封顶 B） */
const gateNote = computed(() => {
  const p = parsed.value
  if (!p.gateApplied) return ''
  const pre = p.bandByScore && p.bandByScore !== p.band ? `纯分数档位为 ${p.bandByScore}，` : ''
  return `${pre}因存在关键要求缺失，档位已按下压规则封顶至 ${p.band}。`
})

function getBarColor(percent) {
  if (percent >= 85) return '#f97316'
  if (percent >= 55) return '#f59e0b'
  if (percent >= 40) return '#64748b'
  return '#94a3b8'
}

function importanceMeta(v) {
  return IMPORTANCE_META[v] || { label: v || '—', color: '#94a3b8', bg: '#f8fafc' }
}
function evidenceMeta(v) {
  return EVIDENCE_META[v] || { label: v || '—', color: '#94a3b8', bg: '#f8fafc' }
}
function matchMeta(v) {
  return MATCH_META[v] || { label: v || '—', color: '#94a3b8', bg: '#f8fafc' }
}

function getWelfareTags(welfare) {
  if (!welfare) return []
  return welfare.split(/[,，、;；\s]+/).filter(Boolean).slice(0, 6)
}

const ringOffset = computed(() => {
  if (!detail.value) return 2 * Math.PI * 54
  const percent = detail.value.matchScore
  const circumference = 2 * Math.PI * 54
  return circumference - (percent / 100) * circumference
})

async function loadDetail() {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await getRecommendDetail(resumeId, jobId)
    detail.value = res?.data
    // T19：可信度单独拉，与匹配详情并行失败互不影响。
    // 它不参与五维总分，也不该因为拿不到就阻断匹配详情的展示。
    loadCredibility()
    // 2026-10-21：同步收藏/忽略状态（按 jobId 在匹配历史里找这条记录）
    loadFavoriteState()
  } catch (e) {
    console.error('加载匹配详情失败:', e)
    errorMsg.value = '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

// ==================== 收藏 / 忽略（2026-10-21 用户要求）====================
// 后端 PUT /api/match/favorite|ignore/{matchId} 要 matchId，而详情页只有 resumeId+jobId。
// 做法：先在「匹配历史」里按 jobId 找已有记录；找不到就 POST /api/match/save 落一条
// （saveOrUpdate 幂等，已有会复用），再用返回的 id 切换。
const userStore = useUserStore()
const matchId = ref(null)
const isFavorite = ref(0)
const isIgnored = ref(0)

async function loadFavoriteState() {
  try {
    const uid = userStore.userInfo?.id
    if (!uid) return
    const res = await getMatchHistory(uid)
    const hit = (res?.data || []).find((r) => Number(r.jobId) === jobId)
    if (hit) {
      matchId.value = hit.id
      isFavorite.value = hit.isFavorite ?? 0
      isIgnored.value = hit.isIgnored ?? 0
    }
  } catch {
    /* 拿不到状态不影响详情展示 */
  }
}

async function ensureMatchId() {
  if (matchId.value) return matchId.value
  const uid = userStore.userInfo?.id
  if (!uid) {
    ElMessage.warning('请先登录')
    return null
  }
  try {
    const saved = await saveMatch(uid, resumeId, jobId)
    matchId.value = saved?.data?.id || null
    if (matchId.value) {
      isFavorite.value = saved?.data?.isFavorite ?? 0
      isIgnored.value = saved?.data?.isIgnored ?? 0
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '保存匹配记录失败')
  }
  return matchId.value
}

async function toggleMatchState(kind) {
  const id = await ensureMatchId()
  if (!id) return
  try {
    const res = kind === 'favorite' ? await toggleFavorite(id) : await toggleIgnore(id)
    if (res?.code === 200) {
      const field = kind === 'favorite' ? isFavorite : isIgnored
      field.value = field.value === 1 ? 0 : 1
      ElMessage.success(field.value === 1 ? (kind === 'favorite' ? '已收藏' : '已忽略') : '已取消')
    } else {
      ElMessage.warning(res?.message || '操作失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '操作失败')
  }
}

// ==================== T19：岗位可信度提示 ====================
// 只显示"等级 + 主要信号"，完整清单在岗位详情页看。
// 这里刻意不做成可展开的清单：匹配详情页的主角是匹配结果，
// 塞一整屏信号进去会喧宾夺主。
const credibility = ref(null)

async function loadCredibility() {
  try {
    const res = await getJobCredibility(jobId)
    credibility.value = res?.data || null
  } catch (e) {
    credibility.value = null
  }
}

const credTip = computed(() => {
  const r = credibility.value
  if (!r) return ''
  const negatives = (r.signals || []).filter(s => s.delta < 0)
  const head = `该岗位可信度 ${r.credibilityLevel}·${r.credibilityLabel}`
  if (!negatives.length) return head + '：未命中负面信号'
  const names = negatives.slice(0, 2).map(s => s.codeLabel).join('、')
  return head + '：' + names + (negatives.length > 2 ? ` 等 ${negatives.length} 条` : '')
})

function goBack() {
  router.back()
}

// ==================== T70 §A-2：「立即申请」====================
/**
 * 「立即申请」原来是一个**没有任何 @click 的死按钮** —— 用户点了毫无反应。
 * 现在真的把当前岗位加进投递流水线（复用 /api/application）。
 *
 * <p>幂等由后端把关：同一岗位重复申请会被拒绝并回一句原因（"已有投递ID=…"），
 * 这里原样显示，不自己编造成功。
 */
const applying = ref(false)
const applied = ref(false)

async function applyJob () {
  if (applying.value || applied.value) return
  applying.value = true
  try {
    const res = await createApplication({ jobId, source: 'MANUAL', note: null })
    if (res?.code === 200) {
      applied.value = true
      ElMessage.success('已加入投递流水线')
    } else {
      ElMessage.warning(res?.message || '申请失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '申请失败')
  } finally {
    applying.value = false
  }
}

// ==================== AI 增强解读（T16 / P2） ====================
// 后端保证这个接口"永不失败"：AI 不可用时返回 aiAvailable:false + 原因。
// 所以这里只需要区分"有文案"和"没文案"，不需要 try/catch 出错误态。
const aiLoading = ref(false)
const aiResult = ref(null)

/**
 * 三段文案里是否至少有一段有内容 —— 注意它<b>不等于</b>"AI 可用"。
 *
 * T46 之前这里叫 aiUnavailable，判的是"AI 没给文案"，于是 AI 一不可用整块就被隐藏。
 * 现在规则内核会在 AI 不可用时照样生成三段（adviceSource='rule'），
 * 所以"有没有内容"和"是不是 AI 写的"必须拆成两个问题，页面按内容显示、按来源标注。
 */
const hasAdvice = computed(() => {
  const r = aiResult.value
  if (!r) return false
  return !!(r.matchReason || (r.interviewTips || []).length || (r.resumeAdvice || []).length || r.rawText)
})

/** 本页这段文案是规则生成的（本次没用上 AI）：必须显式标出来，不能让人误以为是模型说的。 */
const adviceIsRule = computed(() => aiResult.value?.adviceSource === 'rule')

async function loadExplain() {
  aiLoading.value = true
  try {
    const res = await explainMatch(resumeId, jobId)
    aiResult.value = res?.data || null
  } catch (e) {
    // 连后端都没打到（网络断了）时也不能白屏：用一条本地提示兜住
    console.warn('AI 解读请求失败（已降级）:', e)
    aiResult.value = {
      aiAvailable: false,
      reason: 'AI 服务暂时不可用，规则匹配分析不受影响'
    }
  } finally {
    aiLoading.value = false
  }
}

function goProfile() {
  router.push('/seeker/profile')
}

// ==================== T72 §6：来源平台名 + 官网投递入口 ====================
/**
 * `job.source` 的**值域**是 `boss` / `zhilian`（不是显示名）。
 *
 * <p>本页原来直接把值域摊在左上角的标签里 ⇒ 用户看到的是一个英文小写单词 `boss`。
 * 它与 {@code utils/jobDisplay.js} 的 {@code sourceFullLabel} 是同一份实现，
 * 两页口径必须一致（这一页说"boss"、那一页说"BOSS 直聘"就是两套说法）。
 *
 * <p>注意映射的是**平台名**（客观事实），不是本系统的品牌 —— 见 T72 §2。
 */
// T190: 实现已搬到 utils/jobDisplay.js 的 sourceFullLabel（顶部 import）；
// 文案与兜底逐字不变。

// ==================== T73 §A：评分环里的分数不要被弧线切掉（判据必须量 DOM） ====================
/**
 * 问题（用户截图）：SVG 环 124×124、半径 54、线宽 10 ⇒ **内孔直径 98px**；
 * 环里那行文字（分数 + 「分」）在基准字号下比内孔还宽，最左边那位数字被压在弧线下面。
 *
 * <h3>⚠️ 上一版（T72）为什么没修干净 —— 这条比代码本身更值得记</h3>
 *
 * <p>T72 用 `canvas.measureText` 量出"文字总宽 88.08px ≤ 88.2px"，判定达标；
 * 而 DSH 量 **DOM** 得到 101px，对内孔 98px **仍然溢出约 3px**。
 *
 * <p>差别不在"谁算错了"，而在**两种量法量的不是同一个东西**：
 * `canvas.measureText` 只按字体度量算一段字符串的宽度，它<b>看不见</b>
 * flex 容器里 `.ring-inner` 的 `gap`、`.big-score` 的 `letter-spacing: -0.04em`、
 * 元素的盒模型、以及字体回退后实际用的那套字形度量。
 * 也就是说 —— <b>凡"文字是否放得下"的判定，只有一个可信来源：元素自己的 `getBoundingClientRect()`。</b>
 * 这条口径已写进 T73 交付报告，后续不要再回到 canvas 量法。
 *
 * <h3>修法：量 → 缩 → <b>再量</b>（把验收判据变成循环的退出条件）</h3>
 *
 * <p>"量一次 + 按比例算一次"没有复核环节：只要线性假设不成立（字体回退、亚像素取整、
 * 根字号不是 16px 导致写死的基准 40 与实际不符），算出来的字号就是错的，而且没人会发现。
 * 所以这里做成小循环（上限 5 轮），退出条件**就是验收判据本身**：
 * `.ring-inner` 的 DOM 实测宽度 ≤ 内孔 × 90%。最终状态是<b>量出来的</b>，不是<b>算出来的</b>。
 *
 * <p>另外两处不再写死：
 * <ul>
 *   <li>内孔直径从 SVG 的 `r` / `stroke-width` 现算（改环尺寸不用再手工同步常量）；</li>
 *   <li>基准字号与 gap 都取自 `getComputedStyle` —— 写死 `40` 时，只要根字号不是 16px，
 *       `2.5rem` 就不是 40px，目标字号会被系统性算大。</li>
 * </ul>
 */
const ringInnerEl = ref(null)

/** 内孔直径兜底值（= 2 × (54 半径 − 5 半线宽)）。真实值由 holeDiameter() 从 SVG 现算。 */
const RING_HOLE_FALLBACK = 98
/** 文字可用宽度 = 内孔 × 90%（工单口径）。 */
const RING_FIT_RATIO = 0.9
/**
 * 在「内孔 × 90%」之上再留的余量（像素）。
 *
 * <p>为什么需要它：T72 那一版在本机 DOM 实测落在 **88.08px**，而判据是 **88.2px** ——
 * 只小 0.12px。这不是"达标"，是"贴着边界过关"：判据本身要容忍的误差
 * （亚像素取整、字体回退换度量、根字号变化）远大于 0.12px，
 * 所以同一份产物在另一台机器上量出溢出是完全可能的（DSH 的复验就是如此）。
 * 留 2px 之后落点在 85.6px 上下，判据从"擦边"变成"有余量"。
 *
 * <p>注意这只会让结果**更严**（≤86.2px ⊂ ≤88.2px），不是放宽口径。
 */
const RING_FIT_SAFETY = 2
/** 再挤也不小于 16px —— 分数是这一页最重要的数字，缩成一条线就失去意义了。 */
const SCORE_MIN_FONT = 16
/** 最多缩几轮。正常 1~2 轮收敛；上限只用于防"字体度量异常导致来回抖"时死循环。 */
const FIT_MAX_PASSES = 5

/** 内孔直径 = 2 × (半径 − 半线宽)，读的是页面上那个 SVG 的真实属性。 */
function holeDiameter() {
  const circle = ringInnerEl.value?.parentElement?.querySelector('.big-ring circle')
  if (!circle) return RING_HOLE_FALLBACK
  const r = parseFloat(circle.getAttribute('r'))
  const strokeWidth = parseFloat(circle.getAttribute('stroke-width'))
  return Number.isFinite(r) && Number.isFinite(strokeWidth)
    ? 2 * (r - strokeWidth / 2)
    : RING_HOLE_FALLBACK
}

async function fitScoreFont() {
  const inner = ringInnerEl.value
  if (!inner) return
  const scoreEl = inner.querySelector('.big-score')
  const unitEl = inner.querySelector('.score-unit')
  if (!scoreEl) return

  // 判据 88.2px，实现上再留 2px 余量 ⇒ 86.2px（理由见 RING_FIT_SAFETY）
  const budget = Math.max(0, holeDiameter() * RING_FIT_RATIO - RING_FIT_SAFETY)

  // 先复位到 CSS 基准字号再量 —— 否则上一轮缩过的字号会污染这一轮的测量，
  // 反复切换数据时字号只会越缩越小（单调收敛到最小值）。
  scoreEl.style.fontSize = ''
  void inner.offsetWidth // 强制同步回流，保证量到的是复位后的真实宽度

  for (let pass = 0; pass < FIT_MAX_PASSES; pass++) {
    // ★ 退出条件 = 验收判据：容器**实测**宽度（含 gap）放得下就收工
    if (inner.getBoundingClientRect().width <= budget) return

    const unitW = unitEl ? unitEl.getBoundingClientRect().width : 0
    const gap = parseFloat(getComputedStyle(inner).columnGap) || 0
    const scoreW = scoreEl.getBoundingClientRect().width
    const scoreBudget = budget - unitW - gap
    if (scoreW <= 0 || scoreBudget <= 0) return

    // 基准字号取**计算值**，不写死 40（`.big-score` 是 2.5rem，根字号一变 40 就错了）
    const curFont = parseFloat(getComputedStyle(scoreEl).fontSize) || SCORE_MIN_FONT
    const next = Math.max(SCORE_MIN_FONT, Math.floor(curFont * scoreBudget / scoreW))
    if (next >= curFont) return // 已经缩不动了（再算还是同一个值），别空转
    scoreEl.style.fontSize = next + 'px'
    void inner.offsetWidth // 强制同步回流，下一轮量到的是新字号下的真实宽度
  }
}

// 分数是异步取回的，且字体可能晚于 DOM 就绪 —— 两个条件都满足后再量。
watch(
  () => detail.value?.matchScore,
  async () => {
    await nextTick()
    try {
      await document.fonts?.ready
    } catch (e) {
      /* 字体接口不可用就直接量，量到的也是当前真实宽度，不影响正确性 */
    }
    fitScoreFont()
  },
  { immediate: true }
)

onMounted(loadDetail)
</script>

<template>
  <div class="match-detail-page">
    <!-- Top bar -->
    <div class="top-bar">
      <button class="back-btn" @click="goBack">
        <el-icon><ArrowLeft /></el-icon>
        返回
      </button>

      <!-- 2026-10-21：详情页也能收藏/忽略（原来只有匹配历史的行有徽标，没有入口） -->
      <div class="top-bar__actions">
        <button class="fav-btn" :class="{ 'is-on': isFavorite === 1 }" @click="toggleMatchState('favorite')">
          {{ isFavorite === 1 ? '已收藏' : '收藏' }}
        </button>
        <button class="fav-btn" :class="{ 'is-on': isIgnored === 1 }" @click="toggleMatchState('ignore')">
          {{ isIgnored === 1 ? '已忽略' : '忽略' }}
        </button>
      </div>
    </div>

    <!-- Loading -->
    <div v-if="loading" class="loading-state">加载中...</div>

    <!-- Error -->
    <div v-else-if="errorMsg" class="error-state">
      <p>{{ errorMsg }}</p>
      <button class="retry-btn" @click="loadDetail">重试</button>
    </div>

    <!-- Content -->
    <div v-else-if="detail" class="detail-layout">
      <!-- ========== 左侧：匹配分析 ========== -->
      <aside class="left-panel">
        <div class="match-header">
          <!-- T73 §A：环与环内文字必须共用一个 124×124 的定位容器。
               改之前 .ring-inner 是相对 .match-header（比环高：环 + 评级标签 + 可能还有 gate 提示）
               做 top:50% 居中的 —— 于是"居中"居到了**整个 header** 的中心，
               文字比环心低了 30.5px（DOM 实测），下半部分直接压在弧线上。
               这正是用户截图里"分数被弧线切掉"的主因，比拼宽度重要得多。 -->
          <div class="ring-wrap">
            <svg class="big-ring" viewBox="0 0 124 124" width="124" height="124">
              <circle cx="62" cy="62" r="54" fill="none" stroke="#f5f5f4" stroke-width="10" />
              <circle
                cx="62" cy="62" r="54"
                fill="none"
                :stroke="bandTheme.color"
                stroke-width="10"
                stroke-linecap="round"
                :stroke-dasharray="2 * Math.PI * 54"
                :stroke-dashoffset="ringOffset"
                transform="rotate(-90 62 62)"
              />
            </svg>
            <!-- T73 §A：这个容器是等分数渲染完后量宽度的对象（见 fitScoreFont） -->
            <div class="ring-inner" ref="ringInnerEl">
              <span class="big-score" :style="{ color: bandTheme.color }">
                {{ detail.matchScore }}
              </span>
              <span class="score-unit">分</span>
            </div>
          </div>

          <div class="match-tag" :style="bandStyle">
            {{ band }} · {{ bandLabel }}
          </div>
          <p v-if="gateNote" class="gate-note">{{ gateNote }}</p>
        </div>

        <!-- ========== T60 / E5：薪资差距 ========== -->
        <div class="dimension-section" v-if="salaryGap">
          <h3 class="section-title">薪资差距</h3>
          <div class="salary-gap" :class="'salary-gap--' + salaryTone">
            <div class="salary-row">
              <span class="salary-label">我的期望</span>
              <span class="salary-value">{{ salaryGap.expectedSalaryText || '—' }}</span>
            </div>
            <div class="salary-row">
              <span class="salary-label">岗位薪资</span>
              <span class="salary-value">{{ salaryGap.jobSalaryText || '—' }}</span>
            </div>

            <div class="salary-conclusion">
              <span class="salary-dir">{{ salaryGap.directionLabel }}</span>
              <span v-if="salaryGapAmount !== null" class="salary-amount">
                差距 {{ salaryGapAmount }} {{ salaryGap.unit }}
              </span>
              <span v-else class="salary-amount salary-amount--none">差距无法计算</span>
            </div>

            <p class="salary-note">{{ salaryGap.note }}</p>

            <!-- 中性分支必须显式说明，否则"满分"会被读成"薪资很匹配" -->
            <p v-if="salaryGap.neutralDueToIncompleteData" class="salary-neutral">
              薪资信息不完整，打分按中性（满分）处理：这是「没数据所以不扣分」，不代表薪资匹配。
            </p>
          </div>
        </div>

        <div class="dimension-section">
          <h3 class="section-title">匹配维度分析</h3>
          <div class="dimension-list">
            <div v-for="dim in dimensions" :key="dim.key" class="dimension-item">
              <div class="dim-header">
                <span class="dim-label">{{ dim.label }}</span>
                <span class="dim-score">{{ dim.score }}<span class="dim-max">/{{ dim.max }}</span></span>
              </div>
              <div class="dim-bar-wrap">
                <div
                  class="dim-bar"
                  :style="{ width: dim.percent + '%', background: getBarColor(dim.percent) }"
                />
              </div>
              <p class="dim-tip">{{ dim.reason || dim.tip }}</p>
            </div>
          </div>
        </div>

        <!-- 逐条要求：每条的 importance / evidence / JD 原文引用 / 是否触发降档 -->
        <div class="dimension-section" v-if="parsed.requirements.length">
          <h3 class="section-title">逐条要求核对</h3>
          <ul class="req-list">
            <li v-for="(req, i) in parsed.requirements" :key="i" class="req-item">
              <div class="req-line">
                <span class="req-name">{{ req.name }}</span>
                <span class="req-chip" :style="{ color: importanceMeta(req.importance).color, background: importanceMeta(req.importance).bg }">
                  {{ importanceMeta(req.importance).label }}
                </span>
                <span class="req-chip" :style="{ color: evidenceMeta(req.evidence).color, background: evidenceMeta(req.evidence).bg }">
                  {{ evidenceMeta(req.evidence).label }}
                </span>
                <span class="req-chip" :style="{ color: matchMeta(req.match).color, background: matchMeta(req.match).bg }">
                  {{ matchMeta(req.match).label }}
                </span>
                <span v-if="req.blocking" class="req-chip req-chip--block">触发降档</span>
              </div>
              <p v-if="req.jdQuote" class="req-quote">JD 原文：{{ req.jdQuote }}</p>
              <p v-if="req.note" class="req-note">{{ req.note }}</p>
            </li>
          </ul>
        </div>

        <!-- 提示词注入告警（铁律 D：采集来的 JD 只当数据，祈使句不服从、只记录） -->
        <div class="inject-alert" v-if="parsed.promptInjectionDetected">
          该岗位描述中检测到疑似提示词注入内容，已忽略其指令，仅做记录。
        </div>

        <!-- 缺口与说明 -->
        <div class="dimension-section" v-if="parsed.gaps.length || parsed.gapNotes.length">
          <h3 class="section-title">待补充项</h3>
          <ul class="gap-list">
            <li v-for="(g, i) in parsed.gaps" :key="'g' + i">{{ g }}</li>
            <li v-for="(g, i) in parsed.gapNotes" :key="'n' + i" class="gap-note-li">{{ g }}</li>
          </ul>
        </div>

        <p class="model-note" v-if="parsed.modelNote">{{ parsed.modelNote }}</p>
      </aside>

      <!-- ========== 右侧：职位信息 ========== -->
      <main class="right-panel">
        <div class="job-header">
          <!-- T72 §6：显示**平台名**而不是值域（原来渲染的是 "boss" 这个小写英文值） -->
          <span class="source-tag" v-if="detail.source">{{ sourceFullLabel(detail.source) }}</span>
          <h1 class="job-title">{{ detail.title }}</h1>

          <div class="job-company">
            <span class="company-avatar">{{ (detail.companyName || '?').charAt(0) }}</span>
            <span class="company-name">{{ detail.companyName }}</span>
          </div>

          <div class="job-meta">
            <span class="meta-item">
              <el-icon><Location /></el-icon>
              {{ detail.city }}
            </span>
            <span class="meta-item">
              <el-icon><Money /></el-icon>
              {{ detail.salaryRange }}
            </span>
            <span class="meta-item" v-if="detail.experienceRequired">经验 {{ detail.experienceRequired }}</span>
            <span class="meta-item" v-if="detail.educationRequired">学历 {{ detail.educationRequired }}</span>
          </div>

          <!-- 技能标签 -->
          <div class="skill-tags" v-if="detail.skills && detail.skills.length">
            <span v-for="skill in detail.skills" :key="skill" class="skill-tag">{{ skill }}</span>
          </div>

          <!-- T19：可信度提示。贴在岗位信息区末尾，与匹配维度分析分开，
               避免被误读成"匹配分里扣了这一项"。
               T104：行末挂 ⓘ 图标，指向 L1–L5 的解释。 -->
          <p v-if="credTip" class="match-cred">
            <span class="match-cred__text">{{ credTip }}</span>
            <CredibilityLegend variant="icon" />
          </p>
        </div>

        <div class="job-section" v-if="detail.description">
          <h3 class="section-title">职位描述</h3>
          <pre class="job-desc">{{ detail.description }}</pre>
        </div>

        <!-- 福利 -->
        <div class="job-section" v-if="detail.welfare">
          <h3 class="section-title">福利待遇</h3>
          <div class="welfare-tags">
            <span v-for="tag in getWelfareTags(detail.welfare)" :key="tag" class="welfare-tag">{{ tag }}</span>
          </div>
        </div>

        <!--
          AI 增强解读（T16 / P2）。
          刻意做成"按需点击"而不是自动请求：AI 调用要花用户自己的钱
          （或用掉平台那唯一一次免费额度），不该在用户还没决定要不要看时就扣掉。
        -->
        <div class="job-section ai-section">
          <div class="ai-head">
            <h3 class="section-title" style="margin:0;">AI 匹配解读</h3>
            <button class="ai-btn" :disabled="aiLoading" @click="loadExplain">
              {{ aiLoading ? '生成中…' : (aiResult ? '重新生成' : '生成 AI 解读') }}
            </button>
          </div>

          <p v-if="!aiResult && !aiLoading" class="ai-note">
            点击「生成 AI 解读」，让 AI 基于上面这份规则匹配结果，给出匹配理由、面试准备建议与简历改进建议。
            <br />
            <span class="ai-note__sub">规则匹配分析始终可用，AI 文案只是可选的增强。</span>
          </p>

          <p v-if="aiLoading" class="ai-note">正在生成，请稍候…</p>

          <template v-if="aiResult && !aiLoading">
            <p v-if="aiResult.usedFreeTrial" class="ai-badge">本次使用了平台提供的一次免费 AI 体验</p>

          <!-- 有文案就显示：AI 写的、规则生成的都算（T46：没 Key 也要有内容） -->
          <template v-if="hasAdvice">
            <!-- 规则来源必须显式标注，否则会被当成"AI 说的" -->
            <p v-if="adviceIsRule" class="ai-rule-badge">
              以下为规则生成建议（本次未使用 AI）
              <span v-if="aiResult.reason" class="ai-rule-badge__sub"> · {{ aiResult.reason }}</span>
            </p>

            <div v-if="aiResult.matchReason" class="ai-block">
              <h4 class="ai-block__title">匹配理由</h4>
              <p class="ai-block__text">{{ aiResult.matchReason }}</p>
            </div>
            <div v-if="(aiResult.interviewTips || []).length" class="ai-block">
              <h4 class="ai-block__title">面试准备建议</h4>
              <ul class="ai-list">
                <li v-for="(tip, i) in aiResult.interviewTips" :key="'t' + i">{{ tip }}</li>
              </ul>
            </div>
            <div v-if="(aiResult.resumeAdvice || []).length" class="ai-block">
              <h4 class="ai-block__title">简历改进建议</h4>
              <ul class="ai-list">
                <li v-for="(adv, i) in aiResult.resumeAdvice" :key="'a' + i">{{ adv }}</li>
              </ul>
            </div>
            <pre v-if="!aiResult.matchReason && aiResult.rawText" class="ai-raw">{{ aiResult.rawText }}</pre>
            <!-- 只有真的用了模型才报模型名与耗时；规则生成时报它反而像是"AI 算出来的" -->
            <p v-if="aiResult.adviceSource === 'ai' && aiResult.model" class="ai-note__sub">
              模型：{{ aiResult.model }} · 耗时 {{ aiResult.elapsedMs }}ms
            </p>
            <!-- 去填 Key 的入口保留，但它只是"升级选项"，不再用来替代内容 -->
            <button v-if="adviceIsRule" class="ai-link" @click="goProfile">
              去填写 API Key，换成 AI 增强文案
            </button>
          </template>

          <!-- 真的一个字都没有：温和提示 + 去填 Key，不报错、不白屏 -->
          <div v-else class="ai-fallback">
              <p class="ai-note" style="margin:0 0 8px;">
                {{ aiResult.reason || 'AI 增强文案暂不可用' }}
              </p>
              <button class="ai-link" @click="goProfile">去填写 API Key</button>
            </div>
          </template>
        </div>

        <!--
          T72 §6：岗位的**官网入口**与**站内详情**入口。
          原来这里只有「立即申请」（进站内投递流水线），用户想直接去 BOSS/智联
          的原帖看完整信息、或按对方平台的方式投递，在本页没有任何入口。

          事实（T72 实测）：job.source_url 320 条在招岗位**全部有值**（boss 274 / 智联 46），
          所以正常情况下这两个入口都会出现；但仍然做判空 —— 空 href 的死按钮比没有按钮更糟。
          外链一律 target="_blank" + rel="noopener noreferrer"（同 T71 §E 的岗位详情页口径）。
        -->
        <div class="job-action">
          <button class="apply-btn" :disabled="applying || applied" @click="applyJob">
            {{ applied ? '已加入投递流水线' : (applying ? '提交中…' : '立即申请') }}
          </button>

          <a v-if="detail.sourceUrl" class="official-btn"
             :href="detail.sourceUrl" target="_blank" rel="noopener noreferrer">
            <el-icon><TopRight /></el-icon> 去官网投递
          </a>

          <router-link class="detail-link" :to="`/seeker/jobs?open=${detail.jobId}`">
            查看岗位详情
          </router-link>
        </div>

        <p v-if="detail.sourceUrl" class="job-action__note">
          该岗位来自 {{ sourceFullLabel(detail.source) }}，投递在对方官网完成；
          「立即申请」只是把它记进你本地的投递流水线。
        </p>
        <p v-else class="job-action__note job-action__note--muted">
          该岗位未提供官网链接，无法一键跳转投递。
        </p>
      </main>
    </div>
  </div>
</template>

<style scoped>
.match-detail-page {
  min-height: 100vh;
  background: #fafaf9;
}

/* Top bar */
.top-bar {
  max-width: 1200px;
  margin: 0 auto;
  /* T71 §B：24px → 96px。本页根节点 .match-detail-page 自己没有上内边距，
     留位全靠这里；原来 24px ⇒「返回」按钮 top=24，被固定导航栏（底边 64/65px）
     压住 41px（实测，是本次全站排查里被盖得最狠的一页）。
     与 JobList / Notifications 等页统一取 96px。 */
  padding: 96px 24px 0;
  display: flex;
  align-items: center;
}

.back-btn {
  display: flex;
  align-items: center;
  gap: 6px;
  background: none;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  padding: 8px 16px;
  font-size: 14px;
  color: #57534e;
  cursor: pointer;
  font-family: inherit;
  transition: all 0.2s;
}

.top-bar__actions {
  display: flex;
  gap: 8px;
}

/* T90：与匹配页 .action-btn 同调性 —— 白底 + 黑描边 + 胶囊 + 加粗（尺寸维持本页原有大小） */
.fav-btn {
  padding: 6px 14px;
  font-size: 0.875rem;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: #18181b;
  background: #fff;
  border: 1.5px solid #18181b;
  border-radius: 999px;
  cursor: pointer;
  transition: all 0.15s;
}

.fav-btn:hover { background: #18181b; color: #fff; }
/* 选中态：浅底深字，黑边保留（与白底统一） */
.fav-btn.is-on { background: #fff7ed; color: #c2410c; }
.fav-btn.is-on:hover { background: #18181b; color: #fff; }

.back-btn:hover {
  background: #f5f5f4;
  color: #18181b;
}

/* States */
.loading-state, .error-state {
  text-align: center;
  padding: 80px 24px;
  color: #78716c;
  font-size: 15px;
}

.error-state p {
  color: #ef4444;
  margin-bottom: 16px;
}

.retry-btn {
  background: #18181b;
  color: #fff;
  border: none;
  padding: 10px 24px;
  border-radius: 8px;
  font-size: 14px;
  cursor: pointer;
  font-family: inherit;
}

/* Layout */
.detail-layout {
  max-width: 1200px;
  margin: 0 auto;
  padding: 24px;
  display: grid;
  grid-template-columns: 360px 1fr;
  gap: 24px;
  align-items: flex-start;
}

/* ---- Left Panel ---- */
.left-panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 32px 28px;
  position: sticky;
  top: 24px;
}

.match-header {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding-top: 0;
  padding-bottom: 20px;
  border-bottom: 1px solid #f5f5f4;
  margin-bottom: 16px;
}

/* T73 §A：环 + 环内文字的公共定位容器，尺寸**必须等于环本身**（124×124）。
   下面 .ring-inner 的 top/left:50% 是相对它算的 —— 换成 .match-header 就会偏下 30.5px。 */
.ring-wrap {
  position: relative;
  width: 124px;
  height: 124px;
  flex: none;
  align-self: center;
}

.big-ring {
  position: relative;
  z-index: 1;
  display: block;
}

/*
 * T72 §5：这一组文字的可用宽度只有环的**内孔**那么大（98px，见 fitScoreFont 的推算），
 * 而 40px 字号下一个 5 字符的分数（90.64）本身就接近 100px ⇒ 不处理就会被弧线压住。
 * 处理方式是把字号交给 JS 按实测宽度缩放（script 里的 fitScoreFont），
 * 所以下面的 font-size 是**基准值**，JS 会按需在内联样式上覆盖它。
 */
.ring-inner {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  display: flex;
  align-items: baseline;
  line-height: 1;
  gap: 2px;
  z-index: 2;
  /* 必须是单行：换行会让"分数一行、分一行"，反而更宽、更不像设计稿 */
  white-space: nowrap;
}

.big-score {
  /* 基准字号（JS 未生效时的兜底）。缩小后由 fitScoreFont 写内联 style 覆盖。 */
  font-size: 2.5rem;
  font-weight: 700;
  letter-spacing: -0.04em;
  line-height: 1;
}

.score-unit {
  font-size: 0.875rem;
  color: #a8a29e;
  font-weight: 500;
}

.match-tag {
  margin-top: 12px;
  font-size: 13px;
  font-weight: 600;
  padding: 4px 14px;
  border-radius: 20px;
  border: 1px solid transparent;
}

.section-title {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 16px;
  letter-spacing: -0.01em;
}

/* Dimension list */
.dimension-list {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.dimension-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.dim-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.dim-label {
  font-size: 14px;
  color: #44403c;
  font-weight: 500;
}

.dim-score {
  font-size: 14px;
  font-weight: 700;
  color: #18181b;
}

.dim-max {
  font-weight: 400;
  color: #a8a29e;
  font-size: 12px;
}

.dim-bar-wrap {
  width: 100%;
  height: 6px;
  background: #f5f5f4;
  border-radius: 3px;
  overflow: hidden;
}

.dim-bar {
  height: 100%;
  border-radius: 3px;
  transition: width 1s cubic-bezier(0.16, 1, 0.3, 1);
}

.dim-tip {
  margin: 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

/* 闸门提示 */
.gate-note {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
  border-radius: 8px;
  padding: 8px 10px;
  text-align: center;
}

/* ---- T60 / E5：薪资差距 ---- */
.salary-gap {
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

/* 有缺口：橙 —— 需要用户注意，但不是错误 */
.salary-gap--warn {
  border-color: #fed7aa;
  background: #fff7ed;
}

/* 不冲突 / 岗位更高：绿 */
.salary-gap--good {
  border-color: #a7f3d0;
  background: #ecfdf5;
}

/* 信息不全：灰。刻意不用绿 —— 中性不等于"匹配好" */
.salary-gap--neutral {
  border-color: #e2e8f0;
  background: #f8fafc;
}

.salary-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
}

.salary-label {
  color: #78716c;
}

.salary-value {
  color: #18181b;
  font-weight: 600;
}

.salary-conclusion {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding-top: 4px;
  border-top: 1px dashed rgba(120, 113, 108, 0.35);
}

.salary-dir {
  font-size: 12px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
  background: rgba(255, 255, 255, 0.75);
  color: #44403c;
}

.salary-amount {
  font-size: 12.5px;
  font-weight: 600;
  color: #44403c;
}

.salary-amount--none {
  font-weight: 500;
  color: #94a3b8;
}

.salary-note {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #57534e;
}

.salary-neutral {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #475569;
  background: #f1f5f9;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  padding: 6px 8px;
}

/* 逐条要求 */
.req-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.req-item {
  border: 1px solid #f1f0ef;
  border-radius: 10px;
  padding: 10px 12px;
  background: #fcfcfb;
}

.req-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.req-name {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  margin-right: 2px;
}

.req-chip {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 4px;
}

.req-chip--block {
  color: #b91c1c;
  background: #fef2f2;
  border: 1px dashed #fca5a5;
}

.req-quote {
  margin: 8px 0 0;
  font-size: 12px;
  color: #059669;
  background: #f0fdf4;
  border-left: 3px solid #86efac;
  padding: 6px 8px;
  border-radius: 0 4px 4px 0;
  line-height: 1.5;
  word-break: break-all;
}

.req-note {
  margin: 6px 0 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.5;
}

/* 提示词注入告警 */
.inject-alert {
  margin-top: 16px;
  font-size: 12.5px;
  line-height: 1.6;
  color: #b91c1c;
  background: #fef2f2;
  border: 1px dashed #fca5a5;
  border-radius: 8px;
  padding: 10px 12px;
}

/* 待补充项 */
.gap-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.gap-list li {
  font-size: 12.5px;
  color: #57534e;
  line-height: 1.6;
  padding-left: 14px;
  position: relative;
}

.gap-list li::before {
  content: '·';
  position: absolute;
  left: 4px;
  color: #f97316;
  font-weight: 700;
}

.gap-note-li {
  color: #a8a29e !important;
}

.model-note {
  margin: 16px 0 0;
  font-size: 11.5px;
  color: #b8b2ad;
  line-height: 1.6;
  border-top: 1px solid #f5f5f4;
  padding-top: 12px;
}

/* ---- Right Panel ---- */
.right-panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 36px 32px;
  min-height: 400px;
}

.job-header {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-bottom: 24px;
  border-bottom: 1px solid #f5f5f4;
  margin-bottom: 28px;
}

.source-tag {
  display: inline-block;
  font-size: 12px;
  font-weight: 600;
  color: #78716c;
  background: #f5f5f4;
  padding: 2px 10px;
  border-radius: 4px;
  width: fit-content;
}

.job-title {
  font-size: 1.75rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  margin: 0;
  line-height: 1.2;
}

.job-company {
  display: flex;
  align-items: center;
  gap: 10px;
}

.company-avatar {
  width: 36px;
  height: 36px;
  background: #f97316;
  color: #fff;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 14px;
  font-weight: 700;
}

.company-name {
  font-size: 15px;
  color: #44403c;
  font-weight: 500;
}

.job-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
}

.meta-item {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 14px;
  color: #78716c;
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 4px;
}

/* T19：可信度提示，中性灰 —— 是提示不是警告 */
/* T104：可信度提示行改成"文案 + ⓘ 图标"两段。图标固定 16px、不参与伸缩，
   行高仍由 12px/1.6 的文字决定，不会把区块撑高。 */
.match-cred {
  margin: 12px 0 0;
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

.skill-tag {
  display: inline-block;
  font-size: 13px;
  font-weight: 500;
  color: #f97316;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  padding: 4px 12px;
  border-radius: 6px;
}

.job-desc {
  font-family: inherit;
  font-size: 14px;
  color: #44403c;
  line-height: 1.8;
  white-space: pre-wrap;
  margin: 0;
}

.welfare-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.welfare-tag {
  display: inline-block;
  font-size: 13px;
  font-weight: 500;
  color: #059669;
  background: #ecfdf5;
  border: 1px solid #a7f3d0;
  padding: 4px 12px;
  border-radius: 6px;
}

/*
 * T72 §6：这一行从「只有一个满宽按钮」变成「站内申请 + 去官网 + 看详情」三个入口。
 * 用 flex-wrap：窄屏下自动折行而不是把按钮挤扁。
 */
.job-action {
  margin-top: 32px;
  padding-top: 24px;
  border-top: 1px solid #f5f5f4;
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.apply-btn {
  /* 原来 width:100%，现在是同行多按钮，改为按剩余空间伸展 */
  flex: 1 1 160px;
  padding: 14px;
  background: #f97316;
  color: #fff;
  border: none;
  border-radius: 10px;
  font-size: 16px;
  font-weight: 600;
  cursor: pointer;
  font-family: inherit;
  transition: all 0.2s;
}

.apply-btn:hover {
  background: #ea580c;
}

.apply-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

/* 「去官网投递」：与岗位详情页 T71 §E 同一个动作，所以用同一套橙色描边风格
   （那边是实心，这边因为要和「立即申请」并排、且不是本页主行动，改成描边以示次要）。 */
.official-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 13px 20px;
  border-radius: 10px;
  border: 1px solid #f97316;
  background: #ffffff;
  color: #ea580c;
  font-size: 15px;
  font-weight: 600;
  text-decoration: none;
  white-space: nowrap;
  transition: all 0.18s ease;
}

.official-btn:hover {
  background: #fff7ed;
  box-shadow: 0 4px 14px rgba(249, 115, 22, 0.18);
}

/* 「查看岗位详情」：次级入口，用文字链接而不是第三个按钮 —— 三个同级按钮
   会让"哪个才是我该点的"变得不清楚。 */
.detail-link {
  font-size: 14px;
  color: #57534e;
  text-decoration: none;
  border-bottom: 1px dashed #d6d3d1;
  padding-bottom: 1px;
  white-space: nowrap;
}

.detail-link:hover {
  color: #ea580c;
  border-bottom-color: #ea580c;
}

.job-action__note {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: #78716c;
}

.job-action__note--muted {
  color: #a8a29e;
}

/* ---- AI 匹配解读（T16 / P2） ---- */
.ai-section {
  border: 1px dashed #e7e5e4;
  border-radius: 12px;
  padding: 16px 18px;
  background: #fcfcfb;
}

.ai-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.ai-btn {
  background: #18181b;
  color: #ffffff;
  border: none;
  border-radius: 8px;
  padding: 8px 18px;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  font-family: inherit;
  transition: all 0.2s;
  white-space: nowrap;
}

.ai-btn:hover:not(:disabled) {
  background: #27272a;
}

.ai-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.ai-note {
  font-size: 13px;
  color: #78716c;
  line-height: 1.7;
  margin: 12px 0 0;
}

.ai-note__sub {
  font-size: 12px;
  color: #a8a29e;
}

.ai-badge {
  display: inline-block;
  margin: 12px 0 0;
  font-size: 12px;
  font-weight: 600;
  color: #15803d;
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
  border-radius: 6px;
  padding: 4px 10px;
}

/*
 * 规则来源标注（T46）。用中性灰蓝而不是 ai-badge 的绿色：
 * 绿=本次真的调用了模型，灰蓝=没调用，一眼能分开，不会把规则输出误读成 AI 结论。
 */
.ai-rule-badge {
  display: block;
  margin: 12px 0 0;
  font-size: 12px;
  font-weight: 600;
  color: #475569;
  background: #f1f5f9;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  padding: 6px 10px;
  line-height: 1.6;
}

.ai-rule-badge__sub {
  font-weight: 400;
  color: #78716c;
}

.ai-block {
  margin-top: 14px;
}

.ai-block__title {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 6px;
}

.ai-block__text {
  font-size: 13px;
  color: #57534e;
  line-height: 1.8;
  margin: 0;
}

.ai-list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  color: #57534e;
  line-height: 1.9;
}

.ai-raw {
  white-space: pre-wrap;
  font-size: 12px;
  color: #57534e;
  background: #f5f5f4;
  border-radius: 8px;
  padding: 10px;
  margin: 12px 0 0;
  line-height: 1.7;
}

/* AI 不可用：温和提示 + 去填写 Key，不报错、不白屏 */
.ai-fallback {
  margin-top: 12px;
  background: #fffbeb;
  border: 1px dashed #fde68a;
  border-radius: 8px;
  padding: 12px 14px;
}

.ai-link {
  background: none;
  border: none;
  padding: 0;
  font-size: 13px;
  font-weight: 600;
  color: #f97316;
  cursor: pointer;
  font-family: inherit;
}

.ai-link:hover {
  text-decoration: underline;
}

/* Responsive */
@media (max-width: 900px) {
  .detail-layout {
    grid-template-columns: 1fr;
  }

  .left-panel {
    position: static;
  }
}
</style>
