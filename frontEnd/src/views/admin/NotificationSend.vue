<script setup>
/**
 * 管理端「通知发放」（T193 §C）
 *
 * 这是后台第一个能主动给用户发通知的入口。三条纪律：
 *   1. **发送范围由服务端按 sys_user 实表解析**，前端传的 userIds 只是选择条件；
 *   2. **发送前二次确认，写明接收人数** —— 人数来自 preview 接口（只算不写），
 *      确认后才调 create，点一下就全员收到的事不允许发生；
 *   3. **定时只存不发**：sendNow=false 落 SCHEDULED，系统没有任何调度器扫它，
 *      要发必须管理员回到这一页点「立即发送」（工单：不要定时群发）。
 */
import { ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import {
  getAnnouncementUsers,
  previewAnnouncement,
  createAnnouncement,
  getAnnouncements,
  sendAnnouncement,
  revokeAnnouncement
} from '@/api/notification'

const DATE_FMT = 'YYYY-MM-DD HH:mm:ss'

const userOptions = ref([])
const rows = ref([])
const loading = ref(false)
const submitting = ref(false)

const emptyForm = () => ({
  scope: 'ALL',
  role: '0',
  userIds: [],
  title: '',
  content: '',
  linkUrl: '',
  validFrom: null,
  validTo: null,
  sendNow: true,
  scheduledAt: null
})
const form = ref(emptyForm())

const SCOPE_LABEL = { ALL: '全部用户', ROLE: '按角色', USERS: '指定用户' }
const STATUS_META = {
  SENT: { label: '已发出', type: 'success' },
  SCHEDULED: { label: '定时未发', type: 'warning' },
  REVOKED: { label: '已撤回', type: 'info' }
}

/** 统一构造请求体：空值不传，避免后端把 '' 当成有效链接/时间。 */
function payload () {
  const f = form.value
  const data = {
    scope: f.scope,
    title: (f.title || '').trim(),
    content: (f.content || '').trim(),
    sendNow: f.sendNow
  }
  if (f.scope === 'ROLE') data.role = f.role
  if (f.scope === 'USERS') data.userIds = f.userIds
  if (f.linkUrl?.trim()) data.linkUrl = f.linkUrl.trim()
  if (f.validFrom) data.validFrom = f.validFrom
  if (f.validTo) data.validTo = f.validTo
  if (!f.sendNow && f.scheduledAt) data.scheduledAt = f.scheduledAt
  return data
}

/** 列表行还原成 preview 请求体（定时公告手动发出时重新算人数用）。 */
function payloadFromRow (row) {
  const data = { scope: row.scope, title: row.title, content: row.content, sendNow: true }
  if (row.scope === 'ROLE') data.role = row.scopeValue
  if (row.scope === 'USERS') {
    data.userIds = String(row.scopeValue || '').split(',').filter(Boolean).map(Number)
  }
  return data
}

function validate () {
  const f = form.value
  if (!f.title.trim()) return '请填标题'
  if (!f.content.trim()) return '请填正文'
  if (f.scope === 'USERS' && !f.userIds.length) return '指定用户发放时至少要选一个用户'
  if (f.validFrom && f.validTo && f.validFrom > f.validTo) return '生效开始时间不能晚于结束时间'
  if (f.linkUrl?.trim() && !f.linkUrl.trim().startsWith('/')) return '跳转链接要填站内相对路径，如 /seeker/jobs?open=318'
  return null
}

async function loadUsers () {
  try {
    const res = await getAnnouncementUsers()
    if (res?.code === 200) userOptions.value = res.data || []
  } catch { userOptions.value = [] }
}

async function loadList () {
  loading.value = true
  try {
    const res = await getAnnouncements()
    rows.value = res?.code === 200 ? (res.data || []) : []
  } catch {
    rows.value = []
  } finally {
    loading.value = false
  }
}

/**
 * 提交前必须二次确认，且确认框里写明确切的接收人数。
 * 人数由 preview 实时算（不落库），confirm 之后才真正 create。
 */
async function submit () {
  const error = validate()
  if (error) { ElMessage.warning(error); return }
  submitting.value = true
  try {
    const preview = await previewAnnouncement(payload())
    if (preview?.code !== 200) {
      ElMessage.error(preview?.message || '预览接收人数失败')
      return
    }
    const count = preview.data?.recipientCount ?? 0
    if (!count) { ElMessage.warning('该范围内没有接收人，请调整发送范围'); return }

    const f = form.value
    const tip = f.sendNow
      ? `本次将把公告「${f.title}」立即发送给 ${count} 位用户，发送后可在列表中撤回。`
      : `本次将把公告「${f.title}」保存为「定时未发」，接收范围共 ${count} 位用户；保存后不会发给任何人。`
    await ElMessageBox.confirm(tip, '发送前二次确认', {
      type: 'warning',
      confirmButtonText: f.sendNow ? `确认发送给 ${count} 人` : '确认保存',
      cancelButtonText: '再想想'
    })

    const res = await createAnnouncement(payload())
    if (res?.code !== 200) {
      ElMessage.error(res?.message || '发送失败')
      return
    }
    const view = res.data || {}
    ElMessage.success(f.sendNow
      ? `已发送：接收 ${view.recipientCount} 人 / 实际写入 ${view.deliveredCount} 行`
      : '已保存为「定时未发」，不会自动发送')
    form.value = emptyForm()
    await loadList()
  } catch (e) {
    // 取消确认会走这里，不当成失败弹错
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e?.response?.data?.message || e?.message || '操作失败')
    }
  } finally {
    submitting.value = false
  }
}

/** 定时公告手动发出：同样先算人数、再确认。 */
async function sendScheduled (row) {
  try {
    const preview = await previewAnnouncement(payloadFromRow(row))
    const count = preview?.code === 200 ? (preview.data?.recipientCount ?? 0) : 0
    if (!count) { ElMessage.warning('该范围内现在没有接收人，未发送'); return }
    await ElMessageBox.confirm(
      `这条定时公告将立即发送给 ${count} 位用户（按当前用户名单重新计算）。确认发送？`,
      '发送前二次确认', { type: 'warning', confirmButtonText: `确认发送给 ${count} 人`, cancelButtonText: '取消' }
    )
    const res = await sendAnnouncement(row.id)
    if (res?.code !== 200) { ElMessage.error(res?.message || '发送失败'); return }
    ElMessage.success(`已发送：接收 ${res.data?.recipientCount} 人 / 写入 ${res.data?.deliveredCount} 行`)
    await loadList()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e?.response?.data?.message || e?.message || '操作失败')
    }
  }
}

async function revoke (row) {
  try {
    await ElMessageBox.confirm(
      `撤回后所有用户端都不再显示「${row.title}」；已写入的 ${row.deliveredCount} 行通知会保留作历史记录，不会被删除。确认撤回？`,
      '撤回公告', { type: 'warning', confirmButtonText: '确认撤回', cancelButtonText: '取消' }
    )
    const res = await revokeAnnouncement(row.id)
    if (res?.code !== 200) { ElMessage.error(res?.message || '撤回失败'); return }
    ElMessage.success('已撤回，用户端不再显示')
    await loadList()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e?.response?.data?.message || e?.message || '操作失败')
    }
  }
}

const fmt = (v) => (v ? String(v).replace('T', ' ').slice(0, 16) : '—')
const scopeText = (row) => {
  if (row.scope === 'ROLE') return `按角色 role=${row.scopeValue}`
  if (row.scope === 'USERS') return `指定 ${String(row.scopeValue || '').split(',').filter(Boolean).length} 人`
  return SCOPE_LABEL[row.scope] || row.scope
}

onMounted(async () => {
  await loadUsers()
  await loadList()
})
</script>

<template>
  <div class="notice-send">
    <header class="page-head">
      <div>
        <h1>通知发放</h1>
        <p class="sub">
          给站内用户发送公告：可选择全部用户 / 按角色 / 指定用户，设有效期与跳转链接。
          发送前会二次确认并写明接收人数；定时公告只存不发，不会自动群发。
        </p>
      </div>
      <el-button size="small" :loading="loading" @click="loadList">刷新列表</el-button>
    </header>

    <section class="card form-card">
      <h2>新建公告</h2>
      <el-form label-width="110px" label-position="left">
        <el-form-item label="发送范围">
          <el-radio-group v-model="form.scope">
            <el-radio value="ALL">全部用户</el-radio>
            <el-radio value="ROLE">按角色</el-radio>
            <el-radio value="USERS">指定用户</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-if="form.scope === 'ROLE'" label="角色">
          <el-radio-group v-model="form.role">
            <el-radio value="0">求职者 (role=0)</el-radio>
            <el-radio value="1">管理员 (role=1)</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-if="form.scope === 'USERS'" label="选择用户">
          <el-select
            v-model="form.userIds"
            multiple
            filterable
            collapse-tags
            collapse-tags-tooltip
            placeholder="可按用户名搜索，支持多选"
            style="width: 100%"
          >
            <el-option
              v-for="u in userOptions"
              :key="u.id"
              :label="`${u.username}（id=${u.id}, role=${u.role}）`"
              :value="Number(u.id)"
            />
          </el-select>
        </el-form-item>

        <el-form-item label="标题">
          <el-input v-model="form.title" maxlength="120" show-word-limit placeholder="如：系统维护通知" />
        </el-form-item>

        <el-form-item label="正文">
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="公告正文；会原样出现在用户的通知页与首页横幅"
          />
        </el-form-item>

        <el-form-item label="跳转链接（可选）">
          <el-input v-model="form.linkUrl" placeholder="站内相对路径，如 /seeker/jobs?open=318" />
        </el-form-item>

        <el-form-item label="有效期（可选）">
          <div class="range">
            <el-date-picker
              v-model="form.validFrom"
              type="datetime"
              :value-format="DATE_FMT"
              placeholder="生效开始"
            />
            <span class="range__sep">至</span>
            <el-date-picker
              v-model="form.validTo"
              type="datetime"
              :value-format="DATE_FMT"
              placeholder="生效结束"
            />
          </div>
        </el-form-item>

        <el-form-item label="发送方式">
          <el-radio-group v-model="form.sendNow">
            <el-radio :value="true">立即发送</el-radio>
            <el-radio :value="false">定时（只存不发）</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-if="!form.sendNow" label="预定时间">
          <el-date-picker
            v-model="form.scheduledAt"
            type="datetime"
            :value-format="DATE_FMT"
            placeholder="仅作记录，系统不会自动发送"
          />
          <span class="tip">工单禁止定时群发：保存后需回到本页点「立即发送」才会真的发出。</span>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" :loading="submitting" @click="submit">
            {{ form.sendNow ? '预览人数并发送' : '保存为定时未发' }}
          </el-button>
          <el-button @click="form = emptyForm()">清空</el-button>
        </el-form-item>
      </el-form>
    </section>

    <section class="card list-card">
      <h2>发放记录 <span class="count">共 {{ rows.length }} 条</span></h2>
      <el-table v-loading="loading" :data="rows" size="small" border stripe>
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="title" label="标题" min-width="150" show-overflow-tooltip />
        <el-table-column label="范围" min-width="120">
          <template #default="{ row }">{{ scopeText(row) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="STATUS_META[row.status]?.type || 'info'">
              {{ STATUS_META[row.status]?.label || row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="接收人数" width="100" align="center">
          <template #default="{ row }">{{ row.recipientCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="落库行数" width="100" align="center">
          <template #default="{ row }">{{ row.deliveredCount ?? 0 }}</template>
        </el-table-column>
        <el-table-column label="有效期" min-width="180">
          <template #default="{ row }">{{ fmt(row.validFrom) }} ~ {{ fmt(row.validTo) }}</template>
        </el-table-column>
        <el-table-column label="创建" width="140">
          <template #default="{ row }">{{ fmt(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'SCHEDULED'"
              link
              type="primary"
              size="small"
              @click="sendScheduled(row)"
            >立即发送</el-button>
            <el-button
              v-if="row.status !== 'REVOKED'"
              link
              type="danger"
              size="small"
              @click="revoke(row)"
            >撤回</el-button>
            <span v-if="row.status === 'REVOKED'" class="tip">已结束</span>
          </template>
        </el-table-column>
        <template #empty>还没有发过公告</template>
      </el-table>
    </section>
  </div>
</template>

<style scoped>
.notice-send {
  max-width: 1180px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}

.page-head h1 {
  font-size: 24px;
  color: #18181b;
  margin: 0 0 6px;
}

.sub {
  margin: 0;
  max-width: 760px;
  font-size: 13px;
  line-height: 1.7;
  color: #78716c;
}

.card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 20px 24px;
  margin-bottom: 16px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.card h2 {
  font-size: 16px;
  color: #18181b;
  margin: 0 0 18px;
}

.count {
  font-size: 12px;
  font-weight: 400;
  color: #a8a29e;
  margin-left: 8px;
}

.range {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.range__sep {
  color: #a8a29e;
  font-size: 13px;
}

.tip {
  display: block;
  margin-top: 4px;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}
</style>
