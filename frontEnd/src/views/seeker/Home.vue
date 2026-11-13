<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import {
  Search,
  Document,
  Connection,
  TrendCharts,
  ArrowRight,
  Download,
  Plus
} from '@element-plus/icons-vue'
import { getToken } from '@/utils/auth'
import { getUnreadAnnouncements, markNotificationRead } from '@/api/notification'
import JobSubmitPanel from '@/components/business/JobSubmitPanel.vue'

const router = useRouter()
const searchQuery = ref('')
const currentStep = ref(0)
let stepTimer = null

const nextStep = () => {
  currentStep.value = (currentStep.value + 1) % 3
}

onMounted(() => {
  stepTimer = setInterval(nextStep, 2500)
})

onUnmounted(() => {
  clearInterval(stepTimer)
})

const features = [
  {
    icon: Connection,
    title: '双向智能匹配',
    desc: '基于知识图谱，把最合适的职位推给你'
  },
  {
    icon: Document,
    title: '智能简历解析',
    desc: '上传简历，AI 自动提取关键信息与技能画像'
  },
  {
    icon: Search,
    title: '海量职位搜索',
    desc: '覆盖多行业岗位，支持关键词与标签筛选'
  },
  {
    icon: TrendCharts,
    title: '简历优化建议',
    desc: '从结构、关键词、表达方式给出可执行建议'
  }
]

const opportunities = [
  {
    title: '前端开发工程师',
    company: '字节跳动',
    salary: '35K-50K',
    location: '北京',
    tags: ['Vue', 'React', 'TypeScript']
  },
  {
    title: 'Node.js 后端开发',
    company: '美团',
    salary: '30K-45K',
    location: '上海',
    tags: ['Node.js', 'Go', 'MySQL']
  },
  {
    title: '全栈工程师',
    company: '蚂蚁集团',
    salary: '40K-60K',
    location: '杭州',
    tags: ['React', 'Java', 'K8s']
  }
]

const goToJobs = () => router.push('/seeker/jobs')
const goToMatch = () => router.push('/seeker/match')
const goToResume = () => router.push('/seeker/resume')
const goTools = () => router.push({ name: 'Tools' })

// T86 P2：首页「数据不够？自己采」卡片的两个出口之一 ——
// 「提交岗位或行业」直接弹起提交面板（与 JobList 空态同款面板，无 prefill）。
const showSubmitDialog = ref(false)
const openSubmit = () => { showSubmitDialog.value = true }
const closeSubmit = () => { showSubmitDialog.value = false }

// T193 §D：首页「更新公告」改成读后台未读公告。
//
// 改之前是 T86 P3 的硬编码 changelog 数组 + localStorage 按版本记关闭：
// 后台发不发公告、发了什么、撤没撤回，首页一概不知道；换设备或清缓存还会把
// 已经关掉的横幅再弹一次。现在数据源是 /notification/announcements/unread，
// 关闭时调 /notification/{id}/read 写**服务端已读**，撤回/过期的公告后端直接不返回。
const announcements = ref([])
const currentAnnouncement = computed(() => announcements.value[0] || null)
const bannerVisible = computed(() => !!currentAnnouncement.value)
const showAnnouncement = ref(false)

const fmtTime = (v) => (v ? String(v).replace('T', ' ').slice(0, 16) : '—')
const summary = (v) => {
  const text = String(v || '')
  return text.length > 60 ? text.slice(0, 60) + '…' : text
}

async function loadAnnouncements () {
  // 首页游客可进（T70 §A），没登录就不发这个请求，也不渲染横幅。
  if (!getToken()) {
    announcements.value = []
    return
  }
  try {
    const res = await getUnreadAnnouncements()
    announcements.value = res?.code === 200 ? (res.data || []) : []
  } catch {
    // 后端没起来时静默降级成"无公告"，不要拿一条报错盖住首页
    announcements.value = []
  }
}

onMounted(loadAnnouncements)

/**
 * 关闭横幅 = 服务端记已读，不是 localStorage。
 * 若还有下一条未读公告，关掉这条后横幅会显示下一条（不会把整批一起吞掉）。
 */
const dismissBanner = async () => {
  const item = currentAnnouncement.value
  if (!item) return
  try {
    const res = await markNotificationRead(item.id)
    if (res?.code !== 200) {
      ElMessage.error(res?.message || '关闭公告失败，请稍后再试')
      return
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '关闭公告失败，请稍后再试')
    return
  }
  announcements.value = announcements.value.filter(a => a.id !== item.id)
  showAnnouncement.value = false
}

const goAnnouncementLink = (item) => {
  showAnnouncement.value = false
  if (item?.linkUrl) router.push(item.linkUrl)
}

const handleSearch = () => {
  const kw = searchQuery.value.trim()
  if (!kw) {
    // T70 §A：空关键词点「搜索」原来什么都不做（`if` 不成立即静默返回）。
    // 首页是 T69 之后游客可进的页，这条尤其要补 —— 否则游客会以为搜索坏了。
    ElMessage.warning('请输入职位、公司或技能关键词')
    return
  }
  router.push({ path: '/seeker/jobs', query: { q: kw } })
}

/**
 * 「近期好机会」卡片上的「投递」（T70 §A-2）。
 *
 * 这三张卡是首页写死的**演示样例**（字节跳动/美团/蚂蚁，并非库里真实岗位），
 * 所以不能真投递。但按钮绝不能点了没反应：
 *   - 未登录（游客可进首页）→ 明确提示「请先登录」，并把人送到登录页（带回到职位列表的回跳）；
 *   - 已登录 → 说明这里是样例，把人引到真实的职位列表去投。
 */
const handleApplyDemo = () => {
  if (!getToken()) {
    ElMessage.warning('请先登录')
    router.push({ path: '/login', query: { redirect: '/seeker/jobs' } })
    return
  }
  ElMessage.info('首页展示的是样例岗位，请到职位列表投递真实岗位')
  router.push('/seeker/jobs')
}

const toggleTheme = () => {
  isDark.value = !isDark.value
  document.documentElement.setAttribute('data-theme', isDark.value ? 'dark' : 'light')
}
</script>

<template>
  <div class="home">
    <!-- T193 §D：后台发的未读公告；没有就整块不渲染（不再有硬编码的版本 changelog） -->
    <div v-if="bannerVisible" class="changelog-banner">
      <div class="changelog-banner__inner">
        <span class="changelog-banner__tag">系统公告</span>
        <span class="changelog-banner__text">
          {{ currentAnnouncement.title }} —— {{ summary(currentAnnouncement.content) }}
          <span v-if="announcements.length > 1" class="changelog-banner__more">（另有 {{ announcements.length - 1 }} 条）</span>
        </span>
        <button class="changelog-banner__link" @click="showAnnouncement = true">查看</button>
        <button class="changelog-banner__close" aria-label="关闭公告" @click="dismissBanner">
          <svg width="14" height="14" viewBox="0 0 20 20" fill="none">
            <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
          </svg>
        </button>
      </div>
    </div>

    <!-- Hero -->
    <section class="hero">
      <div class="hero__container">
        <!-- Left: Text -->
        <div class="hero__content">
          <div class="hero__eyebrow">AI 简历匹配平台</div>

          <h1 class="hero__title">
            找工作，<br />
            <span class="hero__titleBold">也可以很有方向</span>
          </h1>

          <p class="hero__subtitle">
            先让 AI 读懂你的简历，再帮你找到真正匹配的机会。
          </p>

          <div class="hero__search">
            <div class="hero__searchBox">
              <Search class="hero__searchIcon" />
              <input
                v-model="searchQuery"
                type="text"
                placeholder="职位、公司、关键词…"
                class="hero__searchInput"
                @keyup.enter="handleSearch"
              />
            </div>
            <button class="hero__searchBtn" @click="handleSearch">搜索</button>
          </div>

          <div class="hero__nav">
            <button class="hero__navBtn" @click="goToMatch">
              <Connection class="hero__navBtnIcon" />
              智能匹配
            </button>
            <button class="hero__navBtn hero__navBtn--ghost" @click="goToResume">
              <Document class="hero__navBtnIcon" />
              上传简历
            </button>
          </div>
        </div>

        <!-- Right: SVG Visual -->
        <div class="hero__visual" aria-hidden="true">
          <svg viewBox="0 0 400 340" fill="none" xmlns="http://www.w3.org/2000/svg" class="hero__svg">
            <!-- Background grid dots -->
            <g opacity="0.15">
              <circle
                v-for="i in 80"
                :key="i"
                :cx="((i - 1) % 10) * 40 + 20"
                :cy="Math.floor((i - 1) / 10) * 40 + 20"
                r="1.5"
                fill="currentColor"
              />
            </g>

            <!-- Resume card -->
            <g class="resume-card">
              <rect x="40" y="60" width="120" height="150" rx="8" class="card-bg" />
              <rect x="40" y="60" width="120" height="150" rx="8" class="card-border" />
              <!-- Avatar placeholder -->
              <circle cx="80" cy="95" r="14" class="card-avatar" />
              <!-- Lines -->
              <rect x="58" y="118" width="64" height="6" rx="3" class="card-line" />
              <rect x="58" y="132" width="40" height="4" rx="2" class="card-line-short" />
              <rect x="58" y="148" width="90" height="4" rx="2" class="card-line" />
              <rect x="58" y="160" width="70" height="4" rx="2" class="card-line-short" />
              <rect x="58" y="172" width="82" height="4" rx="2" class="card-line" />
              <rect x="58" y="184" width="55" height="4" rx="2" class="card-line-short" />
              <!-- Tag pills -->
              <rect x="58" y="200" width="32" height="8" rx="4" class="card-tag" />
              <rect x="96" y="200" width="28" height="8" rx="4" class="card-tag" />
            </g>

            <!-- Matching AI node -->
            <g class="ai-node">
              <circle cx="200" cy="135" r="28" class="ai-ring" />
              <circle cx="200" cy="135" r="20" class="ai-core" />
              <!-- AI sparkle lines -->
              <line x1="228" y1="135" x2="244" y2="135" class="ai-spark" />
              <line x1="156" y1="135" x2="172" y2="135" class="ai-spark" />

              <!-- Label -->
              <text x="200" y="135" text-anchor="middle" dominant-baseline="central" class="ai-text">AI</text>
            </g>

            <!-- Connection lines: resume to AI -->
            <path d="M 160 135 Q 180 135 172 135" class="conn-line" />
            <line x1="160" y1="120" x2="175" y2="108" class="conn-line" />
            <line x1="160" y1="150" x2="175" y2="162" class="conn-line" />
            <!-- Job cards emerging from AI -->
            <g class="job-card job-card--1">
              <rect x="240" y="40" width="130" height="52" rx="6" class="card-bg" />
              <rect x="240" y="40" width="130" height="52" rx="6" class="job-border" />
              <rect x="256" y="54" width="60" height="7" rx="3.5" class="card-line" />
              <rect x="256" y="67" width="40" height="4" rx="2" class="card-line-short" />
              <rect x="256" y="77" width="50" height="4" rx="2" class="card-line-short" />
              <rect x="350" y="50" width="14" height="14" rx="3" class="job-match-badge" />
              <text x="357" y="57" text-anchor="middle" dominant-baseline="central" class="match-text">92%</text>
            </g>

            <g class="job-card job-card--2">
              <rect x="240" y="105" width="130" height="52" rx="6" class="card-bg" />
              <rect x="240" y="105" width="130" height="52" rx="6" class="job-border" />
              <rect x="256" y="119" width="50" height="7" rx="3.5" class="card-line" />
              <rect x="256" y="132" width="70" height="4" rx="2" class="card-line-short" />
              <rect x="256" y="142" width="40" height="4" rx="2" class="card-line-short" />
              <rect x="350" y="111" width="14" height="14" rx="3" class="job-match-badge job-match-badge--mid" />
              <text x="357" y="118" text-anchor="middle" dominant-baseline="central" class="match-text">78%</text>
            </g>

            <g class="job-card job-card--3">
              <rect x="240" y="170" width="130" height="52" rx="6" class="card-bg" />
              <rect x="240" y="170" width="130" height="52" rx="6" class="job-border" />
              <rect x="256" y="184" width="55" height="7" rx="3.5" class="card-line" />
              <rect x="256" y="197" width="45" height="4" rx="2" class="card-line-short" />
              <rect x="256" y="207" width="60" height="4" rx="2" class="card-line-short" />
              <rect x="350" y="176" width="14" height="14" rx="3" class="job-match-badge job-match-badge--low" />
              <text x="357" y="183" text-anchor="middle" dominant-baseline="central" class="match-text">64%</text>
            </g>


            <!-- Connection lines: AI to job cards
                 T137：按手绘稿改成**曲线连线**（不是箭头）。三条线都从圆周上出发
                 （圆心 200,135 / r=28）：
                   上：214.8,111.3（-58°）→ 卡片1 左缘 (240,66)
                   中：228,135（0°）      → 卡片2 左缘 (240,131)
                   下：214.8,158.7（+58°）→ 卡片3 左缘 (240,196)
                 左侧三条保持原样（160,120 / 160,135 / 160,150 进圆）—— 手绘稿左边也是三条。 -->
            <path d="M 214.8 111.3 C 226 96 232 78 240 66" class="conn-line" />
            <path d="M 228 135 L 240 131" class="conn-line" />
            <path d="M 214.8 158.7 C 226 174 232 184 240 196" class="conn-line" />

            <!-- Animated data flow dots along lines -->
            <circle r="3" class="flow-dot flow-dot--1" />
            <circle r="3" class="flow-dot flow-dot--2" />
            <circle r="3" class="flow-dot flow-dot--3" />
          </svg>
        </div>
      </div>
    </section>

    <!-- Features（产品特点） -->
    <section class="features">
      <div class="features__container">
        <div class="features__body">
          <!-- Left: text list -->
          <div class="features__text">
            <div class="features__section-tag">核心能力</div>
            <h2 class="features__title">从你的简历出发，<br />找到真正匹配的机会</h2>
            <p class="features__desc">不需要主动去搜索。AI 会先读懂你的简历，理解你的经历和技能，再从海量职位中为你筛选真正合适的。</p>

            <div class="features__list">
              <div
                v-for="(feature, index) in features"
                :key="feature.title"
                class="feature-item"
              >
                <div class="feature-item__num">{{ String(index + 1).padStart(2, '0') }}</div>
                <div class="feature-item__body">
                  <h3 class="feature-item__title">{{ feature.title }}</h3>
                  <p class="feature-item__desc">{{ feature.desc }}</p>
                </div>
              </div>
            </div>
          </div>

          <!-- Right: flow SVG -->
          <div class="features__visual" aria-hidden="true">
            <svg viewBox="0 0 380 420" fill="none" xmlns="http://www.w3.org/2000/svg" class="features__svg">
              <!-- Animated data dot (flows between steps) -->
              <circle class="data-dot" r="5">
                <animateMotion
                  dur="2.5s"
                  repeatCount="indefinite"
                  :path="currentStep === 0 ? 'M160,120 L160,138' : currentStep === 1 ? 'M160,238 L160,266' : 'M160,120 L160,138'"
                  keyPoints="0;1;0"
                  keyTimes="0;0.5;1"
                  calcMode="spline"
                  keySplines="0.4 0 0.6 1; 0.4 0 0.6 1"
                />
              </circle>

              <!-- Step 1: Upload -->
              <g class="step-card" :class="{ 'step-card--active': currentStep === 0, 'step-card--dim': currentStep !== 0 }">
                <rect x="60" y="30" width="200" height="80" rx="10" class="step-bg" />
                <rect x="60" y="30" width="200" height="80" rx="10" class="step-border" />
                <circle cx="100" cy="58" r="16" class="step-icon-bg" />
                <polyline points="92,58 99,65 112,50" class="step-check" />
                <rect x="128" y="50" width="80" height="6" rx="3" class="step-line" />
                <rect x="128" y="62" width="56" height="4" rx="2" class="step-line-sm" />
                <rect x="128" y="72" width="40" height="4" rx="2" class="step-line-sm" />
                <rect x="128" y="82" width="20" height="14" rx="4" class="step-pill" />
                <text x="138" y="92" text-anchor="middle" class="step-pill-text">PDF</text>
              </g>

              <!-- Arrow 1→2 -->
              <g class="arrow-group">
                <line x1="160" y1="110" x2="160" y2="132" class="arrow-line" stroke-dasharray="6 4" />
                <polyline points="153,126 160,134 167,126" class="arrow-head" />
              </g>

              <!-- Step 2: AI Parse -->
              <g class="step-card" :class="{ 'step-card--active': currentStep === 1, 'step-card--dim': currentStep !== 1 }">
                <rect x="40" y="138" width="240" height="100" rx="10" class="step-bg" />
                <rect x="40" y="138" width="240" height="100" rx="10" class="step-border" />
                <circle cx="90" cy="188" r="24" class="ai-circle" />
                <text x="90" y="188" text-anchor="middle" dominant-baseline="middle" class="ai-label">AI</text>
                <line x1="116" y1="188" x2="130" y2="188" class="ai-ray" />
                <line x1="100" y1="163" x2="110" y2="153" class="ai-ray" />
                <line x1="100" y1="213" x2="110" y2="223" class="ai-ray" />
                <rect x="138" y="158" width="100" height="5" rx="2.5" class="step-line" />
                <rect x="138" y="170" width="70" height="4" rx="2" class="step-line-sm" />
                <rect x="138" y="181" width="90" height="5" rx="2.5" class="step-line" />
                <rect x="138" y="193" width="55" height="4" rx="2" class="step-line-sm" />
                <rect x="138" y="205" width="80" height="5" rx="2.5" class="step-line" />
                <rect x="138" y="217" width="45" height="4" rx="2" class="step-line-sm" />
                <rect x="138" y="227" width="32" height="8" rx="4" class="step-tag" />
                <rect x="176" y="227" width="28" height="8" rx="4" class="step-tag" />
                <rect x="210" y="227" width="24" height="8" rx="4" class="step-tag" />
              </g>

              <!-- Arrow 2→3 -->
              <g class="arrow-group">
                <line x1="160" y1="238" x2="160" y2="260" class="arrow-line" stroke-dasharray="6 4" />
                <polyline points="153,254 160,262 167,254" class="arrow-head" />
              </g>

              <!-- Step 3: Match -->
              <g class="step-card" :class="{ 'step-card--active': currentStep === 2, 'step-card--dim': currentStep !== 2 }">
                <rect x="60" y="266" width="200" height="80" rx="10" class="step-bg" />
                <rect x="60" y="266" width="200" height="80" rx="10" class="step-border" />
                <circle cx="100" cy="302" r="18" class="match-ring" />
                <circle cx="100" cy="302" r="18" class="match-ring-bg" />
                <!-- T121/B：92 与 % 原来都是字母基线（y=299 / 310），"92" 的墨迹整体落在圆心上方，
                     看着像数字往上飘。改成 central 基线并按"两行整体居中"配平：
                     92（11px）中心在 298、% （6px）中心在 309，合起来的墨迹中心正好落在圆心 302。 -->
                <text x="100" y="298" text-anchor="middle" dominant-baseline="central" class="match-pct">92</text>
                <text x="100" y="309" text-anchor="middle" dominant-baseline="central" class="match-pct-sm">%</text>
                <rect x="130" y="290" width="90" height="5" rx="2.5" class="step-line" />
                <rect x="130" y="302" width="60" height="4" rx="2" class="step-line-sm" />
                <rect x="130" y="314" width="76" height="5" rx="2.5" class="step-line" />
                <rect x="130" y="326" width="40" height="4" rx="2" class="step-line-sm" />
              </g>

              <!-- Side labels -->
              <text x="276" y="64" class="step-label-text">上传简历</text>
              <text x="296" y="188" class="step-label-text">AI 解析</text>
              <text x="276" y="304" class="step-label-text">智能匹配</text>

              <!-- Bottom step dots -->
              <g class="step-dots">
                <circle cx="100" cy="375" r="6" :class="['step-dot', currentStep === 0 ? 'step-dot--on' : 'step-dot--off']" />
                <circle cx="160" cy="375" r="6" :class="['step-dot', currentStep === 1 ? 'step-dot--on' : 'step-dot--off']" />
                <circle cx="220" cy="375" r="6" :class="['step-dot', currentStep === 2 ? 'step-dot--on' : 'step-dot--off']" />
              </g>
            </svg>
          </div>
        </div>
      </div>
    </section>

    <!-- Opportunities -->
    <section class="opportunities">
      <div class="opportunities__container">
        <div class="opportunities__header">
          <div>
            <h2 class="opportunities__title">近期好机会</h2>
            <p class="opportunities__subtitle">基于匹配度为你筛选的优先推荐</p>
          </div>
          <button class="opportunities__more" @click="goToJobs">
            查看全部
            <ArrowRight class="opportunities__moreIcon" />
          </button>
        </div>

        <div class="opportunities__list">
          <div
            v-for="job in opportunities"
            :key="job.title"
            class="opportunity-card"
          >
            <div class="opportunity-card__main">
              <h3 class="opportunity-card__title">{{ job.title }}</h3>
              <div class="opportunity-card__meta">
                <span>{{ job.company }}</span>
                <span class="opportunity-card__dot" />
                <span>{{ job.location }}</span>
                <span class="opportunity-card__dot" />
                <span class="opportunity-card__salary">{{ job.salary }}</span>
              </div>
              <div class="opportunity-card__tags">
                <span v-for="tag in job.tags" :key="tag" class="opportunity-card__tag">
                  {{ tag }}
                </span>
              </div>
            </div>
            <button class="opportunity-card__action" @click="handleApplyDemo">投递</button>
          </div>
        </div>
      </div>
    </section>

    <!-- Collect CTA（T86 P2：数据不够？自己采） -->
    <section class="collect-cta">
      <div class="collect-cta__container">
        <div class="collect-cta__card">
          <div class="collect-cta__icon">
            <Download class="collect-cta__iconSvg" />
          </div>
          <div class="collect-cta__body">
            <h2 class="collect-cta__title">数据不够？自己采</h2>
            <p class="collect-cta__desc">
              没找到你想要的岗位或行业？下载我们的采集工具，把关心的职位自己采进库里；
              或者先提交一个岗位，让数据慢慢长起来。这里没有，不代表市场上没有。
            </p>
            <div class="collect-cta__actions">
              <button class="collect-cta__btn collect-cta__btn--primary" @click="goTools">
                <Download class="collect-cta__btnIcon" />
                下载采集工具
              </button>
              <button class="collect-cta__btn" @click="openSubmit">
                <Plus class="collect-cta__btnIcon" />
                提交岗位或行业
              </button>
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- Closing -->
    <section class="closing">
      <div class="closing__container">
        <h2 class="closing__title">先把简历传上来</h2>
        <p class="closing__subtitle">
          不需要写得完美，AI 会帮你整理、提炼、润色。
        </p>
        <button class="closing__btn" @click="goToResume">
          <Document class="closing__btnIcon" />
          <span>开始上传简历</span>
          <ArrowRight class="closing__btnArrow" />
        </button>
      </div>
    </section>

    <!-- T86 P2：「提交岗位或行业」面板（与 JobList 空态同款，无 prefill） -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="showSubmitDialog" class="submit-overlay" @click.self="closeSubmit">
          <!-- T97：同 JobList —— 表单必须落在 `detail-panel--form` 里，
               裸 detail-panel 是给岗位详情设计的（零内边距 + 浮层关闭按钮）。 -->
          <div class="detail-panel detail-panel--form">
            <button class="detail-close" aria-label="关闭投稿面板" @click="closeSubmit">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>
            <div class="detail-panel__scroll">
              <JobSubmitPanel />
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>

    <!-- T193 §D：抽屉列的是后台当前未读公告，不是本地写死的版本清单 -->
    <el-drawer v-model="showAnnouncement" title="更新公告" direction="rtl" size="440px">
      <div class="changelog-drawer">
        <div v-for="item in announcements" :key="item.id" class="changelog-item">
          <div class="changelog-item__head">
            <span class="changelog-item__date">{{ fmtTime(item.createdAt) }}</span>
            <span class="changelog-item__type changelog-item__type--feat">公告</span>
          </div>
          <div class="changelog-item__title">{{ item.title }}</div>
          <div class="changelog-item__detail">{{ item.content }}</div>
          <button v-if="item.linkUrl" class="changelog-item__link" @click="goAnnouncementLink(item)">查看相关页面 →</button>
        </div>
        <p v-if="!announcements.length" class="changelog-drawer__empty">当前没有未读公告</p>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
/* ===== CSS Variable System ===== */
.home {
  --brand: #ea580c;
  --brand-hover: #f97316;
  --brand-bg: #fff7ed;
  --brand-border: #fed7aa;
  --bg: #fafaf8;
  --bg-alt: #f5f4f0;
  --bg-card: #ffffff;
  --text: #1f1f1f;
  --text-muted: #888888;
  --text-light: #aaaaaa;
  --border: #e8e6e1;
  --border-light: #f0eeea;
  --radius: 10px;
  --radius-sm: 6px;
  --radius-lg: 12px;
  --shadow-sm: 0 1px 3px rgba(0, 0, 0, 0.06);
  --shadow: 0 4px 16px rgba(0, 0, 0, 0.08);
  --shadow-lg: 0 8px 32px rgba(0, 0, 0, 0.12);
  min-height: 100dvh;
  background: var(--bg);
  color: var(--text);
  transition: background 0.3s ease, color 0.3s ease;
}

/* ===== Hero ===== */
.hero {
  padding: 80px 24px 100px;
  background: var(--bg);
  border-bottom: 1px solid var(--border-light);
}

.hero__container {
  max-width: 1100px;
  margin: 0 auto;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 64px;
  align-items: center;
}

.hero__content {
  /* text-aligned left for split hero */
}

.hero__eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.14em;
  color: var(--brand);
  text-transform: uppercase;
  margin-bottom: 24px;
  background: var(--brand-bg);
  border: 1px solid var(--brand-border);
  padding: 5px 12px;
  border-radius: 20px;
}

.hero__title {
  font-size: clamp(36px, 4.2vw, 52px);
  font-weight: 400;
  line-height: 1.12;
  letter-spacing: -0.03em;
  color: var(--text);
  margin-bottom: 20px;
}

.hero__titleBold {
  font-weight: 700;
  color: var(--brand);
  font-style: normal;
}

.hero__subtitle {
  font-size: 15px;
  line-height: 1.75;
  color: var(--text-muted);
  margin-bottom: 36px;
  max-width: 420px;
}

.hero__search {
  display: flex;
  gap: 8px;
  max-width: 460px;
  margin-bottom: 16px;
}

.hero__searchBox {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 10px;
  background: var(--bg-alt);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  padding: 0 14px;
  transition: all 0.2s ease;
}

.hero__searchBox:focus-within {
  background: var(--bg);
  border-color: var(--brand);
  box-shadow: 0 0 0 3px var(--brand-bg);
}

.hero__searchIcon {
  width: 16px;
  height: 16px;
  color: var(--text-light);
  flex-shrink: 0;
}

.hero__searchInput {
  flex: 1;
  border: none;
  outline: none;
  font-size: 14px;
  padding: 13px 0;
  background: transparent;
  color: var(--text);
}

.hero__searchInput::placeholder {
  color: var(--text-light);
}

.hero__searchBtn {
  padding: 0 22px;
  background: var(--brand);
  color: #fff;
  border: none;
  border-radius: var(--radius);
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.2s ease, transform 0.15s ease;
  white-space: nowrap;
}

.hero__searchBtn:hover {
  background: var(--brand-hover);
}

.hero__searchBtn:active {
  transform: scale(0.97);
}

.hero__nav {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.hero__navBtn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 14px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  font-size: 13px;
  color: var(--text-muted);
  cursor: pointer;
  transition: all 0.2s ease;
}

.hero__navBtn:hover {
  border-color: var(--brand);
  color: var(--brand);
}

.hero__navBtn--ghost {
  background: var(--bg-alt);
}

.hero__navBtnIcon {
  width: 15px;
  height: 15px;
}

/* ===== Hero SVG Visual ===== */
.hero__visual {
  display: flex;
  align-items: center;
  justify-content: center;
}

.hero__svg {
  width: 100%;
  max-width: 420px;
  height: auto;
  overflow: visible;
}

/* Card styles */
.card-bg { fill: var(--bg-card); }
.card-border { stroke: var(--border); stroke-width: 1; fill: none; }
.card-avatar { fill: var(--brand-bg); stroke: var(--brand-border); stroke-width: 1.5; }
.card-line { fill: var(--text-muted); opacity: 0.5; }
.card-line-short { fill: var(--text-light); opacity: 0.4; }
.card-tag { fill: var(--brand-bg); opacity: 0.8; }

/* Job card styles */
.job-border { stroke: var(--border); stroke-width: 1; }
.job-match-badge { fill: var(--brand); }
.job-match-badge--mid { fill: #f59e0b; }
.job-match-badge--low { fill: var(--text-light); }
.match-text { fill: #fff; font-size: 6px; font-weight: 700; font-family: system-ui, sans-serif; }

/* AI node */
.ai-ring {
  fill: none;
  stroke: var(--brand);
  stroke-width: 2;
  opacity: 0.3;
}
.ai-core {
  fill: var(--brand);
}
.ai-spark {
  stroke: var(--brand);
  stroke-width: 1.5;
  opacity: 0.6;
}
.ai-text {
  fill: #fff;
  font-size: 8px;
  font-weight: 800;
  font-family: system-ui, sans-serif;
}

/* Connection lines */
.conn-line {
  fill: none;              /* T137：右侧改成 <path> 曲线后必须显式 none，否则会被填充成实心块 */
  stroke: var(--brand);
  stroke-width: 1.5;
  stroke-dasharray: 4 4;
  opacity: 0.5;
}

/* Flow animation dots
   T132：保留原始 keyframes 轨迹与 3s 节奏（用户要的是最初那版观感），
   只补 animation-fill-mode: both —— 原来 flow-dot--2/3 带 0.5s/1s 延迟却没写 fill，
   延迟期间元素没有 transform，球会缩在 SVG 左上角 (0,0)。 */
.flow-dot {
  fill: var(--brand);
}
.flow-dot--1 {
  animation: flowPath1 3s ease-in-out infinite;
  animation-fill-mode: both;
}
.flow-dot--2 {
  animation: flowPath2 3s ease-in-out infinite 0.5s;
  animation-fill-mode: both;
}
.flow-dot--3 {
  animation: flowPath3 3s ease-in-out infinite 1s;
  animation-fill-mode: both;
}

@keyframes flowPath1 {
  0%   { transform: translate(140px, 118px); opacity: 0; }
  15%  { opacity: 1; }
  50%  { transform: translate(172px, 130px); opacity: 1; }
  85%  { opacity: 1; }
  100% { transform: translate(244px, 58px); opacity: 0; }
}

@keyframes flowPath2 {
  0%   { transform: translate(168px, 120px); opacity: 0; }
  15%  { opacity: 1; }
  50%  { transform: translate(178px, 132px); opacity: 1; }
  85%  { opacity: 1; }
  100% { transform: translate(244px, 132px); opacity: 0; }
}

@keyframes flowPath3 {
  0%   { transform: translate(168px, 152px); opacity: 0; }
  15%  { opacity: 1; }
  50%  { transform: translate(178px, 150px); opacity: 1; }
  85%  { opacity: 1; }
  100% { transform: translate(244px, 197px); opacity: 0; }
}

/* SVG text inherits theme color */
.hero__svg text {
  fill: var(--text);
}

/* ===== Features（产品特点）===== */
.features {
  padding: 80px 24px 100px;
  background: var(--bg-alt);
  border-top: 1px solid var(--border-light);
}

.features__container {
  max-width: 1100px;
  margin: 0 auto;
}

.features__body {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 80px;
  align-items: center;
}

.features__text {
  /* left column */
}

.features__section-tag {
  font-size: 12px;
  font-weight: 500;
  letter-spacing: 0.14em;
  color: var(--brand);
  text-transform: uppercase;
  margin-bottom: 20px;
}

.features__title {
  font-size: clamp(22px, 2.5vw, 30px);
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -0.02em;
  color: var(--text);
  margin-bottom: 16px;
}

.features__desc {
  font-size: 14px;
  line-height: 1.8;
  color: var(--text-muted);
  margin-bottom: 36px;
}

.features__list {
  display: flex;
  flex-direction: column;
  gap: 0;
}

.feature-item {
  display: flex;
  align-items: flex-start;
  gap: 18px;
  padding: 18px 0;
  border-top: 1px solid var(--border);
  transition: transform 0.2s ease;
}

.feature-item:last-child {
  border-bottom: 1px solid var(--border);
}

.feature-item:hover {
  transform: translateX(4px);
}

.feature-item__num {
  font-size: 11px;
  font-weight: 600;
  color: var(--brand);
  letter-spacing: 0.06em;
  flex-shrink: 0;
  padding-top: 2px;
  font-variant-numeric: tabular-nums;
}

.feature-item__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text);
  margin-bottom: 4px;
}

.feature-item__desc {
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-muted);
}

/* Features SVG */
.features__visual {
  display: flex;
  align-items: center;
  justify-content: center;
}

.features__svg {
  width: 100%;
  max-width: 400px;
  height: auto;
  overflow: visible;
}

/* SVG theme tokens */
.step-bg { fill: var(--bg-card); }
.step-border { stroke: var(--border); stroke-width: 1; fill: none; }
.step-icon-bg { fill: var(--brand-bg); stroke: var(--brand-border); stroke-width: 1; }
.step-check {
  stroke: var(--brand);
  stroke-width: 2;
  fill: none;
  stroke-linecap: round;
  stroke-linejoin: round;
}
.step-line { fill: var(--text-muted); opacity: 0.35; }
.step-line-sm { fill: var(--text-light); opacity: 0.3; }
.step-pill { fill: var(--brand-bg); opacity: 0.8; }
.step-pill-text { fill: var(--brand); font-size: 6px; font-weight: 700; font-family: system-ui, sans-serif; }

.ai-circle { fill: var(--brand); }
.ai-label { fill: #fff; font-size: 8px; font-weight: 800; font-family: system-ui, sans-serif; }
.ai-ray { stroke: var(--brand); stroke-width: 1.5; opacity: 0.5; }
.step-tag { fill: var(--brand-bg); opacity: 0.7; }

.match-ring {
  stroke: var(--brand);
  stroke-width: 4;
  fill: none;
  stroke-dasharray: 113;
  stroke-dashoffset: 10;
  transform-origin: 100px 302px;
  transform: rotate(-90deg);
}
.match-ring-bg { stroke: var(--border); stroke-width: 4; fill: none; }
.match-pct { fill: var(--brand); font-size: 11px; font-weight: 800; font-family: system-ui, sans-serif; }
.match-pct-sm { fill: var(--brand); font-size: 6px; font-weight: 600; font-family: system-ui, sans-serif; }

.step-label-text { fill: var(--text-light); font-size: 10px; font-weight: 500; font-family: system-ui, sans-serif; opacity: 0.7; }

.arrow-line { stroke: var(--brand); stroke-width: 1.5; opacity: 0.5; }
.arrow-head { stroke: var(--brand); stroke-width: 1.5; fill: none; opacity: 0.5; }

.step-dot { fill: var(--brand); transition: fill 0.4s ease; }
.step-dot--on { fill: var(--brand); }
.step-dot--off { fill: var(--border); }

/* Step card active/dim states */
.step-card { transition: opacity 0.4s ease; }
.step-card--active { opacity: 1; }
.step-card--dim { opacity: 0.25; }

/* Data dot flowing animation */
.data-dot {
  fill: var(--brand);
  filter: drop-shadow(0 0 4px var(--brand));
}
.data-dot animateMotion {
  repeatCount: indefinite;
}

/* ===== Opportunities ===== */
.opportunities {
  padding: 80px 24px 100px;
  background: var(--bg);
}

.opportunities__container {
  max-width: 720px;
  margin: 0 auto;
}

.opportunities__header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  margin-bottom: 28px;
}

.opportunities__title {
  font-size: 22px;
  font-weight: 600;
  color: var(--text);
  letter-spacing: -0.02em;
  margin-bottom: 4px;
}

.opportunities__subtitle {
  font-size: 13px;
  color: var(--text-muted);
}

.opportunities__more {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 12px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  font-size: 13px;
  color: var(--text-muted);
  cursor: pointer;
  transition: all 0.2s ease;
}

.opportunities__more:hover {
  border-color: var(--brand);
  color: var(--brand);
}

.opportunities__moreIcon {
  width: 14px;
  height: 14px;
}

.opportunities__list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.opportunity-card {
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: var(--radius-lg);
  padding: 18px 20px;
  transition: all 0.2s ease;
  box-shadow: var(--shadow-sm);
}

.opportunity-card:hover {
  border-color: var(--brand-border);
  box-shadow: var(--shadow);
}

.opportunity-card__main {
  flex: 1;
}

.opportunity-card__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text);
  margin-bottom: 7px;
}

.opportunity-card__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 9px;
  font-size: 13px;
  color: var(--text-muted);
}

.opportunity-card__dot {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--text-light);
  flex-shrink: 0;
}

.opportunity-card__salary {
  color: var(--brand);
  font-weight: 600;
}

.opportunity-card__tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.opportunity-card__tag {
  padding: 3px 8px;
  background: var(--bg-alt);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  font-size: 11px;
  color: var(--text-muted);
  font-weight: 500;
}

.opportunity-card__action {
  padding: 7px 16px;
  background: var(--brand);
  color: #fff;
  border: none;
  border-radius: var(--radius-sm);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.2s ease, transform 0.15s ease;
  flex-shrink: 0;
  margin-left: 16px;
}

.opportunity-card__action:hover {
  background: var(--brand-hover);
}

.opportunity-card__action:active {
  transform: scale(0.96);
}

/* ===== Closing ===== */
.closing {
  padding: 100px 24px;
  background: var(--bg-alt);
}

.closing__container {
  max-width: 420px;
  margin: 0 auto;
  text-align: center;
}

.closing__title {
  font-size: 22px;
  font-weight: 600;
  color: var(--text);
  letter-spacing: -0.02em;
  margin-bottom: 10px;
}

.closing__subtitle {
  font-size: 14px;
  color: var(--text-muted);
  line-height: 1.65;
  margin-bottom: 24px;
}

.closing__btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 11px 24px;
  background: var(--brand);
  color: #fff;
  border: none;
  border-radius: var(--radius);
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.2s ease, transform 0.15s ease, box-shadow 0.2s ease;
  box-shadow: 0 4px 14px rgba(15, 118, 110, 0.3);
}

.closing__btn:hover {
  background: var(--brand-hover);
  box-shadow: 0 6px 20px rgba(15, 118, 110, 0.4);
}

.closing__btn:active {
  transform: scale(0.97);
}

.closing__btnIcon,
.closing__btnArrow {
  width: 15px;
  height: 15px;
}

/* ===== 更新公告横幅（T86 P3） ===== */
.changelog-banner {
  /* 导航是 fixed 高 64px，横幅在文档流最顶会被它盖住 —— 先让出 64px */
  padding-top: 64px;
  background: var(--brand-bg);
  border-bottom: 1px solid var(--brand-border);
}

.changelog-banner__inner {
  max-width: 1100px;
  margin: 0 auto;
  padding: 8px 24px;
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
}

.changelog-banner__tag {
  flex-shrink: 0;
  padding: 2px 10px;
  background: var(--brand);
  color: #fff;
  border-radius: 20px;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}

.changelog-banner__text {
  flex: 1;
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.changelog-banner__link {
  flex-shrink: 0;
  border: none;
  background: none;
  color: var(--brand);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 4px;
  text-decoration: underline;
  text-underline-offset: 3px;
}

.changelog-banner__link:hover {
  color: var(--brand-hover);
}

.changelog-banner__close {
  flex-shrink: 0;
  width: 26px;
  height: 26px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: none;
  color: var(--text-light);
  cursor: pointer;
  border-radius: 6px;
  transition: all 0.15s ease;
}

.changelog-banner__close:hover {
  background: rgba(15, 118, 110, 0.1);
  color: var(--brand);
}

/* 抽屉清单 */
.changelog-drawer__ver {
  font-size: 12px;
  color: var(--text-light);
  margin-bottom: 16px;
}

.changelog-item {
  padding: 14px 0;
  border-top: 1px solid var(--border-light);
}

.changelog-item__head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.changelog-item__date {
  font-size: 12px;
  color: var(--text-light);
  font-variant-numeric: tabular-nums;
}

.changelog-item__type {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 8px;
  border-radius: 20px;
}

.changelog-item__type--feat {
  color: var(--brand);
  background: var(--brand-bg);
  border: 1px solid var(--brand-border);
}

.changelog-item__type--fix {
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fde68a;
}

.changelog-item__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--text);
  margin-bottom: 4px;
}

.changelog-item__detail {
  font-size: 13px;
  line-height: 1.65;
  color: var(--text-muted);
}

/* T193：公告抽屉的跳转/空态 与横幅"另有 N 条" */
.changelog-item__link {
  margin-top: 8px;
  border: none;
  background: none;
  padding: 0;
  color: var(--brand, #ea580c);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

.changelog-item__link:hover {
  text-decoration: underline;
}

.changelog-drawer__empty {
  color: var(--text-light);
  font-size: 13px;
  text-align: center;
  padding: 32px 0;
}

.changelog-banner__more {
  color: var(--text-light);
  font-size: 12px;
}

/* ===== Collect CTA（T86 P2：数据不够？自己采） ===== */
.collect-cta {
  padding: 80px 24px;
  background: var(--bg);
  border-top: 1px solid var(--border-light);
}

.collect-cta__container {
  max-width: 720px;
  margin: 0 auto;
}

.collect-cta__card {
  display: flex;
  align-items: center;
  gap: 24px;
  background: linear-gradient(135deg, var(--brand-bg), #ffffff);
  border: 1px solid var(--brand-border);
  border-radius: var(--radius-lg);
  padding: 32px;
  box-shadow: var(--shadow-sm);
}

.collect-cta__icon {
  flex-shrink: 0;
  width: 56px;
  height: 56px;
  border-radius: 14px;
  background: var(--brand);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
}

.collect-cta__iconSvg {
  width: 26px;
  height: 26px;
}

.collect-cta__body {
  flex: 1;
}

.collect-cta__title {
  font-size: 20px;
  font-weight: 700;
  color: var(--text);
  letter-spacing: -0.02em;
  margin-bottom: 8px;
}

.collect-cta__desc {
  font-size: 14px;
  line-height: 1.7;
  color: var(--text-muted);
  margin-bottom: 18px;
}

.collect-cta__actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}

.collect-cta__btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 10px 18px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  font-size: 14px;
  font-weight: 500;
  color: var(--text-muted);
  cursor: pointer;
  transition: all 0.2s ease;
}

.collect-cta__btn:hover {
  border-color: var(--brand);
  color: var(--brand);
}

.collect-cta__btn--primary {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}

.collect-cta__btn--primary:hover {
  background: var(--brand-hover);
  color: #fff;
}

.collect-cta__btnIcon {
  width: 15px;
  height: 15px;
}

/* 提交面板弹层（与 JobList 同款，本地 scoped 复用）
   T204 C10：类名从 .detail-overlay 改为 .submit-overlay —— 原来三个不同弹窗共用一个类名，
   排查样式时根本分不清说的是哪个弹窗。视觉声明一字未改。 */
.submit-overlay {
  position: fixed;
  inset: 0;
  z-index: 1000;
  background: rgba(0, 0, 0, 0.35);
  backdrop-filter: blur(4px);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.detail-panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 20px;
  width: 100%;
  max-width: 720px;
  max-height: calc(100vh - 80px);
  overflow-y: auto;
  position: relative;
  box-shadow: 0 24px 64px rgba(0, 0, 0, 0.14);
}

.detail-close {
  position: absolute;
  top: 16px;
  right: 16px;
  width: 36px;
  height: 36px;
  border-radius: 8px;
  border: 1px solid #e7e5e4;
  background: #ffffff;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: #78716c;
  transition: all 0.18s ease;
  z-index: 1;
}

.detail-close:hover {
  background: #fafaf9;
  border-color: #d6d3d1;
  color: #292524;
}

/* ── T97：弹窗里放表单时的安全区（与 JobList.vue 同款，两处注释保持一致）───
   - 面板不再自己滚（overflow: hidden），滚动下沉到 .detail-panel__scroll，
     这样绝对定位的关闭按钮不会因为内容变长被卷走；
   - 右侧额外留 56px（面板 padding 28 + X 的 36px + right:16 让位），
     标题和正文不会再跑到 X 底下；
   - word-break / overflow-wrap：长链接、长英文不会被横向裁掉；
   - 没把 padding 加在 JobSubmitPanel 根节点上 —— 那个组件还挂在 Profile 的 tab 里，
     那里没有关闭按钮，凭空多 56px 右留白会变成新 bug（详见 JobList.vue 注释）。
   ──────────────────────────────────────────────────────────────────────── */
.detail-panel--form {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.detail-panel--form .detail-close {
  z-index: 2;
  flex-shrink: 0;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
}

.detail-panel__scroll {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  padding: 28px 28px 32px;
  padding-right: 56px;
  word-break: break-word;
  overflow-wrap: anywhere;
}

/* 窄屏：内容再多也在面板内滚动，关闭按钮钉在右上不动 */
@media (max-width: 480px) {
  .submit-overlay {
    padding: 16px;
  }

  .detail-panel--form {
    max-height: calc(100vh - 32px);
  }

  .detail-panel__scroll {
    padding: 20px 18px 24px;
    padding-right: 52px;
  }
}

.detail-fade-enter-active .detail-panel,
.detail-fade-leave-active .detail-panel {
  transition: opacity 0.22s ease, transform 0.22s ease;
}

.detail-fade-enter-from .detail-panel,
.detail-fade-leave-to .detail-panel {
  opacity: 0;
  transform: translateY(12px) scale(0.98);
}

/* ===== Responsive ===== */
@media (max-width: 900px) {
  .hero__container {
    grid-template-columns: 1fr;
    gap: 40px;
  }
  .hero__visual {
    order: -1;
  }
  .hero__svg {
    max-width: 320px;
  }
  .features__body {
    grid-template-columns: 1fr;
    gap: 40px;
  }
  .features__visual {
    order: -1;
  }
  .features__svg {
    max-width: 300px;
  }
}

@media (max-width: 768px) {
  .hero {
    padding: 72px 20px 80px;
  }
  .hero__search {
    flex-direction: column;
  }
  .hero__searchBtn {
    width: 100%;
    padding: 13px;
  }
  .opportunity-card {
    flex-direction: column;
    align-items: flex-start;
    gap: 12px;
  }
  .opportunity-card__action {
    width: 100%;
    text-align: center;
    justify-content: center;
    margin-left: 0;
  }
}

@media (max-width: 640px) {
  .hero__nav {
    flex-direction: column;
    align-items: stretch;
  }
  .hero__navBtn {
    justify-content: center;
  }
  .opportunities__header {
    flex-direction: column;
    gap: 12px;
  }
  .collect-cta__card {
    flex-direction: column;
    align-items: flex-start;
    gap: 16px;
  }
}

</style>
