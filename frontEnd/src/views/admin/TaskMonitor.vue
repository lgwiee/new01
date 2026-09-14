<script setup>
import { ref, onMounted, onBeforeUnmount, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { RefreshRight, Monitor } from '@element-plus/icons-vue'
import { getTaskList } from '@/api/admin'

const loading = ref(false)
const autoRefresh = ref(true)
const tasks = ref([])
let timer = null

const STATUS_MAP = {
  0: { text: '运行中', type: 'warning' },
  1: { text: '成功', type: 'success' },
  2: { text: '失败', type: 'danger' },
  3: { text: '已停止', type: 'info' }
}

const statusOf = (status) => STATUS_MAP[status] || { text: '未知', type: 'info' }

const fmtTime = (value) => (value ? String(value).replace('T', ' ').substring(0, 19) : '-')

const loadTasks = async (silent = false) => {
  if (!silent) loading.value = true
  try {
    const res = await getTaskList()
    tasks.value = (res.code === 200 && Array.isArray(res.data)) ? res.data : []
    if (res.code !== 200 && !silent) {
      ElMessage.error(res.message || '获取任务列表失败')
    }
  } catch (e) {
    if (!silent) ElMessage.error('获取任务列表失败')
  } finally {
    loading.value = false
  }
}

const startPolling = () => {
  stopPolling()
  timer = setInterval(() => loadTasks(true), 3000)
}

const stopPolling = () => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

watch(autoRefresh, (on) => {
  if (on) startPolling()
  else stopPolling()
})

onMounted(() => {
  loadTasks()
  if (autoRefresh.value) startPolling()
})

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<template>
  <div class="task-monitor">
    <div class="task-monitor__header">
      <div>
        <h1 class="task-monitor__title">任务监控</h1>
        <p class="task-monitor__subtitle">采集任务的执行状态与结果明细</p>
      </div>
      <div class="task-monitor__actions">
        <div class="task-monitor__switch">
          <span class="task-monitor__switchLabel">自动刷新</span>
          <el-switch v-model="autoRefresh" />
          <span v-if="autoRefresh" class="task-monitor__switchHint">每 3 秒</span>
        </div>
        <el-button :icon="RefreshRight" @click="loadTasks()">刷新</el-button>
      </div>
    </div>

    <div class="task-monitor__table">
      <el-table
        v-loading="loading"
        :data="tasks"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
      >
        <el-table-column prop="id" label="任务ID" width="90" align="center" />
        <el-table-column prop="query" label="关键词" min-width="130" show-overflow-tooltip />
        <el-table-column prop="city" label="城市" width="100">
          <template #default="{ row }">{{ row.city || '-' }}</template>
        </el-table-column>
        <el-table-column prop="pages" label="页数" width="70" align="center" />
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="statusOf(row.status).type" effect="light">
              {{ statusOf(row.status).text }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="抓取" width="70" align="center">
          <template #default="{ row }">{{ row.fetched ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="新增" width="70" align="center">
          <template #default="{ row }">
            <span class="num-success">{{ row.inserted ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="重复" width="70" align="center">
          <template #default="{ row }">{{ row.duplicated ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="失败" width="70" align="center">
          <template #default="{ row }">
            <span :class="{ 'num-danger': (row.failed ?? 0) > 0 }">{{ row.failed ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="开始时间" width="165">
          <template #default="{ row }">{{ fmtTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="结束时间" width="165">
          <template #default="{ row }">{{ fmtTime(row.finishedAt) }}</template>
        </el-table-column>
        <el-table-column label="错误信息" min-width="160">
          <template #default="{ row }">
            <el-tooltip
              v-if="row.errorMessage"
              :content="row.errorMessage"
              placement="top"
              :show-after="300"
            >
              <span class="error-text">{{ row.errorMessage }}</span>
            </el-tooltip>
            <span v-else class="error-text error-text--empty">—</span>
          </template>
        </el-table-column>

        <template #empty>
          <div class="table-empty">
            <el-icon :size="36" color="#d4d4d4"><Monitor /></el-icon>
            <p>暂无采集任务</p>
          </div>
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.task-monitor {
  max-width: 1200px;
}

.task-monitor__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.task-monitor__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.task-monitor__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.task-monitor__actions {
  display: flex;
  align-items: center;
  gap: 16px;
  padding-top: 4px;
}

.task-monitor__switch {
  display: flex;
  align-items: center;
  gap: 8px;
}

.task-monitor__switchLabel {
  font-size: 14px;
  color: #57534e;
}

.task-monitor__switchHint {
  font-size: 12px;
  color: #a8a29e;
}

.task-monitor__table {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  overflow: hidden;
}

:deep(.el-table) {
  --el-table-border-color: #f5f5f4;
}

.num-success {
  color: #16a34a;
  font-weight: 600;
}

.num-danger {
  color: #ef4444;
  font-weight: 600;
}

.error-text {
  display: block;
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #ef4444;
  font-size: 13px;
  cursor: default;
}

.error-text--empty {
  color: #d4d4d4;
}

.table-empty {
  padding: 40px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: #a8a29e;
}
</style>
