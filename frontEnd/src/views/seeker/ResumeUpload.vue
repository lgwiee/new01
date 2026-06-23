<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import gsap from 'gsap'
import { ScrollTrigger } from 'gsap/ScrollTrigger'
import { mockResumes, mockResumeStats } from '@/mock/resumes'
import {
  Upload,
  Document,
  Clock,
  User,
  Check,
  EditPen,
  Warning,
  RefreshRight,
  Download,
  Delete
} from '@element-plus/icons-vue'

gsap.registerPlugin(ScrollTrigger)

const listRef = ref(null)
const ctx = ref(null)

const resumes = ref([...mockResumes])
const stats = ref({ ...mockResumeStats })

// 状态配置
const statusConfig = {
  parsed: {
    label: '已解析',
    icon: Check,
    color: '#16a34a',
    bg: '#f0fdf4'
  },
  optimized: {
    label: '已优化',
    icon: EditPen,
    color: '#2563eb',
    bg: '#eff6ff'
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
  const groups = { optimized: [], parsed: [], pending: [] }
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
  // Mock 上传行为
}

function handleDelete(id) {
  resumes.value = resumes.value.filter(r => r.id !== id)
  stats.value.total -= 1
  stats.value[resumes.value.find(r => r.id === id)?.status || 'parsed'] -= 1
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
  initAnimation()
})

onUnmounted(() => {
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
          <button class="upload-btn" @click="handleUpload">
            <el-icon><Upload /></el-icon>
            上传简历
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
          <div class="stat-card stat-card--optimized">
            <div class="stat-card__icon" style="color:#2563eb;background:#eff6ff;">
              <EditPen />
            </div>
            <div class="stat-card__num" style="color:#2563eb;">{{ stats.optimized }}</div>
            <div class="stat-card__label">已优化</div>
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
            <div class="stat-card__label">待解析</div>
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
                <button class="action-icon-btn" title="下载">
                  <Download />
                </button>
                <button class="action-icon-btn action-icon-btn--edit" title="编辑">
                  <EditPen />
                </button>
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
          <button class="empty-state__btn" @click="handleUpload">
            <el-icon><Upload /></el-icon>
            上传简历
          </button>
        </div>
      </div>
    </section>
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

/* Stats */
.stats-section {
  padding: 0 0 24px;
}

.stats-grid {
  display: grid;
  grid-template-columns: 2fr 1fr 1fr 1fr 1fr;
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

.action-icon-btn--edit:hover {
  background: #eff6ff;
  border-color: #bfdbfe;
  color: #2563eb;
}

.action-icon-btn--delete:hover {
  background: #fef2f2;
  border-color: #fca5a5;
  color: #ef4444;
}

.action-icon-btn:active {
  transform: scale(0.92);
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
