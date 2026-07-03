<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { getJobList, getFilterOptions, getJobDetail } from '@/api/job'
import {
  Search,
  Location,
  Money,
  Briefcase,
  Clock,
  ArrowRight,
  Loading
} from '@element-plus/icons-vue'

const route = useRoute()

// 数据状态
const jobs = ref([])
const loading = ref(false)
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(10)

// 详情弹窗
const showDetail = ref(false)
const selectedJob = ref(null)
const detailLoading = ref(false)

// 筛选状态
const activeFilters = ref({
  city: '',
  experience: '',
  education: ''
})
const searchKeyword = ref('')
const filterInput = ref({ city: '', experience: '', education: '' })

// 筛选选项（从接口获取）
const filterOptions = ref({
  city: [],
  experience: [],
  education: []
})

// 获取筛选选项
async function fetchFilterOptions() {
  try {
    const res = await getFilterOptions()
    filterOptions.value = res.data || { city: [], experience: [], education: [] }
  } catch (e) {
    console.error('获取筛选选项失败', e)
  }
}

// 自定义筛选输入
function applyCustomFilter(key) {
  const val = filterInput.value[key]?.trim()
  if (val) {
    activeFilters.value[key] = val
    filterInput.value[key] = ''
    currentPage.value = 1
    fetchJobs()
  }
}

// 获取职位列表
async function fetchJobs() {
  loading.value = true
  try {
    const res = await getJobList({
      page: currentPage.value,
      size: pageSize.value,
      keyword: searchKeyword.value || undefined,
      city: activeFilters.value.city || undefined,
      experience: activeFilters.value.experience || undefined,
      education: activeFilters.value.education || undefined
    })
    jobs.value = res.data.records || []
    total.value = res.data.total || 0
  } catch (e) {
    console.error('获取职位列表失败', e)
    jobs.value = []
  } finally {
    loading.value = false
  }
}

// 激活的筛选器数量
const activeFilterCount = computed(() => {
  return Object.values(activeFilters.value).filter(Boolean).length
})

function setFilter(key, value) {
  activeFilters.value[key] = activeFilters.value[key] === value ? '' : value
  currentPage.value = 1
  fetchJobs()
}

function clearAll() {
  activeFilters.value = { city: '', experience: '', education: '' }
  searchKeyword.value = ''
  currentPage.value = 1
  fetchJobs()
}

function handleSearch() {
  currentPage.value = 1
  fetchJobs()
}

function handlePageChange(page) {
  currentPage.value = page
  fetchJobs()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

async function openDetail(id) {
  showDetail.value = true
  detailLoading.value = true
  selectedJob.value = null
  document.body.style.overflow = 'hidden'
  try {
    const res = await getJobDetail(id)
    selectedJob.value = res.data
  } catch (e) {
    console.error('获取职位详情失败', e)
    showDetail.value = false
  } finally {
    detailLoading.value = false
  }
}

function closeDetail() {
  showDetail.value = false
  selectedJob.value = null
  document.body.style.overflow = ''
}

// 计算距离发布天数
function daysAgo(dateStr) {
  if (!dateStr) return ''
  const pub = new Date(dateStr)
  const now = new Date()
  const diff = Math.floor((now - pub) / (1000 * 60 * 60 * 24))
  if (diff <= 0) return '今天发布'
  if (diff === 1) return '1天前发布'
  return `${diff}天前发布`
}

// 公司名取前两字做logo
function companyLogo(name) {
  if (!name) return '??'
  return name.slice(0, 2)
}

// 公司配色 - 基于公司名
function companyColor(name) {
  if (!name) return '#6366f1'
  const colors = ['#f97316', '#6366f1', '#07c160', '#1677ff', '#e1251b', '#00b8ff', '#ff2442', '#fe2c55']
  let hash = 0
  for (let i = 0; i < name.length; i++) hash = name.charCodeAt(i) + ((hash << 5) - hash)
  return colors[Math.abs(hash) % colors.length]
}

onMounted(() => {
  if (route.query.q) searchKeyword.value = route.query.q
  fetchFilterOptions()
  fetchJobs()
})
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
              @keyup.enter="handleSearch"
              @clear="handleSearch"
            >
              <template #prefix>
                <el-icon><Search /></el-icon>
              </template>
              <template #append>
                <el-button type="primary" @click="handleSearch">搜索</el-button>
              </template>
            </el-input>
          </div>

          <!-- Filter Tags -->
          <div class="filter-tags">
            <span class="filter-label">筛选：</span>

            <div class="filter-group">
              <span class="filter-group__title">城市</span>
              <button
                v-for="loc in filterOptions.city"
                :key="loc"
                class="filter-tag"
                :class="{ 'filter-tag--active': activeFilters.city === loc }"
                @click="setFilter('city', loc)"
              >{{ loc }}</button>
              <input
                v-model="filterInput.city"
                class="filter-input"
                placeholder="自定义..."
                @keyup.enter="applyCustomFilter('city')"
              />
            </div>

            <div class="filter-group">
              <span class="filter-group__title">经验</span>
              <button
                v-for="exp in filterOptions.experience"
                :key="exp"
                class="filter-tag"
                :class="{ 'filter-tag--active': activeFilters.experience === exp }"
                @click="setFilter('experience', exp)"
              >{{ exp }}</button>
              <input
                v-model="filterInput.experience"
                class="filter-input"
                placeholder="自定义..."
                @keyup.enter="applyCustomFilter('experience')"
              />
            </div>

            <div class="filter-group">
              <span class="filter-group__title">学历</span>
              <button
                v-for="edu in filterOptions.education"
                :key="edu"
                class="filter-tag"
                :class="{ 'filter-tag--active': activeFilters.education === edu }"
                @click="setFilter('education', edu)"
              >{{ edu }}</button>
              <input
                v-model="filterInput.education"
                class="filter-input"
                placeholder="自定义..."
                @keyup.enter="applyCustomFilter('education')"
              />
            </div>

            <button
              v-if="activeFilterCount > 0"
              class="clear-btn"
              @click="clearAll"
            >清除筛选</button>
          </div>
        </div>

        <div v-if="activeFilterCount > 0" class="result-meta">
          <span class="filter-badge">{{ activeFilterCount }} 个筛选</span>
        </div>
      </div>
    </section>

    <!-- Job List -->
    <section class="job-list-section">
      <div class="container">
        <!-- Loading -->
        <div v-if="loading" class="loading-state">
          <el-icon class="loading-icon" :size="32"><Loading /></el-icon>
          <p>加载中...</p>
        </div>

        <!-- Job Grid -->
        <div v-else class="job-grid">
          <article
            v-for="job in jobs"
            :key="job.id"
            class="job-card"
            @click="openDetail(job.id)"
          >
            <!-- Card Header -->
            <div class="job-card__header">
              <div
                class="job-card__logo"
                :style="{ background: companyColor(job.companyName) }"
              >{{ companyLogo(job.companyName) }}</div>
              <div class="job-card__meta">
                <div class="job-card__posted">
                  <el-icon><Clock /></el-icon>
                  {{ daysAgo(job.publishedAt) }}
                </div>
              </div>
            </div>

            <!-- Card Body -->
            <div class="job-card__body">
              <h3 class="job-card__title">{{ job.title }}</h3>
              <div class="job-card__company">{{ job.companyName }}</div>
              <div class="job-card__salary">
                <el-icon><Money /></el-icon>
                {{ job.salaryRange }}
              </div>
            </div>

            <!-- Card Tags -->
            <div class="job-card__tags">
              <span class="job-tag job-tag--location">
                <el-icon><Location /></el-icon>{{ job.city }}
              </span>
              <span v-if="job.experienceRequired" class="job-tag job-tag--type">
                <el-icon><Briefcase /></el-icon>{{ job.experienceRequired }}
              </span>
              <span v-if="job.educationRequired" class="job-tag job-tag--industry">{{ job.educationRequired }}</span>
            </div>

            <!-- Card Footer -->
            <div class="job-card__footer">
              <div class="job-card__skillTags">
                <span
                  v-for="tag in (job.skills || []).slice(0, 4)"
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

        <!-- Pagination -->
        <div v-if="total > pageSize" class="pagination-wrap">
          <el-pagination
            v-model:current-page="currentPage"
            :page-size="pageSize"
            :total="total"
            layout="prev, pager, next"
            background
            @current-change="handlePageChange"
          />
        </div>

        <!-- Empty State -->
        <div v-if="!loading && jobs.length === 0" class="empty-state">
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

    <!-- Job Detail Modal -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="showDetail" class="detail-overlay" @click.self="closeDetail">
          <div class="detail-panel">
            <button class="detail-close" @click="closeDetail">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>

            <div v-if="detailLoading" class="detail-loading">
              <el-icon class="loading-icon" :size="28"><Loading /></el-icon>
              <p>加载中...</p>
            </div>

            <template v-if="selectedJob && !detailLoading">
              <div class="detail-header">
                <div
                  class="detail-company-logo"
                  :style="{ background: companyColor(selectedJob.companyName) }"
                >{{ companyLogo(selectedJob.companyName) }}</div>
                <div class="detail-header-info">
                  <h2 class="detail-title">{{ selectedJob.title }}</h2>
                  <div class="detail-company-name">{{ selectedJob.companyName }}</div>
                </div>
              </div>

              <div class="detail-body">
                <section class="detail-section">
                  <div class="detail-info-row">
                    <span class="detail-salary">
                      <el-icon><Money /></el-icon> {{ selectedJob.salaryRange }}
                    </span>
                    <span class="detail-info-item">
                      <el-icon><Location /></el-icon> {{ selectedJob.city }}
                    </span>
                    <span v-if="selectedJob.experienceRequired" class="detail-info-item">
                      <el-icon><Briefcase /></el-icon> {{ selectedJob.experienceRequired }}
                    </span>
                  </div>
                  <div v-if="selectedJob.educationRequired" class="detail-info-row">
                    <span class="detail-info-item detail-edu">{{ selectedJob.educationRequired }}</span>
                  </div>
                </section>

                <section v-if="selectedJob.skills && selectedJob.skills.length" class="detail-section">
                  <h4 class="detail-section__title">技能要求</h4>
                  <div class="detail-skills">
                    <span v-for="skill in selectedJob.skills" :key="skill" class="detail-skill-chip">{{ skill }}</span>
                  </div>
                </section>

                <section v-if="selectedJob.description" class="detail-section">
                  <h4 class="detail-section__title">职位描述</h4>
                  <div class="detail-desc" v-html="selectedJob.description.replace(/\n/g, '<br>')"></div>
                </section>

                <section v-if="selectedJob.welfare" class="detail-section">
                  <h4 class="detail-section__title">福利待遇</h4>
                  <p class="detail-welfare">{{ selectedJob.welfare }}</p>
                </section>
              </div>
            </template>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped lang="scss">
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
  max-width: 480px;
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

.filter-input {
  width: 80px;
  padding: 4px 8px;
  border-radius: 9999px;
  border: 1px dashed #d6d3d1;
  background: transparent;
  font-size: 12px;
  color: #57534e;
  outline: none;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1.4;
}

.filter-input::placeholder {
  color: #d6d3d1;
}

.filter-input:focus {
  border-style: solid;
  border-color: #f97316;
  width: 100px;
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

/* Loading */
.loading-state {
  text-align: center;
  padding: 80px 0;
  color: #a8a29e;
}

.loading-icon {
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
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

.job-card__posted {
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

/* Pagination */
.pagination-wrap {
  display: flex;
  justify-content: center;
  padding: 32px 0 16px;
}

:deep(.el-pagination.is-background .el-pager li:not(.is-disabled).is-active) {
  background-color: #f97316;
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

/* ========== Detail Modal ========== */
.detail-overlay {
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

.detail-loading {
  text-align: center;
  padding: 80px 0;
  color: #a8a29e;
}

.detail-loading .loading-icon {
  animation: spin 0.8s linear infinite;
}

.detail-header {
  padding: 28px 28px 0;
  display: flex;
  align-items: center;
  gap: 16px;
}

.detail-company-logo {
  width: 52px;
  height: 52px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
  font-weight: 700;
  font-size: 16px;
  flex-shrink: 0;
}

.detail-header-info {
  flex: 1;
  min-width: 0;
}

.detail-title {
  font-size: 1.375rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0;
  line-height: 1.3;
}

.detail-company-name {
  font-size: 14px;
  color: #78716c;
  font-weight: 500;
  margin-top: 4px;
}

.detail-body {
  padding: 20px 28px 32px;
}

.detail-section {
  margin-bottom: 24px;
}

.detail-section:last-child {
  margin-bottom: 0;
}

.detail-section__title {
  font-size: 13px;
  font-weight: 600;
  color: #78716c;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  margin: 0 0 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid #f5f5f4;
}

.detail-info-row {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.detail-info-row:last-child {
  margin-bottom: 0;
}

.detail-salary {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 18px;
  font-weight: 700;
  color: #f97316;
}

.detail-info-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 13px;
  background: #fafaf9;
  color: #57534e;
  font-weight: 500;
}

.detail-edu {
  background: #faf5ff;
  color: #9333ea;
}

.detail-skills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.detail-skill-chip {
  padding: 5px 14px;
  border-radius: 6px;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  font-size: 13px;
  color: #c2410c;
  font-weight: 500;
}

.detail-desc {
  font-size: 14px;
  color: #44403c;
  line-height: 1.7;
}

.detail-welfare {
  font-size: 14px;
  color: #44403c;
  line-height: 1.6;
  margin: 0;
}

/* Transition */
.detail-fade-enter-active,
.detail-fade-leave-active {
  transition: opacity 0.25s ease;
}

.detail-fade-enter-active .detail-panel,
.detail-fade-leave-active .detail-panel {
  transition: transform 0.25s cubic-bezier(0.4, 0, 0.2, 1), opacity 0.25s ease;
}

.detail-fade-enter-from {
  opacity: 0;
}

.detail-fade-enter-from .detail-panel {
  transform: scale(0.95) translateY(8px);
  opacity: 0;
}

.detail-fade-leave-to {
  opacity: 0;
}

.detail-fade-leave-to .detail-panel {
  transform: scale(0.95) translateY(8px);
  opacity: 0;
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

  .detail-overlay {
    padding: 16px;
  }

  .detail-panel {
    max-height: calc(100vh - 32px);
    border-radius: 16px;
  }

  .detail-header {
    padding: 24px 20px 0;
  }

  .detail-body {
    padding: 16px 20px 24px;
  }
}
</style>
