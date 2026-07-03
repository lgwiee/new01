<script setup>
import { ref, onMounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Location, Money, ArrowLeft } from '@element-plus/icons-vue'
import { getRecommendDetail } from '@/api/match'

const route = useRoute()
const router = useRouter()

const resumeId = Number(route.params.resumeId)
const jobId = Number(route.params.jobId)

const loading = ref(true)
const errorMsg = ref('')
const detail = ref(null)

const dimensionLabels = {
  skillScore: '技能匹配',
  salaryScore: '薪资匹配',
  cityScore: '城市匹配',
  experienceScore: '经验匹配',
  educationScore: '学历匹配',
  titleScore: '标题匹配'
}

const dimensionMax = {
  skillScore: 50,
  salaryScore: 15,
  cityScore: 10,
  experienceScore: 10,
  educationScore: 10,
  titleScore: 5
}

const dimensionTips = {
  skillScore: '你的技能与岗位要求的匹配程度，包含精确匹配和同类技能模糊匹配',
  salaryScore: '你的期望薪资与岗位薪资范围的重合度',
  cityScore: '期望城市与岗位所在地的一致程度',
  experienceScore: '累计工作年限与岗位经验要求的匹配程度',
  educationScore: '最高学历是否满足岗位要求',
  titleScore: '岗位标题中的技术词在你的技能中出现的次数'
}

const dimensions = computed(() => {
  if (!detail.value?.scoreDetail) return []
  const dims = JSON.parse(detail.value.scoreDetail).dimensions || {}
  return Object.entries(dimensionLabels)
    .filter(([key]) => dims[key] !== undefined)
    .map(([key, label]) => ({
      key,
      label,
      score: Math.round(dims[key] * 10) / 10,
      max: dimensionMax[key] || 10,
      percent: Math.round((dims[key] / (dimensionMax[key] || 1)) * 100),
      tip: dimensionTips[key] || ''
    }))
    .sort((a, b) => b.score - a.score)
})

function getScoreColor(score) {
  if (score >= 85) return '#f97316'
  if (score >= 70) return '#f59e0b'
  if (score >= 50) return '#64748b'
  return '#94a3b8'
}

function getScoreLabel(score) {
  if (score >= 85) return '高度匹配'
  if (score >= 70) return '较匹配'
  if (score >= 50) return '一般匹配'
  return '匹配度较低'
}

function getScoreBg(score) {
  if (score >= 85) return '#fff7ed'
  if (score >= 70) return '#fffbeb'
  if (score >= 50) return '#f8fafc'
  return '#f8fafc'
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
  } catch (e) {
    console.error('加载匹配详情失败:', e)
    errorMsg.value = '加载失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

function goBack() {
  router.back()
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
              :stroke="getScoreColor(detail.matchScore)"
              stroke-width="10"
              stroke-linecap="round"
              :stroke-dasharray="2 * Math.PI * 54"
              :stroke-dashoffset="ringOffset"
              transform="rotate(-90 62 62)"
            />
          </svg>
          <div class="ring-inner">
            <span class="big-score" :style="{ color: getScoreColor(detail.matchScore) }">
              {{ detail.matchScore }}
            </span>
            <span class="score-unit">分</span>
          </div>

          <div class="match-tag" :style="{ background: getScoreBg(detail.matchScore), color: getScoreColor(detail.matchScore) }">
            {{ getScoreLabel(detail.matchScore) }}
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
                  :style="{ width: dim.percent + '%', background: getScoreColor(dim.percent) }"
                />
              </div>
              <p class="dim-tip">{{ dim.tip }}</p>
            </div>
          </div>
        </div>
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

        <div class="job-action">
          <button class="apply-btn">立即申请</button>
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
  padding: 24px 24px 0;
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
