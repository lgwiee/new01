<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Search, RefreshRight, Delete, View } from '@element-plus/icons-vue'
import { getJobManageList, deleteJob, updateJobStatus } from '@/api/admin'
import { getJobDetail } from '@/api/job'

const loading = ref(false)
const search = ref('')
const statusFilter = ref('')
const currentPage = ref(1)
const pageSize = ref(10)
const total = ref(0)

const tableData = ref([])

// 详情弹窗
const detailVisible = ref(false)
const selectedJob = ref(null)
const detailLoading = ref(false)

onMounted(async () => {
  await loadData()
})

const loadData = async () => {
  loading.value = true
  try {
    const res = await getJobManageList({
      page: currentPage.value,
      size: pageSize.value,
      keyword: search.value || undefined,
      status: statusFilter.value !== '' ? parseInt(statusFilter.value) : undefined
    })
    if (res?.code === 200 && res.data) {
      tableData.value = res.data.records.map(job => ({
        id: job.id,
        title: job.title,
        company: job.companyName,
        city: job.city,
        salary: job.salaryRange,
        experience: job.experienceRequired,
        education: job.educationRequired,
        source: job.source,
        description: job.description,
        welfare: job.welfare,
        crawTime: job.createdAt ? job.createdAt.replace('T', ' ').substring(0, 16) : '',
        status: job.status === 1 ? 'open' : 'draft'
      }))
      total.value = res.data.total
    }
  } catch (e) {
    ElMessage.error('加载岗位列表失败')
  } finally {
    loading.value = false
  }
}

const showDetail = async (row) => {
  detailLoading.value = true
  detailVisible.value = true
  selectedJob.value = { ...row }
  try {
    const res = await getJobDetail(row.id)
    if (res?.code === 200 && res.data) {
      selectedJob.value = res.data
    }
  } catch {
    // 用列表数据兜底
  } finally {
    detailLoading.value = false
  }
}

const closeDetail = () => {
  detailVisible.value = false
  selectedJob.value = null
}

const handleSearch = () => {
  currentPage.value = 1
  loadData()
}

const handleStatusChange = async (row) => {
  const newStatus = row.status === 'open' ? 0 : 1
  try {
    const res = await updateJobStatus(row.id, newStatus)
    if (res?.code === 200) {
      row.status = newStatus === 1 ? 'open' : 'draft'
      ElMessage.success(newStatus === 1 ? '已上线' : '已下线')
    }
  } catch {
    ElMessage.error('状态更新失败')
  }
}

const handleDelete = async (row) => {
  try {
    await ElMessageBox.confirm('确定删除该岗位吗？删除后不可恢复。', '确认删除', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
    const res = await deleteJob(row.id)
    if (res?.code === 200) {
      tableData.value = tableData.value.filter(j => j.id !== row.id)
      total.value--
      ElMessage.success('删除成功')
    }
  } catch {
  }
}

const handlePageChange = (page) => {
  currentPage.value = page
  loadData()
}

const statusOptions = [
  { label: '全部', value: '' },
  { label: '已上线', value: '1' },
  { label: '已下线', value: '0' }
]

const sourceTagColor = (source) => {
  const map = { 'Boss直聘': '#10b981', '拉勾网': '#3b82f6', '猎聘网': '#f97316', '前程无忧': '#8b5cf6' }
  return map[source] || '#a8a29e'
}
</script>

<template>
  <div class="job-manage">
    <div class="job-manage__header">
      <div>
        <h1 class="job-manage__title">岗位管理</h1>
        <p class="job-manage__subtitle">平台全部招聘信息</p>
      </div>
    </div>

    <div class="job-manage__toolbar">
      <el-input
        v-model="search"
        placeholder="搜索岗位名称、公司..."
        :prefix-icon="Search"
        clearable
        class="job-manage__search"
        @clear="handleSearch"
        @keyup.enter="handleSearch"
      />
      <el-select v-model="statusFilter" placeholder="状态筛选" clearable class="job-manage__filter" @change="handleSearch">
        <el-option
          v-for="opt in statusOptions"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>
      <el-button :icon="RefreshRight" @click="loadData">刷新</el-button>
    </div>

    <div class="job-manage__table">
      <el-table
        v-loading="loading"
        :data="tableData"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
      >
        <el-table-column prop="title" label="岗位名称" min-width="180">
          <template #default="{ row }">
            <span class="job-title">{{ row.title }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="company" label="公司" min-width="120" />
        <el-table-column prop="city" label="城市" width="90" align="center" />
        <el-table-column prop="salary" label="薪资" width="130">
          <template #default="{ row }">
            <span class="salary-text">{{ row.salary }}</span>
          </template>
        </el-table-column>
        <el-table-column label="采集来源" width="100" align="center">
          <template #default="{ row }">
            <span class="source-tag" :style="{ color: sourceTagColor(row.source), background: sourceTagColor(row.source) + '18' }">
              {{ row.source }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="crawTime" label="采集时间" width="150" />
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-button
              :type="row.status === 'open' ? 'success' : 'info'"
              size="small"
              plain
              @click="handleStatusChange(row)"
            >
              {{ row.status === 'open' ? '已上线' : '已下线' }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right" align="center">
          <template #default="{ row }">
            <el-button text size="small" :icon="View" @click="showDetail(row)">查看</el-button>
            <el-button text size="small" type="danger" :icon="Delete" @click="handleDelete(row)">删除</el-button>
          </template>
        </el-table-column>

        <template #empty>
          <div class="table-empty">
            <el-icon :size="36" color="#d4d4d4"><Search /></el-icon>
            <p>暂无数据</p>
          </div>
        </template>
      </el-table>
    </div>

    <div class="job-manage__pagination" v-if="total > pageSize">
      <el-pagination
        background
        layout="prev, pager, next"
        :total="total"
        :page-size="pageSize"
        :current-page="currentPage"
        @current-change="handlePageChange"
      />
    </div>

    <!-- Detail Modal -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="detailVisible" class="detail-overlay" @click.self="closeDetail">
          <div class="detail-panel" v-loading="detailLoading">
            <button class="detail-close" @click="closeDetail">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>

            <!-- Header -->
            <div class="detail-header">
              <div class="detail-name">{{ selectedJob?.title }}</div>
              <span
                class="detail-status-tag"
                :class="selectedJob?.status === 'open' || selectedJob?.status === 1 ? 'detail-status--open' : 'detail-status--draft'"
              >
                {{ selectedJob?.status === 'open' || selectedJob?.status === 1 ? '已上线' : '已下线' }}
              </span>
            </div>

            <div class="detail-body">
              <!-- 基本信息 -->
              <section class="detail-section">
                <h4 class="detail-section__title">基本信息</h4>
                <div class="detail-grid">
                  <div class="detail-field">
                    <span class="detail-field__label">公司</span>
                    <span class="detail-field__value">{{ selectedJob?.companyName || selectedJob?.company || '-' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">城市</span>
                    <span class="detail-field__value">{{ selectedJob?.city || '-' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">薪资范围</span>
                    <span class="detail-field__value salary-text">{{ selectedJob?.salaryRange || selectedJob?.salary || '-' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">经验要求</span>
                    <span class="detail-field__value">{{ selectedJob?.experienceRequired || selectedJob?.experience || '-' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">学历要求</span>
                    <span class="detail-field__value">{{ selectedJob?.educationRequired || selectedJob?.education || '-' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">采集来源</span>
                    <span class="detail-field__value">{{ selectedJob?.source || '-' }}</span>
                  </div>
                </div>
              </section>

              <!-- 技能标签 -->
              <section v-if="selectedJob?.skills?.length" class="detail-section">
                <h4 class="detail-section__title">技能要求</h4>
                <div class="detail-skills">
                  <span
                    v-for="skill in selectedJob.skills"
                    :key="skill"
                    class="detail-skill-chip"
                  >{{ skill }}</span>
                </div>
              </section>

              <!-- 福利 -->
              <section v-if="selectedJob?.welfare" class="detail-section">
                <h4 class="detail-section__title">福利待遇</h4>
                <p class="detail-welfare">{{ selectedJob.welfare }}</p>
              </section>

              <!-- 描述 -->
              <section v-if="selectedJob?.description" class="detail-section">
                <h4 class="detail-section__title">岗位描述</h4>
                <p class="detail-summary">{{ selectedJob.description }}</p>
              </section>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped>
.job-manage {
  max-width: 1200px;
}

.job-manage__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.job-manage__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.job-manage__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.job-manage__toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.job-manage__search {
  width: 300px;
}

.job-manage__filter {
  width: 140px;
}

.job-manage__table {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  overflow: hidden;
}

.job-manage__pagination {
  margin-top: 16px;
  display: flex;
  justify-content: center;
}

:deep(.el-table) {
  --el-table-border-color: #f5f5f4;
}

.job-title {
  font-weight: 600;
  color: #18181b;
}

.salary-text {
  color: #f97316;
  font-weight: 600;
  font-size: 13px;
}

.source-tag {
  font-size: 12px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
}

.table-empty {
  padding: 40px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: #a8a29e;
}

/* Detail Modal */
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

.detail-status-tag {
  display: inline-flex;
  align-items: center;
  padding: 4px 12px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
}

.detail-status--open {
  background: #ecfdf5;
  color: #059669;
}

.detail-status--draft {
  background: #f3f4f6;
  color: #6b7280;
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

.detail-skills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.detail-skill-chip {
  padding: 4px 14px;
  background: #fff7ed;
  color: #c2410c;
  border-radius: 6px;
  font-size: 13px;
  font-weight: 600;
}

.detail-welfare {
  font-size: 14px;
  color: #57534e;
  line-height: 1.6;
  margin: 0;
}

.detail-summary {
  font-size: 14px;
  color: #57534e;
  line-height: 1.7;
  margin: 0;
}

/* Transition */
.detail-fade-enter-active,
.detail-fade-leave-active {
  transition: opacity 0.25s ease;
}

.detail-fade-enter-active .detail-panel,
.detail-fade-leave-active .detail-panel {
  transition: transform 0.25s cubic-bezier(0.16, 1, 0.3, 1), opacity 0.25s ease;
}

.detail-fade-enter-from,
.detail-fade-leave-to {
  opacity: 0;
}

.detail-fade-enter-from .detail-panel {
  transform: scale(0.96) translateY(8px);
  opacity: 0;
}

.detail-fade-leave-to .detail-panel {
  transform: scale(0.96) translateY(8px);
  opacity: 0;
}
</style>
