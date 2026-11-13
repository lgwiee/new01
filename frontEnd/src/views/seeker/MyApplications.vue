<script setup>
/**
 * 我的投递（T16/P3）
 *
 * 两种视图看同一份数据：
 *  - 列表：看"每一条的细节"，适合逐条改状态；
 *  - 看板：看"整条流水线堵在哪一档"，7 档列固定顺序，不会因为某档为空而消失。
 *
 * 状态机的定义**不在这里**：可迁移到哪些状态由后端下发（options.statuses[].nextStates
 * 与每条投递的 nextStates）。前端只负责把允许的按钮画出来，
 * 于是"点了不该点的按钮 → 后端 400 → 用户困惑"这种情况从设计上就不会出现。
 */
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import {
  getApplications,
  createApplication,
  changeApplicationStatus,
  deleteApplication,
  getApplicationHealth,
  getApplicationOptions
} from '@/api/application'

const router = useRouter()

const loading = ref(false)
const errorMsg = ref('')
const successMsg = ref('')

const viewMode = ref('list')
const options = ref({ statuses: [], sources: [], staleThresholdDays: 14 })
const applications = ref([])
const activeStatus = ref('')

const health = ref(null)
const healthLoading = ref(false)

const showAdd = ref(false)
const addForm = reactive({ jobId: '', source: 'MANUAL', note: '' })
const addSubmitting = ref(false)

/** 状态码 → 配色。纯展示，不影响任何判断逻辑。 */
const STATUS_COLORS = {
  PENDING: { bg: '#f5f5f4', fg: '#57534e', dot: '#a8a29e' },
  APPLIED: { bg: '#eff6ff', fg: '#1d4ed8', dot: '#3b82f6' },
  VIEWED: { bg: '#eef2ff', fg: '#4338ca', dot: '#6366f1' },
  INTERVIEWING: { bg: '#fff7ed', fg: '#c2410c', dot: '#f97316' },
  OFFER: { bg: '#ecfdf5', fg: '#047857', dot: '#10b981' },
  REJECTED: { bg: '#fef2f2', fg: '#b91c1c', dot: '#ef4444' },
  IGNORED: { bg: '#f4f4f5', fg: '#71717a', dot: '#d4d4d8' }
}

const colorOf = (code) => STATUS_COLORS[code] || STATUS_COLORS.IGNORED

/** 看板列：始终 7 档，顺序由后端给定 */
const boardColumns = computed(() => options.value.statuses || [])

/** 看板数据：状态码 → 该档的投递 */
const grouped = computed(() => {
  const map = {}
  boardColumns.value.forEach((s) => { map[s.code] = [] })
  applications.value.forEach((app) => {
    const key = app.status
    if (!map[key]) map[key] = []
    map[key].push(app)
  })
  return map
})

const totalCount = computed(() => applications.value.length)

// T190: 这段是死代码（全文件零调用点；表格显示的是后端下发的 row.sourceLabel）。
// 等价实现已收进 utils/jobDisplay.js 的 sourceLabelFromOptions。本单不凭空新增调用，
// 以免改动「来源」列的显示文案。

const formatTime = (value) => value ? String(value).replace('T', ' ').slice(0, 19) : '—'

function flash (msg) {
  successMsg.value = msg
  setTimeout(() => { successMsg.value = '' }, 2500)
}

async function loadOptions () {
  try {
    const res = await getApplicationOptions()
    if (res?.code === 200 && res.data) options.value = res.data
  } catch (e) {
    // 字典拿不到不影响列表展示，静默降级
    console.warn('读取投递字典失败（已降级）:', e)
  }
}

async function loadList () {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await getApplications(activeStatus.value || undefined)
    if (res?.code === 200) {
      applications.value = res.data || []
    } else {
      errorMsg.value = res?.message || '加载投递列表失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '加载投递列表失败，请确认已登录且 match-service 在运行'
  } finally {
    loading.value = false
  }
}

async function loadHealth () {
  healthLoading.value = true
  try {
    const res = await getApplicationHealth()
    if (res?.code === 200) {
      health.value = res.data
    } else {
      errorMsg.value = res?.message || '健康检查失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '健康检查失败'
  } finally {
    healthLoading.value = false
  }
}

async function submitAdd () {
  const jobId = Number(addForm.jobId)
  if (!jobId) {
    // T70 §A-2：这句原来写进页面顶部的 errorMsg，而提交按钮在 el-dialog 里、
    // 遮罩一拉就把顶部提示盖住了 —— 点「加入」等于没有任何反馈。
    // 弹窗内的校验/结果必须用不会被遮罩挡住的 ElMessage 提示。
    ElMessage.warning('请填写岗位 ID')
    return
  }
  addSubmitting.value = true
  try {
    const res = await createApplication({
      jobId,
      source: addForm.source,
      note: addForm.note || null
    })
    if (res?.code === 200) {
      showAdd.value = false
      addForm.jobId = ''
      addForm.note = ''
      flash('已加入投递流水线')
      await loadList()
    } else {
      // 去重就是在这里生效的：后端会回"该岗位已在投递流水线中（投递ID=…）"。
      // 这条信息同样会被弹窗遮罩挡住，所以走 ElMessage 而不是顶部 errorMsg。
      ElMessage.error(res?.message || '添加失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '添加失败')
  } finally {
    addSubmitting.value = false
  }
}

async function applyStatus (app, target) {
  errorMsg.value = ''
  try {
    const res = await changeApplicationStatus(app.id, target)
    if (res?.code === 200) {
      flash(`「${app.jobTitle || '岗位'}」已改为 ${target === app.status ? '原状态' : (res.data?.statusLabel || target)}`)
      await loadList()
    } else {
      // 状态机拒绝：把后端给的原因原样显示（例如"已拒绝 已是终态，不能再改成 面试中"）
      errorMsg.value = res?.message || '状态切换被拒绝'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '状态切换被拒绝'
  }
}

async function removeApp (app) {
  if (!window.confirm(`确定把「${app.jobTitle || app.jobId}」从流水线里删掉吗？`)) return
  errorMsg.value = ''
  try {
    const res = await deleteApplication(app.id)
    if (res?.code === 200) {
      flash('已删除')
      await loadList()
    } else {
      errorMsg.value = res?.message || '删除失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '删除失败'
  }
}

/** 把后端下发的 nextStates（状态码）翻成 {code, label} 供按钮渲染 */
function nextButtonsOf (app) {
  const codes = app.nextStates || []
  return codes
    .map((code) => (options.value.statuses || []).find((s) => s.code === code))
    .filter(Boolean)
}

onMounted(async () => {
  await loadOptions()
  await loadList()
})
</script>

<template>
  <div class="my-applications">
    <header class="page-head">
      <div>
        <h1>我的投递</h1>
        <p class="sub">
          把想投的岗位放进流水线，用状态推进它 —— 共 <b>{{ totalCount }}</b> 条。
        </p>
      </div>
      <div class="head-actions">
        <el-button-group>
          <el-button :type="viewMode === 'list' ? 'primary' : 'default'" @click="viewMode = 'list'">
            列表
          </el-button>
          <el-button :type="viewMode === 'board' ? 'primary' : 'default'" @click="viewMode = 'board'">
            看板
          </el-button>
        </el-button-group>
        <el-button @click="showAdd = true">+ 加入岗位</el-button>
        <el-button :loading="loading" @click="loadList">刷新</el-button>
      </div>
    </header>

    <el-alert v-if="errorMsg" type="error" :closable="true" class="mb" @close="errorMsg = ''">
      <template #title>{{ errorMsg }}</template>
    </el-alert>
    <el-alert v-if="successMsg" type="success" :closable="false" class="mb">
      <template #title>{{ successMsg }}</template>
    </el-alert>

    <!-- ---------- 健康检查 ---------- -->
    <section class="panel">
      <div class="panel-head">
        <div>
          <h2>流水线体检</h2>
          <p class="hint">
            查四件事：同岗位重复投递、状态非法值、超过 {{ options.staleThresholdDays || 14 }} 天没有任何更新、变更时间早于创建时间（并核对投递时间）。
          </p>
        </div>
        <el-button :loading="healthLoading" @click="loadHealth">开始体检</el-button>
      </div>

      <div v-if="health" class="health">
        <el-tag :type="health.healthy ? 'success' : 'warning'" effect="light">
          {{ health.healthy ? '健康' : '有问题' }}
        </el-tag>
        <span class="health-summary">{{ health.summary }}</span>

        <div class="health-grid">
          <div class="health-card">
            <span class="k">同岗位重复投递</span>
            <span class="v" :class="{ bad: health.duplicateCount > 0 }">{{ health.duplicateCount }} 组</span>
            <ul v-if="health.duplicates?.length" class="health-list">
              <li v-for="d in health.duplicates" :key="d.jobId">
                岗位 {{ d.jobId }}「{{ d.jobTitle || '未知岗位' }}」出现 {{ d.occurrences }} 次
                （投递ID：{{ (d.applicationIds || []).join('、') }}）
              </li>
            </ul>
          </div>

          <div class="health-card">
            <span class="k">状态非法值</span>
            <span class="v" :class="{ bad: health.illegalStatusCount > 0 }">{{ health.illegalStatusCount }} 条</span>
            <ul v-if="health.illegalStatuses?.length" class="health-list">
              <li v-for="i in health.illegalStatuses" :key="i.applicationId">
                投递 {{ i.applicationId }} 的状态「{{ i.status }}」不在 7 个合法状态内
              </li>
            </ul>
          </div>

          <div class="health-card">
            <span class="k">超 {{ health.staleThresholdDays }} 天无更新</span>
            <span class="v" :class="{ bad: health.staleCount > 0 }">{{ health.staleCount }} 条</span>
            <ul v-if="health.stale?.length" class="health-list">
              <li v-for="s in health.stale" :key="s.applicationId">
                投递 {{ s.applicationId }}「{{ s.jobTitle || '未知岗位' }}」停在
                {{ s.statusLabel }} 已 {{ s.daysSinceUpdate }} 天
              </li>
            </ul>
          </div>

          <div class="health-card">
            <span class="k">时间线倒置</span>
            <span
              class="v"
              :class="{ bad: (health.changedBeforeCreatedCount || 0) > 0 || (health.appliedBeforeCreatedCount || 0) > 0 }"
            >
              {{ health.changedBeforeCreatedCount || 0 }} 条变更倒置 / {{ health.appliedBeforeCreatedCount || 0 }} 条投递倒置
            </span>
            <ul v-if="health.changedBeforeCreated?.length" class="health-list">
              <li v-for="row in health.changedBeforeCreated" :key="`changed-${row.applicationId}`">
                投递 {{ row.applicationId }}「{{ row.jobTitle || '未知岗位' }}」：{{ row.issueLabel }}
                {{ row.daysBeforeCreated }} 天（创建 {{ formatTime(row.createdAt) }}，变更 {{ formatTime(row.statusChangedAt) }}）
              </li>
            </ul>
            <ul v-if="health.appliedBeforeCreated?.length" class="health-list">
              <li v-for="row in health.appliedBeforeCreated" :key="`applied-${row.applicationId}`">
                投递 {{ row.applicationId }}「{{ row.jobTitle || '未知岗位' }}」：{{ row.issueLabel }}
                {{ row.daysBeforeCreated }} 天（创建 {{ formatTime(row.createdAt) }}，投递 {{ formatTime(row.appliedAt) }}）
              </li>
            </ul>
          </div>
        </div>
      </div>
      <p v-else class="hint">还没体检。点右上角按钮跑一次。</p>
    </section>

    <!-- ---------- 状态筛选 ---------- -->
    <div class="filters">
      <button
        class="chip"
        :class="{ active: activeStatus === '' }"
        @click="activeStatus = ''; loadList()"
      >全部</button>
      <button
        v-for="s in boardColumns"
        :key="s.code"
        class="chip"
        :class="{ active: activeStatus === s.code }"
        @click="activeStatus = s.code; loadList()"
      >{{ s.label }}</button>
    </div>

    <!-- ---------- 列表视图 ---------- -->
    <section v-if="viewMode === 'list'" class="panel">
      <el-table v-loading="loading" :data="applications" style="width: 100%" empty-text="还没有投递，先点「加入岗位」">
        <el-table-column label="岗位" min-width="220">
          <template #default="{ row }">
            <div class="job-cell">
              <span class="job-title">{{ row.jobTitle || `岗位 ${row.jobId}` }}</span>
              <span class="job-sub">{{ row.companyName || '—' }} · {{ row.city || '—' }} · {{ row.salaryRange || '—' }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <span class="status-pill" :style="{ background: colorOf(row.status).bg, color: colorOf(row.status).fg }">
              <i class="dot" :style="{ background: colorOf(row.status).dot }"></i>
              {{ row.statusLabel }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="停留" width="90">
          <template #default="{ row }">
            <span :class="{ warn: row.daysSinceUpdate > 14 && !row.terminal }">{{ row.daysSinceUpdate }} 天</span>
          </template>
        </el-table-column>

        <el-table-column label="来源" width="100">
          <template #default="{ row }">{{ row.sourceLabel }}</template>
        </el-table-column>

        <el-table-column label="推进" min-width="260">
          <template #default="{ row }">
            <span v-if="row.terminal" class="hint">终态，不可再改</span>
            <template v-else>
              <el-button
                v-for="n in nextButtonsOf(row)"
                :key="n.code"
                size="small"
                @click="applyStatus(row, n.code)"
              >{{ n.label }}</el-button>
            </template>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button size="small" type="danger" text @click="removeApp(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <!-- ---------- 看板视图 ---------- -->
    <section v-else class="board">
      <div v-for="col in boardColumns" :key="col.code" class="column">
        <div class="column-head" :style="{ borderTopColor: colorOf(col.code).dot }">
          <span class="column-title">{{ col.label }}</span>
          <span class="column-count">{{ (grouped[col.code] || []).length }}</span>
        </div>
        <div class="column-body">
          <div v-for="app in grouped[col.code]" :key="app.id" class="card">
            <div class="card-title">{{ app.jobTitle || `岗位 ${app.jobId}` }}</div>
            <div class="card-sub">{{ app.companyName || '—' }}</div>
            <div class="card-meta">
              <span>{{ app.sourceLabel }}</span>
              <span :class="{ warn: app.daysSinceUpdate > 14 && !app.terminal }">{{ app.daysSinceUpdate }} 天</span>
            </div>
            <div v-if="!app.terminal" class="card-actions">
              <el-button
                v-for="n in nextButtonsOf(app)"
                :key="n.code"
                size="small"
                @click="applyStatus(app, n.code)"
              >{{ n.label }}</el-button>
            </div>
            <div v-else class="card-terminal">终态</div>
          </div>
          <p v-if="!(grouped[col.code] || []).length" class="empty-col">空</p>
        </div>
      </div>
    </section>

    <!-- ---------- 加入岗位 ---------- -->
    <el-dialog v-model="showAdd" title="把岗位加入投递流水线" width="440px">
      <el-form label-width="80px">
        <el-form-item label="岗位 ID">
          <el-input v-model="addForm.jobId" placeholder="例如 1（可先在职位列表里找到 ID）" />
        </el-form-item>
        <el-form-item label="来源">
          <el-select v-model="addForm.source" style="width: 100%">
            <el-option
              v-for="s in options.sources"
              :key="s.code"
              :label="s.label"
              :value="s.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="addForm.note" type="textarea" :rows="2" placeholder="可选，例如「3 月 5 日二面」" />
        </el-form-item>
      </el-form>
      <p class="hint">
        加入后状态是「待投递」。同一个岗位只能有一条 —— 重复添加会被拒绝，
        这是流水线去重的第一层。
      </p>
      <template #footer>
        <el-button @click="showAdd = false">取消</el-button>
        <el-button type="primary" :loading="addSubmitting" @click="submitAdd">加入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.my-applications {
  max-width: 1200px;
  margin: 0 auto;
  /* T71 §B：32px → 96px。导航栏是 position:fixed（底边 64/65px），
     原先这个上内边距只有 32px ⇒ 标题「我的投递」的 top=32 被盖住 33px（实测）。
     96px 与 JobList.vue 的 .page-header 取同一个值，不新造数值。 */
  padding: 96px 24px 64px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}

.page-head h1 {
  font-size: 26px;
  color: #18181b;
  margin: 0 0 6px;
}

.sub {
  color: #57534e;
  font-size: 14px;
  margin: 0;
}

.head-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.mb {
  margin-bottom: 16px;
}

.panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px;
  margin-bottom: 20px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.04);
}

.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
}

.panel-head h2 {
  font-size: 16px;
  margin: 0 0 4px;
  color: #18181b;
}

.hint {
  color: #a8a29e;
  font-size: 13px;
  margin: 0;
}

.health {
  margin-top: 16px;
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.health-summary {
  color: #57534e;
  font-size: 14px;
}

.health-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
  width: 100%;
  margin-top: 12px;
}

.health-card {
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  background: #fafaf9;
}

.health-card .k {
  font-size: 12px;
  color: #a8a29e;
}

.health-card .v {
  font-size: 18px;
  font-weight: 600;
  color: #18181b;
}

.health-card .v.bad {
  color: #ea580c;
}

.health-list {
  margin: 4px 0 0;
  padding-left: 18px;
  font-size: 12px;
  color: #57534e;
  line-height: 1.7;
}

.filters {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.chip {
  border: 1px solid #e7e5e4;
  background: #ffffff;
  color: #57534e;
  border-radius: 9999px;
  padding: 6px 14px;
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.chip:hover {
  border-color: #d6d3d1;
}

.chip.active {
  background: #f97316;
  border-color: #f97316;
  color: #fff;
}

.job-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.job-title {
  font-weight: 600;
  color: #18181b;
}

.job-sub {
  font-size: 12px;
  color: #a8a29e;
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: 9999px;
  font-size: 12px;
  font-weight: 500;
}

.status-pill .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
}

.warn {
  color: #ea580c;
  font-weight: 600;
}

.board {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 10px;
  overflow-x: auto;
}

.column {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  min-height: 180px;
}

.column-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-bottom: 1px solid #f5f5f4;
  border-top: 3px solid #e7e5e4;
  border-radius: 12px 12px 0 0;
}

.column-title {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
}

.column-count {
  font-size: 12px;
  color: #a8a29e;
}

.column-body {
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex: 1;
}

.card {
  border: 1px solid #f5f5f4;
  border-radius: 10px;
  padding: 10px;
  background: #fafaf9;
}

.card-title {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  line-height: 1.4;
}

.card-sub {
  font-size: 12px;
  color: #a8a29e;
  margin-top: 2px;
}

.card-meta {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: #a8a29e;
  margin-top: 8px;
}

.card-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 8px;
}

.card-terminal {
  margin-top: 8px;
  font-size: 11px;
  color: #a8a29e;
}

.empty-col {
  font-size: 12px;
  color: #d6d3d1;
  text-align: center;
  margin: 12px 0 0;
}
</style>
