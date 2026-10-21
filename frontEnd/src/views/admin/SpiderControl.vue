<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Promotion, VideoPause, RefreshRight, Monitor, VideoPlay } from '@element-plus/icons-vue'
import { startSpider, stopSpider, getTaskList, checkCollectorHealth, startCollector } from '@/api/admin'

const form = ref({
  query: 'Java开发',
  city: '长沙',
  pages: 1,
  platform: 'zhipin'
})

// T88-J：采集平台下拉。value 与采集端 /api/jobs/search?platform= 对齐，
// 默认 zhipin（BOSS 直聘），保持旧行为。
const platformOptions = [
  { label: 'BOSS 直聘', value: 'zhipin' },
  { label: '智联招聘', value: 'zhilian' },
  { label: '猎聘', value: 'liepin' }
]

const starting = ref(false)
const loading = ref(false)
const tasks = ref([])
let timer = null

const runningTasks = computed(() => tasks.value.filter(t => t.status === 0))

const STATUS_MAP = {
  0: { text: '运行中', type: 'warning' },
  1: { text: '成功', type: 'success' },
  2: { text: '失败', type: 'danger' },
  3: { text: '已停止', type: 'info' }
}

const statusOf = (status) => STATUS_MAP[status] || { text: '未知', type: 'info' }

/** 平台文案（2026-10-21：任务列表要能看出抓的是哪个站）。 */
const platformLabel = (p) => ({ zhipin: 'BOSS', zhilian: '智联', liepin: '猎聘' }[p] || p || '-')

const fmtTime = (value) => (value ? String(value).replace('T', ' ').substring(0, 19) : '-')

const pickError = (e, fallback) => e?.response?.data?.message || e?.message || fallback

// ── T89：采集端环境检查 / 启动采集端 ──────────────────────────────────
// 背景：task 47 因采集端 8000 没起而失败，页面上只有一个"失败"红标，
// 管理员无从知道该先把采集端拉起来。这两个按钮把"探测 + 拉起"搬进页面。
const healthLoading = ref(false)
const startLoading = ref(false)
/** 最近一次探测/启动的结果：{up, version, platforms, reason, note, logFile...} */
const collectorHealth = ref(null)

const PLATFORM_CN = { zhipin: 'BOSS', zhilian: '智联', liepin: '猎聘', boss: 'BOSS' }

const healthPlatformsText = computed(() => {
  const list = collectorHealth.value?.platforms
  if (!Array.isArray(list) || !list.length) return ''
  return list.map((p) => PLATFORM_CN[p] || p).join(' / ')
})

const handleHealthCheck = async () => {
  healthLoading.value = true
  try {
    const res = await checkCollectorHealth()
    if (res.code === 200) {
      collectorHealth.value = res.data
    } else {
      ElMessage.error(res.message || '环境检查失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '环境检查失败'))
  } finally {
    healthLoading.value = false
  }
}

const handleStartCollector = async () => {
  startLoading.value = true
  try {
    // 后端最长轮询 60s（admin.js 里这个请求的超时已放大到 90s），按钮全程 loading
    const res = await startCollector()
    if (res.code === 200) {
      collectorHealth.value = res.data
      if (res.data?.up) {
        ElMessage.success('采集端已上线')
      } else {
        ElMessage.warning(res.data?.note || '采集端未能上线，请检查启动日志')
      }
    } else {
      ElMessage.error(res.message || '启动采集端失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '启动采集端失败'))
  } finally {
    startLoading.value = false
  }
}

/**
 * T89：失败原因是"采集端根本没起"时，在列表里直接给行动指引，
 * 而不是只留一个悬停才能看到原因的红"失败"。
 * 采集端未启动时错误信息里带 "Connection refused" 或指向 8000 端口。
 */
const looksLikeCollectorDown = (row) =>
  row.status === 2 && /connection refused|:8000|\b8000\b/i.test(row.errorMessage || '')

const loadTasks = async () => {
  loading.value = true
  try {
    const res = await getTaskList()
    tasks.value = (res.code === 200 && Array.isArray(res.data)) ? res.data : []
  } catch (e) {
    // 轮询失败不弹提示，避免每 3 秒刷一条报错；只在首次加载时提示
    if (!timer) ElMessage.error('获取采集任务失败')
  } finally {
    loading.value = false
  }
}

const handleStart = async () => {
  if (!form.value.query || !form.value.query.trim()) {
    ElMessage.warning('请输入搜索关键词')
    return
  }
  starting.value = true
  try {
    const res = await startSpider({
      query: form.value.query.trim(),
      city: form.value.city,
      pages: form.value.pages,
      platform: form.value.platform
    })
    if (res.code === 200) {
      ElMessage.success('采集任务已启动')
      await loadTasks()
    } else {
      ElMessage.error(res.message || '启动采集失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '启动采集失败'))
  } finally {
    starting.value = false
  }
}

const handleStop = async (task) => {
  try {
    await ElMessageBox.confirm(
      `确定停止任务「${task.query}」的采集？当前页处理完后才会真正停下。`,
      '停止采集',
      { type: 'warning' }
    )
  } catch (e) {
    return
  }

  try {
    const res = await stopSpider(task.id)
    if (res.code === 200) {
      ElMessage.success('已请求停止，当前页处理完即结束')
      await loadTasks()
    } else {
      ElMessage.error(res.message || '停止失败')
    }
  } catch (e) {
    ElMessage.error(pickError(e, '停止失败'))
  }
}

onMounted(() => {
  loadTasks()
  timer = setInterval(loadTasks, 3000)
})

onBeforeUnmount(() => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
})
</script>

<template>
  <div class="spider-control">
    <div class="spider-control__header">
      <div>
        <h1 class="spider-control__title">采集控制台</h1>
        <p class="spider-control__subtitle">调度招聘平台岗位采集（BOSS 直聘 / 智联招聘 / 猎聘），实时查看抓取进度</p>
      </div>
      <div class="spider-control__headerRight">
        <!-- T89：环境检查 / 启动采集端。采集端没起时采集任务只会"失败"，
             这两个按钮把"先看状态、再拉起来"变成页面上的显式操作。 -->
        <div class="spider-control__opsBtns">
          <el-button size="small" :icon="Monitor" :loading="healthLoading" @click="handleHealthCheck">
            环境检查
          </el-button>
          <el-button
            size="small"
            type="primary"
            plain
            :icon="VideoPlay"
            :loading="startLoading"
            @click="handleStartCollector"
          >
            启动采集端
          </el-button>
        </div>
        <div class="spider-control__stat">
          运行中 <strong>{{ runningTasks.length }}</strong> 个任务
        </div>
      </div>
    </div>

    <!-- T89：最近一次环境检查 / 启动的结果。没点过按钮就不显示，不占位。 -->
    <div
      v-if="collectorHealth"
      class="spider-control__healthBar"
      :class="collectorHealth.up ? 'is-up' : 'is-down'"
    >
      <span class="healthBar-dot" />
      <template v-if="collectorHealth.up">
        采集端运行中<template v-if="collectorHealth.version"> · 版本 {{ collectorHealth.version }}</template><template v-if="healthPlatformsText"> · 平台：{{ healthPlatformsText }}</template>
      </template>
      <template v-else>
        采集端未启动<template v-if="collectorHealth.reason">（{{ collectorHealth.reason }}）</template>，点上方「启动采集端」拉起后再发起采集<template v-if="collectorHealth.note"> · {{ collectorHealth.note }}</template>
      </template>
    </div>

    <!-- 控制卡 -->
    <div class="spider-control__card">
      <div class="spider-control__cardTitle">
        <el-icon class="spider-control__cardIcon"><Promotion /></el-icon>
        新建采集任务
      </div>
      <div class="spider-control__form">
        <div class="spider-control__field">
          <label class="spider-control__label">关键词</label>
          <el-input v-model="form.query" placeholder="如：Java开发" clearable />
        </div>
        <div class="spider-control__field">
          <label class="spider-control__label">城市</label>
          <el-input v-model="form.city" placeholder="如：长沙 / 武汉 / 广州" clearable />
        </div>
        <div class="spider-control__field">
          <label class="spider-control__label">平台</label>
          <el-select v-model="form.platform" placeholder="选择平台" style="width: 100%">
            <el-option
              v-for="opt in platformOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </div>
        <div class="spider-control__field spider-control__field--narrow">
          <label class="spider-control__label">页数</label>
          <el-input-number v-model="form.pages" :min="1" :max="5" :step="1" controls-position="right" />
        </div>
        <div class="spider-control__field spider-control__field--action">
          <el-button
            type="primary"
            :icon="Promotion"
            :loading="starting"
            @click="handleStart"
          >
            启动采集
          </el-button>
        </div>
      </div>
      <p class="spider-control__hint">
        单次最多 5 页，每页约 15 条，页间隔 3–5 秒。频率过高会触发平台风控，请勿短时间内重复采集同一关键词。
      </p>
    </div>

    <!-- 运行中任务 -->
    <div v-if="runningTasks.length" class="spider-control__card">
      <div class="spider-control__cardTitle">
        <span class="spider-control__dot" />
        运行中任务
      </div>
      <div class="running-list">
        <div v-for="task in runningTasks" :key="task.id" class="running-item">
          <div class="running-item__head">
            <div class="running-item__title">
              <span class="running-item__query">{{ task.query }}</span>
              <span class="running-item__meta">{{ task.city || '默认城市' }} · 计划 {{ task.pages }} 页</span>
            </div>
            <el-button
              type="danger"
              plain
              size="small"
              :icon="VideoPause"
              @click="handleStop(task)"
            >
              停止采集
            </el-button>
          </div>
          <div class="running-item__progress">
            <div class="progress-cell">
              <span class="progress-cell__num">{{ task.fetched ?? 0 }}</span>
              <span class="progress-cell__label">已抓取</span>
            </div>
            <div class="progress-cell">
              <span class="progress-cell__num progress-cell__num--success">{{ task.inserted ?? 0 }}</span>
              <span class="progress-cell__label">新增</span>
            </div>
            <div class="progress-cell">
              <span class="progress-cell__num progress-cell__num--muted">{{ task.duplicated ?? 0 }}</span>
              <span class="progress-cell__label">重复</span>
            </div>
            <div class="progress-cell">
              <span class="progress-cell__num progress-cell__num--danger">{{ task.failed ?? 0 }}</span>
              <span class="progress-cell__label">失败</span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 采集记录 -->
    <div class="spider-control__card spider-control__card--table">
      <div class="spider-control__cardTitle">
        采集记录
        <el-button text :icon="RefreshRight" class="spider-control__refresh" @click="loadTasks">刷新</el-button>
      </div>
      <el-table
        v-loading="loading"
        :data="tasks"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
      >
        <el-table-column prop="id" label="任务ID" width="90" align="center" />
        <el-table-column prop="query" label="关键词" min-width="140" show-overflow-tooltip />
        <el-table-column prop="city" label="城市" width="110">
          <template #default="{ row }">{{ row.city || '-' }}</template>
        </el-table-column>
        <!-- 2026-10-21：任务列表区分平台（原来看不出这条任务抓的是哪个站） -->
        <el-table-column label="平台" width="100" align="center">
          <template #default="{ row }">{{ platformLabel(row.platform) }}</template>
        </el-table-column>
        <el-table-column prop="pages" label="页数" width="80" align="center" />
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <!-- 2026-10-21：失败任务必须能看原因（悬停显示 errorMessage），
                 之前只显示一个"失败"红标，用户完全不知道为什么失败 -->
            <el-tooltip
              :disabled="row.status !== 2 || !row.errorMessage"
              :content="row.errorMessage || ''"
              placement="top"
            >
              <el-tag size="small" :type="statusOf(row.status).type" effect="light">
                {{ statusOf(row.status).text }}
              </el-tag>
            </el-tooltip>
            <!-- T89：失败原因是采集端没起时，直接给行动指引（错误信息含
                 Connection refused / 8000 即判定），不用悬停也能看懂。 -->
            <div v-if="looksLikeCollectorDown(row)" class="collector-down-hint">
              采集端未启动，点上方「启动采集端」
            </div>
          </template>
        </el-table-column>
        <el-table-column label="抓取" width="80" align="center">
          <template #default="{ row }">{{ row.fetched ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="新增" width="80" align="center">
          <template #default="{ row }">
            <span class="num-success">{{ row.inserted ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="重复" width="80" align="center">
          <template #default="{ row }">{{ row.duplicated ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="失败" width="80" align="center">
          <template #default="{ row }">
            <span :class="{ 'num-danger': (row.failed ?? 0) > 0 }">{{ row.failed ?? 0 }}</span>
          </template>
        </el-table-column>
        <el-table-column label="开始时间" width="170">
          <template #default="{ row }">{{ fmtTime(row.startedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="100" fixed="right" align="center">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 0"
              text
              size="small"
              type="danger"
              :icon="VideoPause"
              @click="handleStop(row)"
            >
              停止
            </el-button>
            <span v-else class="op-done">—</span>
          </template>
        </el-table-column>

        <template #empty>
          <div class="table-empty">
            <el-icon :size="36" color="#d4d4d4"><Promotion /></el-icon>
            <p>还没有采集记录</p>
          </div>
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.spider-control {
  max-width: 1200px;
}

.spider-control__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 24px;
}

.spider-control__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.spider-control__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.spider-control__stat {
  font-size: 14px;
  color: #78716c;
  padding-top: 4px;
}

/* T89：标题行右侧 = 运维按钮 + 运行中统计 */
.spider-control__headerRight {
  display: flex;
  align-items: center;
  gap: 16px;
}

.spider-control__opsBtns {
  display: flex;
  gap: 8px;
}

/* T89：环境检查 / 启动结果条。UP 用绿色、DOWN 用红色 ——
   这是"服务在不在"的客观状态，不是采集业务成败。 */
.spider-control__healthBar {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  line-height: 1.6;
  border-radius: 8px;
  padding: 10px 14px;
  margin-bottom: 20px;
}

.spider-control__healthBar.is-up {
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
  color: #166534;
}

.spider-control__healthBar.is-down {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #991b1b;
}

.healthBar-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}

.is-up .healthBar-dot {
  background: #16a34a;
  box-shadow: 0 0 0 3px rgba(22, 163, 74, 0.15);
}

.is-down .healthBar-dot {
  background: #ef4444;
  box-shadow: 0 0 0 3px rgba(239, 68, 68, 0.15);
}

/* T89：状态列里"采集端没起"的行动指引 */
.collector-down-hint {
  margin-top: 4px;
  font-size: 12px;
  color: #ef4444;
  line-height: 1.4;
}

.spider-control__stat strong {
  color: #f97316;
  font-size: 16px;
}

.spider-control__card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 20px;
  margin-bottom: 20px;
}

.spider-control__card--table {
  padding: 20px 0 0;
  overflow: hidden;
}

.spider-control__card--table :deep(.el-table) {
  --el-table-border-color: #f5f5f4;
}

.spider-control__cardTitle {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
  margin-bottom: 16px;
}

.spider-control__card--table .spider-control__cardTitle {
  padding: 0 20px;
}

.spider-control__refresh {
  margin-left: auto;
  color: #78716c;
}

.spider-control__cardIcon {
  color: #f97316;
}

.spider-control__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #f97316;
  box-shadow: 0 0 0 3px rgba(249, 115, 22, 0.15);
}

.spider-control__form {
  display: flex;
  align-items: flex-end;
  gap: 16px;
  flex-wrap: wrap;
}

.spider-control__field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
  min-width: 180px;
}

.spider-control__field--narrow {
  flex: 0 0 150px;
  min-width: 150px;
}

.spider-control__field--action {
  flex: 0 0 auto;
  min-width: auto;
}

.spider-control__label {
  font-size: 13px;
  color: #57534e;
  font-weight: 500;
}

.spider-control__hint {
  margin: 14px 0 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}

/* 运行中任务 */
.running-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.running-item {
  border: 1px solid #f5f5f4;
  border-radius: 10px;
  padding: 14px 16px;
  background: #fffbf7;
}

.running-item__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

.running-item__title {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.running-item__query {
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
}

.running-item__meta {
  font-size: 12px;
  color: #a8a29e;
}

.running-item__progress {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 8px;
}

.progress-cell {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  padding: 8px 0;
  background: #ffffff;
  border-radius: 8px;
  border: 1px solid #f5f5f4;
}

.progress-cell__num {
  font-size: 18px;
  font-weight: 700;
  color: #18181b;
  font-variant-numeric: tabular-nums;
}

.progress-cell__num--success {
  color: #16a34a;
}

.progress-cell__num--muted {
  color: #a8a29e;
}

.progress-cell__num--danger {
  color: #ef4444;
}

.progress-cell__label {
  font-size: 12px;
  color: #a8a29e;
}

/* 表格辅助 */
.num-success {
  color: #16a34a;
  font-weight: 600;
}

.num-danger {
  color: #ef4444;
  font-weight: 600;
}

.op-done {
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
