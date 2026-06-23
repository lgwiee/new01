<script setup>
import { ref, computed, onMounted, onUnmounted, nextTick } from 'vue'
import gsap from 'gsap'
import { ScrollTrigger } from 'gsap/ScrollTrigger'
import { mockMatches, mockMatchStats } from '@/mock/matches'
import { Location, Money, TrendCharts, RefreshRight } from '@element-plus/icons-vue'

gsap.registerPlugin(ScrollTrigger)

const listRef = ref(null)
const statsRef = ref(null)
const ctx = ref(null)

const sortedMatches = computed(() =>
  [...mockMatches].sort((a, b) => b.matchScore - a.matchScore)
)

const stats = ref({
  totalMatches: 0,
  avgScore: 0,
  updatedAt: ''
})

// SVG ring 颜色
function getScoreColor(score) {
  if (score >= 85) return '#f97316'
  if (score >= 70) return '#f59e0b'
  if (score >= 50) return '#64748b'
  return '#94a3b8'
}

function getScoreLabel(score) {
  if (score >= 85) return '高度匹配'
  if (score >= 70) return '匹配'
  if (score >= 50) return '一般'
  return '较低'
}

function getScoreBg(score) {
  if (score >= 85) return '#fff7ed'
  if (score >= 70) return '#fffbeb'
  if (score >= 50) return '#f8fafc'
  return '#f8fafc'
}

// SVG dash offset
function dashOffset(radius, percent) {
  const circumference = 2 * Math.PI * radius
  return circumference - (percent / 100) * circumference
}

// 数字动画
function animateStats() {
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (prefersReduced) {
    stats.value = { ...mockMatchStats }
    return
  }
  const obj = { total: 0, avg: 0 }
  gsap.to(obj, {
    total: mockMatchStats.totalMatches,
    avg: mockMatchStats.avgScore,
    duration: 1.8,
    ease: 'power2.out',
    onUpdate() {
      stats.value.totalMatches = Math.round(obj.total)
      stats.value.avgScore = Math.round(obj.avg)
    },
    onComplete() {
      stats.value = { ...mockMatchStats }
    }
  })
}

// 圆环动画
const ringRefs = ref([])
const ringProgresses = ref(mockMatches.map(() => 0))
const ringAnimated = ref(false)

function animateRings() {
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches

  if (prefersReduced) {
    ringProgresses.value = mockMatches.map(m => m.matchScore)
    ringAnimated.value = true
    return
  }

  if (ringAnimated.value) return
  ringAnimated.value = true

  mockMatches.forEach((match, i) => {
    const start = { val: 0 }
    gsap.to(start, {
      val: match.matchScore,
      duration: 1.4,
      delay: i * 0.1,
      ease: 'power2.out',
      onUpdate() {
        ringProgresses.value[i] = Math.round(start.val)
      }
    })
  })
}

function initAnimation() {
  if (!listRef.value) return
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches

  ctx.value = gsap.context(() => {
    // 卡片 stagger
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
          once: true,
          onEnter: animateRings
        }
      }
    )
  }, listRef.value)
}

onMounted(() => {
  animateStats()
  nextTick(initAnimation)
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

    <!-- Stats Bar -->
    <section class="stats-section">
      <div class="container">
        <div ref="statsRef" class="stats-bar">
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
            <div class="stat-updated">
              <el-icon><RefreshRight /></el-icon>
              {{ mockMatchStats.updatedAt }}
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- Match Cards -->
    <section class="match-section">
      <div class="container">
        <div ref="listRef" class="match-list">
          <article
            v-for="(match, index) in sortedMatches"
            :key="match.id"
            class="match-card"
          >
            <!-- Ring -->
            <div class="match-ring-wrap">
              <svg class="match-ring" viewBox="0 0 100 100" width="100" height="100">
                <!-- Track -->
                <circle
                  cx="50" cy="50" r="40"
                  fill="none"
                  stroke="#f5f5f4"
                  stroke-width="8"
                />
                <!-- Progress -->
                <circle
                  cx="50" cy="50" r="40"
                  fill="none"
                  :stroke="getScoreColor(match.matchScore)"
                  stroke-width="8"
                  stroke-linecap="round"
                  :stroke-dasharray="2 * Math.PI * 40"
                  :stroke-dashoffset="dashOffset(40, ringProgresses[index])"
                  transform="rotate(-90 50 50)"
                  style="transition: stroke-dashoffset 0.05s linear;"
                />
              </svg>
              <div class="match-ring__inner">
                <div class="match-ring__scoreRow">
                  <span
                    class="match-ring__score"
                    :style="{ color: getScoreColor(match.matchScore) }"
                  >{{ ringProgresses[index] }}</span>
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
                    background: getScoreBg(match.matchScore),
                    color: getScoreColor(match.matchScore)
                  }"
                >{{ getScoreLabel(match.matchScore) }}</div>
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
            </div>

            <!-- Reasons -->
            <div class="match-reasons">
              <div class="reasons-title">匹配原因</div>
              <ul class="reasons-list">
                <li
                  v-for="reason in match.reasons"
                  :key="reason"
                  class="reason-item"
                >
                  <span class="reason-dot" :style="{ background: getScoreColor(match.matchScore) }" />
                  {{ reason }}
                </li>
              </ul>
            </div>

            <!-- Action -->
            <div class="match-action">
              <button class="action-btn">查看详情</button>
            </div>
          </article>
        </div>
      </div>
    </section>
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

.stat-updated {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #a8a29e;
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
  cursor: pointer;
}

.match-card:hover {
  border-color: #fdba74;
  box-shadow: 0 8px 28px rgba(249,115,22,0.08), 0 2px 8px rgba(0,0,0,0.05);
  transform: translateY(-2px);
}

.match-card:active {
  transform: translateY(0) scale(0.995);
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

.match-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
}

.match-title {
  font-size: 1.0625rem;
  font-weight: 600;
  color: #18181b;
  letter-spacing: -0.01em;
  margin: 0;
  line-height: 1.3;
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
  gap: 6px;
}

.reason-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  color: #57534e;
  line-height: 1.4;
}

.reason-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex-shrink: 0;
  margin-top: 5px;
}

/* Action */
.match-action {
  flex-shrink: 0;
}

.action-btn {
  padding: 10px 24px;
  background: #18181b;
  color: #ffffff;
  border: none;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
  white-space: nowrap;
}

.action-btn:hover {
  background: #27272a;
}

.action-btn:active {
  transform: scale(0.97);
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
</style>
