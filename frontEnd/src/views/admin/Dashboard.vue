<script setup>
import { ref, onMounted, onBeforeUnmount, watch } from 'vue'
import * as echarts from 'echarts'
import { ElMessage } from 'element-plus'
import {
  WarningFilled,
  CircleCheckFilled,
  CircleCloseFilled,
  Loading,
  Upload
} from '@element-plus/icons-vue'
import { ingestJobs, getParseSummary, getParseStats, getCrawlSummary, getCrawlStats, getJobTypeDistribution } from '@/api/admin'
import { getFreshnessStats } from '@/api/job'

const loading = ref(true)
const importing = ref(false)
const showImport = ref(false)
const importText = ref('')
const trendRef = ref(null)
const jobTypeRef = ref(null)
let trendChart = null
let jobTypeChart = null
const chartDays = ref(7)

// 采集概况
const crawlerStats = ref({ today: 0, week: 0, successRate: 0, sources: 0 })

// T23/P0：数据新鲜度。默认全是 0 而不是"-"，因为这是个计数面板，
// 而且加载失败时用户应该看到 0 而不是以为接口没接上。
// T43：字段名跟着后端口径走 —— 统计的是**采集时间** created_at，不是 updated_at。
// updated_at 是"行最后被写入的时间"，会被回填这类非数据写入污染（S6 事故：159 行被刷成当天）。
const freshness = ref({
  total: 0, fresh: 0, aging: 0, stale: 0, veryStale: 0, unknown: 0,
  bySource: [], oldestCollectedAt: null, latestCollectedAt: null
})

/** 时间显示到分钟；缺失就显示"未知"，不拿别的值顶替。 */
function fmt(v) {
  return v ? String(v).replace('T', ' ').slice(0, 16) : '未知'
}
// 解析概况
const parseStats = ref({ total: 0, success: 0, failed: 0, pending: 0 })

// 告警
const alerts = ref([])

const initTrendChart = (crawlData = [], parsedData = [], dateLabels = []) => {
  if (!trendRef.value) return
  if (trendChart) trendChart.dispose()
  trendChart = echarts.init(trendRef.value)
  const collected = crawlData.map(d => d || 0)
  const parsed = parsedData.map(d => d || 0)

  trendChart.setOption({
    tooltip: {
      trigger: 'axis',
      backgroundColor: '#fff',
      borderColor: '#e7e5e4',
      textStyle: { color: '#57534e', fontSize: 13 }
    },
    legend: {
      data: ['采集岗位', '解析简历'],
      bottom: 0,
      textStyle: { color: '#78716c', fontSize: 12 }
    },
    grid: { top: 20, right: 20, bottom: 50, left: 55, containLabel: false },
    xAxis: {
      type: 'category',
      data: dateLabels,
      axisLine: { lineStyle: { color: '#e7e5e4' } },
      axisLabel: { color: '#78716c', fontSize: 12 }
    },
    yAxis: {
      type: 'value',
      splitLine: { lineStyle: { color: '#f5f5f4' } },
      axisLabel: { color: '#78716c', fontSize: 12 }
    },
    series: [
      {
        name: '采集岗位',
        type: 'bar',
        data: collected,
        itemStyle: { color: '#3b82f6', borderRadius: [4, 4, 0, 0] },
        barMaxWidth: 28
      },
      {
        name: '解析简历',
        type: 'bar',
        data: parsed,
        itemStyle: { color: '#10b981', borderRadius: [4, 4, 0, 0] },
        barMaxWidth: 28
      }
    ]
  })
}

const initJobTypeChart = (data = []) => {
  if (!jobTypeRef.value) return
  jobTypeChart = echarts.init(jobTypeRef.value)
  const colors = ['#3b82f6', '#10b981', '#f97316', '#8b5cf6', '#06b6d4', '#d4d4d4']
  const chartData = data.length > 0 ? data : [
    { name: '暂无数据', value: 1 }
  ]
  chartData.forEach((d, i) => { d.itemStyle = { color: colors[i % colors.length] } })
  jobTypeChart.setOption({
    tooltip: {
      trigger: 'item',
      backgroundColor: '#fff',
      borderColor: '#e7e5e4',
      textStyle: { color: '#57534e', fontSize: 13 },
      formatter: '{b}: {c} 个 ({d}%)'
    },
    legend: { bottom: 0, textStyle: { color: '#78716c', fontSize: 12 } },
    series: [
      {
        type: 'pie',
        radius: ['45%', '70%'],
        center: ['50%', '45%'],
        avoidLabelOverlap: true,
        itemStyle: { borderRadius: 6, borderColor: '#fff', borderWidth: 2 },
        label: {
          color: '#78716c',
          fontSize: 12,
          formatter: '{b}\n{c}'
        },
        labelLine: { lineStyle: { color: '#d4d4d4' } },
        data: chartData,
        emphasis: {
          itemStyle: { shadowBlur: 10, shadowColor: 'rgba(0,0,0,0.08)' }
        }
      }
    ]
  })
}

const loadTrendChart = async (days) => {
  const dateLabels = []
  for (let i = days - 1; i >= 0; i--) {
    const d = new Date()
    d.setDate(d.getDate() - i)
    dateLabels.push(`${d.getMonth() + 1}/${d.getDate()}`)
  }
  const dateKeys = []
  for (let i = days - 1; i >= 0; i--) {
    const d = new Date()
    d.setDate(d.getDate() - i)
    dateKeys.push(`${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`)
  }
  let crawlData = dateKeys.map(() => 0)
  let parsedData = dateKeys.map(() => 0)

  try {
    const cs = await getCrawlStats(days)
    if (cs?.code === 200 && cs.data) {
      cs.data.forEach(item => {
        const idx = dateKeys.indexOf(item.date)
        if (idx !== -1) crawlData[idx] = item.count
      })
    }
  } catch { /* ignore */ }
  try {
    const ps = await getParseStats(days)
    if (ps?.code === 200 && ps.data) {
      ps.data.forEach(item => {
        const idx = dateKeys.indexOf(item.date)
        if (idx !== -1) parsedData[idx] = item.count
      })
    }
  } catch { /* ignore */ }

  initTrendChart(crawlData, parsedData, dateLabels)
}

const handleResize = () => {
  trendChart?.resize()
  jobTypeChart?.resize()
}

const handleImport = () => {
  showImport.value = true
  importText.value = ''
}

const submitImport = async () => {
  const text = importText.value.trim()
  if (!text) {
    ElMessage.warning('请粘贴爬取数据')
    return
  }

  try {
    importing.value = true
    const res = await ingestJobs({ rawText: text })
    if (res.code === 200) {
      ElMessage.success(`已提交清洗，共 ${res.data?.count || '?'} 条`)
      showImport.value = false
    } else {
      ElMessage.error(res.message || '导入失败')
    }
  } catch (err) {
    ElMessage.error('导入失败：' + (err.response?.data?.message || err.message))
  } finally {
    importing.value = false
  }
}

onMounted(async () => {
  await new Promise(r => setTimeout(r, 600))

  // 采集概况 - 真实数据
  try {
    const crawlSummary = await getCrawlSummary()
    if (crawlSummary?.code === 200 && crawlSummary.data) {
      crawlerStats.value = crawlSummary.data
    }
  } catch { /* ignore */ }

  // 解析概况 - 真实数据
  try {
    const summary = await getParseSummary()
    if (summary?.code === 200 && summary.data) {
      parseStats.value = summary.data
    }
  } catch { /* ignore */ }

  // T23/P0：数据新鲜度 - 真实数据。
  // 单独 try：这个接口挂了不能把整个大盘拖成白屏，宁可两个卡片显示 0。
  try {
    const fr = await getFreshnessStats()
    if (fr?.code === 200 && fr.data) {
      freshness.value = fr.data
    }
  } catch { /* ignore */ }

  // 动态
  alerts.value = []

  loading.value = false

  // 动态 - 最近15天
  const last15 = []
  for (let i = 14; i >= 0; i--) {
    const d = new Date()
    d.setDate(d.getDate() - i)
    const dateStr = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
    last15.push(dateStr)
  }
  const crawlByDate = {}
  const parseByDate = {}

  try {
    const cs = await getCrawlStats(15)
    if (cs?.code === 200 && cs.data) {
      cs.data.forEach(item => { crawlByDate[item.date] = item.count })
    }
  } catch { /* ignore */ }
  try {
    const ps = await getParseStats(15)
    if (ps?.code === 200 && ps.data) {
      ps.data.forEach(item => { parseByDate[item.date] = item.count })
    }
  } catch { /* ignore */ }

  const alertList = []
  last15.forEach(dateStr => {
    const [y, m, d] = dateStr.split('-')
    const label = `${parseInt(m)}月${parseInt(d)}日`
    const crawlCount = crawlByDate[dateStr] || 0
    const parseCount = parseByDate[dateStr] || 0
    if (crawlCount > 0 || parseCount > 0) {
      const parts = []
      if (crawlCount > 0) parts.push(`采集 ${crawlCount} 个岗位`)
      if (parseCount > 0) parts.push(`解析 ${parseCount} 份简历`)
      alertList.push({ type: 'info', msg: `${label}  ${parts.join('，')}`, time: '' })
    }
  })
  alerts.value = alertList

  // 趋势图表 - 默认7天
  await loadTrendChart(7)

  // 岗位类型分布 - 真实数据
  try {
    const td = await getJobTypeDistribution()
    if (td?.code === 200 && td.data) {
      initJobTypeChart(td.data)
    } else {
      initJobTypeChart([])
    }
  } catch {
    initJobTypeChart([])
  }
  window.addEventListener('resize', handleResize)
})

watch(chartDays, (val) => loadTrendChart(val))

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  trendChart?.dispose()
  jobTypeChart?.dispose()
})
</script>

<template>
  <div class="dashboard">
    <div class="dashboard__header">
      <div>
        <h1 class="dashboard__title">系统监控大盘</h1>
        <p class="dashboard__subtitle">智能招聘辅助平台 · 实时运行状态</p>
      </div>
      <button class="import-btn" :disabled="importing" @click="handleImport">
        <el-icon><Upload /></el-icon>
        {{ importing ? '导入中...' : '导入爬取数据' }}
      </button>
    </div>

    <!-- 三线概况 -->
    <div class="dashboard__section">
      <!-- 采集概况 -->
      <div class="section-card">
        <div class="section-card__title">
          <span class="section-card__dot" style="background:#3b82f6"></span>
          采集概况
        </div>
        <div v-if="loading" class="section-card__skeleton"></div>
        <div v-else class="section-card__body">
          <div class="stat-grid">
            <div class="stat-item">
              <div class="stat-item__value" style="color:#3b82f6">{{ crawlerStats.today }}</div>
              <div class="stat-item__label">今日采集</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value">{{ crawlerStats.week }}</div>
              <div class="stat-item__label">本周累计</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#10b981">{{ crawlerStats.successRate }}%</div>
              <div class="stat-item__label">成功率</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value">{{ crawlerStats.sources }}</div>
              <div class="stat-item__label">采集来源</div>
            </div>
          </div>
        </div>
      </div>

      <!-- 解析概况 -->
      <div class="section-card">
        <div class="section-card__title">
          <span class="section-card__dot" style="background:#10b981"></span>
          解析概况
        </div>
        <div v-if="loading" class="section-card__skeleton"></div>
        <div v-else class="section-card__body">
          <div class="stat-grid">
            <div class="stat-item">
              <div class="stat-item__value" style="color:#10b981">{{ parseStats.success }}</div>
              <div class="stat-item__label">解析成功</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#ef4444">{{ parseStats.failed }}</div>
              <div class="stat-item__label">解析失败</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#f59e0b">{{ parseStats.pending }}</div>
              <div class="stat-item__label">待解析</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value">{{ parseStats.total }}</div>
              <div class="stat-item__label">累计解析</div>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- T23/P0：数据新鲜度 + T23/P3：来源分布 -->
    <div class="dashboard__section">
      <div class="section-card">
        <div class="section-card__title">
          <span class="section-card__dot" style="background:#f59e0b"></span>
          数据新鲜度
        </div>
        <div v-if="loading" class="section-card__skeleton"></div>
        <div v-else class="section-card__body">
          <div class="stat-grid">
            <div class="stat-item">
              <div class="stat-item__value" style="color:#10b981">{{ freshness.fresh }}</div>
              <div class="stat-item__label">3天内</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#f59e0b">{{ freshness.aging }}</div>
              <div class="stat-item__label">4-7天</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#ef4444">{{ freshness.stale }}</div>
              <div class="stat-item__label">8-30天</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#dc2626">{{ freshness.veryStale }}</div>
              <div class="stat-item__label">30天以上</div>
            </div>
          </div>
          <!-- 最早/最晚两个时间点必须显示：只给"各档计数"回答不了
               "最新的一条是哪天采的"这种最常被问的问题。
               这两个是**采集时间**（我们什么时候采到的），不是"行什么时候被写过"。 -->
          <div class="freshness-foot">
            <span>最早采集 {{ fmt(freshness.oldestCollectedAt) }}</span>
            <span>最新采集 {{ fmt(freshness.latestCollectedAt) }}</span>
            <span v-if="freshness.unknown" class="freshness-unknown">
              {{ freshness.unknown }} 条时间缺失
            </span>
          </div>
        </div>
      </div>

      <div class="section-card">
        <div class="section-card__title">
          <span class="section-card__dot" style="background:#8b5cf6"></span>
          数据来源分布
        </div>
        <div v-if="loading" class="section-card__skeleton"></div>
        <div v-else class="section-card__body">
          <div class="stat-grid">
            <div v-for="s in freshness.bySource || []" :key="s.source" class="stat-item">
              <div class="stat-item__value" style="color:#8b5cf6">{{ s.count }}</div>
              <div class="stat-item__label">{{ s.source }}</div>
            </div>
            <!-- 只有一个来源时不隐藏，如实显示 —— 隐藏等于假装多源已经打通 -->
            <div v-if="!(freshness.bySource || []).length" class="stat-item">
              <div class="stat-item__value">—</div>
              <div class="stat-item__label">暂无数据</div>
            </div>
          </div>
          <div class="freshness-foot">
            <span>共 {{ freshness.total }} 条在招岗位</span>
          </div>
        </div>
      </div>
    </div>

    <!-- 图表区 -->
    <div class="dashboard__charts">
      <el-card class="chart-card" shadow="never">
        <template #header>
          <div class="chart-card__header">
            <span class="chart-card__title">采集与解析趋势</span>
            <div class="chart-tabs">
              <span
                v-for="tab in [{label:'7天',val:7},{label:'30天',val:30},{label:'全部',val:365}]"
                :key="tab.val"
                :class="['chart-tab', { 'chart-tab--active': chartDays === tab.val }]"
                @click="chartDays = tab.val"
              >{{ tab.label }}</span>
            </div>
          </div>
        </template>
        <div v-if="loading" class="chart-placeholder">
          <el-icon class="is-loading" :size="28" color="#d4d4d4"><Loading /></el-icon>
        </div>
        <div v-else ref="trendRef" class="chart"></div>
      </el-card>

      <el-card class="chart-card" shadow="never">
        <template #header>
          <div class="chart-card__header">
            <span class="chart-card__title">岗位类型分布</span>
            <el-tag size="small" type="info">当前在招</el-tag>
          </div>
        </template>
        <div v-if="loading" class="chart-placeholder">
          <el-icon class="is-loading" :size="28" color="#d4d4d4"><Loading /></el-icon>
        </div>
        <div v-else ref="jobTypeRef" class="chart"></div>
      </el-card>
    </div>

    <!-- 告警区 -->
    <div class="dashboard__alerts" v-if="!loading && alerts.length">
      <div class="alerts-title">数据动态</div>
      <div class="alerts-list">
        <div
          v-for="(alert, i) in alerts"
          :key="i"
          class="alert-item"
          :class="`alert-item--${alert.type}`"
        >
          <el-icon :size="14" class="alert-item__icon">
            <CircleCloseFilled v-if="alert.type === 'error'" />
            <WarningFilled v-else-if="alert.type === 'warning'" />
            <CircleCheckFilled v-else />
          </el-icon>
          <span class="alert-item__msg">{{ alert.msg }}</span>
          <span class="alert-item__time">{{ alert.time }}</span>
        </div>
      </div>
    </div>

    <!-- 导入弹窗 -->
    <el-dialog v-model="showImport" title="导入爬取数据" width="640px" :close-on-click-modal="false">
      <p style="margin:0 0 8px;color:#78716c;font-size:13px;">粘贴爬虫输出的 JSON 数据（支持混合命令行输出的文本）</p>
      <el-input
        v-model="importText"
        type="textarea"
        :rows="14"
        placeholder='[{"title":"Java开发工程师","company":"某公司",...}]'
      />
      <template #footer>
        <el-button @click="showImport = false">取消</el-button>
        <el-button type="primary" :loading="importing" @click="submitImport">提交清洗</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.dashboard {
  max-width: 1200px;
}

.dashboard__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 24px;
}

.dashboard__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.dashboard__subtitle {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.import-btn {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 20px;
  background: #f97316;
  color: white;
  border: none;
  border-radius: 8px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
  white-space: nowrap;
  flex-shrink: 0;
}

.import-btn:hover {
  background: #ea580c;
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.3);
}

.import-btn:active {
  transform: translateY(0) scale(0.98);
}

.import-btn:disabled {
  opacity: 0.65;
  cursor: not-allowed;
  transform: none;
}

.dashboard__section {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px;
  margin-bottom: 16px;
}

.section-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 18px 20px;
}

/* T23/P0：新鲜度卡片脚注（最早/最新采集时间） */
.freshness-foot {
  display: flex;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid #f5f5f4;
  font-size: 12px;
  color: #a8a29e;
}
.freshness-unknown { color: #b45309; }

.section-card__title {
  font-size: 14px;
  font-weight: 600;
  color: #44403c;
  margin-bottom: 14px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.section-card__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}

.section-card__skeleton {
  height: 72px;
  background: linear-gradient(90deg, #f5f5f4 25%, #e7e5e4 50%, #f5f5f4 75%);
  background-size: 200% 100%;
  animation: shimmer 1.5s infinite;
  border-radius: 6px;
}

@keyframes shimmer {
  0% { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 12px;
}

.stat-item {
  text-align: center;
}

.stat-item__value {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.stat-item__label {
  font-size: 12px;
  color: #a8a29e;
  margin-top: 2px;
}

.dashboard__charts {
  display: grid;
  grid-template-columns: 3fr 2fr;
  gap: 16px;
  margin-top: 24px;
}

.chart-card {
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  background: #ffffff;
}

:deep(.el-card__header) {
  padding: 14px 20px;
  border-bottom: 1px solid #f5f5f4;
}

.chart-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.chart-card__title {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.chart-tabs {
  display: flex;
  gap: 4px;
}

.chart-tab {
  padding: 4px 12px;
  font-size: 12px;
  border-radius: 6px;
  cursor: pointer;
  color: #78716c;
  background: #f5f5f4;
  transition: all 0.2s;
  user-select: none;
}

.chart-tab:hover {
  background: #e7e5e4;
}

.chart-tab--active {
  background: #3b82f6;
  color: #fff;
}

.chart {
  height: 240px;
  width: 100%;
}

.chart-placeholder {
  height: 240px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.dashboard__alerts {
  margin-top: 24px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 16px 20px;
}

.alerts-title {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
  margin-bottom: 12px;
}

.alerts-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.alert-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  padding: 8px 12px;
  border-radius: 6px;
}

.alert-item--error {
  background: rgba(239, 68, 68, 0.06);
  color: #dc2626;
}
.alert-item--warning {
  background: rgba(245, 158, 11, 0.06);
  color: #d97706;
}
.alert-item--info {
  background: rgba(59, 130, 246, 0.06);
  color: #2563eb;
}

.alert-item__msg {
  flex: 1;
}

.alert-item__time {
  font-size: 12px;
  opacity: 0.6;
  flex-shrink: 0;
}

@media (max-width: 1024px) {
  .dashboard__section {
    grid-template-columns: 1fr;
  }
  .dashboard__charts {
    grid-template-columns: 1fr;
  }
}
</style>
