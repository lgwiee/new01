<script setup>
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import gsap from 'gsap'
import { ScrollTrigger } from 'gsap/ScrollTrigger'
import { mockJobs, filterOptions } from '@/mock/jobs'
import {
  Location,
  Money,
  Briefcase,
  OfficeBuilding,
  Clock,
  User,
  ArrowRight
} from '@element-plus/icons-vue'

gsap.registerPlugin(ScrollTrigger)

const route = useRoute()
const router = useRouter()

// 筛选状态
const activeFilters = ref({
  location: '',
  salary: '',
  type: '',
  industry: ''
})
const searchKeyword = ref('')

// 筛选后的职位
const filteredJobs = computed(() => {
  return mockJobs.filter(job => {
    if (activeFilters.value.location && job.location !== activeFilters.value.location) return false
    if (activeFilters.value.type && job.type !== activeFilters.value.type) return false
    if (activeFilters.value.industry && job.industry !== activeFilters.value.industry) return false
    if (searchKeyword.value) {
      const kw = searchKeyword.value.toLowerCase()
      const match = job.title.toLowerCase().includes(kw) ||
        job.company.toLowerCase().includes(kw) ||
        job.tags.some(t => t.toLowerCase().includes(kw))
      if (!match) return false
    }
    return true
  })
})

// 激活的筛选器数量
const activeFilterCount = computed(() => {
  return Object.values(activeFilters.value).filter(Boolean).length
})

function setFilter(key, value) {
  activeFilters.value[key] = activeFilters.value[key] === value ? '' : value
}

function clearAll() {
  activeFilters.value = { location: '', salary: '', type: '', industry: '' }
  searchKeyword.value = ''
}

function goDetail(id) {
  router.push(`/seeker/jobs/${id}`)
}

// GSAP 动效
let ctx = null
const listRef = ref(null)

function initAnimation() {
  if (!listRef.value) return
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (prefersReduced) return

  ctx = gsap.context(() => {
    const cards = listRef.value.querySelectorAll('.job-card')
    gsap.fromTo(
      cards,
      { opacity: 0, y: 28 },
      {
        opacity: 1,
        y: 0,
        duration: 0.55,
        ease: 'power3.out',
        stagger: 0.07,
        scrollTrigger: {
          trigger: listRef.value,
          start: 'top 90%',
          once: true
        }
      }
    )
  }, listRef.value)
}

onMounted(() => {
  if (route.query.q) searchKeyword.value = route.query.q
  initAnimation()
})

onUnmounted(() => {
  ctx?.revert()
})

watch(filteredJobs, () => {
  if (ctx) {
    ctx.revert()
    ctx = null
  }
  setTimeout(initAnimation, 50)
})

// 公司配色
const companyColors = {
  '字节跳动': '#fe2c55',
  '美团': '#07c160',
  '蚂蚁集团': '#1677ff',
  '小红书': '#ff2442',
  '阿里云': '#00b8ff',
  '拼多多': '#e1251b',
  '腾讯': '#07c160'
}
</script>

<template>
  <div class="job-list-page">
    <!-- Page Header -->
    <section class="page-header">
      <div class="container">
        <div class="page-header__content">
          <h1 class="page-title">探索职位</h1>
          <p class="page-subtitle">找到最适合自己的机会</p>
        </div>
      </div>
    </section>

    <!-- Search & Filter -->
    <section class="filter-section">
      <div class="container">
        <div class="filter-bar">
          <!-- Search -->
          <div class="search-wrap">
            <el-input
              v-model="searchKeyword"
              placeholder="搜索职位、公司或技能..."
              size="large"
              class="search-input"
              clearable
            >
              <template #prefix>
                <el-icon><Location /></el-icon>
              </template>
            </el-input>
          </div>

          <!-- Filter Tags -->
          <div class="filter-tags">
            <span class="filter-label">筛选：</span>

            <div class="filter-group">
              <span class="filter-group__title">地点</span>
              <button
                v-for="loc in filterOptions.location"
                :key="loc"
                class="filter-tag"
                :class="{ 'filter-tag--active': activeFilters.location === loc }"
                @click="setFilter('location', loc)"
              >{{ loc }}</button>
            </div>

            <div class="filter-group">
              <span class="filter-group__title">类型</span>
              <button
                v-for="t in filterOptions.type"
                :key="t"
                class="filter-tag"
                :class="{ 'filter-tag--active': activeFilters.type === t }"
                @click="setFilter('type', t)"
              >{{ t }}</button>
            </div>

            <div class="filter-group">
              <span class="filter-group__title">行业</span>
              <button
                v-for="ind in filterOptions.industry"
                :key="ind"
                class="filter-tag"
                :class="{ 'filter-tag--active': activeFilters.industry === ind }"
                @click="setFilter('industry', ind)"
              >{{ ind }}</button>
            </div>

            <button
              v-if="activeFilterCount > 0"
              class="clear-btn"
              @click="clearAll"
            >清除筛选</button>
          </div>
        </div>

        <!-- Result Count -->
        <div class="result-meta">
          <span class="result-count">共 <strong>{{ filteredJobs.length }}</strong> 个职位</span>
          <span v-if="activeFilterCount > 0" class="filter-badge">{{ activeFilterCount }} 个筛选</span>
        </div>
      </div>
    </section>

    <!-- Job List -->
    <section class="job-list-section">
      <div class="container">
        <div ref="listRef" class="job-grid">
          <article
            v-for="job in filteredJobs"
            :key="job.id"
            class="job-card"
            @click="goDetail(job.id)"
          >
            <!-- Card Header -->
            <div class="job-card__header">
              <div
                class="job-card__logo"
                :style="{ background: companyColors[job.company] || '#6366f1' }"
              >{{ job.logo }}</div>
              <div class="job-card__meta">
                <div class="job-card__posted">
                  <el-icon><Clock /></el-icon>
                  {{ job.postedDays }}天前发布
                </div>
                <div class="job-card__applicants">
                  <el-icon><User /></el-icon>
                  {{ job.applicants }} 人投递
                </div>
              </div>
            </div>

            <!-- Card Body -->
            <div class="job-card__body">
              <h3 class="job-card__title">{{ job.title }}</h3>
              <div class="job-card__company">{{ job.company }}</div>
              <div class="job-card__salary">
                <el-icon><Money /></el-icon>
                {{ job.salary }}
              </div>
            </div>

            <!-- Card Tags -->
            <div class="job-card__tags">
              <span class="job-tag job-tag--location">
                <el-icon><Location /></el-icon>{{ job.location }}
              </span>
              <span class="job-tag job-tag--type">
                <el-icon><Briefcase /></el-icon>{{ job.type }}
              </span>
              <span class="job-tag job-tag--industry">{{ job.industry }}</span>
            </div>

            <!-- Card Footer -->
            <div class="job-card__footer">
              <div class="job-card__skillTags">
                <span
                  v-for="tag in job.tags.slice(0, 3)"
                  :key="tag"
                  class="skill-tag"
                >{{ tag }}</span>
              </div>
              <span class="job-card__arrow">
                <ArrowRight />
              </span>
            </div>
          </article>
        </div>

        <!-- Empty State -->
        <div v-if="filteredJobs.length === 0" class="empty-state">
          <div class="empty-state__icon">
            <svg width="64" height="64" viewBox="0 0 64 64" fill="none">
              <circle cx="32" cy="32" r="30" stroke="#e7e5e4" stroke-width="2"/>
              <path d="M24 28h16M24 36h10" stroke="#d6d3d1" stroke-width="2" stroke-linecap="round"/>
            </svg>
          </div>
          <h3 class="empty-state__title">没有找到匹配的职位</h3>
          <p class="empty-state__desc">试试调整筛选条件或搜索关键词</p>
          <button class="empty-state__btn" @click="clearAll">清除筛选</button>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
@import '@/assets/styles/variables.scss';

.job-list-page {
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
  max-width: 480px;
}

.page-title {
  font-size: 2.25rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  line-height: 1.1;
  margin: 0 0 12px;
}

.page-subtitle {
  font-size: 1.0625rem;
  color: #78716c;
  margin: 0;
  line-height: 1.5;
}

/* Filter */
.filter-section {
  background: #fafaf9;
  padding-bottom: 8px;
  position: sticky;
  top: 64px;
  z-index: 100;
}

.filter-bar {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
  box-shadow: 0 1px 3px rgba(0,0,0,0.04);
}

.search-wrap {
  max-width: 400px;
}

.search-input {
  --el-input-bg-color: #fafaf9;
  --el-input-border-color: #e7e5e4;
  --el-input-hover-border-color: #d6d3d1;
  --el-input-focus-border-color: #f97316;
}

:deep(.search-input .el-input__wrapper) {
  border-radius: 10px;
  box-shadow: none !important;
  border: 1px solid #e7e5e4;
  transition: all 0.2s;
}

:deep(.search-input .el-input__wrapper:hover) {
  border-color: #d6d3d1;
}

:deep(.search-input .el-input__wrapper.is-focus) {
  border-color: #f97316;
}

.filter-tags {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-label {
  font-size: 13px;
  color: #a8a29e;
  font-weight: 500;
  white-space: nowrap;
}

.filter-group {
  display: flex;
  align-items: center;
  gap: 6px;
}

.filter-group__title {
  font-size: 12px;
  color: #a8a29e;
  white-space: nowrap;
  padding-right: 2px;
}

.filter-tag {
  padding: 5px 12px;
  border-radius: 9999px;
  border: 1px solid #e7e5e4;
  background: transparent;
  font-size: 13px;
  color: #57534e;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1;
}

.filter-tag:hover {
  border-color: #f97316;
  color: #f97316;
  background: #fff7ed;
}

.filter-tag--active {
  border-color: #f97316;
  color: #ffffff;
  background: #f97316;
}

.filter-tag--active:hover {
  background: #ea580c;
  border-color: #ea580c;
  color: #ffffff;
}

.clear-btn {
  padding: 5px 14px;
  border-radius: 9999px;
  border: 1px solid #e7e5e4;
  background: transparent;
  font-size: 13px;
  color: #78716c;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1;
}

.clear-btn:hover {
  color: #ef4444;
  border-color: #fca5a5;
  background: #fef2f2;
}

.result-meta {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 0;
}

.result-count {
  font-size: 14px;
  color: #78716c;
}

.result-count strong {
  color: #18181b;
  font-weight: 600;
}

.filter-badge {
  padding: 2px 10px;
  border-radius: 9999px;
  background: #fff7ed;
  color: #f97316;
  font-size: 12px;
  font-weight: 500;
}

/* Job List Section */
.job-list-section {
  padding: 16px 0 80px;
  background: #fafaf9;
}

.job-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px;
}

/* Job Card */
.job-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 24px;
  cursor: pointer;
  transition: all 0.25s cubic-bezier(0.16, 1, 0.3, 1);
  display: flex;
  flex-direction: column;
  gap: 16px;
  position: relative;
  overflow: hidden;
}

.job-card::before {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: 16px;
  opacity: 0;
  transition: opacity 0.25s ease;
  background: linear-gradient(135deg, rgba(249,115,22,0.04) 0%, rgba(249,115,22,0.01) 100%);
}

.job-card:hover {
  border-color: #fdba74;
  transform: translateY(-3px);
  box-shadow: 0 12px 32px rgba(249,115,22,0.10), 0 4px 12px rgba(0,0,0,0.06);
}

.job-card:hover::before {
  opacity: 1;
}

.job-card:active {
  transform: translateY(-1px) scale(0.99);
  box-shadow: 0 4px 16px rgba(249,115,22,0.08);
}

.job-card__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}

.job-card__logo {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
  font-weight: 700;
  font-size: 14px;
  letter-spacing: 0.02em;
  flex-shrink: 0;
}

.job-card__meta {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
}

.job-card__posted,
.job-card__applicants {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: #a8a29e;
}

.job-card__body {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.job-card__title {
  font-size: 1.0625rem;
  font-weight: 600;
  color: #18181b;
  letter-spacing: -0.01em;
  margin: 0;
  line-height: 1.3;
}

.job-card__company {
  font-size: 14px;
  color: #78716c;
  font-weight: 500;
}

.job-card__salary {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 15px;
  font-weight: 700;
  color: #f97316;
  margin-top: 4px;
  letter-spacing: -0.01em;
}

.job-card__tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.job-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 500;
  line-height: 1;
}

.job-tag--location {
  background: #f0fdf4;
  color: #16a34a;
}

.job-tag--type {
  background: #eff6ff;
  color: #2563eb;
}

.job-tag--industry {
  background: #faf5ff;
  color: #9333ea;
}

.job-card__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 12px;
  border-top: 1px solid #f5f5f4;
}

.job-card__skillTags {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.skill-tag {
  padding: 3px 8px;
  border-radius: 4px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  font-size: 11px;
  color: #78716c;
  font-weight: 500;
}

.job-card__arrow {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #a8a29e;
  font-size: 14px;
  transition: all 0.2s ease;
  flex-shrink: 0;
}

.job-card:hover .job-card__arrow {
  background: #f97316;
  border-color: #f97316;
  color: #ffffff;
  transform: translateX(2px);
}

/* Empty State */
.empty-state {
  text-align: center;
  padding: 80px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.empty-state__icon {
  margin-bottom: 8px;
  opacity: 0.5;
}

.empty-state__title {
  font-size: 1.125rem;
  font-weight: 600;
  color: #18181b;
  margin: 0;
}

.empty-state__desc {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.empty-state__btn {
  margin-top: 8px;
  padding: 10px 24px;
  background: #f97316;
  color: white;
  border: none;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
}

.empty-state__btn:hover {
  background: #ea580c;
}

/* Responsive */
@media (max-width: 768px) {
  .page-header {
    padding: 80px 0 24px;
  }

  .page-title {
    font-size: 1.75rem;
  }

  .filter-section {
    top: 64px;
  }

  .filter-bar {
    padding: 16px;
    border-radius: 12px;
  }

  .filter-group {
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
  }

  .filter-group::-webkit-scrollbar {
    display: none;
  }

  .job-grid {
    grid-template-columns: 1fr;
  }
}
</style>
