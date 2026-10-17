<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import gsap from 'gsap'
import { ScrollTrigger } from 'gsap/ScrollTrigger'
import { ElMessage } from 'element-plus'
import { mockResumes, mockResumeStats } from '@/mock/resumes'
import { uploadResume, getResumeList, deleteResume } from '@/api/resume'
import {
  Upload,
  Document,
  Clock,
  User,
  Check,
  Warning,
  Delete
} from '@element-plus/icons-vue'

gsap.registerPlugin(ScrollTrigger)

const listRef = ref(null)
const ctx = ref(null)
const uploading = ref(false)
const loadingList = ref(false)
const pollTimer = ref(null)

const resumes = ref([])

// 后端正忙时兜底用 Mock
const USE_MOCK_FALLBACK = true

// 状态映射：后端 parseStatus -> 前端 status
function mapParseStatus(parseStatus) {
  if (parseStatus === 1) return 'parsed'
  if (parseStatus === 2) return 'pending' // 解析失败，可重试
  return 'pending' // 0 = 解析中
}

// 从 education 对象生成展示文本
function formatEducation(education) {
  if (!education) return ''
  const parts = [education.schoolName, education.degree, education.major].filter(Boolean)
  return parts.join(' · ')
}

// 从 summary 中简单提取技能关键词
function extractSkills(summary) {
  if (!summary) return []
  const keywords = ['Java', 'Spring', 'Spring Boot', 'MyBatis', 'MySQL', 'Redis',
    'Vue', 'React', 'TypeScript', 'JavaScript', 'Node.js', 'Docker', 'K8s',
    'UniApp', 'Python', 'Linux', 'Git', 'MongoDB', 'Nginx', '微服务']
  return keywords.filter(k => summary.toLowerCase().includes(k.toLowerCase())).slice(0, 5)
}

// 后端 ResumeVO -> 前端展示格式
function transformResume(r) {
  const status = mapParseStatus(r.parseStatus)
  const createdAt = r.createdAt ? new Date(r.createdAt) : new Date()
  const daysAgo = Math.max(0, Math.floor((Date.now() - createdAt.getTime()) / (1000 * 60 * 60 * 24)))
  const filename = r.fileUrl ? r.fileUrl.split('/').pop() : '未知文件'

  return {
    id: r.id,
    fileUrl: r.fileUrl,
    name: filename,
    displayName: r.fullName || filename,
    uploadTime: createdAt.toLocaleString('zh-CN'),
    uploadDaysAgo: daysAgo,
    status,
    matchCount: 0,
    // 原始数据保留，供详情弹窗使用
    raw: {
      fullName: r.fullName,
      email: r.email,
      phone: r.phone,
      expectedCity: r.expectedCity,
      expectedSalary: r.expectedSalary,
      summary: r.summary,
      education: r.education,
      experiences: r.experiences || [],
      skills: r.skills || []
    },
    parseInfo: {
      skills: r.skills || extractSkills(r.summary),
      experience: r.summary || '',
      education: formatEducation(r.education)
    }
  }
}

async function fetchResumes() {
  loadingList.value = true
  try {
    const res = await getResumeList()
    if (res.code === 200 && Array.isArray(res.data)) {
      resumes.value = res.data.map(transformResume)
      return
    }
  } catch (e) {
    console.warn('获取简历列表失败:', e.message)
  }
  // 兜底 Mock
  if (USE_MOCK_FALLBACK && resumes.value.length === 0) {
    resumes.value = [...mockResumes]
  }
  loadingList.value = false
}

// 开始轮询：检测是否有待解析的简历
function startPolling() {
  if (pollTimer.value) return // 已在轮询中
  pollTimer.value = setInterval(async () => {
    const hasPending = resumes.value.some(r => r.status === 'pending')
    if (!hasPending) {
      stopPolling()
      return
    }
    await fetchResumes()
  }, 5000)
}

// 停止轮询
function stopPolling() {
  if (pollTimer.value) {
    clearInterval(pollTimer.value)
    pollTimer.value = null
  }
}

// 详情弹窗
const showDetail = ref(false)
const selectedResume = ref(null)

function openDetail(resume) {
  selectedResume.value = resume
  showDetail.value = true
  document.body.style.overflow = 'hidden'
}

function closeDetail() {
  showDetail.value = false
  document.body.style.overflow = ''
}

// 统计数据实时计算
const stats = computed(() => {
  const total = resumes.value.length
  const parsed = resumes.value.filter(r => r.status === 'parsed').length
  const pending = resumes.value.filter(r => r.status === 'pending').length
  const totalMatches = resumes.value.reduce((sum, r) => sum + (r.matchCount || 0), 0)
  return { total, parsed, pending, totalMatches }
})

// 状态配置
const statusConfig = {
  parsed: {
    label: '已解析',
    icon: Check,
    color: '#16a34a',
    bg: '#f0fdf4'
  },
  pending: {
    label: '待解析',
    icon: Clock,
    color: '#d97706',
    bg: '#fffbeb'
  }
}

// 按状态分组
const groupedByStatus = computed(() => {
  const groups = { parsed: [], pending: [] }
  resumes.value.forEach(r => {
    if (groups[r.status]) groups[r.status].push(r)
  })
  return groups
})

function getStatusCfg(status) {
  return statusConfig[status] || statusConfig.pending
}

function getRelativeTime(daysAgo) {
  if (daysAgo === 0) return '今天'
  if (daysAgo === 1) return '1 天前'
  return `${daysAgo} 天前`
}

function handleUpload() {
  const input = document.createElement('input')
  input.type = 'file'
  // T84 跟进（2026-10-17）：后端已支持 jpg/jpeg/png（走 OCR 兜底），文件选择器必须同步放行 ——
  // 否则就是"功能做完了但 UI 选不到文件"，也正是 T84 交付报告 §⑤-7 自己标出的半可用点。
  input.accept = '.pdf,.doc,.docx,.txt,.jpg,.jpeg,.png'
  input.onchange = async (e) => {
    const file = e.target.files[0]
    if (!file) return

    const maxSize = 50 * 1024 * 1024
    if (file.size > maxSize) {
      ElMessage.warning('文件大小不能超过 50MB')
      return
    }

    uploading.value = true
    try {
      const formData = new FormData()
      formData.append('file', file)
      const res = await uploadResume(formData)
      if (res.code === 200) {
        ElMessage.success('上传成功，正在解析简历...')
        await fetchResumes()
        startPolling()
      } else {
        ElMessage.error(res.message || '上传失败')
      }
    } catch (e) {
      ElMessage.error('上传失败：' + (e.response?.data?.message || e.message))
    } finally {
      uploading.value = false
    }
  }
  input.click()
}

async function handleDelete(id) {
  const resume = resumes.value.find(r => r.id === id)
  if (!resume) return
  try {
    await deleteResume(id)
    ElMessage.success('删除成功')
    await fetchResumes()
  } catch (e) {
    ElMessage.error('删除失败：' + (e.response?.data?.message || e.message))
  }
}

function initAnimation() {
  if (!listRef.value) return
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (prefersReduced) return

  ctx.value = gsap.context(() => {
    const cards = listRef.value.querySelectorAll('.resume-card')
    gsap.fromTo(
      cards,
      { opacity: 0, y: 24 },
      {
        opacity: 1,
        y: 0,
        duration: 0.55,
        ease: 'power3.out',
        stagger: 0.07,
        scrollTrigger: {
          trigger: listRef.value,
          start: 'top 88%',
          once: true
        }
      }
    )
  }, listRef.value)
}

onMounted(() => {
  fetchResumes()
  initAnimation()
})

onUnmounted(() => {
  stopPolling()
  ctx.value?.revert()
})
</script>

<template>
  <div class="resume-page">
    <!-- Page Header -->
    <section class="page-header">
      <div class="container">
        <div class="page-header__row">
          <div class="page-header__content">
            <div class="page-icon">
              <Document style="width:28px;height:28px;color:#f97316;" />
            </div>
            <h1 class="page-title">简历管理</h1>
            <p class="page-subtitle">统一管理多版本简历，追踪匹配情况</p>
          </div>
          <button class="upload-btn" :disabled="uploading" @click="handleUpload">
            <el-icon><Upload /></el-icon>
            {{ uploading ? '上传中...' : '上传简历' }}
          </button>
        </div>
      </div>
    </section>

    <!-- Stats -->
    <section class="stats-section">
      <div class="container">
        <div class="stats-grid">
          <div class="stat-card stat-card--total">
            <div class="stat-card__num">{{ stats.total }}</div>
            <div class="stat-card__label">简历总数</div>
          </div>
          <div class="stat-card stat-card--parsed">
            <div class="stat-card__icon" style="color:#16a34a;background:#f0fdf4;">
              <Check />
            </div>
            <div class="stat-card__num" style="color:#16a34a;">{{ stats.parsed }}</div>
            <div class="stat-card__label">已解析</div>
          </div>
          <div class="stat-card stat-card--pending">
            <div class="stat-card__icon" style="color:#d97706;background:#fffbeb;">
              <Warning />
            </div>
            <div class="stat-card__num" style="color:#d97706;">{{ stats.pending }}</div>
            <div class="stat-card__label">解析中</div>
          </div>
          <div class="stat-card stat-card--matches">
            <div class="stat-card__icon" style="color:#f97316;background:#fff7ed;">
              <User />
            </div>
            <div class="stat-card__num" style="color:#f97316;">{{ stats.totalMatches }}</div>
            <div class="stat-card__label">总匹配职位</div>
          </div>
        </div>
      </div>
    </section>

    <!-- Resume List -->
    <section class="resume-section">
      <div class="container">
        <div ref="listRef" class="resume-list">
          <article
            v-for="resume in resumes"
            :key="resume.id"
            class="resume-card"
            @click="openDetail(resume)"
          >
            <!-- Status indicator bar -->
            <div
              class="resume-card__statusBar"
              :style="{ background: getStatusCfg(resume.status).color }"
            />

            <div class="resume-card__body">
              <!-- Left: Icon -->
              <div class="resume-card__iconWrap">
                <div class="resume-icon">
                  <Document style="width:24px;height:24px;color:#78716c;" />
                </div>
              </div>

              <!-- Middle: Info -->
              <div class="resume-card__info">
                <div class="resume-card__top">
                  <h3 class="resume-card__name">{{ resume.displayName }}</h3>
                  <span
                    class="resume-card__status"
                    :style="{
                      background: getStatusCfg(resume.status).bg,
                      color: getStatusCfg(resume.status).color
                    }"
                  >
                    <el-icon>
                      <component :is="getStatusCfg(resume.status).icon" />
                    </el-icon>
                    {{ getStatusCfg(resume.status).label }}
                  </span>
                </div>

                <div class="resume-card__meta">
                  <span class="meta-item">
                    <el-icon><Clock /></el-icon>
                    {{ getRelativeTime(resume.uploadDaysAgo) }}
                  </span>
                  <span class="meta-sep">·</span>
                  <span class="meta-item">
                    {{ resume.uploadTime }}
                  </span>
                </div>

                <!-- Skills -->
                <div class="resume-card__skills">
                  <span
                    v-for="skill in resume.parseInfo.skills.slice(0, 5)"
                    :key="skill"
                    class="skill-chip"
                  >{{ skill }}</span>
                  <span v-if="resume.parseInfo.skills.length > 5" class="skill-chip skill-chip--more">
                    +{{ resume.parseInfo.skills.length - 5 }}
                  </span>
                </div>

                <!-- Tags row -->
                <div class="resume-card__tags">
                  <span class="info-tag">
                    <el-icon><User /></el-icon>
                    {{ resume.parseInfo.experience }}
                  </span>
                  <span class="info-tag">
                    {{ resume.parseInfo.education }}
                  </span>
                  <span v-if="resume.matchCount > 0" class="info-tag info-tag--accent">
                    匹配 {{ resume.matchCount }} 个职位
                  </span>
                </div>
              </div>

              <!-- Right: Actions -->
              <div class="resume-card__actions">
                <button
                  class="action-icon-btn action-icon-btn--delete"
                  title="删除"
                  @click.stop="handleDelete(resume.id)"
                >
                  <Delete />
                </button>
              </div>
            </div>
          </article>
        </div>

        <!-- Empty -->
        <div v-if="resumes.length === 0" class="empty-state">
          <div class="empty-icon">
            <svg width="72" height="72" viewBox="0 0 72 72" fill="none">
              <rect x="14" y="8" width="44" height="56" rx="4" stroke="#e7e5e4" stroke-width="2" fill="none"/>
              <path d="M26 28h20M26 36h14M26 44h10" stroke="#d6d3d1" stroke-width="2" stroke-linecap="round"/>
              <circle cx="54" cy="54" r="14" fill="#f97316"/>
              <path d="M54 48v12M48 54h12" stroke="white" stroke-width="2" stroke-linecap="round"/>
            </svg>
          </div>
          <h3 class="empty-state__title">还没有简历</h3>
          <p class="empty-state__desc">上传第一份简历，开始智能匹配</p>
          <button class="empty-state__btn" :disabled="uploading" @click="handleUpload">
            <el-icon><Upload /></el-icon>
            {{ uploading ? '上传中...' : '上传简历' }}
          </button>
        </div>
      </div>
    </section>

    <!-- Detail Modal -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="showDetail" class="detail-overlay" @click.self="closeDetail">
          <div class="detail-panel">
            <button class="detail-close" @click="closeDetail">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>

            <!-- Header -->
            <div class="detail-header">
              <div class="detail-name">
                {{ selectedResume?.raw.fullName || selectedResume?.displayName }}
              </div>
              <span
                class="detail-status"
                :style="{
                  background: getStatusCfg(selectedResume?.status).bg,
                  color: getStatusCfg(selectedResume?.status).color
                }"
              >
                <el-icon>
                  <component :is="getStatusCfg(selectedResume?.status).icon" />
                </el-icon>
                {{ getStatusCfg(selectedResume?.status).label }}
              </span>
            </div>

            <div class="detail-body">
              <!-- Basic Info -->
              <section class="detail-section">
                <h4 class="detail-section__title">基本信息</h4>
                <div class="detail-grid">
                  <div class="detail-field">
                    <span class="detail-field__label">邮箱</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.email || '未填写' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">电话</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.phone || '未填写' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">期望城市</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.expectedCity || '未填写' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">期望薪资</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.expectedSalary || '未填写' }}</span>
                  </div>
                </div>
              </section>

              <!-- Summary -->
              <section v-if="selectedResume?.raw.summary" class="detail-section">
                <h4 class="detail-section__title">自我评价</h4>
                <p class="detail-summary">{{ selectedResume?.raw.summary }}</p>
              </section>

              <!-- Education -->
              <section v-if="selectedResume?.raw.education" class="detail-section">
                <h4 class="detail-section__title">教育背景</h4>
                <div class="detail-edu-card">
                  <div class="detail-edu-card__main">
                    <span class="detail-edu-card__school">{{ selectedResume?.raw.education.schoolName }}</span>
                    <span class="detail-edu-card__sep">·</span>
                    <span class="detail-edu-card__major">{{ selectedResume?.raw.education.major }}</span>
                  </div>
                  <div class="detail-edu-card__meta">
                    <span class="detail-edu-meta-tag">{{ selectedResume?.raw.education.degree }}</span>
                    <span class="detail-edu-card__sep">·</span>
                    <span>{{ selectedResume?.raw.education.duration }}</span>
                  </div>
                  <p v-if="selectedResume?.raw.education.description" class="detail-edu-card__desc">
                    {{ selectedResume?.raw.education.description }}
                  </p>
                </div>
              </section>

              <!-- Work Experiences -->
              <section v-if="selectedResume?.raw.experiences?.length" class="detail-section">
                <h4 class="detail-section__title">工作 / 实践经历</h4>
                <div
                  v-for="(exp, idx) in selectedResume?.raw.experiences"
                  :key="idx"
                  class="detail-exp-card"
                >
                  <div class="detail-exp-card__top">
                    <span class="detail-exp-card__company">{{ exp.companyName }}</span>
                    <span class="detail-exp-card__position">{{ exp.position }}</span>
                  </div>
                  <div class="detail-exp-card__duration">{{ exp.duration }}</div>
                  <p class="detail-exp-card__desc">{{ exp.description }}</p>
                </div>
              </section>

              <!-- Skills -->
              <section v-if="selectedResume?.raw.skills?.length" class="detail-section">
                <h4 class="detail-section__title">技能标签</h4>
                <div class="detail-skills">
                  <span
                    v-for="skill in selectedResume?.raw.skills"
                    :key="skill"
                    class="detail-skill-chip"
                  >{{ skill }}</span>
                </div>
              </section>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped>
.resume-page {
  min-height: 100vh;
  background: #fafaf9;
}

/* Header */
.page-header {
  padding: 96px 0 32px;
  background: #fafaf9;
}

.container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 0 24px;
}

.page-header__row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
}

.page-header__content {
  display: flex;
  flex-direction: column;
  gap: 8px;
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

.upload-btn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 24px;
  background: #f97316;
  color: white;
  border: none;
  border-radius: 10px;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
  white-space: nowrap;
  flex-shrink: 0;
  align-self: flex-start;
  margin-top: 8px;
}

.upload-btn:hover {
  background: #ea580c;
  transform: translateY(-1px);
  box-shadow: 0 4px 14px rgba(249,115,22,0.3);
}

.upload-btn:active {
  transform: translateY(0) scale(0.98);
}

.upload-btn:disabled {
  opacity: 0.65;
  cursor: not-allowed;
  transform: none;
}

/* Stats */
.stats-section {
  padding: 0 0 24px;
}

.stats-grid {
  display: grid;
  grid-template-columns: 2fr 1fr 1fr 1fr;
  gap: 12px;
}

.stat-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  transition: all 0.2s ease;
}

.stat-card:hover {
  box-shadow: 0 4px 12px rgba(0,0,0,0.06);
  transform: translateY(-1px);
}

.stat-card--total {
  background: #18181b;
  border-color: #27272a;
}

.stat-card__num {
  font-size: 2rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.04em;
  line-height: 1;
}

.stat-card--total .stat-card__num {
  color: #ffffff;
}

.stat-card__label {
  font-size: 12px;
  color: #a8a29e;
  font-weight: 500;
}

.stat-card--total .stat-card__label {
  color: #71717a;
}

.stat-card__icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
}

/* Resume List */
.resume-section {
  padding: 8px 0 80px;
}

.resume-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.resume-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  overflow: hidden;
  transition: all 0.22s ease;
  cursor: pointer;
}

.resume-card:hover {
  border-color: #d6d3d1;
  box-shadow: 0 4px 16px rgba(0,0,0,0.06);
  transform: translateY(-1px);
}

.resume-card:active {
  transform: scale(0.995);
}

.resume-card__statusBar {
  height: 3px;
  width: 100%;
  transition: height 0.2s ease;
}

.resume-card:hover .resume-card__statusBar {
  height: 4px;
}

.resume-card__body {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  padding: 20px 24px;
}

.resume-card__iconWrap {
  flex-shrink: 0;
}

.resume-icon {
  width: 48px;
  height: 48px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.resume-card__info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.resume-card__top {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.resume-card__name {
  font-size: 1rem;
  font-weight: 600;
  color: #18181b;
  margin: 0;
  letter-spacing: -0.01em;
}

.resume-card__status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  flex-shrink: 0;
}

.resume-card__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #a8a29e;
}

.meta-item {
  display: flex;
  align-items: center;
  gap: 4px;
}

.meta-sep {
  color: #d6d3d1;
}

.resume-card__skills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.skill-chip {
  padding: 3px 8px;
  border-radius: 4px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  font-size: 11px;
  color: #57534e;
  font-weight: 500;
}

.skill-chip--more {
  color: #a8a29e;
  border-color: transparent;
  background: transparent;
}

.resume-card__tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.info-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: #78716c;
  padding: 2px 0;
}

.info-tag--accent {
  color: #f97316;
  font-weight: 500;
}

/* Actions */
.resume-card__actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.action-icon-btn {
  width: 34px;
  height: 34px;
  border-radius: 8px;
  border: 1px solid #e7e5e4;
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: #a8a29e;
  font-size: 14px;
  transition: all 0.18s ease;
}

.action-icon-btn:hover {
  background: #fafaf9;
  border-color: #d6d3d1;
  color: #57534e;
}

.action-icon-btn--delete:hover {
  background: #fef2f2;
  border-color: #fca5a5;
  color: #ef4444;
}

.action-icon-btn:active {
  transform: scale(0.92);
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
  max-width: 680px;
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

/* Header */
.detail-header {
  padding: 28px 28px 0;
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.detail-name {
  font-size: 1.375rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
}

.detail-status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 12px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
}

/* Body */
.detail-body {
  padding: 20px 28px 32px;
}

/* Sections */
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

/* Grid fields */
.detail-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.detail-field {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.detail-field__label {
  font-size: 12px;
  color: #a8a29e;
  font-weight: 500;
}

.detail-field__value {
  font-size: 14px;
  color: #292524;
  font-weight: 500;
}

/* Summary */
.detail-summary {
  font-size: 14px;
  color: #44403c;
  line-height: 1.7;
  margin: 0;
}

/* Education card */
.detail-edu-card {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 16px;
}

.detail-edu-card__main {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}

.detail-edu-card__school {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.detail-edu-card__sep {
  color: #d6d3d1;
  font-size: 12px;
}

.detail-edu-card__major {
  font-size: 14px;
  color: #57534e;
}

.detail-edu-card__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #78716c;
  margin-bottom: 8px;
}

.detail-edu-meta-tag {
  padding: 1px 8px;
  border-radius: 4px;
  background: #f97316;
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
}

.detail-edu-card__desc {
  font-size: 13px;
  color: #78716c;
  line-height: 1.6;
  margin: 0;
}

/* Experience card */
.detail-exp-card {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 16px;
  margin-bottom: 10px;
}

.detail-exp-card:last-child {
  margin-bottom: 0;
}

.detail-exp-card__top {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 4px;
}

.detail-exp-card__company {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.detail-exp-card__position {
  padding: 1px 8px;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
  font-size: 11px;
  font-weight: 600;
}

.detail-exp-card__duration {
  font-size: 12px;
  color: #a8a29e;
  margin-bottom: 8px;
}

.detail-exp-card__desc {
  font-size: 13px;
  color: #57534e;
  line-height: 1.65;
  margin: 0;
}

/* Skills */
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

/* Empty State */
.empty-state {
  text-align: center;
  padding: 80px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.empty-icon {
  margin-bottom: 8px;
  opacity: 0.6;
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
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 28px;
  background: #f97316;
  color: white;
  border: none;
  border-radius: 10px;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
}

.empty-state__btn:hover {
  background: #ea580c;
}

/* Responsive */
@media (max-width: 1024px) {
  .stats-grid {
    grid-template-columns: repeat(3, 1fr);
  }

  .stat-card--total {
    grid-column: 1 / -1;
  }
}

@media (max-width: 768px) {
  .page-header {
    padding: 80px 0 24px;
  }

  .page-header__row {
    flex-direction: column;
  }

  .upload-btn {
    width: 100%;
    justify-content: center;
  }

  .page-title {
    font-size: 1.75rem;
  }

  .stats-grid {
    grid-template-columns: repeat(2, 1fr);
  }

  .stat-card--total {
    grid-column: 1 / -1;
  }

  .resume-card__body {
    padding: 16px;
    gap: 12px;
  }

  .resume-card__iconWrap {
    display: none;
  }

  .resume-card__actions {
    flex-direction: row;
    width: 100%;
    justify-content: flex-end;
    padding-top: 8px;
    border-top: 1px solid #f5f5f4;
  }
}
</style>
