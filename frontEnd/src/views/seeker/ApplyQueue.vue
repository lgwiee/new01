<script setup>
/**
 * AI 找岗 / 透明投递队列（T221，设计文档 §4）
 *
 * 三条可见性铁律（不是装饰，是这一页存在的理由）：
 *   1. 每一行常驻显示：分数、推荐理由、命中/缺失技能；点「看理由」再展开四个分项。
 *   2. 通过后行内才出现红色的「确认发送…」；点它弹窗，先把公司/岗位/薪资/城市/
 *      将要发送的完整文案摆出来，并写明「发送后无法撤回」，然后才让用户点确认。
 *   3. 一次只发一条 —— 没有全选、没有批量按钮；全局 sending 锁住所有发送入口。
 *
 * 接口全部来自 api/applyQueue.js；身份由 request.js 的 Authorization 头统一注入，
 * 这里不传也不该传 userId。后端返回的统一信封是 {code,message,data}，故统一用 ok()。
 */
import { ref, reactive, computed, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { sha256HexSync } from '@/utils/sha256'
import { isBossPosting, planQueryId } from '@/utils/planLinks'
import {
  searchApplyQueue,
  getApplyQueue,
  getApplyQueueItem,
  trackApplyQueueJob,
  getApplyQueueStats,
  updateApplyQueueStatus,
  draftApplyGreeting,
  updateApplyGreeting,
  sendApplyQueue
} from '@/api/applyQueue'

const STATUS = {
  PENDING: { label: '待审阅', tone: 'pending' },
  APPROVED: { label: '已通过', tone: 'approved' },
  SENT: { label: '已发送', tone: 'sent' },
  REJECTED: { label: '已跳过', tone: 'rejected' },
  FAILED: { label: '发送失败', tone: 'failed' }
}

const statusLabel = (s) => STATUS[s]?.label || s || '未知状态'
const statusTone = (s) => STATUS[s]?.tone || 'pending'
const ok = (res) => res?.code === 200
const route = useRoute()
const router = useRouter()
const focusId = computed(() => planQueryId(route.query.queueId))
const focusResumeId = computed(() => focusId.value ? planQueryId(route.query.resumeId) : undefined)
const focusMatchId = computed(() => focusId.value ? planQueryId(route.query.matchId) : undefined)

// ---------- ① 检索条 ----------
const form = reactive({ keyword: 'Java', city: '', limit: 10 })
const searching = ref(false)
const progressText = ref('')
const searchNotice = ref(null)

// ---------- ② 统计卡 / ③ 列表 ----------
const stats = ref({ pending: 0, approved: 0, sent: 0, rejected: 0, failed: 0 })
const activeStatus = ref('')
const records = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const loading = ref(false)
const listError = ref('')
let listRequest = 0

const statsCards = computed(() => [
  { key: '', label: '全部', value: Object.values(stats.value).reduce((a, b) => a + b, 0), tone: 'all' },
  { key: 'PENDING', label: '待审阅', value: stats.value.pending, tone: 'pending' },
  { key: 'APPROVED', label: '已通过', value: stats.value.approved, tone: 'approved' },
  { key: 'SENT', label: '已发送', value: stats.value.sent, tone: 'sent' },
  { key: 'REJECTED', label: '已跳过', value: stats.value.rejected, tone: 'rejected' },
  { key: 'FAILED', label: '发送失败', value: stats.value.failed, tone: 'failed' }
])

// 后端已按 score DESC, created_at DESC 排；这里再按 score 稳一次，保证页面可见的排序口径。
const sortedRecords = computed(() =>
  [...records.value].sort((a, b) => (Number(b.score) || 0) - (Number(a.score) || 0))
)

// ---------- 行内展开状态 ----------
const reasonOpen = reactive({}) // id -> 是否展开四分项
const draftState = reactive({}) // id -> { open, text, saving, note, usedFacts }
const rowBusy = reactive({}) // id -> 该行的通过/跳过/生成是否在途

function ensureDraft (row) {
  if (!draftState[row.id]) {
    draftState[row.id] = { open: false, text: row.greeting || '', saving: false, note: '', usedFacts: [] }
  }
  return draftState[row.id]
}

// ---------- ④ 确认弹窗 / ⑤ 发送结果 ----------
const confirmVisible = ref(false)
const confirmTarget = ref(null)
const confirmRetry = ref(false)
const sending = ref(false) // 全局闸：任何时刻最多一条在发
const sendNoteOf = reactive({}) // id -> 409「24h 内已发过」回执说明

/**
 * 弹窗打开那一刻的**文案快照**（T222 ②）。
 *
 * <p>为什么要有它：后端 {@code send} 以前只收一个 {@code confirm} 布尔，
 * 于是"用户看到的那份"和"库里当前那份"完全可能不是同一份 ——
 * 先开弹窗、再在行内点「生成招呼语」，库里的文案当场被换掉，
 * 用户点确认时发出去的却是他从没见过的那一版。
 *
 * <p>现在弹窗打开时把文案连同它的 SHA-256 指纹一起冻结在这里，
 * 预览区展示的、请求体里带的就是这同一份；后端拿它与库内文案逐字比对，
 * 不一致就 409 且**不发**（见 ApplyQueueServiceImpl.send 的闸门 4/5）。
 */
const confirmSnapshot = ref({ greeting: '', hash: '' })

/** 后端 409 之后置 true：弹窗里要显式告诉用户"你刚才看的那份已经变了"。 */
const confirmStale = ref(false)

function snapshotOf (row) {
  const greeting = String(row?.greeting || '')
  return { greeting, hash: sha256HexSync(greeting) }
}

async function loadStats () {
  try {
    const res = await getApplyQueueStats()
    if (ok(res)) stats.value = { ...stats.value, ...(res.data || {}) }
  } catch (e) {
    // 统计卡是辅助信息，取不到就保持 0；列表自己的请求会给出真实错误提示
  }
}

async function loadList () {
  const requestId = ++listRequest
  const selected = focusId.value
  loading.value = true
  listError.value = ''
  try {
    const params = { page: page.value, size: pageSize.value }
    if (activeStatus.value) params.status = activeStatus.value
    const res = selected ? await getApplyQueueItem(selected) : await getApplyQueue(params)
    if (requestId !== listRequest) return
    if (ok(res)) {
      records.value = selected ? (res.data?.id ? [res.data] : []) : res.data?.records || []
      total.value = selected ? records.value.length : res.data?.total || 0
    } else {
      listError.value = res?.message || '队列加载失败'
    }
  } catch (e) {
    if (requestId === listRequest) {
      listError.value = e?.response?.data?.message || '队列加载失败，请重试'
    }
  } finally {
    if (requestId === listRequest) {
      if (listError.value) {
        records.value = []
        total.value = 0
      }
      loading.value = false
    }
  }
}

watch(focusId, () => {
  activeStatus.value = ''
  page.value = 1
  records.value = []
  total.value = 0
  loadList()
})

function reload () {
  loadStats()
  loadList()
}

function selectStatus (key) {
  activeStatus.value = key
  page.value = 1
  loadList()
}

async function handleSearch () {
  const keyword = String(form.keyword || '').trim()
  if (!keyword) {
    ElMessage.warning('请先填写检索关键词')
    return
  }
  searching.value = true
  progressText.value = '正在 BOSS 检索（第 1 批）…'
  searchNotice.value = null
  try {
    const res = await searchApplyQueue({
      keyword,
      city: String(form.city || '').trim(),
      limit: Number(form.limit) || 10
    })
    if (ok(res)) {
      const d = res.data || {}
      searchNotice.value = { found: d.found || 0, newCount: d.newCount || 0, batchId: d.batchId }
      // 检索完回到「全部」，让用户亲眼看到这批新岗位排在什么位置
      activeStatus.value = ''
      page.value = 1
      reload()
      ElMessage.success(`本轮找到 ${d.found || 0} 条，新增 ${d.newCount || 0} 条`)
    } else {
      ElMessage.error(res?.message || '检索失败')
    }
  } catch (e) {
    ElMessage.error('检索失败：' + (e?.message || '网络错误'))
  } finally {
    progressText.value = ''
    searching.value = false
  }
}

function toggleReason (row) {
  reasonOpen[row.id] = !reasonOpen[row.id]
}

/** 生成招呼语：草稿进编辑框，必须点「保存」才更新 row.greeting（弹窗永远读已保存的文案）。 */
async function handleDraft (row) {
  const st = ensureDraft(row)
  if (st.open) {
    st.open = false
    return
  }
  rowBusy[row.id] = true
  try {
    const res = await draftApplyGreeting(row.id, String(row.id) === focusId.value ? focusResumeId.value : undefined)
    if (ok(res)) {
      st.text = res.data?.greeting || ''
      st.usedFacts = res.data?.usedFacts || []
      st.note = res.data?.fallback
        ? (res.data.note || 'AI 不可用，已用中性模板；请自己改写后再发送')
        : ''
      st.open = true
    } else {
      ElMessage.error(res?.message || '生成招呼语失败')
    }
  } catch (e) {
    ElMessage.error('生成招呼语失败：' + (e?.message || '网络错误'))
  } finally {
    rowBusy[row.id] = false
  }
}

async function openTrackedApplication (row) {
  if (rowBusy[row.id]) return
  rowBusy[row.id] = true
  try {
    const res = await trackApplyQueueJob(row.id, String(row.id) === focusId.value ? focusMatchId.value : undefined)
    if (!ok(res) || !res.data?.id) throw new Error(res?.message || '打开投递记录失败')
    await router.push({ name: 'PlanApplications', query: { applicationId: res.data.id } })
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || error.message || '打开投递记录失败')
  } finally {
    rowBusy[row.id] = false
  }
}

async function saveGreeting (row) {
  const st = ensureDraft(row)
  const text = String(st.text || '').trim()
  if (!text) {
    ElMessage.warning('招呼语不能为空')
    return
  }
  if (greetingLength(text) > 120) {
    ElMessage.warning('招呼语不能超过 120 字')
    return
  }
  st.saving = true
  try {
    const res = await updateApplyGreeting(row.id, text)
    if (ok(res)) {
      row.greeting = res.data?.greeting ?? text
      st.text = row.greeting
      ElMessage.success('招呼语已保存')
    } else {
      ElMessage.error(res?.message || '保存招呼语失败')
    }
  } catch (e) {
    ElMessage.error('保存招呼语失败：' + (e?.message || '网络错误'))
  } finally {
    st.saving = false
  }
}

/** 通过 / 跳过都只改队列状态，绝不碰采集端。 */
async function changeStatus (row, status) {
  rowBusy[row.id] = true
  try {
    const res = await updateApplyQueueStatus(row.id, status)
    if (ok(res)) {
      Object.assign(row, res.data || {})
      reload()
      ElMessage.success(status === 'APPROVED' ? '已通过，这一行现在可以确认发送' : '已跳过，不会发送任何消息')
    } else {
      ElMessage.error(res?.message || '操作失败')
    }
  } catch (e) {
    ElMessage.error('操作失败：' + (e?.message || '网络错误'))
  } finally {
    rowBusy[row.id] = false
  }
}

/** 打开确认弹窗。FAILED 的重试走同一个函数 —— 重试必须重新确认。 */
function openConfirm (row, isRetry = false) {
  if (sending.value) {
    ElMessage.warning('同一时间只能发送一条，请等当前这条结束')
    return
  }
  if (!row.greeting) {
    ElMessage.warning('请先生成并保存招呼语')
    return
  }
  if (!row.jobUrl) {
    ElMessage.warning('该岗位没有可用链接，不能发送')
    return
  }
  confirmTarget.value = row
  confirmRetry.value = isRetry
  // 关键：快照必须在**打开弹窗这一刻**取，并且此后不再跟着 row.greeting 变
  confirmSnapshot.value = snapshotOf(row)
  confirmStale.value = false
  confirmVisible.value = true
}

/**
 * 后端回 409「文案已更新」之后：把弹窗刷成库里的最新文案，并保持打开。
 *
 * <p>为什么要重新拉一遍列表而不是把 409 的 message 直接显示完就算：
 * 用户的下一个动作只能是"看着新文案再确认一次"，那就必须让他**看见**新文案。
 * 拉完之后如果这行已经不满足发送条件（被别人发掉/跳过），就把弹窗关掉并说明原因。
 */
async function refreshConfirmAfterConflict (rowId) {
  await loadList()
  const fresh = records.value.find((r) => r.id === rowId)
  if (!fresh || (fresh.status !== 'APPROVED' && fresh.status !== 'FAILED')) {
    confirmVisible.value = false
    confirmTarget.value = null
    ElMessage.warning('这条记录的状态已经变了，请回到列表重新操作')
    return
  }
  confirmTarget.value = fresh
  confirmSnapshot.value = snapshotOf(fresh)
  confirmStale.value = true
  ElMessage.warning('文案已更新，请核对后重新确认')
}

/** 唯一的发送入口：把弹窗里那份快照（文案 + 指纹）一起带上，由后端逐字比对。 */
async function doSend () {
  const row = confirmTarget.value
  if (!row || sending.value) return
  const snapshot = confirmSnapshot.value
  if (!snapshot.greeting) {
    ElMessage.warning('文案为空，请先生成招呼语')
    return
  }
  sending.value = true
  try {
    const res = await sendApplyQueue(row.id, snapshot.greeting, snapshot.hash)
    // 409（业务码 902）：用户确认的那份文案已经不是库里那份 —— 绝不静默重发，
    // 保持弹窗打开、刷成新文案、让用户重新确认一次。
    if (res?.code === 902) {
      await refreshConfirmAfterConflict(row.id)
      return
    }
    const d = res?.data || {}
    if (ok(res) && d.id) Object.assign(row, d)
    confirmVisible.value = false
    confirmTarget.value = null
    confirmStale.value = false
    reload()
    if (!ok(res)) {
      ElMessage.error(res?.message || '发送失败')
    } else if (d.status === 'SENT') {
      if (d.sendNote) {
        sendNoteOf[row.id] = d.sendNote
        ElMessage.warning(d.sendNote)
      } else {
        ElMessage.success('发送成功，已回读消息确认')
      }
    } else {
      // 后端把失败写成 status=FAILED + failReason（HTTP 仍是 200）
      ElMessage.error(d.failReason || '发送失败，请看这一行的失败原因')
    }
  } catch (e) {
    confirmVisible.value = false
    confirmTarget.value = null
    confirmStale.value = false
    reload()
    ElMessage.error('发送失败：' + (e?.message || '网络错误'))
  } finally {
    sending.value = false
  }
}

// ---------- 展示小工具 ----------
function greetingLength (text) {
  return [...String(text || '')].length // 与后端 codePointCount 口径一致
}

function formatTime (v) {
  if (!v) return ''
  return String(v).replace('T', ' ').slice(0, 16)
}

function scoreTone (s) {
  const n = Number(s) || 0
  return n >= 80 ? 'high' : n >= 60 ? 'mid' : 'low'
}

function scoreItems (row) {
  const d = row.scoreDetail || {}
  return [
    { key: 'skill', label: '技能匹配', value: Number(d.skill) || 0, max: 40 },
    { key: 'salary', label: '薪资匹配', value: Number(d.salary) || 0, max: 20 },
    { key: 'city', label: '城市匹配', value: Number(d.city) || 0, max: 20 },
    { key: 'title', label: '标题相关', value: Number(d.title) || 0, max: 20 }
  ]
}

onMounted(() => {
  loadStats()
  loadList()
})
</script>

<template>
  <div class="apply-queue">
    <header class="page-head">
      <h2>{{ focusId ? '审阅岗位' : 'AI 找岗' }}</h2>
      <p class="sub">
        在这里检索岗位或准备招呼语。<strong>发送前逐条确认。</strong>
        <span v-if="focusResumeId">本次用匹配时选择的简历生成草稿。</span>
      </p>
      <router-link v-if="focusId" :to="{ name: 'PlanAiApply' }" class="queue-link">查看完整队列</router-link>
      <router-link v-else :to="{ name: 'MatchRecommend' }" class="queue-link">去岗位匹配选岗</router-link>
    </header>

    <!-- ① 顶部检索条 -->
    <section v-if="!focusId" class="search-bar">
      <div class="search-bar__fields">
        <label class="field">
          <span>关键词</span>
          <el-input v-model="form.keyword" placeholder="例如：Java" clearable :disabled="searching" @keyup.enter="handleSearch" />
        </label>
        <label class="field">
          <span>城市</span>
          <el-input v-model="form.city" placeholder="不限" clearable :disabled="searching" />
        </label>
        <label class="field field--num">
          <span>数量</span>
          <el-input-number v-model="form.limit" :min="1" :max="50" :disabled="searching" />
        </label>
        <el-button type="primary" :loading="searching" :disabled="searching || sending" @click="handleSearch">
          开始检索
        </el-button>
      </div>
      <p v-if="progressText" class="search-bar__progress">{{ progressText }}</p>
      <p v-else-if="searchNotice" class="search-bar__notice">
        本轮找到 <b>{{ searchNotice.found }}</b> 条，新增 <b>{{ searchNotice.newCount }}</b> 条
        <span v-if="searchNotice.batchId"> · 批次 {{ searchNotice.batchId }}</span>
      </p>
      <p v-else class="search-bar__hint">检索只会把岗位放进审阅队列，不会自动发送任何消息。</p>
    </section>

    <!-- ② 统计卡（点卡片即筛选） -->
    <section v-if="!focusId" class="stats">
      <button
        v-for="card in statsCards"
        :key="card.key"
        class="stat"
        :class="[`stat--${card.tone}`, { 'stat--active': activeStatus === card.key }]"
        @click="selectStatus(card.key)"
      >
        <span class="stat__value">{{ card.value }}</span>
        <span class="stat__label">{{ card.label }}</span>
      </button>
    </section>

    <!-- ③ 审阅队列 -->
    <section class="queue">
      <header class="queue__head">
        <h3>审阅队列 <span class="queue__count">{{ total }} 条</span></h3>
        <span v-if="!focusId" class="queue__sort">按匹配分数降序</span>
      </header>

      <p v-if="loading" class="empty">加载中…</p>
      <p v-else-if="listError" class="empty" role="alert">{{ listError }}</p>
      <p v-else-if="!sortedRecords.length" class="empty">
        {{ focusId ? '这条队列记录无法查看' : '队列中还没有岗位。可以检索，或从职位和匹配详情选岗。' }}
      </p>

      <article
        v-for="row in sortedRecords"
        :key="row.id"
        class="row"
        :class="`row--${statusTone(row.status)}`"
      >
        <div class="row__main">
          <div class="score" :class="`score--${scoreTone(row.score)}`">
            <strong>{{ row.score ?? 0 }}</strong><span>分</span>
          </div>

          <div class="row__info">
            <div class="row__titleLine">
              <a v-if="isBossPosting(row.jobUrl)" :href="row.jobUrl" target="_blank" rel="noopener noreferrer" class="row__title">
                {{ row.title || '未命名岗位' }}
              </a>
              <span v-else class="row__title">{{ row.title || '未命名岗位' }}</span>
              <span class="badge" :class="`badge--${statusTone(row.status)}`">{{ statusLabel(row.status) }}</span>
            </div>
            <div class="row__meta">
              <span v-if="row.company">{{ row.company }}</span>
              <span v-if="row.city">· {{ row.city }}</span>
              <span v-if="row.salary">· {{ row.salary }}</span>
            </div>

            <!-- 可见性 1：理由、命中/缺失技能常驻，不点也能看见 -->
            <div class="chips">
              <span v-for="s in (row.hitSkills || [])" :key="`h-${s}`" class="chip chip--hit">命中 {{ s }}</span>
              <span v-for="s in (row.missSkills || [])" :key="`m-${s}`" class="chip chip--miss">缺 {{ s }}</span>
              <span v-if="!row.hitSkills?.length && !row.missSkills?.length" class="chip chip--plain">暂无技能数据</span>
            </div>
            <p class="reason">{{ row.reason || '暂无推荐说明' }}</p>
            <div class="queue-job-links">
              <button v-if="row.jobId" type="button" class="btn btn--ghost" :disabled="!!rowBusy[row.id] || sending"
                      @click="openTrackedApplication(row)">打开投递记录</button>
              <router-link v-if="focusResumeId && row.jobId" :to="{
                name: 'MatchDetail', params: { jobId: row.jobId, resumeId: focusResumeId }
              }" class="queue-link">查看本次匹配</router-link>
            </div>
          </div>

          <div class="row__actions">
            <button class="btn btn--ghost" @click="toggleReason(row)">
              {{ reasonOpen[row.id] ? '收起理由' : '看理由' }}
            </button>
            <button class="btn btn--ghost" :disabled="!!rowBusy[row.id]" @click="handleDraft(row)">
              {{ draftState[row.id]?.open ? '收起草稿' : '生成招呼语' }}
            </button>
            <template v-if="row.status === 'PENDING'">
              <button class="btn btn--approve" :disabled="!!rowBusy[row.id] || sending" @click="changeStatus(row, 'APPROVED')">
                通过
              </button>
              <button class="btn btn--skip" :disabled="!!rowBusy[row.id]" @click="changeStatus(row, 'REJECTED')">
                跳过
              </button>
            </template>
            <!-- 可见性 2：只有通过后才出现红色发送按钮 -->
            <button
              v-if="row.status === 'APPROVED'"
              class="btn btn--send"
              :disabled="sending"
              @click="openConfirm(row, false)"
            >确认发送…（真实发送）</button>
            <!-- ⑤ 失败重试：仍要重新走确认弹窗 -->
            <button
              v-if="row.status === 'FAILED'"
              class="btn btn--send"
              :disabled="sending"
              @click="openConfirm(row, true)"
            >重试（仍需确认）</button>
          </div>
        </div>

        <!-- 看理由：四个分项 -->
        <div v-if="reasonOpen[row.id]" class="panel">
          <h3>这个分数怎么来的</h3>
          <div class="breakdown">
            <div v-for="item in scoreItems(row)" :key="item.key" class="breakdown__item">
              <span class="breakdown__label">{{ item.label }}</span>
              <div class="bar"><i :style="{ width: `${Math.min(100, (item.value / item.max) * 100)}%` }"></i></div>
              <span class="breakdown__num">{{ item.value }}/{{ item.max }}</span>
            </div>
          </div>
          <p class="panel__note">{{ row.reason || '暂无匹配详情' }}</p>
        </div>

        <!-- 生成招呼语：行内可编辑草稿 + 保存 -->
        <div v-if="draftState[row.id]?.open" class="panel panel--draft">
          <h3>这次要发出去的文案（可改写）</h3>
          <textarea
            v-model="draftState[row.id].text"
            class="draft-area"
            rows="3"
            placeholder="写一段给招聘方看的招呼语"
          ></textarea>
          <div class="draft-foot">
            <span class="counter" :class="{ 'counter--over': greetingLength(draftState[row.id].text) > 120 }">
              {{ greetingLength(draftState[row.id].text) }}/120
            </span>
            <span v-if="draftState[row.id].note" class="draft-note">{{ draftState[row.id].note }}</span>
            <button class="btn btn--approve" :disabled="draftState[row.id].saving" @click="saveGreeting(row)">
              保存
            </button>
          </div>
        </div>

        <!-- ⑤ 发送结果状态 -->
        <div v-if="row.status === 'SENT' || row.status === 'FAILED'" class="result">
          <template v-if="row.status === 'SENT'">
            <span class="result__ok">✓ 已发送<span v-if="row.sentAt"> · {{ formatTime(row.sentAt) }}</span></span>
            <span v-if="sendNoteOf[row.id] || row.sendNote" class="result__note">
              {{ sendNoteOf[row.id] || row.sendNote }}
            </span>
          </template>
          <template v-else>
            <span class="result__fail">✗ 发送失败：{{ row.failReason || '未知原因' }}</span>
            <span class="result__tip">没有自动重试；要再发一次请点上面的「重试」并重新确认。</span>
          </template>
        </div>
      </article>

      <div v-if="!focusId && total > pageSize" class="pager">
        <el-pagination
          v-model:current-page="page"
          background
          layout="prev, pager, next"
          :page-size="pageSize"
          :total="total"
          @current-change="loadList"
        />
      </div>
    </section>

    <!-- ④ 确认弹窗：展示完整信息后才允许点确认 -->
    <el-dialog
      v-model="confirmVisible"
      title="确认发送这一条"
      width="540px"
      :close-on-click-modal="false"
      :close-on-press-escape="!sending"
    >
      <div v-if="confirmTarget" class="confirm">
        <div class="confirm__warning">发送后无法撤回，请确认下面这条就是要投的岗位。</div>
        <!-- T222 ②：后端判定"你确认的那份文案已经过期"（409）时的显式提示。
             此时弹窗不关，下面展示的就是刷新后的最新文案 —— 用户必须重新点一次确认。 -->
        <div v-if="confirmStale" class="confirm__stale">
          文案已更新，请核对后重新确认。下面展示的是<b>当前最新文案</b>，
          和你刚才看到的不一样 —— 确认后发出去的是这一份。
        </div>
        <p v-if="confirmRetry" class="confirm__retry">这是重试：采集端按 24 小时去重，若该岗位已发过会返回说明。</p>
        <dl class="confirm__facts">
          <div><dt>公司</dt><dd>{{ confirmTarget.company || '—' }}</dd></div>
          <div><dt>岗位</dt><dd>{{ confirmTarget.title || '—' }}</dd></div>
          <div><dt>薪资</dt><dd>{{ confirmTarget.salary || '—' }}</dd></div>
          <div><dt>城市</dt><dd>{{ confirmTarget.city || '—' }}</dd></div>
        </dl>
        <div class="confirm__msg">
          <div class="confirm__msgHead">将要发送的完整文案（与发送请求逐字一致）</div>
          <!-- 绑定的是**快照**而不是 confirmTarget.greeting：预览区展示什么，请求就带什么 -->
          <pre class="confirm__text">{{ confirmSnapshot.greeting || '（尚未生成招呼语）' }}</pre>
        </div>
      </div>
      <template #footer>
        <el-button :disabled="sending" @click="confirmVisible = false">取消</el-button>
        <el-button
          type="danger"
          :loading="sending"
          :disabled="!confirmSnapshot.greeting || !confirmTarget?.jobUrl"
          @click="doSend"
        >确认发送这一条</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.apply-queue {
  max-width: 1120px;
  margin: 0 auto;
  padding: 24px 24px 64px;
}

.page-head {
  margin-bottom: 20px;
}

.page-head h2 {
  font-size: 26px;
  color: #18181b;
  margin: 0 0 8px;
}

.queue-link {
  display: inline-block;
  margin-top: 8px;
  color: #9a3412;
  font-size: 14px;
}

.queue-job-links {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
  margin-top: 8px;
}

.queue-job-links .queue-link {
  margin-top: 0;
}

.sub {
  color: #57534e;
  font-size: 14px;
  margin: 0;
  line-height: 1.7;
  max-width: 780px;
}

.sub strong {
  color: #ea580c;
}

/* ① 检索条 */
.search-bar {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 16px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
  margin-bottom: 14px;
}

.search-bar__fields {
  display: flex;
  align-items: flex-end;
  gap: 12px;
  flex-wrap: wrap;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: #78716c;
}

.field .el-input {
  width: 220px;
}

.field--num .el-input-number {
  width: 130px;
}

.search-bar__progress,
.search-bar__notice,
.search-bar__hint {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.6;
}

.search-bar__progress {
  color: #ea580c;
  font-weight: 600;
}

.search-bar__notice {
  color: #15803d;
}

.search-bar__hint {
  color: #a8a29e;
}

/* ② 统计卡 */
.stats {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 18px;
}

.stat {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 14px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: all 0.15s ease;
}

.stat:hover {
  border-color: #fdba74;
  background: #fffbf5;
}

.stat--active {
  border-color: #f97316;
  box-shadow: 0 0 0 2px rgba(249, 115, 22, 0.12);
}

.stat__value {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  line-height: 1.2;
}

.stat__label {
  font-size: 12px;
  color: #78716c;
}

.stat--sent .stat__value { color: #15803d; }
.stat--failed .stat__value { color: #dc2626; }
.stat--approved .stat__value { color: #ea580c; }

/* ③ 列表 */
.queue {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  overflow: hidden;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.queue__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid #e7e5e4;
  background: #fafaf9;
}

.queue__head h3 {
  font-size: 15px;
  color: #18181b;
  margin: 0;
}

.queue__count {
  font-size: 12px;
  font-weight: 500;
  color: #a8a29e;
  margin-left: 6px;
}

.queue__sort {
  font-size: 12px;
  color: #78716c;
}

.empty {
  margin: 0;
  padding: 48px 16px;
  text-align: center;
  font-size: 13px;
  color: #a8a29e;
}

.row {
  padding: 16px;
  border-bottom: 1px solid #f5f5f4;
}

.row:last-child {
  border-bottom: none;
}

.row--sent { background: #fbfff9; }
.row--failed { background: #fffafa; }

.row__main {
  display: flex;
  align-items: flex-start;
  gap: 14px;
}

.score {
  flex: none;
  width: 58px;
  height: 58px;
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  line-height: 1.1;
}

.score strong {
  font-size: 20px;
}

.score span {
  font-size: 11px;
  opacity: 0.8;
}

.score--high { color: #15803d; background: #dcfce7; }
.score--mid { color: #ea580c; background: #ffedd5; }
.score--low { color: #78716c; background: #f5f5f4; }

.row__info {
  flex: 1;
  min-width: 0;
}

.row__titleLine {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.row__title {
  font-size: 15px;
  font-weight: 600;
  color: #18181b;
  text-decoration: none;
}

a.row__title:hover {
  color: #ea580c;
  text-decoration: underline;
}

.badge {
  flex: none;
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 9999px;
}

.badge--pending { color: #9a3412; background: #ffedd5; }
.badge--approved { color: #c2410c; background: #ffedd5; }
.badge--sent { color: #15803d; background: #dcfce7; }
.badge--rejected { color: #78716c; background: #f5f5f4; }
.badge--failed { color: #dc2626; background: #fee2e2; }

.row__meta {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 4px;
  font-size: 12px;
  color: #78716c;
}

.chips {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 8px;
}

.chip {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 6px;
  line-height: 1.6;
}

.chip--hit { color: #15803d; background: #f0fdf4; border: 1px solid #bbf7d0; }
.chip--miss { color: #a8a29e; background: #fafaf9; border: 1px solid #e7e5e4; }
.chip--plain { color: #a8a29e; background: #fafaf9; border: 1px dashed #e7e5e4; }

.reason {
  margin: 8px 0 0;
  font-size: 12px;
  color: #57534e;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.row__actions {
  flex: none;
  width: 148px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.btn {
  padding: 7px 10px;
  border-radius: 8px;
  border: 1px solid #e7e5e4;
  background: #ffffff;
  font-family: inherit;
  font-size: 12px;
  font-weight: 600;
  color: #57534e;
  cursor: pointer;
  transition: all 0.15s ease;
}

.btn:hover:not(:disabled) { background: #fafaf9; border-color: #d6d3d1; }
.btn:disabled { opacity: 0.45; cursor: not-allowed; }

.btn--approve {
  color: #15803d;
  border-color: #86efac;
  background: #f0fdf4;
}

.btn--approve:hover:not(:disabled) { background: #dcfce7; }

.btn--skip { color: #78716c; }

/* 真实发送按钮：红色，且必须显式写"真实发送" */
.btn--send {
  color: #ffffff;
  background: #dc2626;
  border-color: #dc2626;
  box-shadow: 0 1px 3px rgba(220, 38, 38, 0.25);
}

.btn--send:hover:not(:disabled) { background: #b91c1c; border-color: #b91c1c; }

/* 展开面板 */
.panel {
  margin-top: 12px;
  padding: 12px;
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  background: #fafaf9;
}

.panel h3 {
  font-size: 12px;
  color: #57534e;
  margin: 0 0 10px;
}

.breakdown {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 18px;
}

.breakdown__item {
  display: flex;
  align-items: center;
  gap: 8px;
}

.breakdown__label {
  flex: none;
  width: 60px;
  font-size: 11px;
  color: #78716c;
}

.bar {
  flex: 1;
  height: 6px;
  border-radius: 9999px;
  background: #e7e5e4;
  overflow: hidden;
}

.bar i {
  display: block;
  height: 100%;
  background: #f97316;
  border-radius: 9999px;
}

.breakdown__num {
  flex: none;
  width: 42px;
  text-align: right;
  font-size: 11px;
  color: #57534e;
}

.panel__note {
  margin: 10px 0 0;
  font-size: 12px;
  color: #57534e;
  line-height: 1.6;
}

.panel--draft { background: #fffbf5; border-color: #fed7aa; }

.draft-area {
  width: 100%;
  box-sizing: border-box;
  resize: vertical;
  padding: 9px 11px;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.6;
  color: #292524;
  background: #ffffff;
}

.draft-foot {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 8px;
}

.counter {
  font-size: 12px;
  color: #78716c;
}

.counter--over { color: #dc2626; font-weight: 600; }
.draft-note { font-size: 12px; color: #ea580c; flex: 1; }
.draft-foot .btn { margin-left: auto; }

/* ⑤ 发送结果 */
.result {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 12px;
  padding: 9px 12px;
  border-radius: 8px;
  font-size: 12px;
}

.row--sent .result { background: #f0fdf4; color: #15803d; }
.row--failed .result { background: #fef2f2; color: #dc2626; }

.result__ok, .result__fail { font-weight: 600; }
.result__note, .result__tip { color: #78716c; }

.pager {
  display: flex;
  justify-content: center;
  padding: 14px;
  border-top: 1px solid #f5f5f4;
}

/* ④ 弹窗 */
.confirm__warning {
  padding: 10px 12px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  border-radius: 8px;
  color: #dc2626;
  font-size: 13px;
  font-weight: 600;
}

.confirm__retry {
  margin: 10px 0 0;
  font-size: 12px;
  color: #ea580c;
}

/* T222 ②：409 之后的"文案已更新"提示，用比 retry 更重的色，因为它改变了要发的内容 */
.confirm__stale {
  margin: 10px 0 0;
  padding: 10px 12px;
  border: 1px solid #fca5a5;
  border-radius: 8px;
  background: #fef2f2;
  color: #b91c1c;
  font-size: 12.5px;
  line-height: 1.6;
}

.confirm__facts {
  margin: 14px 0;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.confirm__facts div {
  display: flex;
  gap: 8px;
  font-size: 13px;
}

.confirm__facts dt {
  flex: none;
  width: 34px;
  color: #a8a29e;
}

.confirm__facts dd {
  margin: 0;
  color: #292524;
  word-break: break-word;
}

.confirm__msgHead {
  font-size: 12px;
  font-weight: 600;
  color: #78716c;
  margin-bottom: 6px;
}

.confirm__text {
  margin: 0;
  padding: 12px;
  max-height: 220px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  background: #1c1917;
  color: #fed7aa;
  border-radius: 8px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  line-height: 1.7;
}

@media (max-width: 900px) {
  .stats { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .row__main { flex-wrap: wrap; }
  .row__actions { width: 100%; flex-direction: row; flex-wrap: wrap; }
  .breakdown { grid-template-columns: 1fr; }
  .confirm__facts { grid-template-columns: 1fr; }
}
</style>
