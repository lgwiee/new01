<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { Search, RefreshRight, Delete, View } from '@element-plus/icons-vue'
import { getJobManageList, deleteJob, updateJobStatus } from '@/api/admin'
import { getJobDetail, getJobCredibility, getRefreshCandidates, buildRefreshPlan, verifyJobCompany } from '@/api/job'
import CompanyVerifyPanel from '@/components/business/CompanyVerifyPanel.vue'
// T190: 来源全称 + 配色统一到 utils/jobDisplay.js
import { SOURCE_META, sourceLabelForManage as sourceLabel, sourceTagColor } from '@/utils/jobDisplay'

const loading = ref(false)
const search = ref('')
const statusFilter = ref('')
/**
 * T78 ④-3：来源筛选。
 *
 * <p>后端 {@code adminList} 在 T78 之前**忽略**了这个参数（R4-4），传了也不生效；
 * 本单补上之后，"只看用户投稿（待审队列）"才真的成立。
 */
const sourceFilter = ref('')
/**
 * T107：只看「有用户标注」的岗位。
 *
 * <p>它筛的是"在 job_offline_report 里出现过"，<b>不看标注状态</b> ——
 * 已经被确认下架的也要能查到，否则"我确认过的那些到底是哪些"就查不出来了。
 */
const hasReportFilter = ref('')
/** T107：排序方式。'' = 原排序（采集时间倒序）；'reportCount' = 按标注数倒序。 */
const sortBy = ref('')
const currentPage = ref(1)
const pageSize = ref(10)
const total = ref(0)

const tableData = ref([])

// 详情弹窗
const detailVisible = ref(false)
const selectedJob = ref(null)
const detailLoading = ref(false)

// ==================== T29：企业主体核验 ====================
// 三条自我约束：
//  ① **按公司名缓存**，不按岗位。同一家公司挂了 8 个岗位，核验一次就够了 ——
//     按岗位各查一遍是把额度乘以 8，纯浪费。
//  ② **列表首屏只读缓存**（GET /job/{id}/credibility），不触发任何额度消耗。
//     想看状态是一回事，真的去查是另一回事，两者不能混在一次页面加载里。
//  ③ **没有"全选批量核验"**。批量入口一旦存在，误点一次就是十几家的额度。
//     工单明确禁止，这里连按钮都不给。

/** companyName -> CompanyVerification。跨行共享，切页不失效。 */
const cvByCompany = ref({})
const cvLoading = ref(false)
/** 正在核验的行（按 jobId），用于行内按钮 loading */
const verifyingId = ref(null)

function cvOf(row) {
  return row?.company ? cvByCompany.value[row.company] : null
}

function cvLabel(row) {
  const v = cvOf(row)
  if (!v) return cvLoading.value ? '读取中' : '未核验'
  return v.statusLabel || '未核验'
}

/** 结论码 -> 配色，含义与求职端保持一致，不另起一套。 */
const CV_TAG_CLASS = {
  UNCHECKED: 'cv-cell__tag--idle',
  VERIFIED: 'cv-cell__tag--ok',
  STAFFING: 'cv-cell__tag--staffing',
  ABNORMAL: 'cv-cell__tag--bad',
  NOT_FOUND: 'cv-cell__tag--missing',
  UNKNOWN: 'cv-cell__tag--unknown'
}

function cvTagClass(row) {
  const v = cvOf(row)
  if (!v || v.status === 'UNCHECKED') return 'cv-cell__tag--idle'
  return CV_TAG_CLASS[v.status] || 'cv-cell__tag--idle'
}

/**
 * 补齐当前页的核验状态。按公司名去重后并发拉取 —— 
 * 这是**只读缓存**的请求，不会调用外部工具。
 */
async function loadVerificationForPage(rows) {
  const names = [...new Set(rows.map((r) => r.company).filter(Boolean))].filter(
    (n) => cvByCompany.value[n] === undefined
  )
  if (!names.length) return

  cvLoading.value = true
  const queue = [...names]
  const jobIdOf = (name) => rows.find((r) => r.company === name)?.id

  // 并发 4：接口本身很轻（纯读缓存），但没必要把整页请求一次性打出去
  const workers = Array.from({ length: Math.min(4, queue.length) }, async () => {
    while (queue.length) {
      const name = queue.shift()
      const id = jobIdOf(name)
      let v = null
      try {
        const res = await getJobCredibility(id)
        v = res?.data?.companyVerification || null
      } catch {
        v = null // 拿不到就是"未核验"，绝不编一个状态出来
      }
      cvByCompany.value = { ...cvByCompany.value, [name]: v }
    }
  })
  await Promise.all(workers)
  cvLoading.value = false
}

/** 单行核验。有缓存时 0 次调用，没有缓存才会真的消耗额度 —— 所以要先问一遍。 */
async function handleVerifyCompany(row) {
  if (!row.company || verifyingId.value) return
  const known = cvOf(row)
  const hasRecord = known && known.status && known.status !== 'UNCHECKED'

  try {
    await ElMessageBox.confirm(
      hasRecord
        ? `「${row.company}」已有核验记录，本次先读缓存，命中则不消耗额度。`
        : `将核验「${row.company}」在工商登记库中的主体信息，会消耗天眼AI 账号额度。`,
      '核验企业主体',
      { confirmButtonText: '确认核验', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }

  verifyingId.value = row.id
  try {
    const res = await verifyJobCompany(row.id, false)
    const v = res?.data || null
    cvByCompany.value = { ...cvByCompany.value, [row.company]: v }
    if (v?.fromCache) {
      ElMessage.success('已从缓存取出结果，本次未消耗额度')
    } else if (v?.status === 'UNKNOWN') {
      // 无凭证 / 额度用尽 / 超时。原样转述原因，不美化成"未核验"
      ElMessage.warning(v?.note || '本次未能完成核验')
    } else {
      ElMessage.success(`核验完成：${v?.statusLabel || ''}`)
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || e?.message || '核验请求失败')
  } finally {
    verifyingId.value = null
  }
}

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
      status: statusFilter.value !== '' ? parseInt(statusFilter.value) : undefined,
      // T78 ④-3：来源精确匹配（空值不传 ⇒ 后端不拼条件，行为与改前一致）
      source: sourceFilter.value || undefined,
      // T107：只看有用户标注的岗位（空值不传 ⇒ 后端不拼条件）
      hasReport: hasReportFilter.value === '1' ? true : undefined,
      // T107：按标注数排序（只在点了表头排序时传；不传 = 原排序）
      sortBy: sortBy.value || undefined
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
        // T43：这一列绑回 createdAt（采集时间），表头也改回"采集时间"。
        // 中间那段历史（T23 时改绑 updatedAt、表头写"最近更新"）是错的：
        // updated_at 是"行最后被写入的时间"，S6 只回填了两个字段就把 159 行刷成当天，
        // 面板上的"最近更新"因此全是假的新时间。created_at 才是"我们什么时候采到的"。
        crawTime: job.createdAt ? job.createdAt.replace('T', ' ').substring(0, 16) : '',
        firstCrawlTime: job.createdAt ? job.createdAt.replace('T', ' ').substring(0, 16) : '',
        freshnessDays: job.freshnessDays ?? null,
        freshnessLevel: job.freshnessLevel || '',
        // T107：标注数由后端一次 GROUP BY 补上（不是逐行查）；查不到时后端填 0
        reportCount: job.reportCount ?? 0,
        pendingReportCount: job.pendingReportCount ?? 0,
        status: job.status === 1 ? 'open' : 'draft'
      }))
      total.value = res.data.total
      // T29：列表先渲染出来，核验状态再慢慢补 —— 
      // 不 await 是因为它是"只读缓存"的附加信息，不该拖慢首屏。
      loadVerificationForPage(tableData.value)
    }
  } catch (e) {
    // T208：改前这里对任何失败都只弹一句「加载岗位列表失败」，把"请求超时"和"接口真的报错"
    // 压成了同一句话 —— 看到「加载失败」人会去查接口，而实际是**请求根本没等到响应**。
    // 真正的根因是 axios 的 10s 超时早于后端返回（不带筛选时实测 10.2～10.6s），
    // 时间窗已在这个接口上单独放宽到 30s（见 api/admin.js 的 getJobManageList）。
    // 再超时就是真的异常，这时必须把"等了多久"说出来，而不是让人对着空表格猜。
    const isTimeout = e?.code === 'ECONNABORTED' || /timeout/i.test(e?.message || '')
    ElMessage.error(isTimeout
      ? '加载岗位列表超时：接口 30 秒内没有返回，请稍后重试'
      : '加载岗位列表失败')
  } finally {
    loading.value = false
  }
}

/** T23/P0：是否达到"太久没采集"（T43：判据是采集时间，不是 updatedAt） */
function isStale(row) {
  return row.freshnessLevel === 'STALE' || row.freshnessLevel === 'VERY_STALE'
}

/** 详情弹窗里核验完 → 把结果同步回列表那一列，不用手动刷新整页 */
function onPanelUpdated(v) {
  const name = selectedJob.value?.companyName || selectedJob.value?.company
  if (!name) return
  cvByCompany.value = { ...cvByCompany.value, [name]: v }
}

// ==================== T23/P1：待刷新列表与刷新计划 ====================
// 这里只做"看"和"出计划"，不做采集。真正的采集必须走既有链路并受窗口时刻表约束
// —— 把这两件事分开，是为了让风控约束不可能被一次点击绕过。

const REFRESH_REASONS = [
  { value: 'missing_industry', label: '缺行业' },
  { value: 'missing_scale', label: '缺公司规模' },
  // T43：后端 stale 已改成按采集时间判，文案跟着改 —— 说"未更新"会是假的口径
  { value: 'stale', label: '超过 7 天未采集' }
]

const refreshReason = ref('missing_industry')
const refreshLimit = ref(10)
const candidateLoading = ref(false)
const planLoading = ref(false)
const refreshCandidates = ref([])
const refreshPlanText = ref('')

async function loadCandidates() {
  candidateLoading.value = true
  refreshPlanText.value = ''
  try {
    const res = await getRefreshCandidates(refreshReason.value, refreshLimit.value)
    refreshCandidates.value = res?.data || []
    if (!refreshCandidates.value.length) {
      ElMessage.info('没有需要刷新的岗位')
    }
  } catch (e) {
    // 后端对非法 reason / 超限 limit 会报错，这里如实显示，不吞
    ElMessage.error(e?.response?.data?.message || e?.message || '获取刷新候选失败')
    refreshCandidates.value = []
  } finally {
    candidateLoading.value = false
  }
}

async function generatePlan() {
  planLoading.value = true
  try {
    const res = await buildRefreshPlan({
      reason: refreshReason.value,
      limit: refreshLimit.value
    })
    refreshPlanText.value = JSON.stringify(res?.data || {}, null, 2)
    ElMessage.success(`已生成 ${res?.data?.count || 0} 条刷新计划`)
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || e?.message || '生成刷新计划失败')
  } finally {
    planLoading.value = false
  }
}

function copyPlan() {
  if (!refreshPlanText.value) return
  navigator.clipboard?.writeText(refreshPlanText.value)
    .then(() => ElMessage.success('计划已复制到剪贴板'))
    .catch(() => ElMessage.warning('浏览器拒绝了剪贴板访问，请手动选中复制'))
}

function exportPlan() {
  if (!refreshPlanText.value) return
  const blob = new Blob([refreshPlanText.value], { type: 'application/json;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `refresh-plan-${refreshReason.value}-${Date.now()}.json`
  a.click()
  URL.revokeObjectURL(url)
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

// ==================== T107：标注数列的排序 ====================
// 只支持一个维度：标注数。后端 sortBy 只认 'reportCount'（不让前端传任意列名进 ORDER BY，
// 那是一处注入面）。取消排序（order=null）时回到原排序，而不是"保持上一次的排序"。
const handleSortChange = ({ prop, order }) => {
  sortBy.value = prop === 'reportCount' && order === 'descending' ? 'reportCount' : ''
  currentPage.value = 1
  loadData()
}

const hasReportOptions = [
  { label: '全部岗位', value: '' },
  { label: '有用户标注', value: '1' }
]

const handleStatusChange = async (row) => {
  const newStatus = row.status === 'open' ? 0 : 1
  // T78 ④-5：用户投稿的状态切换就是"审核"。同一套按钮、同一个接口
  // （PUT /api/job/{id}/status），只是把提示话说准 —— 后端在状态改完之后
  // 会给投稿人写一条站内通知，管理端这边说"会收到通知"是有依据的。
  const isSubmit = row.source === 'user_submit'

  // ── T222 ④：D 级操作先确认（动作 + 影响范围 + 后果）────────────────────────────
  // 改前这个按钮点一下直接调接口：一次误触就下线一个岗位，求职者端当场看不见，
  // 而"下线"在数据库里是会写 offline_reason/offline_at 的状态变化，不像删除那样有二次确认兜底。
  // 文案风格与 T221 的「确认发送这一条」一致：说清做什么、影响几条、后果是什么，按钮用危险色。
  const actionLabel = newStatus === 1 ? '上线' : '下架'
  const jobName = row.title || '未命名岗位'
  const notify = isSubmit ? '，并会给投稿人发一条站内通知' : ''
  const scopeText = newStatus === 1
    ? `求职者端立即可见${notify}`
    : `求职者端不再展示${notify}，下架原因记为「人工下架」`
  try {
    await ElMessageBox.confirm(
      `将${actionLabel}岗位「${jobName}」（1 条）。${actionLabel}后${scopeText}。确定执行？`,
      `确认${actionLabel}这条岗位`,
      {
        type: 'warning',
        confirmButtonText: `确认${actionLabel}`,
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger'
      }
    )
  } catch {
    return // 用户取消：静默返回，不发请求
  }

  try {
    const res = await updateJobStatus(row.id, newStatus)
    if (res?.code === 200) {
      row.status = newStatus === 1 ? 'open' : 'draft'
      // T102：本地同步下架痕迹，免得"刚点完看不到原因、要刷新才出现"。
      // 值只用于这一行的展示，真正的 reason 由后端写成 manual（本页面不要求填原因）。
      row.offlineReason = newStatus === 1 ? null : 'manual'
      row.offlineAt = newStatus === 1 ? null : new Date().toISOString()
      if (isSubmit) {
        ElMessage.success(newStatus === 1
          ? '投稿已通过并上线，投稿人会收到站内通知'
          : '投稿未通过（或已下架），投稿人会收到站内通知')
      } else {
        ElMessage.success(newStatus === 1 ? '已上线' : '已下线')
      }
    } else {
      // T70 §A-2：原先只有 code===200 才有提示，非 200（业务拒绝）既不提示也不回滚，
      // 按钮点了像没反应。补上失败提示。
      ElMessage.error(res?.message || '状态更新失败')
    }
  } catch {
    ElMessage.error('状态更新失败')
  }
}

const handleDelete = async (row) => {
  // T70 §A-2：原先 user-cancel 与请求失败共用同一个空 catch —— 请求真的失败时
  // 界面毫无反应。这里把"取消"与"失败"分开：取消静默，失败必须提示。
  try {
    await ElMessageBox.confirm('确定删除该岗位吗？删除后不可恢复。', '确认删除', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return // 用户点了取消/关闭，静默返回
  }
  try {
    const res = await deleteJob(row.id)
    if (res?.code === 200) {
      tableData.value = tableData.value.filter(j => j.id !== row.id)
      total.value--
      ElMessage.success('删除成功')
    } else {
      ElMessage.error(res?.message || '删除失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '删除失败')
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

/**
 * 来源筛选项（T78 ④-3）。
 *
 * <p>只列<b>当前真的会出现的来源</b>：{@code SOURCE_META} 里为了"将来接入不用改代码"
 * 预置了 lagou / liepin / 51job，但那三个库里一条都没有 —— 把它们摆进下拉框，
 * 用户点进去只会得到空表格，还以为筛选坏了。
 */
const sourceOptions = [
  { label: '全部来源', value: '' },
  { label: 'BOSS 直聘', value: 'boss' },
  { label: '智联招聘', value: 'zhilian' },
  // T88-J：猎聘渠道已接通（只读检索入库，source=liepin），加入来源筛选
  { label: '猎聘', value: 'liepin' },
  // ↓ 待审队列就在这一项：source=user_submit AND status=0
  { label: '用户投稿', value: 'user_submit' }
]

/**
 * 采集来源的**显示名 + 配色**。
 *
 * <p>⚠️ T72 §4（已实测确认并修复）：这里的键**必须是 {@code job.source} 的值域**
 * （{@code boss} / {@code zhilian}），不能是显示名。
 *
 * <p>改前这张表的键是 {@code 'Boss直聘'} 这类**中文显示名**，而调用处传进来的是
 * {@code row.source}，值域是 {@code boss} / {@code zhilian} ⇒ <b>永远匹配不上、
 * 永远落到默认灰 {@code #a8a29e}</b>。CDP 实测（2026-10-10，/admin/jobs）：
 * 页面上 8 个 .source-tag 的颜色**只有 1 种** {@code rgb(168,162,158)}，
 * 即 8/8 全部走了兜底分支 —— 配色表等于没生效。
 *
 * <p>同一个 bug 还有第二副面孔：表格单元格渲染的是 {@code {{ row.source }}}，
 * 所以用户看到的是小写英文 {@code boss} 而不是「BOSS 直聘」。
 * 这一处一并修掉（{@link sourceLabel}），否则颜色对了、文字还是值域。
 *
 * <p>兜底策略：**不认识的来源**用"原样显示值域 + 灰色"。
 * 不猜、不丢 —— 新接入一个平台时页面会多一个灰色标签提醒我们补这张表，
 * 而不是静默显示成某个已知平台（那才是真的会误导人）。
 */
// T190: SOURCE_META / sourceLabel / sourceTagColor 已收进 utils/jobDisplay.js，
// 用 import alias 保持模板里的调用名不变，显示文案与配色逐字未改。

/**
 * 这条是不是"用户投稿且还没审"（T78 §A：待审 = source='user_submit' AND status=0）。
 *
 * <p>为什么要单独判：{@code job.status=0} 在 T78 之前只有一个含义"已下架"，
 * 现在它<b>同时</b>表示"待审"—— 同一个值两种语义是 0 改表付出的代价（见报告）。
 * 两列一起看才能区分，所以这里把它显式写成一个判定，避免页面上"待审核的投稿"
 * 被显示成"已下线"从而被当成下架岗位忽略掉。
 */
const isPendingSubmit = (row) => row?.source === 'user_submit' && row?.status === 'draft'

/** 状态列的按钮文案：投稿待审时不显示"已下线"，否则管理员会把它当成已处理过的岗位。 */
const statusText = (row) => {
  if (row.status === 'open') return '已上线'
  return isPendingSubmit(row) ? '待审核' : '已下线'
}

/**
 * T102：状态列动作按钮的文案。
 *
 * 这里说的是<b>点下去会发生什么</b>，不是当前状态 —— 标签已经负责显示状态了。
 * 投稿待审的"上线"实质是审核通过，所以单独给它一个更准的词。
 */
const statusActionText = (row) => {
  if (row.status === 'open') return '下架'
  return isPendingSubmit(row) ? '审核通过' : '恢复上线'
}

/**
 * T102：下架原因的中文短标签。
 *
 * 只做展示映射，不参与任何判定 —— 判定的唯一真相是后端写的 offline_reason 原值。
 * 遇到未知值直接显示原值（而不是"未知"），这样后端将来加新原因时前端不用跟着发版。
 */
const offlineReasonLabel = (reason) => ({
  detail_404: '详情 404',
  not_in_list_7d: '7 天未出现',
  manual: '手动下架'
}[reason] || reason)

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
      <!-- T78 ④-3：来源筛选。选「用户投稿」即进入待审队列（配合状态=已下线/待审核）。 -->
      <el-select v-model="sourceFilter" placeholder="来源筛选" clearable class="job-manage__filter" @change="handleSearch">
        <el-option
          v-for="opt in sourceOptions"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>
      <!-- T107：只看有用户标注的岗位（配合下面的「标注数」列使用） -->
      <el-select v-model="hasReportFilter" placeholder="标注筛选" class="job-manage__filter" @change="handleSearch">
        <el-option
          v-for="opt in hasReportOptions"
          :key="opt.value"
          :label="opt.label"
          :value="opt.value"
        />
      </el-select>
      <el-button :icon="RefreshRight" @click="loadData">刷新</el-button>
    </div>

    <!-- T23/P1：待刷新列表。放在表格上方，因为它是行动区（"哪些该刷"），
         而下面的表格是明细区。 -->
    <div class="refresh-panel">
      <div class="refresh-panel__head">
        <h2 class="refresh-panel__title">待刷新</h2>
        <span class="refresh-panel__hint">
          只生成计划，<b>不执行采集</b>。真实采集须走 drip-collect.ps1 链路，并受窗口时刻表约束。
        </span>
      </div>

      <div class="refresh-panel__bar">
        <el-select v-model="refreshReason" class="refresh-panel__select">
          <el-option
            v-for="opt in REFRESH_REASONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-input-number v-model="refreshLimit" :min="1" :max="20" size="default" />
        <el-button :loading="candidateLoading" @click="loadCandidates">查询候选</el-button>
        <el-button type="primary" :loading="planLoading" @click="generatePlan">生成刷新计划</el-button>
        <el-button v-if="refreshPlanText" @click="copyPlan">复制</el-button>
        <el-button v-if="refreshPlanText" @click="exportPlan">导出</el-button>
      </div>

      <el-table
        v-if="refreshCandidates.length"
        v-loading="candidateLoading"
        :data="refreshCandidates"
        size="small"
        style="width: 100%"
      >
        <el-table-column prop="jobId" label="ID" width="70" />
        <el-table-column prop="title" label="岗位" min-width="160" />
        <el-table-column prop="companyName" label="公司" min-width="120" />
        <el-table-column prop="city" label="城市" width="90" />
        <el-table-column label="建议查询词" width="140">
          <template #default="{ row }">
            <span v-if="row.keyword">{{ row.keyword }}</span>
            <!-- 抽不出来就是抽不出来，显示"需人工指定"而不是留空或编一个 -->
            <span v-else class="refresh-none">需人工指定</span>
          </template>
        </el-table-column>
        <el-table-column label="缺失字段" width="160">
          <template #default="{ row }">
            <span v-for="f in row.missingFields" :key="f" class="refresh-field">{{ f }}</span>
          </template>
        </el-table-column>
        <!-- T43：key 与表头都从"距更新"改成"距采集" —— 后端算的是采集时间 -->
        <el-table-column prop="daysSinceCollect" label="距采集" width="90" align="center">
          <template #default="{ row }">
            {{ row.daysSinceCollect === null ? '未知' : row.daysSinceCollect + ' 天' }}
          </template>
        </el-table-column>
      </el-table>

      <el-input
        v-if="refreshPlanText"
        v-model="refreshPlanText"
        type="textarea"
        readonly
        :rows="8"
        class="refresh-panel__plan"
      />
    </div>

    <div class="job-manage__table">
      <!-- T29：把成本口径摆在表格上方。管理员最该知道的是"什么时候会花钱" -->
      <p class="cv-hint">
        主体核验只在你点击「核验」时执行：<b>先读本地缓存，命中则不消耗额度</b>；
        核验结果按公司名共享，同一家公司的多个岗位只算一次。
      </p>
      <el-table
        v-loading="loading"
        :data="tableData"
        stripe
        style="width: 100%"
        :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
        @sort-change="handleSortChange"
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
            <!-- T72 §4：文字也从值域（boss）换成显示名（BOSS 直聘），与颜色同一张表驱动 -->
            <span class="source-tag" :style="{ color: sourceTagColor(row.source), background: sourceTagColor(row.source) + '18' }">
              {{ sourceLabel(row.source) }}
            </span>
          </template>
        </el-table-column>
        <!-- T43：表头与数据都回到"采集时间" createdAt。
             中间那版写"最近更新"绑 updatedAt 是口径错误，详见上面 crawTime 的注释。 -->
        <el-table-column prop="crawTime" label="采集时间" width="150">
          <template #default="{ row }">
            <span>{{ row.crawTime || '未知' }}</span>
            <!-- STALE 及以上加标记。用琥珀色而不是红色：数据旧是我们的采集节奏问题，
                 不是这个岗位有问题。
                 文案必须说"未采集"而不是"未更新" —— 记的是采集时间，说成更新就是撒谎。 -->
            <span v-if="isStale(row)" class="stale-mark" :title="`已 ${row.freshnessDays} 天未重新采集`">
              {{ row.freshnessDays }}天未采集
            </span>
          </template>
        </el-table-column>
        <!-- T29：主体核验列。状态默认取本地缓存（0 次调用），点「核验」才真的去查 -->
        <el-table-column label="主体核验" width="190" align="center">
          <template #default="{ row }">
            <div class="cv-cell">
              <span class="cv-cell__tag" :class="cvTagClass(row)">{{ cvLabel(row) }}</span>
              <el-button
                text
                size="small"
                :disabled="!row.company"
                :loading="verifyingId === row.id"
                @click="handleVerifyCompany(row)"
              >
                核验
              </el-button>
            </div>
          </template>
        </el-table-column>
        <!-- T107：用户标注数。sortable="custom" = 排序交给后端 ——
             前端只能排当前这一页 10 条，翻页就乱；后端按子查询排序才是跨页正确的结果。 -->
        <el-table-column label="标注数" prop="reportCount" width="110" align="center" sortable="custom">
          <template #default="{ row }">
            <span v-if="row.reportCount" class="report-count">
              {{ row.reportCount }} 次
              <em v-if="row.pendingReportCount" class="report-count__pending">待核 {{ row.pendingReportCount }}</em>
            </span>
            <span v-else class="report-count__none">—</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="150" align="center">
          <template #default="{ row }">
            <!-- T78：投稿待审时文案是「待审核」而不是「已下线」——
                 同一个 status=0 现在有两种含义（待审 / 已下架），
                 照旧显示"已下线"会让待审投稿被当成已处理过的岗位跳过。 -->
            <el-tag
              size="small"
              effect="light"
              class="status-tag"
              :type="row.status === 'open' ? 'success' : (isPendingSubmit(row) ? 'warning' : 'info')"
            >
              {{ statusText(row) }}
            </el-tag>
            <!-- T102：标记只负责"显示状态"，动作单独一个按钮。
                 原来一个按钮既当标签又当开关（点「已上线」其实是下架），
                 文案和行为对不上——下架与恢复必须各自说清。 -->
            <el-button
              text
              size="small"
              class="status-action"
              :type="row.status === 'open' ? 'danger' : 'success'"
              @click="handleStatusChange(row)"
            >
              {{ statusActionText(row) }}
            </el-button>
            <!-- T102：下架原因必须看得见，否则"为什么下架"只能去翻日志。
                 投稿待审与在招都没有 offlineReason，所以这里不会显示。 -->
            <div
              v-if="row.offlineReason"
              class="offline-reason"
              :title="`下架时间：${row.offlineAt ? String(row.offlineAt).replace('T', ' ').substring(0, 19) : '—'}`"
            >
              {{ offlineReasonLabel(row.offlineReason) }}
            </div>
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

              <!-- T29：与求职端共用同一块核验面板，避免两处的展示与措辞各自漂移 -->
              <CompanyVerifyPanel
                v-if="selectedJob?.companyName || selectedJob?.company"
                :job-id="selectedJob.id"
                :company-name="selectedJob.companyName || selectedJob.company"
                :verification="cvOf({ company: selectedJob.companyName || selectedJob.company })"
                @updated="onPanelUpdated"
              />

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
  /* T29 加了一列「主体核验」后，1200px 会把表格挤得贴边，
     这里放宽到 1400px —— 列是给人读的，读不清就等于没有。 */
  max-width: 1400px;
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

/* T23/P0：太久没更新的标记。琥珀色，不用红色 —— 见模板里的注释。 */
.stale-mark {
  display: inline-block;
  margin-left: 6px;
  padding: 0 5px;
  border-radius: 4px;
  font-size: 11px;
  line-height: 17px;
  color: #b45309;
  background: #fef3c7;}

/* T23/P1：待刷新面板 */
.refresh-panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 16px 18px;
  margin-bottom: 16px;
}
.refresh-panel__head {
  display: flex;
  align-items: baseline;
  gap: 12px;
  flex-wrap: wrap;
}
.refresh-panel__title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #292524;
}
.refresh-panel__hint {
  font-size: 12px;
  color: #a8a29e;
}
.refresh-panel__bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin: 12px 0;
}
.refresh-panel__select { width: 150px; }
.refresh-panel__plan { margin-top: 12px; font-family: ui-monospace, Consolas, monospace; }
.refresh-none { color: #b45309; font-size: 12px; }
.refresh-field {
  display: inline-block;
  margin-right: 4px;
  padding: 0 5px;
  border-radius: 4px;
  font-size: 11px;
  line-height: 17px;
  color: #57534e;
  background: #f5f5f4;
}

.job-manage__table {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  overflow: hidden;
}

/* T29：核验列 + 成本提示 */
.cv-hint {
  margin: 0;
  padding: 10px 16px;
  font-size: 12px;
  line-height: 1.7;
  color: #78716c;
  background: #fafaf9;
  border-bottom: 1px solid #f5f5f4;
}

.cv-cell {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.cv-cell__tag {
  display: inline-block;
  padding: 1px 7px;
  border-radius: 4px;
  font-size: 12px;
  line-height: 18px;
  white-space: nowrap;
}

.cv-cell__tag--idle {
  color: #57534e;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}
.cv-cell__tag--ok {
  color: #15803d;
  background: #dcfce7;
  border: 1px solid #86efac;
}
.cv-cell__tag--staffing {
  color: #c2410c;
  background: #ffedd5;
  border: 1px solid #fdba74;
}
.cv-cell__tag--bad {
  color: #b91c1c;
  background: #fee2e2;
  border: 1px solid #fca5a5;
}
.cv-cell__tag--missing {
  color: #a16207;
  background: #fef3c7;
  border: 1px solid #fcd34d;
}
.cv-cell__tag--unknown {
  color: #6b7280;
  background: #f3f4f6;
  border: 1px solid #e5e7eb;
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
/* T102：状态列下方的下架原因小字。
   刻意用小号灰字而不是红色标签：下架是正常运营动作，不是错误。 */
.offline-reason {
  margin-top: 4px;
  font-size: 11px;
  color: #a8a29e;
  line-height: 1.3;
}
/* T102：标签与动作按钮要在 150px 列宽里并排不换行。
   用 inline-flex 而不是直接让 el-button 撑开——el-tag 是 inline-block，
   默认基线对齐会让两者错开半个字。 */
.status-tag {
  vertical-align: middle;
}
.status-action {
  vertical-align: middle;
  margin-left: 2px;
}
/* T107：标注数列。次数是主信息，"待核 N" 是补充——
   两者分开显示，因为"被标过 5 次但都已处理"与"被标 5 次还剩 3 条待办"
   对管理员是完全不同的优先级。 */
.report-count { font-size: 13px; color: #44403c; }
.report-count__pending {
  display: inline-block;
  margin-left: 4px;
  font-style: normal;
  font-size: 11px;
  color: #b45309;
  background: #fffbeb;
  border: 1px solid #fcd34d;
  border-radius: 4px;
  padding: 0 4px;
  line-height: 16px;
}
.report-count__none { color: #d6d3d1; }
</style>
