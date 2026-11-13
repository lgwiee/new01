<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { Search, RefreshRight, WarningFilled } from '@element-plus/icons-vue'
import {
  getOfflineReportList,
  getOfflineReportStats,
  confirmOfflineReport,
  rejectOfflineReport,
  ignoreOfflineReport,
  unbanReportUser
} from '@/api/admin'

/**
 * 管理端「标注核实」队列（T107）。
 *
 * <p>用户标注**不会**直接改岗位状态（一个人点一下就把岗位从全站摘掉，误伤面太大），
 * 它只进这个队列；管理员点「确认下架」才走 T102 的下架链路。
 *
 * <p>三个操作各自说清会发生什么 —— 它们对用户的影响完全不同：
 * <ul>
 *   <li><b>确认下架</b>：岗位 status→0，同岗位其它待核实一并置「重复忽略」，
 *       详情页会显示「该岗位已下架」；</li>
 *   <li><b>驳回</b>：岗位不动。若勾了「判定为恶意」，会计入该用户的连续恶意天数 ——
 *       连续 3 天会发站内提醒并当日禁标，第 4 次永久禁标。这一勾是有后果的，所以单独弹窗确认；</li>
 *   <li><b>忽略重复</b>：这条记录归档，岗位不动、用户不受影响。</li>
 * </ul>
 *
 * <p>排序由后端 SQL 决定（被标注次数 desc、最早标注时间 asc）——
 * 页面不提供"按时间/按次数"切换：优先看被多人标注的是产品口径，
 * 让前端能改排序等于让这个口径变成每个人自己的习惯。
 */

const loading = ref(false)
const rows = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)

const stats = ref({ pending: 0, pendingJobs: 0, todayNew: 0, todayMalicious: 0, bannedUsers: 0 })

// 筛选
const statusFilter = ref('')       // '' = 全部
const sourceFilter = ref('')
const dateRange = ref([])          // [from, to]，'YYYY-MM-DD'
const keyword = ref('')

const statusOptions = [
  { label: '全部状态', value: '' },
  { label: '待核实', value: '0' },
  { label: '已确认下架', value: '1' },
  { label: '已驳回', value: '2' },
  { label: '重复忽略', value: '3' }
]

/**
 * 平台筛选项：只列**库里真的存在**的来源。
 *
 * <p>与 JobManage.vue 的 sourceOptions 同口径：预置的 lagou / 51job 库里一条都没有，
 * 摆进下拉框只会让人点进去得到空表格，然后以为筛选坏了。
 */
const sourceOptions = [
  { label: '全部平台', value: '' },
  { label: 'BOSS 直聘', value: 'boss' },
  { label: '智联招聘', value: 'zhilian' },
  { label: '猎聘', value: 'liepin' },
  { label: '用户投稿', value: 'user_submit' }
]

const SOURCE_LABEL = {
  boss: 'BOSS 直聘',
  zhilian: '智联招聘',
  liepin: '猎聘',
  user_submit: '用户投稿'
}

const STATUS_META = {
  0: { label: '待核实', type: 'warning' },
  1: { label: '已确认下架', type: 'success' },
  2: { label: '已驳回', type: 'info' },
  3: { label: '重复忽略', type: 'info' }
}

/** 原因可能是中文整句（前端提交时合成），也可能是历史/造数留下的原因码。 */
const REASON_LABEL = {
  page_unreachable: '页面打不开',
  filled: '已招满',
  cancelled: '职位取消',
  other: '其它'
}

const reasonText = (reason) => {
  if (!reason) return '未填写'
  return REASON_LABEL[reason] || reason
}

const statusText = (status) => STATUS_META[status]?.label || `未知(${status})`
const statusTagType = (status) => STATUS_META[status]?.type || 'info'
const sourceText = (source) => SOURCE_LABEL[source] || source || '—'

const formatTime = (v) => (v ? String(v).replace('T', ' ').substring(0, 19) : '—')

/** 当前筛选里"待核实"这一项的条数，用于提示（不做前端过滤，只显示统计值）。 */
const pendingHint = computed(() => stats.value.pending)

const loadStats = async () => {
  try {
    const res = await getOfflineReportStats()
    if (res?.code === 200 && res.data) {
      stats.value = res.data
    }
  } catch {
    // 统计失败不影响列表；页面上会显示 0，而不是编一个数字
  }
}

const loadList = async () => {
  loading.value = true
  try {
    const res = await getOfflineReportList({
      status: statusFilter.value === '' ? undefined : parseInt(statusFilter.value),
      source: sourceFilter.value || undefined,
      // 时间范围闭区间：只传 to 时后端会加一天再比较（当天 23:59 也算）
      from: dateRange.value?.[0] || undefined,
      to: dateRange.value?.[1] || undefined,
      keyword: keyword.value || undefined,
      page: page.value,
      size: size.value
    })
    if (res?.code === 200 && res.data) {
      rows.value = res.data.records || []
      total.value = res.data.total || 0
    } else {
      rows.value = []
      total.value = 0
    }
  } catch (e) {
    rows.value = []
    total.value = 0
    ElMessage.error(e?.response?.data?.message || '加载核实队列失败')
  } finally {
    loading.value = false
  }
}

const reload = async () => {
  await Promise.all([loadList(), loadStats()])
}

const handleSearch = () => {
  page.value = 1
  reload()
}

const resetFilters = () => {
  statusFilter.value = ''
  sourceFilter.value = ''
  dateRange.value = []
  keyword.value = ''
  handleSearch()
}

const handlePageChange = (p) => {
  page.value = p
  loadList()
}

onMounted(reload)

// ==================== 三个核实动作 ====================

/** 确认下架：不可逆（岗位从列表/推荐里消失），所以必须二次确认并说清后果。 */
const handleConfirm = async (row) => {
  try {
    await ElMessageBox.confirm(
      `确认「${row.jobTitle || '该岗位'}」已下架？\n`
      + '岗位状态会改为已下架（offline_reason=user_report），同岗位其它待核实记录会一并标为「重复忽略」。',
      '确认下架',
      { confirmButtonText: '确认下架', cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    const res = await confirmOfflineReport(row.id, 'user_report')
    if (res?.code === 200) {
      ElMessage.success('已确认下架，岗位详情页会显示「该岗位已下架」')
      applyRow(res.data)
      loadStats()
    } else {
      ElMessage.error(res?.message || '确认下架失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '确认下架失败')
  }
}

// 驳回弹窗
const rejectVisible = ref(false)
const rejectTarget = ref(null)
const rejectMalicious = ref(false)
const rejectNote = ref('')
const rejecting = ref(false)

const openReject = (row) => {
  rejectTarget.value = row
  rejectMalicious.value = false
  rejectNote.value = ''
  rejectVisible.value = true
}

const submitReject = async () => {
  if (!rejectTarget.value || rejecting.value) return
  rejecting.value = true
  try {
    const res = await rejectOfflineReport(rejectTarget.value.id, {
      malicious: rejectMalicious.value,
      note: rejectNote.value.trim()
    })
    if (res?.code === 200) {
      ElMessage.success(rejectMalicious.value
        ? '已驳回并记为恶意（连续 3 天将通知用户并当日禁标，第 4 次永久限制）'
        : '已驳回')
      applyRow(res.data)
      rejectVisible.value = false
      loadStats()
    } else {
      ElMessage.error(res?.message || '驳回失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '驳回失败')
  } finally {
    rejecting.value = false
  }
}

const handleIgnore = async (row) => {
  try {
    await ElMessageBox.confirm(
      '把这条记为「重复忽略」？岗位状态不会改变，用户也不会受影响。',
      '忽略重复',
      { confirmButtonText: '忽略', cancelButtonText: '取消', type: 'info' }
    )
  } catch {
    return
  }
  try {
    const res = await ignoreOfflineReport(row.id, 'duplicate')
    if (res?.code === 200) {
      ElMessage.success('已忽略')
      applyRow(res.data)
      loadStats()
    } else {
      ElMessage.error(res?.message || '操作失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '操作失败')
  }
}

/** 就地更新一行（用后端返回的最新行），避免整页重载丢掉筛选与页码。 */
const applyRow = (updated) => {
  if (!updated || updated.id == null) return
  const idx = rows.value.findIndex((r) => r.id === updated.id)
  if (idx >= 0) {
    rows.value.splice(idx, 1, updated)
  }
}

// ==================== 解除封禁 ====================

const unbanVisible = ref(false)
const unbanUserId = ref('')
const unbanning = ref(false)

const openUnban = (row) => {
  unbanUserId.value = row?.userId ? String(row.userId) : ''
  unbanVisible.value = true
}

const submitUnban = async () => {
  const id = String(unbanUserId.value || '').trim()
  if (!/^\d+$/.test(id)) {
    ElMessage.warning('请输入数字形式的用户 ID')
    return
  }
  unbanning.value = true
  try {
    const res = await unbanReportUser(Number(id))
    if (res?.code === 200) {
      ElMessage.success(`已解除用户 ${id} 的标注限制`)
      unbanVisible.value = false
      reload()
    } else {
      ElMessage.error(res?.message || '解除失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '解除失败')
  } finally {
    unbanning.value = false
  }
}
</script>

<template>
  <div class="report-queue">
    <div class="report-queue__header">
      <div>
        <h1 class="report-queue__title">标注核实</h1>
        <p class="report-queue__subtitle">
          用户上报的「岗位已下架」在这里核实。<b>用户标注不会直接改岗位状态</b>，只有你点「确认下架」才会下架。
        </p>
      </div>
      <el-button :icon="WarningFilled" @click="openUnban(null)">解除标注封禁</el-button>
    </div>

    <!-- 顶部统计：三个数字对应三件不同的事，不要合成一个"总量" -->
    <div class="stat-cards">
      <div class="stat-card stat-card--pending">
        <div class="stat-card__label">待核实</div>
        <div class="stat-card__value">{{ stats.pending }}</div>
        <div class="stat-card__hint">涉及 {{ stats.pendingJobs }} 个岗位</div>
      </div>
      <div class="stat-card">
        <div class="stat-card__label">今日新增</div>
        <div class="stat-card__value">{{ stats.todayNew }}</div>
        <div class="stat-card__hint">今天用户提交的标注数</div>
      </div>
      <div class="stat-card stat-card--bad">
        <div class="stat-card__label">今日恶意</div>
        <div class="stat-card__value">{{ stats.todayMalicious }}</div>
        <div class="stat-card__hint">今天被判恶意的驳回数</div>
      </div>
      <div class="stat-card">
        <div class="stat-card__label">被限制用户</div>
        <div class="stat-card__value">{{ stats.bannedUsers }}</div>
        <div class="stat-card__hint">当前处于禁标期（含永久）</div>
      </div>
    </div>

    <div class="report-queue__toolbar">
      <el-input
        v-model="keyword"
        placeholder="搜索岗位 / 公司"
        :prefix-icon="Search"
        clearable
        class="report-queue__search"
        @clear="handleSearch"
        @keyup.enter="handleSearch"
      />
      <el-select v-model="statusFilter" class="report-queue__filter" @change="handleSearch">
        <el-option v-for="o in statusOptions" :key="o.value" :label="o.label" :value="o.value" />
      </el-select>
      <el-select v-model="sourceFilter" class="report-queue__filter" @change="handleSearch">
        <el-option v-for="o in sourceOptions" :key="o.value" :label="o.label" :value="o.value" />
      </el-select>
      <el-date-picker
        v-model="dateRange"
        type="daterange"
        value-format="YYYY-MM-DD"
        start-placeholder="开始日期"
        end-placeholder="结束日期"
        class="report-queue__date"
        @change="handleSearch"
      />
      <el-button @click="resetFilters">重置</el-button>
      <el-button :icon="RefreshRight" @click="reload">刷新</el-button>
    </div>

    <!-- 排序口径写在表头旁边：默认顺序不是"最新优先"，而是"被多人标注的优先" -->
    <p class="sort-hint">
      默认排序：<b>被标注次数从多到少</b>，次数相同时<b>最早标注的排前面</b>
      （优先处理被多人举报、且挂得最久的岗位）。当前待核实 {{ pendingHint }} 条。
    </p>

    <el-table
      v-loading="loading"
      :data="rows"
      stripe
      style="width: 100%"
      :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
    >
      <el-table-column label="岗位 / 公司" min-width="220">
        <template #default="{ row }">
          <div class="job-cell">
            <span class="job-cell__title">{{ row.jobTitle || '（岗位已删除）' }}</span>
            <span class="job-cell__company">{{ row.companyName || '—' }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="平台" width="100" align="center">
        <template #default="{ row }">
          <span class="source-tag">{{ sourceText(row.source) }}</span>
        </template>
      </el-table-column>

      <el-table-column label="标注人" width="150">
        <template #default="{ row }">
          <div class="user-cell">
            <span>{{ row.username || `用户#${row.userId}` }}</span>
            <!-- 该用户当前是否被限制：管理员在决定"要不要再判恶意"时，这是必要上下文 -->
            <el-tag v-if="row.userBanned" size="small" type="danger" effect="plain">已限制标注</el-tag>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="原因" min-width="160">
        <template #default="{ row }">
          <span class="reason-text">{{ reasonText(row.reason) }}</span>
        </template>
      </el-table-column>

      <el-table-column label="标注时间" width="160">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>

      <!-- 工单要求的排序依据，直接显示出来：管理员能看到"它为什么排在这里" -->
      <el-table-column label="该岗位被标注" width="120" align="center">
        <template #default="{ row }">
          <span class="count-badge" :class="{ 'count-badge--hot': row.reportedCount >= 3 }">
            {{ row.reportedCount }} 次
          </span>
        </template>
      </el-table-column>

      <el-table-column label="状态" width="150" align="center">
        <template #default="{ row }">
          <el-tag size="small" effect="light" :type="statusTagType(row.status)">
            {{ statusText(row.status) }}
          </el-tag>
          <!-- 岗位当前是否在招：确认下架之后这里会变成"已下架"，是闭环的直接证据 -->
          <div class="job-status-hint">
            {{ row.jobStatus === 1 ? '岗位在招' : '岗位已下架' }}
          </div>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="230" fixed="right" align="center">
        <template #default="{ row }">
          <template v-if="row.status === 0">
            <el-button text size="small" type="success" @click="handleConfirm(row)">确认下架</el-button>
            <el-button text size="small" type="danger" @click="openReject(row)">驳回</el-button>
            <el-button text size="small" @click="handleIgnore(row)">忽略重复</el-button>
          </template>
          <template v-else>
            <!-- 已处理的记录只留"解除该用户封禁"这一个补救动作（工单：申诉不做，但管理员能清） -->
            <el-button v-if="row.userBanned" text size="small" @click="openUnban(row)">解除封禁</el-button>
            <span v-else class="reviewed-text">{{ row.reviewedByUsername || '已处理' }}</span>
          </template>
        </template>
      </el-table-column>

      <template #empty>
        <div class="table-empty">
          <el-icon :size="36" color="#d4d4d4"><Search /></el-icon>
          <p>没有符合条件的标注</p>
        </div>
      </template>
    </el-table>

    <div class="report-queue__pager">
      <el-pagination
        layout="total, prev, pager, next"
        :total="total"
        :current-page="page"
        :page-size="size"
        @current-change="handlePageChange"
      />
    </div>

    <!-- 驳回弹窗：恶意勾选单独解释后果，不给"手滑勾上"留空间 -->
    <el-dialog v-model="rejectVisible" title="驳回这条标注" width="460px">
      <div class="reject-form">
        <p class="reject-form__row">
          岗位：<b>{{ rejectTarget?.jobTitle || '—' }}</b>
          <span class="reject-form__sep">·</span>
          标注人：{{ rejectTarget?.username || `用户#${rejectTarget?.userId}` }}
        </p>
        <el-checkbox v-model="rejectMalicious" class="reject-form__check">
          判定为恶意标注
        </el-checkbox>
        <p class="reject-form__tip">
          勾选后会累计该用户的<b>连续恶意天数</b>：连续 3 天 → 发站内提醒并当天禁止标注；
          连续 4 次 → 永久限制标注功能（可在本页右上角手工解除）。
        </p>
        <el-input v-model="rejectNote" type="textarea" :rows="3" maxlength="100" show-word-limit
                  placeholder="核实备注（可选），例如：岗位详情页正常、在招中" />
      </div>
      <template #footer>
        <el-button @click="rejectVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejecting" @click="submitReject">确认驳回</el-button>
      </template>
    </el-dialog>

    <!-- 解除封禁：申诉入口不做，但管理员要能人工清掉 banned_until -->
    <el-dialog v-model="unbanVisible" title="解除标注封禁" width="420px">
      <p class="reject-form__tip">
        解除后该用户可立即恢复标注（同时会把连续恶意天数归零，避免下次驳回立刻又变永久）。
      </p>
      <el-input v-model="unbanUserId" placeholder="用户 ID（sys_user.id）" />
      <template #footer>
        <el-button @click="unbanVisible = false">取消</el-button>
        <el-button type="primary" :loading="unbanning" @click="submitUnban">确认解除</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped lang="scss">
.report-queue {
  padding: 24px 28px 40px;
}

.report-queue__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.report-queue__title {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 700;
  color: #18181b;
}

.report-queue__subtitle {
  margin: 0;
  font-size: 13px;
  color: #78716c;
  line-height: 1.6;
}

.stat-cards {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.stat-card {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 14px 16px;
}

.stat-card--pending { border-left: 3px solid #f59e0b; }
.stat-card--bad { border-left: 3px solid #dc2626; }

.stat-card__label { font-size: 12px; color: #a8a29e; }
.stat-card__value { font-size: 24px; font-weight: 700; color: #18181b; line-height: 1.4; }
.stat-card__hint { font-size: 11px; color: #b8b2ac; }

.report-queue__toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.report-queue__search { width: 220px; }
.report-queue__filter { width: 140px; }
.report-queue__date { width: 260px; }

.sort-hint {
  margin: 0 0 10px;
  font-size: 12px;
  color: #78716c;
  background: #fafaf9;
  border-left: 3px solid #d6d3d1;
  padding: 8px 12px;
  border-radius: 6px;
}

.job-cell { display: flex; flex-direction: column; gap: 2px; }
.job-cell__title { font-size: 13px; color: #18181b; font-weight: 500; }
.job-cell__company { font-size: 12px; color: #a8a29e; }

.user-cell { display: flex; flex-direction: column; gap: 4px; font-size: 13px; color: #44403c; }

.source-tag {
  display: inline-block;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 11px;
  line-height: 18px;
  color: #57534e;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}

.reason-text { font-size: 13px; color: #44403c; word-break: break-all; }

.count-badge {
  display: inline-block;
  min-width: 48px;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  color: #57534e;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}

/* ≥3 次用琥珀色：这是"被多人标注"的直观提示，也是默认排序的第一依据 */
.count-badge--hot { color: #b45309; background: #fffbeb; border-color: #fcd34d; }

.job-status-hint { font-size: 11px; color: #a8a29e; margin-top: 4px; }
.reviewed-text { font-size: 12px; color: #a8a29e; }

.report-queue__pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}

.table-empty { padding: 24px 0; color: #a8a29e; font-size: 13px; }

.reject-form { display: flex; flex-direction: column; gap: 8px; }
.reject-form__row { margin: 0; font-size: 13px; color: #44403c; }
.reject-form__sep { margin: 0 6px; color: #d6d3d1; }
.reject-form__check { font-size: 13px; }
.reject-form__tip { margin: 0; font-size: 12px; color: #a8a29e; line-height: 1.7; }
</style>
