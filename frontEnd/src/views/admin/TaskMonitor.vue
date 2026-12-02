<script setup>
import { ref, onMounted, onBeforeUnmount, watch } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { RefreshRight, Monitor } from '@element-plus/icons-vue'
import { getTaskList } from '@/api/admin'
import { loadCollectErrorDict, resolveCollectError } from '@/utils/collectError'

const loading = ref(false)
const autoRefresh = ref(true)
const tasks = ref([])
let timer = null
let tasksPending = false

const STATUS_MAP = {
  0: { text: '运行中', type: 'warning' },
  1: { text: '成功', type: 'success' },
  2: { text: '失败', type: 'danger' },
  3: { text: '已停止', type: 'info' }
}

const metrics = [
  { key: 'fetched', title: '抓取' },
  { key: 'inserted', title: '新增' },
  { key: 'duplicated', title: '重复' },
  { key: 'failed', title: '失败' },
]

const statusOf = (status) => STATUS_MAP[status] || { text: '未知', type: 'info' }
const fmtTime = (value) => value ? String(value).replace('T', ' ').slice(0, 19) : '—'

const loadTasks = async (silent = false) => {
  if (tasksPending) return
  tasksPending = true
  loading.value = !silent && tasks.value.length === 0
  try {
    await loadCollectErrorDict()
    const res = await getTaskList()
    if (res.code !== 200 || !Array.isArray(res.data)) {
      if (!silent) ElMessage.error(res.message || '获取任务列表失败')
      return
    }
    tasks.value = res.data.map((row) => ({ ...row, _err: resolveCollectError(row.errorMessage) }))
  } catch {
    if (!silent) ElMessage.error('获取任务列表失败')
  } finally {
    loading.value = false
    tasksPending = false
  }
}

const stopPolling = () => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

const startPolling = () => {
  stopPolling()
  timer = setInterval(() => loadTasks(true), 3000)
}

watch(autoRefresh, (on) => {
  if (on) startPolling()
  else stopPolling()
})

onMounted(() => {
  loadTasks()
  if (autoRefresh.value) startPolling()
})

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="task-monitor">
    <header class="task-monitor__header">
      <div>
        <h1>任务监控</h1>
        <p>采集任务的执行状态与结果明细</p>
      </div>
      <div class="task-monitor__actions">
        <div class="task-monitor__switch">
          <span>自动刷新</span>
          <el-switch v-model="autoRefresh" aria-label="自动刷新" />
          <span v-if="autoRefresh" class="task-monitor__muted">每 3 秒</span>
        </div>
        <el-button :icon="RefreshRight" @click="loadTasks()">刷新</el-button>
      </div>
    </header>

    <div v-loading="loading" class="task-monitor__table">
      <table v-if="tasks.length" class="task-table" role="table" aria-label="采集任务记录">
        <thead role="rowgroup">
          <tr role="row">
            <th scope="col">采集任务</th>
            <th scope="col">执行结果</th>
            <th scope="col">执行时间</th>
            <th scope="col">错误信息</th>
          </tr>
        </thead>
        <tbody role="rowgroup">
          <tr v-for="row in tasks" :key="row.id" role="row">
            <td class="task-table__task" role="cell">
              <div class="task-table__taskTitle">
                <strong>{{ row.query || '—' }}</strong>
                <el-tag size="small" :type="statusOf(row.status).type" effect="light">
                  {{ statusOf(row.status).text }}
                </el-tag>
              </div>
              <div class="task-monitor__muted">#{{ row.id }} · {{ row.city || '城市不限' }} · {{ row.pages ?? '—' }} 页</div>
            </td>
            <td role="cell">
              <span class="task-table__mobileLabel">执行结果</span>
              <dl class="task-table__metrics">
                <div v-for="metric in metrics" :key="metric.key">
                  <dt>{{ metric.title }}</dt>
                  <dd :class="{ 'num-success': metric.key === 'inserted', 'num-danger': metric.key === 'failed' && row.failed > 0 }">
                    {{ row[metric.key] ?? 0 }}
                  </dd>
                </div>
              </dl>
            </td>
            <td role="cell">
              <span class="task-table__mobileLabel">执行时间</span>
              <dl class="task-table__time">
                <div><dt>开始</dt><dd>{{ fmtTime(row.startedAt) }}</dd></div>
                <div><dt>结束</dt><dd>{{ fmtTime(row.finishedAt) }}</dd></div>
              </dl>
            </td>
            <td v-if="row.errorMessage" class="task-table__error" role="cell">
              <span class="task-table__mobileLabel">错误信息</span>
              <div v-if="row._err" class="task-table__errorSummary">
                <strong>{{ row._err.title }}</strong>
                <span>建议：{{ row._err.suggestedAction }}</span>
                <span class="task-monitor__muted">原始码 {{ row._err.code }}</span>
              </div>
              <div v-else class="task-table__preview">{{ row.errorMessage }}</div>
              <details class="task-table__details">
                <summary>查看完整错误</summary>
                <div class="task-table__raw">{{ row.errorMessage }}</div>
              </details>
            </td>
            <td v-else class="task-table__error task-table__error--empty" role="cell">—</td>
          </tr>
        </tbody>
      </table>
      <div v-else class="table-empty">
        <el-icon :size="36" color="#d4d4d4"><Monitor /></el-icon>
        <p>暂无采集任务</p>
      </div>
    </div>
  </div>
</template>

<style scoped>
.task-monitor { max-width: 1200px; min-width: 0; }

.task-monitor__header,
.task-monitor__actions,
.task-monitor__switch,
.task-table__taskTitle {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.task-monitor__header { justify-content: space-between; margin-bottom: 20px; }
.task-monitor__header h1 { margin: 0 0 4px; color: #18181b; font-size: 22px; }
.task-monitor__header p { margin: 0; color: #78716c; font-size: 14px; }
.task-monitor__switch { color: #57534e; font-size: 14px; }
.task-monitor__muted { color: #78716c; font-size: 12px; }

.task-monitor__table {
  container: task-table / inline-size;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  background: #fff;
  overflow: hidden;
}

.task-table {
  width: 100%;
  table-layout: fixed;
  border-collapse: collapse;
  color: #44403c;
  font-size: 13px;
  text-align: left;
}

.task-table th { padding: 11px 14px; background: #fafaf9; color: #57534e; }
.task-table th:first-child { width: 20%; }
.task-table th:nth-child(2) { width: 18%; }
.task-table th:nth-child(3) { width: 23%; }

.task-table td {
  padding: 12px 14px;
  border-top: 1px solid #f0efed;
  vertical-align: top;
  overflow-wrap: anywhere;
}

.task-table tbody tr:nth-child(even) { background: #fafaf9; }
.task-table__taskTitle { margin-bottom: 4px; color: #292524; }
.task-table dl, .task-table dd { margin: 0; }
.task-table dl > div { display: flex; gap: 6px; }
.task-table dt { color: #78716c; white-space: nowrap; }
.task-table dd { font-variant-numeric: tabular-nums; }
.task-table__metrics { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 4px 9px; }
.task-table__time { display: grid; gap: 4px; }
.num-success { color: #15803d; font-weight: 600; }
.num-danger { color: #b91c1c; font-weight: 600; }
.task-table__error--empty { color: #a8a29e; }

.task-table__errorSummary { display: grid; gap: 3px; }
.task-table__errorSummary strong, .task-table__preview { color: #b91c1c; }
.task-table__preview { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.task-table__details { margin-top: 7px; }
.task-table__details summary { color: #9a3412; cursor: pointer; font-size: 12px; font-weight: 600; }
.task-table__raw {
  margin-top: 7px;
  padding: 9px 10px;
  border: 1px solid #e7e5e4;
  border-radius: 6px;
  background: #fff;
  white-space: pre-wrap;
}

.task-table__mobileLabel { display: none; }
.table-empty { display: grid; justify-items: center; padding: 32px 16px; color: #78716c; }

@container task-table (max-width: 820px) {
  .task-table, .task-table tbody { display: block; }
  .task-table thead { display: none; }
  .task-table tbody tr {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px 12px;
    padding: 12px;
    border-bottom: 1px solid #f0efed;
  }
  .task-table tbody tr:last-child { border-bottom: 0; }
  .task-table td { padding: 0; border: 0; }
  .task-table__task, .task-table__error { grid-column: 1 / -1; }
  .task-table__error--empty { display: none; }
  .task-table__mobileLabel { display: block; margin-bottom: 4px; color: #57534e; font-weight: 600; }
  .task-table td.task-table__error { padding-top: 9px; border-top: 1px solid #f0efed; }
  .task-table .task-table__time > div { display: block; }
}
</style>
