<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Search,
  Document,
  Connection,
  TrendCharts,
  ArrowRight
} from '@element-plus/icons-vue'
import { getToken } from '@/utils/auth'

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
              <line x1="200" y1="107" x2="200" y2="91" class="ai-spark" />
              <line x1="200" y1="163" x2="200" y2="179" class="ai-spark" />
              <!-- Label -->
              <text x="200" y="139" text-anchor="middle" dominant-baseline="middle" class="ai-text">AI</text>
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
              <text x="357" y="60.5" text-anchor="middle" dominant-baseline="middle" class="match-text">92%</text>
            </g>

            <g class="job-card job-card--2">
              <rect x="240" y="105" width="130" height="52" rx="6" class="card-bg" />
              <rect x="240" y="105" width="130" height="52" rx="6" class="job-border" />
              <rect x="256" y="119" width="50" height="7" rx="3.5" class="card-line" />
              <rect x="256" y="132" width="70" height="4" rx="2" class="card-line-short" />
              <rect x="256" y="142" width="40" height="4" rx="2" class="card-line-short" />
              <rect x="350" y="111" width="14" height="14" rx="3" class="job-match-badge job-match-badge--mid" />
              <text x="357" y="121.5" text-anchor="middle" dominant-baseline="middle" class="match-text">78%</text>
            </g>

            <g class="job-card job-card--3">
              <rect x="240" y="170" width="130" height="52" rx="6" class="card-bg" />
              <rect x="240" y="170" width="130" height="52" rx="6" class="job-border" />
              <rect x="256" y="184" width="55" height="7" rx="3.5" class="card-line" />
              <rect x="256" y="197" width="45" height="4" rx="2" class="card-line-short" />
              <rect x="256" y="207" width="60" height="4" rx="2" class="card-line-short" />
              <rect x="350" y="176" width="14" height="14" rx="3" class="job-match-badge job-match-badge--low" />
              <text x="357" y="186.5" text-anchor="middle" dominant-baseline="middle" class="match-text">64%</text>
            </g>

            <!-- Connection lines: AI to job cards -->
            <line x1="228" y1="56" x2="240" y2="66" class="conn-line" />
            <line x1="228" y1="135" x2="240" y2="131" class="conn-line" />
            <line x1="228" y1="157" x2="240" y2="196" class="conn-line" />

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
                <text x="100" y="299" text-anchor="middle" class="match-pct">92</text>
                <text x="100" y="310" text-anchor="middle" class="match-pct-sm">%</text>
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
  </div>
</template>

<style scoped>
/* ===== CSS Variable System ===== */
.home {
  --brand: #0f766e;
  --brand-hover: #0d9488;
  --brand-bg: #f0fdfa;
  --brand-border: #ccfbf1;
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
  stroke: var(--brand);
  stroke-width: 1.5;
  stroke-dasharray: 4 4;
  opacity: 0.5;
}

/* Flow animation dots */
.flow-dot {
  fill: var(--brand);
}
.flow-dot--1 {
  animation: flowPath1 3s ease-in-out infinite;
}
.flow-dot--2 {
  animation: flowPath2 3s ease-in-out infinite 0.5s;
}
.flow-dot--3 {
  animation: flowPath3 3s ease-in-out infinite 1s;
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
}

</style>
