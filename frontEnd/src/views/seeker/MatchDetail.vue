<script setup>
import { ref, onMounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Location, Money, ArrowLeft } from '@element-plus/icons-vue'
import { getRecommendDetail, explainMatch } from '@/api/match'
import { getJobCredibility } from '@/api/job'
import { createApplication } from '@/api/application'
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
  } catch (e) {
    console.error('加载匹配详情失败:', e)
    errorMsg.value = '加载失败，请稍后重试'
  } finally {
    loading.value = false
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
          <div class="ring-inner">
            <span class="big-score" :style="{ color: bandTheme.color }">
              {{ detail.matchScore }}
            </span>
            <span class="score-unit">分</span>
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
          <span class="source-tag" v-if="detail.source">{{ detail.source }}</span>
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
               避免被误读成"匹配分里扣了这一项"。 -->
          <p v-if="credTip" class="match-cred">{{ credTip }}</p>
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

        <div class="job-action">
          <button class="apply-btn" :disabled="applying || applied" @click="applyJob">
            {{ applied ? '已加入投递流水线' : (applying ? '提交中…' : '立即申请') }}
          </button>
        </div>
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

.big-ring {
  position: relative;
  z-index: 1;
  display: block;
}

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
}

.big-score {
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
.match-cred {
  margin: 12px 0 0;
  font-size: 12px;
  color: #78716c;
  line-height: 1.6;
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

.job-action {
  margin-top: 32px;
  padding-top: 24px;
  border-top: 1px solid #f5f5f4;
}

.apply-btn {
  width: 100%;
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
