<script setup>
import { ref, computed, nextTick, onMounted, onBeforeUnmount, watch } from 'vue'
// ───────────────────────────────────────────────────────────────────────────
// T207：ECharts 按需引入（改前 `import * as echarts from 'echarts'` = 1010kB / gzip 334kB）
//
// 本页只有 4 张图，按实际用到的类型精确取：
//   ① 采集与解析趋势  → 两列 bar
//   ② 岗位类型分布    → pie（环形，label 关掉了，所以不需要 LabelLayout）
//   ③ 投递漏斗        → 横向 bar（不是 echarts 的 funnel 形状，原因见 initFunnelChart 注释）
//   ④ 投递趋势        → 4 条 line（smooth）
// 组件侧：grid/xAxis/yAxis 来自 GridComponent，tooltip 来自 TooltipComponent
// （它内部会连带装上 axisPointer，所以漏斗图 tooltip 的 axisPointer:shadow 不用单独引），
// legend 来自 LegendComponent。没引 TitleComponent —— 本页没有 title 配置项。
//
// 少引一个的表现是**图表白屏 / 渲染成空白 div**（控制台报 "Component xxx is used but not imported"），
// 多引一个只是浪费体积。改这里必须回看截图，别只看 DOM 里有没有 canvas。
// ───────────────────────────────────────────────────────────────────────────
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  CanvasRenderer
])
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import {
  WarningFilled,
  CircleCheckFilled,
  CircleCloseFilled,
  Loading,
  Upload
} from '@element-plus/icons-vue'
import {
  ingestJobs,
  getParseSummary,
  getParseStats,
  getCrawlSummary,
  getCrawlStats,
  getJobTypeDistribution,
  getApplicationFunnel,
  getApplicationFunnelTrend,
  getApplicationWeeklyDigest
} from '@/api/admin'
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

// ---- T63：投递漏斗 / 趋势 / 周报 ----
const funnelRef = ref(null)
const funnelTrendRef = ref(null)
let funnelChart = null
let funnelTrendChart = null

// 趋势窗口默认与【后端】保持一致（ApplicationFunnelController 文档：默认 7、上限 90）。
// ⚠️ 不要在前后端各写一个默认窗口 —— 那会产生第二处真相，改一边就静默偏离；要改默认请在【后端】改。
// 注：本演示库的 10 条投递创建于 2026-09-14 / 09-17，7 天窗口内是 0，页面会如实提示
//    「本窗口内 4 个指标全部为 0」，切到 14天 / 30天 即可看到真实曲线。

const funnelDays = ref(7)
const funnelGran = ref('day')

const funnel = ref(null)
const funnelTrend = ref(null)
const digest = ref(null)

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
  // T85-P2：分类一多（实测 9 类）外侧两行标签 + 底部横排图例必然互相压住。
  // 改为「饼图左移 + 右侧垂直图例（名称+数值都在图例里）」：
  // 图例每项独占一行，9 类 × ~22px ≈ 200px < 卡片高 240px，1440/1366 都放得下；
  // 扇区不再画标签，数值细节由 tooltip 兜底。
  const colors = ['#3b82f6', '#10b981', '#f97316', '#8b5cf6', '#06b6d4', '#ec4899', '#84cc16', '#f59e0b', '#6366f1', '#d4d4d4']
  const isEmpty = data.length === 0
  const chartData = isEmpty ? [{ name: '暂无数据', value: 1 }] : data
  chartData.forEach((d, i) => { d.itemStyle = { color: colors[i % colors.length] } })
  // 名称 → 数值映射，图例 formatter 用它把数值带进每一行；占位数据不带数值
  const valueMap = {}
  if (!isEmpty) chartData.forEach(d => { valueMap[d.name] = d.value })
  jobTypeChart.setOption({
    tooltip: {
      trigger: 'item',
      backgroundColor: '#fff',
      borderColor: '#e7e5e4',
      textStyle: { color: '#57534e', fontSize: 13 },
      formatter: '{b}: {c} 个 ({d}%)'
    },
    legend: {
      orient: 'vertical',
      right: 6,
      top: 'middle',
      itemWidth: 10,
      itemHeight: 10,
      itemGap: 8,
      textStyle: { color: '#57534e', fontSize: 12 },
      formatter: (name) => {
        const v = valueMap[name]
        return v === undefined ? name : `${name}  ${v}`
      }
    },
    series: [
      {
        type: 'pie',
        radius: ['48%', '72%'],
        center: ['32%', '50%'],
        itemStyle: { borderRadius: 6, borderColor: '#fff', borderWidth: 2 },
        label: { show: false },
        labelLine: { show: false },
        data: chartData,
        emphasis: {
          scaleSize: 6,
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

/**
 * 漏斗图 —— 这里用的是**横向条形图，不是 echarts 的 funnel 形状**。
 *
 * 为什么：statusFunnel 每一档的 count 是"当前停在这个状态的条数"（存量分布），
 * 不是"经过逐级转化后剩下的条数"。实测 7 档是 1/2/2/1/1/2/1 —— 并不单调递减。
 * 硬套 funnel 形状会画出一张忽宽忽窄的"漏斗"，视觉上暗示了根本不存在的逐级流失，
 * 答辩被问"为什么漏斗第三档比第二档宽"时答不上来。横条图只承诺"这一档有多少条"。
 *
 * 想换成真·漏斗形状的话：把下面 series 的 type 改成 'funnel' 并加 sort:'none'，
 * 但那只是换了画法，数据的存量语义没变，照样会被问。
 */
const initFunnelChart = (stages = []) => {
  if (!funnelRef.value) return
  if (funnelChart) funnelChart.dispose()
  funnelChart = echarts.init(funnelRef.value)

  // 反向：echarts 类目轴 data[0] 在最下面，翻过来才能让"待投递"在最上面
  const list = [...stages].reverse()
  const dwellText = (s) =>
    s.avgHoursInStatus == null ? '该档 0 条，无停留时长' : `${s.avgHoursInStatus} 小时`

  funnelChart.setOption({
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      backgroundColor: '#fff',
      borderColor: '#e7e5e4',
      textStyle: { color: '#57534e', fontSize: 13 },
      formatter: (params) => {
        const s = list[params[0].dataIndex]
        return [
          `<b>${s.label}</b>`,
          `条数：${s.count}（占 ${s.percentage}%）`,
          `平均停留：${dwellText(s)}`,
          `其中已进入面试及以后：${s.interviewReachedCount}`,
          s.terminal ? '终态：不会再流转' : `下一跳：${(s.nextStates || []).join(' / ') || '无'}`
        ].join('<br/>')
      }
    },
    // right 留 90：条形末端的「N 条 · x%」是画在坐标系外的，留窄了会被卡片裁掉（实测踩过）
    grid: { top: 8, right: 90, bottom: 8, left: 8, containLabel: true },
    xAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: '#f5f5f4' } },
      axisLabel: { color: '#78716c', fontSize: 12 }
    },
    yAxis: {
      type: 'category',
      data: list.map(s => s.label),
      axisLine: { lineStyle: { color: '#e7e5e4' } },
      axisTick: { show: false },
      axisLabel: { color: '#78716c', fontSize: 12 }
    },
    series: [
      {
        type: 'bar',
        data: list.map(s => s.count),
        barMaxWidth: 18,
        itemStyle: { color: '#6366f1', borderRadius: [0, 4, 4, 0] },
        label: {
          show: true,
          position: 'right',
          color: '#57534e',
          fontSize: 12,
          formatter: (p) => `${list[p.dataIndex].count} 条 · ${list[p.dataIndex].percentage}%`
        }
      }
    ]
  })
}

/** 趋势图：4 条线，x 轴直接用后端给的 label（后端已处理"按周"时的区间标签）。 */
const initFunnelTrendChart = (points = []) => {
  if (!funnelTrendRef.value) return
  if (funnelTrendChart) funnelTrendChart.dispose()
  funnelTrendChart = echarts.init(funnelTrendRef.value)

  const line = (name, key, color) => ({
    name,
    type: 'line',
    data: points.map(p => p[key] ?? 0),
    itemStyle: { color },
    lineStyle: { width: 2 },
    symbolSize: 5,
    smooth: true
  })

  funnelTrendChart.setOption({
    tooltip: {
      trigger: 'axis',
      backgroundColor: '#fff',
      borderColor: '#e7e5e4',
      textStyle: { color: '#57534e', fontSize: 13 }
    },
    legend: {
      data: ['新增投递', '状态变化', '进面试', '被拒'],
      bottom: 0,
      textStyle: { color: '#78716c', fontSize: 12 }
    },
    // 左右各留 40：boundaryGap:false 时首/尾的 x 轴标签骑在坐标系**两端外侧**，containLabel 管不到它俩。
    // 【T66 像素实测】right:20 → 右端标签的墨迹到达画布最后一列（= 被右边界裁掉）；
    //                right:40 → 右端仍余 14 设备像素，完整。
    // left 30→40 是留余量：本次数据下 left:30 尚未出现缺字（y 轴标签宽度会被 containLabel 预留），
    // 但 T63 报过首字被裁，两端都留够更稳。
    grid: { top: 20, right: 40, bottom: 50, left: 40, containLabel: true },
    xAxis: {
      type: 'category',
      data: points.map(p => p.label),
      boundaryGap: false,
      axisLine: { lineStyle: { color: '#e7e5e4' } },
      axisLabel: { color: '#78716c', fontSize: 12 }
    },
    yAxis: {
      type: 'value',
      minInterval: 1,
      splitLine: { lineStyle: { color: '#f5f5f4' } },
      axisLabel: { color: '#78716c', fontSize: 12 }
    },
    series: [
      line('新增投递', 'newApplications', '#3b82f6'),
      line('状态变化', 'statusChanged', '#8b5cf6'),
      line('进面试', 'interviewReached', '#10b981'),
      line('被拒', 'rejected', '#ef4444')
    ]
  })
}

const loadFunnel = async () => {
  try {
    const r = await getApplicationFunnel()
    funnel.value = (r?.code === 200 && r.data) ? r.data : null
  } catch {
    funnel.value = null
  }
  await nextTick()
  initFunnelChart(funnel.value?.statusFunnel || [])
}

const loadFunnelTrend = async () => {
  try {
    const r = await getApplicationFunnelTrend({ days: funnelDays.value, granularity: funnelGran.value })
    funnelTrend.value = (r?.code === 200 && r.data) ? r.data : null
  } catch {
    funnelTrend.value = null
  }
  await nextTick()
  initFunnelTrendChart(funnelTrend.value?.points || [])
}

const loadDigest = async () => {
  try {
    const r = await getApplicationWeeklyDigest()
    digest.value = (r?.code === 200 && r.data) ? r.data : null
  } catch {
    digest.value = null
  }
}

/** 窗口内 4 个量全是 0 —— 如实提示，而不是让用户对着一张空图猜是不是接口挂了。 */
const funnelTrendEmpty = computed(() => {
  const t = funnelTrend.value
  if (!t) return true
  return !(t.totalNew || t.totalStatusChanged || t.totalInterviewReached || t.totalRejected)
})

/** delta 是【环比差值】，必须带符号；0 就显示 0，不写 +/-。 */
const signed = (n) => (n > 0 ? `+${n}` : String(n ?? 0))
/** passRate 的 delta 是百分点差，不是百分比差，单位要写"个百分点"。 */
const signedPp = (n) => (n > 0 ? `+${n}` : String(n ?? 0))
/** 差值的配色只做视觉区分，不带"红=坏/绿=好"的判断 —— 投递量下降未必是坏事。 */
const dCls = (n) => (n > 0 ? 'delta--up' : n < 0 ? 'delta--down' : 'delta--flat')

const handleResize = () => {
  trendChart?.resize()
  jobTypeChart?.resize()
  funnelChart?.resize()
  funnelTrendChart?.resize()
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

  // T63：投递漏斗 / 趋势 / 周报。
  // 三个接口各自在 load 函数里 try 包住了，任一挂掉只让那一块显示"暂无数据"，
  // 不会把整个大盘拖成白屏。三个并发，不串行等。
  await Promise.all([loadFunnel(), loadFunnelTrend(), loadDigest()])

  window.addEventListener('resize', handleResize)
})

watch(chartDays, (val) => loadTrendChart(val))

// 趋势窗口 / 粒度一变就重新拉。days 越界由后端压到上下限并在 paramNote 里说明，前端不拦。
watch([funnelDays, funnelGran], () => loadFunnelTrend())

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  trendChart?.dispose()
  jobTypeChart?.dispose()
  funnelChart?.dispose()
  funnelTrendChart?.dispose()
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

    <!-- ==========================================================
         T63：投递漏斗 / 趋势 / 周报
         三个接口后端（T60 / commit 594f39b）早已在跑，本单只做前端接入。
         口径文案一律原样展示 —— 答辩被问"这数字怎么来的"时，屏幕上就是答案。
         ========================================================== -->
    <div class="dashboard__funnel">

      <!-- ① 投递漏斗 -->
      <el-card class="chart-card" shadow="never">
        <template #header>
          <div class="chart-card__header">
            <span class="chart-card__title">投递漏斗 · 各状态存量</span>
            <el-tag size="small" type="info">共 {{ funnel?.total ?? 0 }} 条</el-tag>
          </div>
        </template>
        <div v-if="!funnel" class="chart-empty">
          暂无数据：接口未返回数据，或当前身份无权访问 /api/admin/**。
        </div>
        <template v-else>
          <div ref="funnelRef" class="chart chart--funnel"></div>

          <p class="funnel-caveat">
            图上每条是<b>当前停在该状态的条数（存量分布）</b>，<b>不是</b>逐级转化后剩下的量。
            库里只存当前状态、没有状态流转历史，画不出真正的逐级漏斗，
            所以这里用横条图而不是漏斗形状 —— 免得暗示一个并不存在的逐级流失。
          </p>

          <div class="funnel-sub">各来源渠道通过率</div>
          <table class="mini-table">
            <thead>
              <tr>
                <th>来源</th><th>总数</th><th>进面试</th><th>被拒</th><th>进行中</th><th>通过率</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="s in funnel.sourcePassRate || []" :key="s.source">
                <td>{{ s.label }}</td>
                <td>{{ s.total }}</td>
                <td>{{ s.interviewReached }}</td>
                <td>{{ s.rejected }}</td>
                <td>{{ s.inProgress }}</td>
                <td>{{ s.passRate }}%</td>
              </tr>
              <tr v-if="!(funnel.sourcePassRate || []).length">
                <td colspan="6" class="mini-table__empty">暂无数据</td>
              </tr>
            </tbody>
          </table>

          <div class="def-note">
            <div class="def-note__row">
              <span class="def-note__k">通过口径</span>{{ funnel.passDefinition }}
            </div>
            <div class="def-note__row">
              <span class="def-note__k">停留口径</span>{{ funnel.dwellDefinition }}
            </div>
            <div class="def-note__row">
              <span class="def-note__k">原库对照</span>
              <code>GROUP BY status</code> =
              <span v-for="(v, k, i) in (funnel.rawGroupByStatus || {})" :key="k">{{ i ? '、' : '' }}{{ k }}:{{ v }}</span>
              <span v-if="!Object.keys(funnel.rawGroupByStatus || {}).length">（空）</span>
            </div>
            <div
              v-if="Object.keys(funnel.illegalStatusInDb || {}).length"
              class="def-note__row def-note__row--warn"
            >
              <span class="def-note__k">非法状态</span>
              库里出现了不属于 7 个合法状态的值：
              <span v-for="(v, k, i) in funnel.illegalStatusInDb" :key="k">{{ i ? '、' : '' }}{{ k }}:{{ v }}</span>
            </div>
          </div>
        </template>
      </el-card>

      <!-- ② 投递趋势 -->
      <el-card class="chart-card" shadow="never">
        <template #header>
          <div class="chart-card__header">
            <span class="chart-card__title">投递趋势</span>
            <div class="chart-tabs">
              <span
                v-for="d in [7, 14, 30]"
                :key="d"
                :class="['chart-tab', { 'chart-tab--active': funnelDays === d }]"
                @click="funnelDays = d"
              >{{ d }}天</span>
              <span class="chart-tab__sep"></span>
              <span
                v-for="g in [{ l: '按日', v: 'day' }, { l: '按周', v: 'week' }]"
                :key="g.v"
                :class="['chart-tab', { 'chart-tab--active': funnelGran === g.v }]"
                @click="funnelGran = g.v"
              >{{ g.l }}</span>
            </div>
          </div>
        </template>
        <div v-if="!funnelTrend" class="chart-empty">
          暂无数据：接口未返回数据，或当前身份无权访问 /api/admin/**。
        </div>
        <template v-else>
          <div class="funnel-range">
            窗口 {{ funnelTrend.from }} ~ {{ funnelTrend.toExclusive }}（<b>含起不含止</b>）
            · {{ funnelTrend.granularity === 'week' ? '按周' : '按日' }}
            · 时区 {{ funnelTrend.timezone }}
          </div>

          <div class="stat-grid stat-grid--4">
            <div class="stat-item">
              <div class="stat-item__value" style="color:#3b82f6">{{ funnelTrend.totalNew }}</div>
              <div class="stat-item__label">新增投递</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#8b5cf6">{{ funnelTrend.totalStatusChanged }}</div>
              <div class="stat-item__label">状态变化</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#10b981">{{ funnelTrend.totalInterviewReached }}</div>
              <div class="stat-item__label">进面试</div>
            </div>
            <div class="stat-item">
              <div class="stat-item__value" style="color:#ef4444">{{ funnelTrend.totalRejected }}</div>
              <div class="stat-item__label">被拒</div>
            </div>
          </div>

          <div ref="funnelTrendRef" class="chart"></div>

          <!-- 全 0 必须说出来：否则用户分不清"真没数据"和"接口挂了" -->
          <div v-if="funnelTrendEmpty" class="funnel-warn">
            本窗口内 4 个指标全部为 0（这是真实结果，不是接口故障）。
            本演示库的投递都创建于更早的日期 —— 切到「14天」「30天」或「按周」即可看到数据。
            <br>
            其中<b>「按周」不只是换个刻度</b>：为了让第一周不是残周，后端会把窗口起点往前顶到那一周的周一
            （<code>ApplicationFunnelService.trend()</code>），所以<b>实际覆盖的天数会多于你选的天数</b>，
            看起来就像窗口被静默拉长了。真正查了哪一段，以上面那行「窗口 x ~ y（含起不含止）」为准。
          </div>

          <div class="def-note">
            <div class="def-note__row">
              <span class="def-note__k">统计口径</span>{{ funnelTrend.definition }}
            </div>
            <div v-if="funnelTrend.paramNote" class="def-note__row def-note__row--warn">
              <span class="def-note__k">入参说明</span>{{ funnelTrend.paramNote }}
            </div>
          </div>
        </template>
      </el-card>

      <!-- ③ 投递周报 -->
      <el-card class="chart-card" shadow="never">
        <template #header>
          <div class="chart-card__header">
            <span class="chart-card__title">投递周报 · 本周 vs 上周</span>
            <el-tag size="small" type="info">{{ digest?.timezone || '时区未知' }}</el-tag>
          </div>
        </template>
        <div v-if="!digest" class="chart-empty">
          暂无数据：接口未返回数据，或当前身份无权访问 /api/admin/**。
        </div>
        <template v-else>
          <table class="mini-table">
            <thead>
              <tr>
                <th>指标</th>
                <th>本周 {{ digest.thisWeek?.label }}</th>
                <th>上周 {{ digest.lastWeek?.label }}</th>
                <th>环比（本周 − 上周）</th>
              </tr>
            </thead>
            <tbody>
              <tr>
                <td>新增投递</td>
                <td>{{ digest.thisWeek?.newApplications }}</td>
                <td>{{ digest.lastWeek?.newApplications }}</td>
                <td :class="dCls(digest.delta?.newApplications)">{{ signed(digest.delta?.newApplications) }}</td>
              </tr>
              <tr>
                <td>状态变化</td>
                <td>{{ digest.thisWeek?.statusChanged }}</td>
                <td>{{ digest.lastWeek?.statusChanged }}</td>
                <td :class="dCls(digest.delta?.statusChanged)">{{ signed(digest.delta?.statusChanged) }}</td>
              </tr>
              <tr>
                <td>进面试</td>
                <td>{{ digest.thisWeek?.interviewReached }}</td>
                <td>{{ digest.lastWeek?.interviewReached }}</td>
                <td :class="dCls(digest.delta?.interviewReached)">{{ signed(digest.delta?.interviewReached) }}</td>
              </tr>
              <tr>
                <td>已 offer</td>
                <td>{{ digest.thisWeek?.offer }}</td>
                <td>{{ digest.lastWeek?.offer }}</td>
                <td :class="dCls(digest.delta?.offer)">{{ signed(digest.delta?.offer) }}</td>
              </tr>
              <tr>
                <td>被拒</td>
                <td>{{ digest.thisWeek?.rejected }}</td>
                <td>{{ digest.lastWeek?.rejected }}</td>
                <td :class="dCls(digest.delta?.rejected)">{{ signed(digest.delta?.rejected) }}</td>
              </tr>
              <tr>
                <td>转化率</td>
                <td>{{ digest.thisWeek?.passRate }}%</td>
                <td>{{ digest.lastWeek?.passRate }}%</td>
                <td :class="dCls(digest.delta?.passRate)">
                  {{ signedPp(digest.delta?.passRate) }} 个百分点
                </td>
              </tr>
            </tbody>
          </table>

          <!-- 工单 §4.1：delta 是环比差值，不是绝对值 —— 这句必须写在页面上 -->
          <p class="funnel-caveat">
            ⚠️「环比」列是 <b>本周 − 上周 的差值</b>，<b>不是本周的绝对值</b>；
            负值表示比上周少，属正常现象。转化率的环比单位是<b>百分点</b>，不是百分比。
          </p>

          <div class="funnel-sub">各状态两周对照</div>
          <table class="mini-table">
            <thead>
              <tr><th>状态</th><th>本周</th><th>上周</th><th>环比</th></tr>
            </thead>
            <tbody>
              <tr v-for="s in digest.statusBreakdown || []" :key="s.status">
                <td>{{ s.label }}</td>
                <td>{{ s.thisWeek }}</td>
                <td>{{ s.lastWeek }}</td>
                <td :class="dCls(s.delta)">{{ signed(s.delta) }}</td>
              </tr>
              <tr v-if="!(digest.statusBreakdown || []).length">
                <td colspan="4" class="mini-table__empty">暂无数据</td>
              </tr>
            </tbody>
          </table>

          <div class="def-note">
            <div class="def-note__row">
              <span class="def-note__k">周的定义</span>{{ digest.weekDefinition }}
            </div>
            <div class="def-note__row">
              <span class="def-note__k">新增投递</span>{{ digest.newApplicationDefinition }}
            </div>
            <div class="def-note__row">
              <span class="def-note__k">进面试</span>{{ digest.interviewReachedDefinition }}
            </div>
            <div class="def-note__row">
              <span class="def-note__k">转化率</span>{{ digest.conversionDefinition }}
            </div>
            <div class="def-note__row def-note__row--warn">
              <span class="def-note__k">归因限制</span>{{ digest.attributionNote }}
            </div>
          </div>
        </template>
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

/* ---- T63：投递漏斗 / 趋势 / 周报 ---- */
.dashboard__funnel {
  display: flex;
  flex-direction: column;
  gap: 16px;
  margin-top: 24px;
}

/* 漏斗 7 档竖着排，比默认的 240px 高一点才放得下 */
.chart--funnel {
  height: 260px;
}

.chart-empty {
  padding: 40px 0;
  text-align: center;
  font-size: 13px;
  color: #a8a29e;
}

.funnel-sub {
  font-size: 13px;
  font-weight: 600;
  color: #44403c;
  margin: 16px 0 8px;
}

.funnel-range {
  font-size: 12px;
  color: #78716c;
  margin-bottom: 12px;
}

/* 全 0 不能静默：用橙色条明确说"不是故障" */
.funnel-warn {
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: 6px;
  background: rgba(245, 158, 11, 0.08);
  color: #b45309;
  font-size: 12px;
  line-height: 1.6;
}

.funnel-caveat {
  margin: 10px 0 0;
  padding: 8px 12px;
  border-radius: 6px;
  background: #fafaf9;
  border: 1px solid #f5f5f4;
  font-size: 12px;
  line-height: 1.7;
  color: #78716c;
}

.stat-grid--4 {
  grid-template-columns: repeat(4, 1fr);
}

.mini-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.mini-table th,
.mini-table td {
  padding: 7px 10px;
  text-align: right;
  border-bottom: 1px solid #f5f5f4;
  color: #57534e;
}

.mini-table th {
  color: #a8a29e;
  font-weight: 600;
  white-space: nowrap;
}

.mini-table th:first-child,
.mini-table td:first-child {
  text-align: left;
}

.mini-table tbody tr:last-child td {
  border-bottom: none;
}

.mini-table__empty {
  text-align: center !important;
  color: #a8a29e;
}

/* 环比差值：只做视觉区分，不隐含好坏判断 */
.delta--up { color: #2563eb; font-weight: 600; }
.delta--down { color: #d97706; font-weight: 600; }
.delta--flat { color: #a8a29e; }

/* 口径文案块：后端特意把定义写进响应体，前端不许吞掉 */
.def-note {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid #f5f5f4;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.def-note__row {
  font-size: 12px;
  line-height: 1.7;
  color: #78716c;
}

.def-note__row--warn {
  color: #b45309;
}

.def-note__k {
  display: inline-block;
  min-width: 60px;
  margin-right: 8px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f5f5f4;
  color: #57534e;
  font-weight: 600;
  text-align: center;
}

.chart-tab__sep {
  width: 1px;
  align-self: stretch;
  margin: 2px 4px;
  background: #e7e5e4;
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
