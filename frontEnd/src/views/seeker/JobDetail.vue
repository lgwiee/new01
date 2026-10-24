<script setup>
import { ref, onMounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Money, Location, Briefcase, Loading, TopRight, Search, WarningFilled } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { getJobDetail, getJobCredibility, getMyOfflineReport, reportJobOffline } from '@/api/job'
import CompanyVerifyPanel from '@/components/business/CompanyVerifyPanel.vue'
import LinkCheckPanel from '@/components/business/LinkCheckPanel.vue'
// T104：信任度 L1–L5 解释悬窗（徽标右侧，图标形态）
import CredibilityLegend from '@/components/business/CredibilityLegend.vue'

/**
 * 岗位详情页。
 *
 * <p><b>本轮（T19）只做到"能打开、能显示"</b>：基本信息 + 招聘方身份 + 可信度信号清单。
 * 完整的岗位详情页（投递、收藏、相似岗位推荐等）不在本轮范围，已归入小问题清单，
 * 这里不做半成品 —— 与其堆一堆点不动的按钮，不如先把"能看"这件事做扎实。
 *
 * <p>注意：列表页（JobList.vue）目前是点卡片开<b>弹窗</b>看详情，不走这个路由。
 * 这个页面是为了补齐"死路由"（/job/:id 直接访问或刷新时是空白页）而做的。
 */
const route = useRoute()
const router = useRouter()

const loading = ref(false)
const error = ref('')
const job = ref(null)
/** T29：企业主体核验结论（来自 /job/{id}/credibility 的 companyVerification 段）。 */
const verification = ref(null)

/**
 * T102：已下架信息。非 null 表示这条岗位**确实下架过**（后端保证 offline_reason 非空），
 * 此时页面显示"该岗位已下架（原因 · 时间）"而不是报错。
 *
 * <p>为什么不在 error 里处理：error 是"拿不到数据"，而这里是"拿到了，但它是下架的"。
 * 两者对用户的意义完全不同 —— 前者该重试，后者只能换个岗位看。
 */
const offlineInfo = ref(null)

/** 下架原因的中文短标签；未知值原样显示（后端将来加原因时前端不用跟着发版）。 */
const offlineReasonLabel = (reason) => ({
  detail_404: '详情页连续 3 次无法访问',
  not_in_list_7d: '超过 7 天未出现在招聘列表中',
  manual: '招聘方已停止招聘'
}[reason] || reason || '平台已撤下')

/** 可信度等级 -> 徽标配色，与 JobList 保持一致 */
function credibilityClass(level) {
  return 'cred-badge cred-badge--' + (level || 'L3').toLowerCase()
}

// ==================== T23/P0：三个时间的口径 ====================
// publishedAt=平台发布于 ｜ createdAt=首次采集（新鲜度口径）｜ updatedAt=行最后被写入的时间
//   ↑ T43：新鲜度按 createdAt 算。updated_at 会被回填、上下线这类非数据写入刷成当天，
//     且入库对重复职位是"已存在则跳过"、重采不回写，所以它根本不代表"又采到了"。
// 缺哪个就显示"未知"，绝不拿另一个顶替 —— 顶替出来的"完整信息"是假信息。
function formatDateTime(v) {
  if (!v) return '未知'
  // 后端返回的是 LocalDateTime，形如 "2026-09-15T15:39:12"
  return String(v).replace('T', ' ').slice(0, 19)
}

/** T43：文案必须说"采集" —— 后端 freshnessDays 记的是采集时间，说成"更新"就是撒谎。 */
function freshnessTextOf(j) {
  const d = j?.freshnessDays
  if (d === null || d === undefined) return ''
  if (d <= 0) return '今天采集'
  return `${d} 天前采集`
}

function isStale(j) {
  const lv = j?.freshnessLevel
  return lv === 'STALE' || lv === 'VERY_STALE'
}

function sourceLabel(source) {
  if (!source) return ''
  return source === 'boss' ? 'BOSS' : source === 'zhilian' ? '智联' : source
}

/**
 * 来源平台的**完整**名称，用于「该岗位来自 X」这类整句。
 *
 * <p>与紧凑的 {@link sourceLabel}（徽标里只放得下「BOSS」两个字）分开：
 * 徽标要短，句子要说全 —— 一句「该岗位来自 BOSS」读着像截断的。
 * 这两个名字是**数据来源的客观事实**（岗位确实是从这个平台采的），不是冒名，保留。
 */
function sourceFullLabel(source) {
  if (!source) return '外部平台'
  return source === 'boss' ? 'BOSS 直聘' : source === 'zhilian' ? '智联招聘' : source
}

// ==================== T71 §E：去官网投递 ====================
// 数据早就有了：job 表有 source_url（后端 JobDetailResponse 已返回 sourceUrl），
// 只是这个页面从来没把入口做出来（原注释写着"投递、收藏…不在本轮范围"）。
// 用户的原话是：「都没有这个按钮，怎么跳转，要么就实现，要么就告诉别人要去官网投递」。
// 本轮按**引导去官网**做：站内投递流程（写 application 表、状态机、去重）不在本轮范围，
// 报告里要写明这一点，不能让人以为站内投递已经能用了。
//
// 为什么用 <a target="_blank" rel="noopener noreferrer"> 而不是 window.open：
//   rel=noopener 让新页面拿不到本页的 window.opener（否则对方页面可以改写本页地址做钓鱼），
//   noreferrer 顺带不带 Referer —— 我们只是把人送过去，不递送额外信息。

// ==================== T71 §F：已核验 / 未核验 徽标 ====================
// 数据来源：**已经加载的** verification（来自 /job/{id}/credibility 的 companyVerification 段）。
// 那个接口只读 company_verify_cache，**一次天眼调用都不发** ⇒ 展示徽标零额度消耗。
// 绝不为了"让徽标好看"去主动调一次核验。
//
// 口径红线（沿用 T29/T19 的不对称原则）：**只允许"信息不足"降档，绝不把"没证据"当成"有假"**。
// 所以：
//   - 拿到工商数据（VERIFIED / STAFFING / ABNORMAL）→ 「✅ 已核验」，异常单独提示；
//   - NOT_FOUND（工商库里确实检索不到）→ 如实说「查无此企业」，**不写成"已核验"**；
//   - UNKNOWN（我们没查成：无凭证/额度用尽/匿名公司名）→ 「无法核验」+ 原样转述原因；
//   - UNCHECKED（还没查过）→ 「未核验」+ 「建议去官网确认后再投递」。
// 后三种**都不是**"这家公司有问题"，文案上必须区分开。
const VERIFY_HAS_BASIS = ['VERIFIED', 'STAFFING', 'ABNORMAL']

const hasVerifyBasis = computed(() => VERIFY_HAS_BASIS.includes(verification.value?.status))

const verifyState = computed(() => {
  const v = verification.value
  // 结论本身没取到（请求失败/服务未响应）时，**不能**断言"尚未做过核验"——
  // 那是在替后端下结论。如实说"没取到"。
  if (!v) {
    return { cls: 'muted', text: '未核验', hint: '尚未取到该岗位的企业核验结论（可能服务未响应），建议去官网确认后再投递。' }
  }
  const st = v.status || 'UNCHECKED'
  switch (st) {
    case 'VERIFIED':
      return { cls: 'ok', text: '✅ 已核验', hint: `已在工商登记库中核到主体：${v.matchedName || '—'}` }
    case 'STAFFING':
      return { cls: 'ok', text: '✅ 已核验', hint: `已在工商登记库中核到主体：${v.matchedName || '—'}（经营范围含劳务服务牌照）` }
    case 'ABNORMAL':
      return { cls: 'warn', text: '⚠ 已核验 · 登记状态异常', hint: `工商登记状态为「${v.regStatus || '异常'}」，投递前请先去官网确认。` }
    case 'NOT_FOUND':
      return { cls: 'warn', text: '查无此企业', hint: '在工商登记库中检索不到该名称 —— 这不等于企业虚假（平台可能对部分岗位隐藏真实公司名），但投递前建议先去官网核实。' }
    case 'UNKNOWN':
      return { cls: 'muted', text: '无法核验', hint: v.note || '本次未能完成核验（可能无凭证或额度用尽）。' }
    default:
      return { cls: 'muted', text: '未核验', hint: '该岗位尚未做过企业主体核验，建议去官网确认后再投递。' }
  }
})

/** 徽标悬停时展示的依据摘要（展开看则是下面那块 .verify-basis）。 */
const verifyBasisText = computed(() => {
  const v = verification.value
  if (!v) return '尚未读取核验结论'
  const parts = [`核验结论：${v.statusLabel || '-'}`]
  if (v.matchedName) parts.push(`工商全名：${v.matchedName}`)
  if (v.creditCode) parts.push(`统一社会信用代码：${v.creditCode}`)
  if (v.regStatus) parts.push(`登记状态：${v.regStatus}`)
  if (v.checkedAt) parts.push(`核验时间：${formatDateTime(v.checkedAt)}`)
  parts.push(v.fromCache ? '本次读的是本地缓存（0 次外部调用）' : '来源：本次核验结果')
  return parts.join('\n')
})

async function load() {
  loading.value = true
  error.value = ''
  offlineInfo.value = null
  try {
    const res = await getJobDetail(route.params.id)
    const data = res.data

    // T102：服务端只在"真的下架过"时才会把 status=0 返回给普通用户
    // （未审核的投稿仍然返回"岗位不存在"，防枚举口径不变）。
    // 因此这里的 status=0 可以直接告诉用户"已下架 + 原因 + 时间"。
    if (data && data.status === 0) {
      offlineInfo.value = { reason: data.offlineReason, at: data.offlineAt }
      job.value = data
      return
    }

    job.value = data
    // T29：可信度报告里带 companyVerification 段。单独请求是因为它比详情重
    // （要跑信号规则 + 读核验缓存），失败也不该拖垮整个详情页 —— 所以不 await、
    // 不放进 try 的失败路径，拿不到就只是不显示核验区块。
    loadVerification()
    // T107：标注入口的状态（已标注 / 剩余次数 / 是否被封禁）。同样不 await：
    // 它只影响页面最底部那个次要链接，不该拖慢正文渲染。
    loadReportState()
  } catch (e) {
    error.value = '岗位信息加载失败，可能已被删除或链接有误。'
  } finally {
    loading.value = false
  }
}

/** T29：读核验缓存。**这个请求不消耗额度**（后端只读 company_verify_cache）。 */
async function loadVerification() {
  try {
    const res = await getJobCredibility(route.params.id)
    verification.value = res?.data?.companyVerification || null
  } catch {
    verification.value = null
  }
}

const skills = computed(() => job.value?.skills || [])

// ==================== T76 ③：先检查这个链接 ====================
// 就放在「去官网投递」旁边，回答的是同一个问题的另一半：
// 「去官网投递」说"去哪儿投"，这个按钮说"那个地址安不安全"。
//
// 为什么默认收起而不是一进页面就自动查：这是一次真实的服务端比对，
// 用户没打算点之前不该替他发起请求；而且结论区块挺长，默认铺开会把详情页顶下去。
// 点开后才懒挂载组件（v-if），并且只在点开的那一刻查一次（auto-check）。
const linkCheckVisible = ref(false)

function openLinkCheck() {
  linkCheckVisible.value = true
}

// ==================== T107：标注「这个岗位已下架」 ====================
// 位置刻意放在**页面最底部**、样式是次要链接，不是主按钮：
// 这一页的主行动是「去官网投递」，把"举报下架"做得同样醒目，会让人以为
// 这个岗位有问题（实际上多数岗位没问题）。
//
// 三个状态全部来自服务端（GET /job/{jobId}/offline-report），不在前端本地记：
//   · 已标注 → 按钮改成「已标注，等待核实」，再点只提示剩余次数；
//   · 被封禁 → 按钮置灰 + 说明原因（当日 / 永久）；
//   · 正常   → 可点，弹窗里选原因。
// 本地存剩余次数会在换设备、清缓存、管理员手工解除封禁之后立刻变成假话。
const REPORT_REASONS = [
  { value: 'page_unreachable', label: '页面打不开' },
  { value: 'filled', label: '已招满' },
  { value: 'cancelled', label: '职位取消' },
  { value: 'other', label: '其它' }
]

const reportState = ref({
  reported: false,
  status: null,
  remainingToday: 10,
  banned: false,
  bannedForever: false,
  bannedUntil: null,
  message: ''
})
const reportDialogVisible = ref(false)
const reportReason = ref('page_unreachable')
const reportNote = ref('')
const reportSubmitting = ref(false)

/** 按钮文案：三态各说各的，别用一句"标注"糊过去。 */
const reportButtonText = computed(() => {
  if (reportState.value.banned) return '标注功能已被限制'
  if (reportState.value.reported) return '已标注，等待核实'
  return '标注：这个岗位已下架'
})

/** 按钮下方的补充说明（已标注/被封禁时才出现）。 */
const reportHint = computed(() => {
  const s = reportState.value
  if (s.banned) return s.message || '你当前的标注功能已被限制'
  if (s.reported) return `管理员核实前无法重复提交；今天还能标注 ${s.remainingToday} 个岗位`
  return `发现岗位已下架、长期招满或页面打不开时告诉我们（每人每天最多 10 条）`
})

/** 读服务端状态。失败就保持默认值 —— 不猜、不编。 */
async function loadReportState() {
  try {
    const res = await getMyOfflineReport(route.params.id)
    if (res?.code === 200 && res.data) {
      reportState.value = { ...reportState.value, ...res.data }
    }
  } catch {
    // 拿不到状态时不显示"已标注"也不显示"被封禁"，保持可点 + 由提交时的后端判定兜底
  }
}

function openReportDialog() {
  const s = reportState.value
  if (s.banned) {
    ElMessage.warning(s.message || '你当前的标注功能已被限制')
    return
  }
  if (s.reported) {
    // 工单要求：已标注后再点，提示"今天还能标注 N 个"
    ElMessage.info(`已标注，等待管理员核实。今天还能标注 ${s.remainingToday} 个岗位`)
    return
  }
  reportReason.value = 'page_unreachable'
  reportNote.value = ''
  reportDialogVisible.value = true
}

async function submitReport() {
  if (reportSubmitting.value) return
  const opt = REPORT_REASONS.find((r) => r.value === reportReason.value)
  const note = reportNote.value.trim()
  // 后端只有一个 reason 字段（varchar 100），所以把"下拉选项 + 备注"合成一句中文：
  // 只存 code 会把用户写的备注丢掉，只存备注又会丢掉"他选的是哪一类"。
  const label = opt ? opt.label : reportReason.value
  const reason = note ? `${label}：${note}` : label

  reportSubmitting.value = true
  try {
    const res = await reportJobOffline(route.params.id, reason)
    if (res?.code === 200 && res.data) {
      const data = res.data
      reportState.value.reported = true
      reportState.value.status = data.status
      reportState.value.remainingToday = data.remainingToday
      reportDialogVisible.value = false
      ElMessage.success(data.duplicate
        ? '你之前已经标注过这个岗位，正在等管理员核实'
        : '已标注，等待核实')
    } else if (res?.code === 429) {
      // REPORT_LIMIT_EXCEEDED：今天标够了。这是"明天再来"，不是报错
      reportState.value.remainingToday = 0
      ElMessage.warning(res.message || '今日标注已达上限（10 条），明天再来')
    } else if (res?.code === 403) {
      // REPORT_BANNED：被限制标注。以服务端文案为准（当日 / 永久的说法不同）
      reportState.value.banned = true
      reportState.value.message = res.message || '你当前的标注功能已被限制'
      reportDialogVisible.value = false
      ElMessage.error(reportState.value.message)
    } else {
      ElMessage.error(res?.message || '标注失败，请稍后再试')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '标注失败，请稍后再试')
  } finally {
    reportSubmitting.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="job-detail-page">
    <div class="container">
      <button class="back-btn" @click="router.back()">
        <el-icon><ArrowLeft /></el-icon> 返回
      </button>

      <div v-if="loading" class="state-box">
        <el-icon class="loading-icon" :size="28"><Loading /></el-icon>
        <p>加载中...</p>
      </div>

      <!-- T102：已下架。用户可能是从收藏、浏览历史或外部链接点进来的，
           所以不能只丢一句"加载失败"——得说清"下架了、什么时候、为什么"，
           并给一条能继续找岗位的路。 -->
      <div v-else-if="offlineInfo" class="state-box offline-box">
        <el-icon class="offline-box__icon" :size="30"><WarningFilled /></el-icon>
        <p class="offline-box__title">该岗位已下架</p>
        <p class="offline-box__meta">
          原因：{{ offlineReasonLabel(offlineInfo.reason) }}
          <span class="offline-box__sep">·</span>
          时间：{{ formatDateTime(offlineInfo.at) }}
        </p>
        <p class="offline-box__hint">
          它已被平台撤下或连续多次无法访问，因此不再出现在职位列表与推荐结果里。
        </p>
        <button class="back-btn" @click="router.push('/seeker/jobs')">返回职位列表</button>
      </div>

      <div v-else-if="error" class="state-box">
        <p class="state-error">{{ error }}</p>
        <!-- T70 §A-2：这里原来写的是 '/jobs' —— 该路由不存在，会命中 catch-all 被弹回首页
             （游客点"回到职位列表"却回了首页）。改为真实的职位列表路径。 -->
        <button class="back-btn" @click="router.push('/seeker/jobs')">回到职位列表</button>
      </div>

      <template v-else-if="job">
        <header class="detail-header">
          <h1 class="detail-title">{{ job.title }}</h1>
          <div class="detail-company">{{ job.companyName }}</div>
          <div class="detail-meta-row">
            <span class="detail-meta"><el-icon><Money /></el-icon> {{ job.salaryRange }}</span>
            <span class="detail-meta"><el-icon><Location /></el-icon> {{ job.city }}</span>
            <span v-if="job.experienceRequired" class="detail-meta">
              <el-icon><Briefcase /></el-icon> {{ job.experienceRequired }}
            </span>
            <span v-if="job.educationRequired" class="detail-meta">{{ job.educationRequired }}</span>
          </div>
          <div class="detail-badges">
            <span v-if="job.employerTypeLabel" class="employer-tag">{{ job.employerTypeLabel }}</span>
            <span v-if="job.credibilityLevel" :class="credibilityClass(job.credibilityLevel)">
              {{ job.credibilityLevel }} {{ job.credibilityLabel }}
            </span>
            <!-- T104：徽标只写四个字母，紧挨着给一个"这是什么意思"的入口 -->
            <CredibilityLegend v-if="job.credibilityLevel" variant="icon" />
            <span v-if="sourceLabel(job.source)" class="source-tag">{{ sourceLabel(job.source) }}</span>
          </div>

          <!-- T23/P0：三个时间各归各位，不许混用。
               平台发布于 = BOSS 上挂出来的时间；首次采集/最近更新 = 我们自己的动作
               （"数据有多旧"看首次采集，最近更新只说明这一行何时被写过）。
               混在一起会让"这条数据新不新鲜"变成一笔糊涂账。 -->
          <dl class="time-meta">
            <div class="time-meta__row">
              <dt>平台发布于</dt>
              <dd>{{ formatDateTime(job.publishedAt) }}</dd>
            </div>
            <div class="time-meta__row">
              <dt>首次采集</dt>
              <dd>
                {{ formatDateTime(job.createdAt) }}
                <!-- T43：新鲜度徽标挂在这一行 —— 它记的就是采集时间，挂到"最近更新"旁边会让人以为
                     徽标说的是 updatedAt。 -->
                <span v-if="freshnessTextOf(job)" class="time-meta__fresh"
                      :class="{ 'time-meta__fresh--stale': isStale(job) }">
                  · {{ freshnessTextOf(job) }}
                </span>
              </dd>
            </div>
            <!-- 这一行就是"行最后被写入的时间"：回填、上下线切换都会刷它，
                 所以它照实叫"最近更新"，但不再承担"数据有多旧"的口径。 -->
            <div class="time-meta__row">
              <dt>最近更新</dt>
              <dd>{{ formatDateTime(job.updatedAt) }}</dd>
            </div>
          </dl>
        </header>

        <!-- ==================== T71 §E + §F：投递入口 + 核验徽标 ====================
             放在详情头部正下方（页面最显眼的位置），因为它俩回答的是同一个问题：
             「这个岗位要不要投、去哪儿投」。
             数据全部来自**已经加载的** job 与 verification —— 不新增任何请求；
             核验结论尤其如此：只读 company_verify_cache，**一次天眼调用都不发**。 -->
        <section class="apply-box">
          <div class="apply-box__badges">
            <span class="verify-badge" :class="'verify-badge--' + verifyState.cls"
                  :title="verifyBasisText">{{ verifyState.text }}</span>
            <span v-if="job.credibilityLevel" :class="credibilityClass(job.credibilityLevel)">
              {{ job.credibilityLevel }} {{ job.credibilityLabel }}
            </span>
            <!-- T106：投递区这处的徽标也要能解释自己。同一个组件、同一个 variant，
                 图标固定 16px 见方，行高由 verify-badge（约 24px）决定，不会把本行顶高。 -->
            <CredibilityLegend v-if="job.credibilityLevel" variant="icon" placement="bottom" />
          </div>

          <div class="apply-box__action">
            <a v-if="job.sourceUrl" class="apply-btn"
               :href="job.sourceUrl" target="_blank" rel="noopener noreferrer">
              <el-icon><TopRight /></el-icon> 去官网投递
            </a>
            <!-- T76 ③：投递前先看一眼这个链接安不安全（零额度、本地比对、不外发） -->
            <button v-if="job.sourceUrl" class="linkcheck-btn" @click="openLinkCheck">
              <el-icon><Search /></el-icon> 先检查这个链接
            </button>
            <span v-if="job.sourceUrl" class="apply-note">
              该岗位来自 {{ sourceFullLabel(job.source) }}，投递在对方官网完成
            </span>
            <span v-else class="apply-note apply-note--muted">
              该岗位未提供官网链接，无法一键跳转投递
            </span>
          </div>
        </section>

        <!-- T76 ③：点「先检查这个链接」后就地展开结论（结论 + 命中来源 + 数据更新时间） -->
        <LinkCheckPanel
          v-if="linkCheckVisible && job.sourceUrl"
          :url="job.sourceUrl"
          auto-check
        />

        <p class="verify-hint" :class="'verify-hint--' + verifyState.cls">{{ verifyState.hint }}</p>

        <!-- 核验依据：把「凭什么这么说」摊开可核对，而不是只给一个徽标。
             用原生 <details> —— 零依赖、默认收起不占版面、无键盘可达性问题。 -->
        <details v-if="hasVerifyBasis" class="verify-basis">
          <summary>查看核验依据</summary>
          <dl>
            <div v-if="verification.matchedName" class="verify-basis__row">
              <dt>工商全名</dt><dd>{{ verification.matchedName }}</dd>
            </div>
            <div v-if="verification.creditCode" class="verify-basis__row">
              <dt>统一社会信用代码</dt><dd class="verify-basis__mono">{{ verification.creditCode }}</dd>
            </div>
            <div v-if="verification.regStatus" class="verify-basis__row">
              <dt>登记状态</dt><dd>{{ verification.regStatus }}</dd>
            </div>
            <div v-if="verification.legalPerson" class="verify-basis__row">
              <dt>法定代表人</dt><dd>{{ verification.legalPerson }}</dd>
            </div>
            <div v-if="verification.establishedAt" class="verify-basis__row">
              <dt>成立日期</dt><dd>{{ verification.establishedAt }}</dd>
            </div>
            <div v-if="verification.staffingTerms?.length" class="verify-basis__row">
              <dt>用工服务牌照</dt><dd>{{ verification.staffingTerms.join('、') }}</dd>
            </div>
            <div class="verify-basis__row">
              <dt>核验时间</dt>
              <dd>
                {{ formatDateTime(verification.checkedAt) }}
                <span v-if="verification.fromCache" class="verify-basis__cache">· 来自本地缓存，0 次外部调用</span>
              </dd>
            </div>
            <div v-if="verification.note" class="verify-basis__row">
              <dt>备注</dt><dd>{{ verification.note }}</dd>
            </div>
          </dl>
          <p class="verify-basis__disclaimer">
            核验的是企业在<b>工商登记库</b>里的主体信息，<b>核验不了"岗位真假"</b>；
            查不到只说明该名称在工商库中检索不到，不等于这家企业有问题。
          </p>
        </details>

        <section v-if="job.employerTypeLabel" class="detail-section">
          <h2 class="section-title">
            招聘方身份
            <span class="employer-tag employer-tag--inline">{{ job.employerTypeLabel }}</span>
          </h2>
          <p v-if="job.recruiterTitle" class="cred-meta">
            描述中的招聘者职位：{{ job.recruiterTitle }}
            <template v-if="job.financingStage"> · 融资阶段：{{ job.financingStage }}</template>
          </p>
          <ul v-if="job.employerEvidence?.length" class="cred-evidence">
            <li v-for="(ev, i) in job.employerEvidence" :key="i">
              <span class="cred-evidence__rule">{{ ev.ruleLabel }}</span>
              <span v-if="ev.matchedText" class="cred-evidence__quote">“{{ ev.matchedText }}”</span>
            </li>
          </ul>
        </section>

        <!-- T29：企业主体核验。放在可信度之前 —— 
             "这家公司在工商登记里是不是真的存在、是不是人力服务公司"是比
             信号评分更硬的信息，用户应该先看到它再看规则评分。 -->
        <CompanyVerifyPanel
          v-if="job.companyName"
          :job-id="job.id || route.params.id"
          :company-name="job.companyName"
          :verification="verification"
          @updated="verification = $event"
        />

        <section v-if="job.credibilityLevel" class="detail-section">
          <h2 class="section-title">岗位可信度</h2>
          <p class="cred-disclaimer">
            以下是对<b>已采集文本</b>的规则化分级，<b>不是对岗位真假的判决</b>。每条信号都附原文依据。
          </p>
          <ul v-if="job.credibilitySignals?.length" class="cred-signals">
            <li v-for="(s, i) in job.credibilitySignals" :key="i"
                :class="'cred-signal cred-signal--' + (s.riskLevel || '').toLowerCase()">
              <div class="cred-signal__head">
                <span class="cred-signal__name">{{ s.codeLabel }}</span>
                <span class="cred-signal__delta">{{ s.delta > 0 ? '+' + s.delta : s.delta }}</span>
                <span v-if="s.evidenceType === 'ABSENCE'" class="cred-signal__tag">信息缺失</span>
                <span v-else class="cred-signal__tag cred-signal__tag--quote">原文命中</span>
              </div>
              <div class="cred-signal__text">{{ s.matchedText }}</div>
              <div v-if="s.note" class="cred-signal__note">{{ s.note }}</div>
            </li>
          </ul>
          <p v-else class="cred-meta">未命中任何信号。</p>
        </section>

        <section v-if="skills.length" class="detail-section">
          <h2 class="section-title">技能要求</h2>
          <div class="skill-chips">
            <span v-for="s in skills" :key="s" class="skill-chip">{{ s }}</span>
          </div>
        </section>

        <!-- T103：读 jdText（真 JD 正文），**不回退 description**。
             description 现在是 `行业：…；规模：…；招聘者：…` 的标签串 ——
             以前这里读它，用户看到的"职位描述"其实是一行标签，根本没有岗位职责。
             没有正文（jdText 为空）时整块不渲染，比显示一段标签更诚实。 -->
        <section v-if="job.jdText" class="detail-section">
          <h2 class="section-title">职位描述</h2>
          <div class="detail-desc">{{ job.jdText }}</div>
        </section>

        <!-- ==================== T107：标注「这个岗位已下架」 ====================
             放在页面最底部、用次要样式（虚线描边的文字链接），刻意不抢「去官网投递」。
             用户标注不直接改岗位状态 —— 它只进管理端核实队列，由管理员确认后才下架。
             这样一个人点一下不至于把岗位从全站摘掉。 -->
        <section class="report-entry">
          <button class="report-link" :class="{ 'report-link--disabled': reportState.banned }"
                  :disabled="reportState.banned"
                  @click="openReportDialog">
            {{ reportButtonText }}
          </button>
          <span class="report-entry__hint">{{ reportHint }}</span>
        </section>

        <!-- 弹窗：原因下拉 + 选填备注。用 el-dialog 而不是自定义遮罩，键盘可达性由组件库保证。 -->
        <el-dialog v-model="reportDialogVisible" title="标注这个岗位已下架" width="420px"
                   :close-on-click-modal="!reportSubmitting">
          <div class="report-form">
            <label class="report-form__label">原因</label>
            <el-select v-model="reportReason" class="report-form__select" placeholder="请选择原因">
              <el-option v-for="r in REPORT_REASONS" :key="r.value" :label="r.label" :value="r.value" />
            </el-select>

            <label class="report-form__label">备注（选填）</label>
            <el-input v-model="reportNote" type="textarea" :rows="3" maxlength="60" show-word-limit
                      placeholder="例如：打开提示岗位已删除 / 该岗位已连续两周无法投递" />

            <p class="report-form__tip">
              我们会把这个岗位送进管理端核实队列，<b>不会直接下架</b>。
              虚假标注会影响其他求职者，连续恶意标注会被限制该功能。
            </p>
          </div>
          <template #footer>
            <button class="report-btn report-btn--ghost" :disabled="reportSubmitting"
                    @click="reportDialogVisible = false">取消</button>
            <button class="report-btn" :disabled="reportSubmitting" @click="submitReport">
              {{ reportSubmitting ? '提交中…' : '提交标注' }}
            </button>
          </template>
        </el-dialog>
      </template>
    </div>
  </div>
</template>

<style scoped lang="scss">
.job-detail-page {
  min-height: 100vh;
  background: #fafaf9;
  padding: 96px 0 60px;
}

.container {
  max-width: 880px;
  margin: 0 auto;
  padding: 0 24px;
}

.back-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid #e7e5e4;
  background: #fff;
  border-radius: 8px;
  padding: 6px 12px;
  font-size: 13px;
  color: #57534e;
  cursor: pointer;
  margin-bottom: 20px;
}

.back-btn:hover { border-color: #d6d3d1; }

.state-box {
  text-align: center;
  padding: 60px 0;
  color: #78716c;
}

.state-error { color: #b91c1c; }

/* T102：已下架状态。用琥珀色而不是红色 —— 下架是正常的运营结果，不是错误。 */
.offline-box__icon {
  color: #f59e0b;
  margin-bottom: 8px;
}

.offline-box__title {
  margin: 0 0 8px;
  font-size: 17px;
  font-weight: 600;
  color: #18181b;
}

.offline-box__meta {
  margin: 0 0 6px;
  font-size: 13px;
  color: #57534e;
}

.offline-box__sep {
  margin: 0 6px;
  color: #d6d3d1;
}

.offline-box__hint {
  margin: 0 0 16px;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}

.detail-header {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 24px;
  margin-bottom: 16px;
}

.detail-title {
  font-size: 1.5rem;
  font-weight: 700;
  color: #18181b;
  margin: 0 0 6px;
}

.detail-company { color: #57534e; font-size: 15px; margin-bottom: 14px; }

.detail-meta-row {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 12px;
}

.detail-meta {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 14px;
  color: #44403c;
}

/* T104：补 align-items:center —— 16px 的 ⓘ 与 20px 的徽标同一基线，否则图标会贴顶 */
.detail-badges { display: flex; align-items: center; gap: 8px; }

/* T23/P0：三个时间并排列出，dt 是固定宽度的标签，dd 是值。 */
.time-meta {
  margin-top: 14px;
  padding: 12px 16px;
  background: #fafaf9;
  border: 1px solid #f0eeec;
  border-radius: 10px;
}
.time-meta__row {
  display: flex;
  gap: 12px;
  font-size: 13px;
  line-height: 22px;
}
.time-meta__row dt {
  width: 76px;
  flex: none;
  color: #a8a29e;
}
.time-meta__row dd {
  margin: 0;
  color: #57534e;
}
.time-meta__fresh { color: #b8b2ac; }
.time-meta__fresh--stale { color: #b45309; }

.source-tag {
  display: inline-block;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 11px;
  line-height: 18px;
  color: #78716c;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}

/* ===== T71 §E + §F：投递入口 + 核验徽标 ===== */
.apply-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 16px 24px;
  margin-bottom: 12px;
}

.apply-box__badges {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

/* 核验徽标：三种色只表达"核验到什么程度"，不表达"企业好坏"。
   ok=拿到工商数据 warn=有结论但需留意 muted=没结论（未核验/无法核验） */
.verify-badge {
  display: inline-block;
  padding: 3px 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  line-height: 20px;
  cursor: help;
}

.verify-badge--ok { color: #15803d; background: #dcfce7; border: 1px solid #86efac; }
.verify-badge--warn { color: #b45309; background: #fef3c7; border: 1px solid #fcd34d; }
.verify-badge--muted { color: #57534e; background: #f5f5f4; border: 1px solid #e7e5e4; }

.apply-box__action {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.apply-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 20px;
  border-radius: 10px;
  background: #f97316;
  color: #fff;
  font-size: 14px;
  font-weight: 600;
  text-decoration: none;
  transition: all 0.18s ease;
}

.apply-btn:hover {
  background: #ea580c;
  box-shadow: 0 4px 14px rgba(249, 115, 22, 0.32);
}

.apply-note { font-size: 13px; color: #78716c; }
.apply-note--muted { color: #a8a29e; }

/* T76 ③：与「去官网投递」并排，但用**冷色描边**而不是实心橙色 ——
   橙色实心是"点它就走了"的主行动，这个按钮只是"先看一眼"，
   视觉权重要低于投递按钮，否则会抢走主次。 */
.linkcheck-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 18px;
  border-radius: 10px;
  background: #eef2ff;
  color: #3730a3;
  border: 1px solid #c7d2fe;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.18s ease;
}

.linkcheck-btn:hover {
  background: #e0e7ff;
  border-color: #a5b4fc;
}

.verify-hint {
  font-size: 12px;
  line-height: 1.7;
  margin: 0 0 16px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #fafaf9;
  border-left: 3px solid #d6d3d1;
  color: #78716c;
}

.verify-hint--ok { border-left-color: #86efac; color: #15803d; background: #f0fdf4; }
.verify-hint--warn { border-left-color: #fcd34d; color: #92400e; background: #fffbeb; }

.verify-basis {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 12px 20px;
  margin-bottom: 16px;
  font-size: 13px;
}

.verify-basis summary {
  cursor: pointer;
  color: #4338ca;
  font-weight: 500;
  outline: none;
}

.verify-basis dl { margin: 10px 0 0; }

.verify-basis__row {
  display: flex;
  gap: 12px;
  line-height: 24px;
}

.verify-basis__row dt {
  width: 130px;
  flex: none;
  color: #a8a29e;
}

.verify-basis__row dd { margin: 0; color: #292524; word-break: break-all; }
.verify-basis__mono { font-family: ui-monospace, Consolas, monospace; }
.verify-basis__cache { color: #a8a29e; }

.verify-basis__disclaimer {
  font-size: 12px;
  color: #78716c;
  line-height: 1.7;
  margin: 10px 0 0;
  padding-top: 8px;
  border-top: 1px dashed #e7e5e4;
}

.detail-section {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 24px;
  margin-bottom: 16px;
}

.section-title {
  font-size: 1rem;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 12px;
}

.employer-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  line-height: 18px;
  color: #4338ca;
  background: #eef2ff;
  border: 1px solid #c7d2fe;
}

.employer-tag--inline { margin-left: 8px; font-weight: 400; }

.cred-badge {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}

.cred-badge--l1 { color: #15803d; background: #dcfce7; border: 1px solid #86efac; }
.cred-badge--l2 { color: #4d7c0f; background: #ecfccb; border: 1px solid #bef264; }
.cred-badge--l3 { color: #a16207; background: #fef3c7; border: 1px solid #fcd34d; }
.cred-badge--l4 { color: #c2410c; background: #ffedd5; border: 1px solid #fdba74; }
.cred-badge--l5 { color: #b91c1c; background: #fee2e2; border: 1px solid #fca5a5; }

.cred-meta { font-size: 13px; color: #57534e; margin: 0 0 8px; }

.cred-disclaimer {
  font-size: 12px;
  color: #78716c;
  background: #fafaf9;
  border-left: 3px solid #d6d3d1;
  padding: 8px 10px;
  margin: 0 0 10px;
  line-height: 1.6;
}

.cred-evidence { list-style: none; padding: 0; margin: 0; }

.cred-evidence li {
  font-size: 13px;
  color: #44403c;
  padding: 6px 0;
  border-bottom: 1px dashed #e7e5e4;
  line-height: 1.6;
}

.cred-evidence li:last-child { border-bottom: none; }
.cred-evidence__rule { color: #1c1917; }
.cred-evidence__quote { color: #78716c; margin-left: 6px; }

.cred-signals { list-style: none; padding: 0; margin: 0; }

.cred-signal {
  padding: 10px 12px;
  border-radius: 10px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  margin-bottom: 8px;
}

.cred-signal--high { border-left: 3px solid #dc2626; }
.cred-signal--medium { border-left: 3px solid #f59e0b; }
.cred-signal--low { border-left: 3px solid #a8a29e; }
.cred-signal--positive { border-left: 3px solid #16a34a; }

.cred-signal__head { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.cred-signal__name { font-size: 13px; font-weight: 600; color: #1c1917; }
.cred-signal__delta { font-size: 12px; font-weight: 600; color: #b91c1c; }
.cred-signal--positive .cred-signal__delta { color: #15803d; }

.cred-signal__tag {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f5f5f4;
  color: #78716c;
  border: 1px solid #e7e5e4;
}

.cred-signal__tag--quote { color: #4338ca; background: #eef2ff; border-color: #c7d2fe; }
.cred-signal__text { font-size: 12px; color: #57534e; line-height: 1.6; word-break: break-all; }
.cred-signal__note { font-size: 12px; color: #78716c; line-height: 1.6; margin-top: 4px; }

.skill-chips { display: flex; flex-wrap: wrap; gap: 8px; }

.skill-chip {
  padding: 4px 10px;
  border-radius: 6px;
  background: #f5f5f4;
  color: #44403c;
  font-size: 13px;
}

.detail-desc { font-size: 14px; color: #44403c; line-height: 1.8; white-space: pre-wrap; }

/* ===== T107：标注入口 =====
   次要样式：虚线描边 + 灰字，hover 才变红。它回答的是"这条岗位可能有问题"，
   不该和橙色的「去官网投递」抢视觉权重（用户来这一页首先是想投递）。 */
.report-entry {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 4px 0 40px;
  padding: 14px 4px 0;
  border-top: 1px dashed #e7e5e4;
}

.report-link {
  border: 1px dashed #d6d3d1;
  background: transparent;
  color: #78716c;
  font-size: 13px;
  padding: 6px 14px;
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.18s ease;
}

.report-link:hover:not(:disabled) {
  color: #b91c1c;
  border-color: #fca5a5;
  background: #fef2f2;
}

/* 被封禁：置灰 + 不可点。cursor/disabled 两处都写，避免只靠 hover 提示 */
.report-link:disabled,
.report-link--disabled {
  cursor: not-allowed;
  color: #c7c2bd;
  border-color: #e7e5e4;
  background: transparent;
}

.report-entry__hint {
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}

.report-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.report-form__label {
  font-size: 13px;
  color: #57534e;
}

.report-form__select {
  width: 100%;
}

.report-form__tip {
  margin: 4px 0 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.7;
}

.report-btn {
  background: #f97316;
  color: #fff;
  border: none;
  border-radius: 8px;
  padding: 8px 18px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  margin-left: 8px;
}

.report-btn:disabled { opacity: 0.6; cursor: not-allowed; }

.report-btn--ghost {
  background: #fff;
  color: #57534e;
  border: 1px solid #e7e5e4;
}
</style>
