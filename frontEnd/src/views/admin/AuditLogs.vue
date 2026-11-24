<script setup>
/**
 * 管理端「审计日志」（T218）
 *
 * 把 T217 落地到 admin_audit_log 表的危险操作留痕做成可查界面。四条纪律：
 *   1. 筛选不自动请求 —— 输入/选择只改本地表单，必须点「查询」才打接口；
 *   2. 403 是本页的一种**状态**（不是异常）—— 显示本地文案，不跳登录、不白屏；
 *   3. 表格**没有 params 列** —— T217 明确 params 只存不读，接口也不返回；
 *   4. action 下拉选项从接口返回的数据累积去重 —— 不硬编码动作字典，
 *      避免后端新增动作后前端下拉永远选不到。
 */
import { ref, onMounted } from 'vue'
import { Search, RefreshLeft, Document, Lock, WarningFilled } from '@element-plus/icons-vue'
import { getAuditLogs } from '@/api/admin'

const SIZE = 20

// 工单硬要求：D 红 / W 橙 / R 灰；SUCCESS 绿 / FAIL 红 / PARTIAL 橙。
// el-tag 的 danger/warning/info/success 正好一一对应，不用自定义 CSS 硬涂颜色。
const LEVEL_TYPE = { D: 'danger', W: 'warning', R: 'info' }
const RESULT_TYPE = { SUCCESS: 'success', FAIL: 'danger', PARTIAL: 'warning' }
const levelType = (v) => LEVEL_TYPE[v] || 'info'
const resultType = (v) => RESULT_TYPE[v] || 'info'

const form = ref({ action: '', operatorId: '', dateRange: null })
// applied 只在你点「查询」时才同步 —— 这样"输入框在变"和"接口在查"是两件事。
const applied = ref({ action: '', operatorId: '', from: '', to: '' })

const actionOptions = ref([])
const rows = ref([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const forbidden = ref(false)
const loadFailed = ref(false)

const shortTime = (v) => (v ? String(v).replace('T', ' ').slice(0, 16) : '—')
const fullTime = (v) => (v ? String(v).replace('T', ' ') : '—')

/**
 * T217 §4 的 records 字段清单里**没有 error_msg**，但失败记录确实落了这一列。
 * 两种命名都认：后端按契约补 errorMsg 或按 snake_case 给 error_msg 都能显示。
 * 都没有就显示"无错误信息"，不编造内容。
 */
const errorMsg = (row) => row?.errorMsg || row?.error_msg || ''

/** 选项累积去重：翻页/筛选后新出现的动作并进来，已出现的不会因筛选结果变少而消失。 */
function collectActions (records) {
  const set = new Set(actionOptions.value)
  for (const r of records) {
    if (r.action) set.add(r.action)
  }
  actionOptions.value = [...set].sort()
}

/** 空值不传，避免后端把 '' 当成有效筛选（尤其 from/to 传空串可能被当成 1970-01-01）。 */
function buildParams () {
  const a = applied.value
  const params = { page: page.value, size: SIZE }
  if (a.action) params.action = a.action
  if (a.operatorId) params.operatorId = a.operatorId
  if (a.from) params.from = a.from
  if (a.to) params.to = a.to
  return params
}

async function load () {
  loading.value = true
  forbidden.value = false
  loadFailed.value = false
  try {
    const res = await getAuditLogs(buildParams())

    // 口径①：业务码 403（HTTP 200+code=403 的老服务，或 HTTP 403 带 body.code
    // 被 request.js 拦截器 resolve 出来的 payload）。
    if (res?.code === 403) {
      forbidden.value = true
      rows.value = []
      total.value = 0
      return
    }
    if (res?.code !== 200) {
      loadFailed.value = true
      rows.value = []
      total.value = 0
      return
    }

    // 兼容两种返回：{code:200,data:{records,...}} 与本单契约写的裸 {records,...}。
    // 联调时后端是哪一种都能跑，不必等 T217 改口。
    const data = res.data && typeof res.data === 'object' ? res.data : res
    rows.value = Array.isArray(data.records) ? data.records : []
    total.value = data.total ?? rows.value.length
    collectActions(rows.value)
  } catch (err) {
    // 口径②：真 HTTP 403 且响应体不带业务码 —— request.js 会 reject 到这里。
    // 这两路缺一路，403 就会掉进"加载失败"，验收③会看到错误文案。
    if (err?.response?.status === 403 || err?.response?.data?.code === 403) {
      forbidden.value = true
    } else {
      loadFailed.value = true
    }
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function handleSearch () {
  const f = form.value
  applied.value = {
    action: f.action || '',
    operatorId: (f.operatorId || '').trim(),
    from: f.dateRange?.[0] || '',
    to: f.dateRange?.[1] || ''
  }
  page.value = 1
  load()
}

function handleReset () {
  form.value = { action: '', operatorId: '', dateRange: null }
  applied.value = { action: '', operatorId: '', from: '', to: '' }
  page.value = 1
  // 工单：筛选变化不自动请求 —— 重置只清条件，必须再点「查询」才发请求。
  // 所以这里刻意不调 load()，表格保留上次查询结果，直到用户主动点查询。
}

function handlePageChange (p) {
  page.value = p
  load()
}

onMounted(load)
</script>

<template>
  <div class="audit-logs">
    <header class="audit-logs__head">
      <div>
        <h1 class="audit-logs__title">审计日志</h1>
        <p class="audit-logs__sub">
          危险操作留痕：谁、在什么时间、对什么对象做了什么。记录只增不改；参数明细不对外展示。
        </p>
      </div>
      <div v-if="!forbidden && !loadFailed" class="audit-logs__total">
        共 <strong>{{ total }}</strong> 条记录
      </div>
    </header>

    <!-- 403 是本页的一种状态：本地文案，不跳登录、不白屏 -->
    <div v-if="forbidden" class="audit-state audit-state--forbidden">
      <el-icon :size="44" color="#ef4444"><Lock /></el-icon>
      <h2>当前身份无权查看审计日志</h2>
      <p>审计日志仅管理员（role=1）可见。如需查看，请切换为管理员账号。</p>
    </div>

    <!-- 非 403 的接口异常：给重试入口，不把人丢在一片空白上 -->
    <div v-else-if="loadFailed" class="audit-state">
      <el-icon :size="44" color="#a8a29e"><WarningFilled /></el-icon>
      <h2>加载审计日志失败</h2>
      <p>接口暂时不可用，请稍后重试。</p>
      <el-button size="small" type="primary" @click="load">重试</el-button>
    </div>

    <template v-else>
      <div class="audit-logs__filter">
        <el-select
          v-model="form.action"
          placeholder="动作（全部）"
          clearable
          filterable
          class="audit-logs__action"
        >
          <el-option v-for="a in actionOptions" :key="a" :label="a" :value="a" />
        </el-select>
        <el-input
          v-model="form.operatorId"
          placeholder="操作者 ID"
          clearable
          class="audit-logs__operator"
        />
        <el-date-picker
          v-model="form.dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          class="audit-logs__date"
        />
        <el-button type="primary" :icon="Search" :loading="loading" @click="handleSearch">查询</el-button>
        <el-button :icon="RefreshLeft" @click="handleReset">重置</el-button>
      </div>

      <div class="audit-logs__table">
        <el-table
          v-loading="loading"
          element-loading-text="正在加载审计日志..."
          :data="rows"
          row-key="id"
          stripe
          style="width: 100%"
          :header-cell-style="{ background: '#fafaf9', color: '#57534e', fontWeight: 600, fontSize: '13px' }"
        >
          <!-- 行展开：完整时间 + error_msg（契约没返回时显示"无错误信息"） -->
          <el-table-column type="expand">
            <template #default="{ row }">
              <div class="audit-expand">
                <div class="audit-expand__item">
                  <span class="audit-expand__label">完整时间</span>
                  <span class="audit-expand__value">{{ fullTime(row.createdAt) }}</span>
                </div>
                <div class="audit-expand__item">
                  <span class="audit-expand__label">错误信息</span>
                  <span
                    class="audit-expand__value"
                    :class="{ 'audit-expand__value--muted': !errorMsg(row) }"
                  >{{ errorMsg(row) || '无错误信息' }}</span>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="时间" min-width="150">
            <template #default="{ row }">{{ shortTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作者" min-width="120">
            <template #default="{ row }">{{ row.operatorName || '—' }}</template>
          </el-table-column>
          <el-table-column label="动作" min-width="200" prop="action" show-overflow-tooltip />
          <el-table-column label="级别" width="90" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="levelType(row.level)" effect="light">{{ row.level || '—' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="目标类型" min-width="160">
            <template #default="{ row }">{{ row.targetType || '—' }}</template>
          </el-table-column>
          <el-table-column label="目标 ID" min-width="110">
            <template #default="{ row }">{{ row.targetId ?? '—' }}</template>
          </el-table-column>
          <el-table-column label="结果" width="120" align="center">
            <template #default="{ row }">
              <el-tag size="small" :type="resultType(row.result)" effect="light">{{ row.result || '—' }}</el-tag>
            </template>
          </el-table-column>
          <!-- 刻意没有 params 列：接口不返回，前端也不展示 -->
          <template #empty>
            <div class="audit-empty">
              <el-icon :size="36" color="#d4d4d4"><Document /></el-icon>
              <p>当前筛选条件下没有审计记录</p>
            </div>
          </template>
        </el-table>
      </div>

      <div class="audit-logs__pager">
        <el-pagination
          v-model:current-page="page"
          :page-size="SIZE"
          :total="total"
          layout="total, prev, pager, next, jumper"
          background
          @current-change="handlePageChange"
        />
      </div>
    </template>
  </div>
</template>

<style scoped>
.audit-logs {
  max-width: 1200px;
}

.audit-logs__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  margin-bottom: 20px;
}

.audit-logs__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 4px;
}

.audit-logs__sub {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
  line-height: 1.6;
}

.audit-logs__total {
  font-size: 14px;
  color: #78716c;
  padding-top: 4px;
  white-space: nowrap;
}

.audit-logs__filter {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
}

.audit-logs__action { width: 220px; }
.audit-logs__operator { width: 180px; }
.audit-logs__date { width: 260px; }

.audit-logs__table {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  overflow: hidden;
}

.audit-logs__pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

.audit-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 48px 0;
}

.audit-empty p {
  margin: 0;
  color: #a8a29e;
  font-size: 14px;
}

.audit-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 360px;
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  gap: 10px;
  text-align: center;
  padding: 32px;
}

.audit-state--forbidden {
  border-color: #fecaca;
  background: #fff7f7;
}

.audit-state h2 {
  margin: 6px 0 0;
  font-size: 18px;
  color: #18181b;
}

.audit-state--forbidden h2 {
  color: #b91c1c;
}

.audit-state p {
  margin: 0;
  font-size: 13px;
  color: #78716c;
  line-height: 1.6;
}

.audit-state .el-button {
  margin-top: 8px;
}

.audit-expand {
  padding: 4px 24px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  background: #fafaf9;
}

.audit-expand__item {
  display: flex;
  gap: 12px;
  font-size: 13px;
  line-height: 1.6;
}

.audit-expand__label {
  flex: 0 0 72px;
  color: #a8a29e;
}

.audit-expand__value {
  color: #3f3f46;
  word-break: break-all;
}

.audit-expand__value--muted {
  color: #a8a29e;
}
</style>
