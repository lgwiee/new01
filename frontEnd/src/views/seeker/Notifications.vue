<script setup>
/**
 * 站内通知（T67 §C）
 *
 * 这是一个**真的站内通知**，不是"页面上标个黄"：
 *   表（notification）→ 生成（定时扫描 + 读接口惰性兜底，同一个幂等生成器）
 *   → 未读（徽标 + 未读数）→ 已读（单条 / 全部）。
 *
 * 现在的通知来源只有一类：**投递超过 N 天没有更新**（N 从接口拿，不写死在前端）。
 * 判据与「我的投递」页的体检完全同源，所以两处看到的是同一批数据。
 *
 * 身份：一律由后端从 token 取 userId，前端不传 —— 所以这里天然只能看到自己的通知。
 */
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import {
  getNotifications,
  markNotificationRead,
  markAllNotificationsRead,
  getNotificationOptions
} from '@/api/notification'

const router = useRouter()

const loading = ref(false)
const errorMsg = ref('')
const successMsg = ref('')

const records = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const pages = ref(1)
const unreadCount = ref(0)

const staleThresholdDays = ref(14)
const typeLabels = ref({})

function flash (msg) {
  successMsg.value = msg
  setTimeout(() => { successMsg.value = '' }, 2500)
}

/**
 * 把最新未读数广播给导航栏铃铛（T67 §C）。
 *
 * <p>否则会出现"页面说 0 条未读、铃铛还挂着 3"的矛盾画面 —— 因为 Navbar 原来
 * 只在**路由切换**时刷新，而"点已读"不换路由。这里用浏览器原生事件在本页内同步，
 * 不引依赖、不新增请求。数值由本页权威给出，Navbar 直接采用。
 */
function broadcastUnread () {
  try {
    window.dispatchEvent(new CustomEvent('notification:unread-changed', {
      detail: { unreadCount: unreadCount.value }
    }))
  } catch (e) {
    // 非浏览器环境（如 SSR/测试）忽略即可，徽标本身会随下次换页自愈
  }
}

async function loadOptions () {
  try {
    const res = await getNotificationOptions()
    if (res?.code === 200 && res.data) {
      if (res.data.staleThresholdDays) staleThresholdDays.value = res.data.staleThresholdDays
      const map = {}
      ;(res.data.types || []).forEach((t) => { map[t.code] = t.label })
      typeLabels.value = map
    }
  } catch (e) {
    console.warn('读取通知字典失败（已降级，仍可读通知）:', e)
  }
}

async function load () {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await getNotifications({ page: page.value, size: size.value })
    if (res?.code === 200 && res.data) {
      records.value = res.data.records || []
      total.value = res.data.total || 0
      pages.value = res.data.pages || 1
      page.value = res.data.page || 1
      unreadCount.value = res.data.unreadCount || 0
    } else {
      errorMsg.value = res?.message || '加载通知失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '加载通知失败，请确认已登录且 match-service 在运行'
  } finally {
    loading.value = false
  }
}

async function readOne (item) {
  if (item.isRead === 1) return
  try {
    const res = await markNotificationRead(item.id)
    if (res?.code === 200) {
      item.isRead = 1
      unreadCount.value = Math.max(0, unreadCount.value - 1)
      broadcastUnread()
    } else {
      errorMsg.value = res?.message || '标记已读失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '标记已读失败'
  }
}

async function readAll () {
  if (!unreadCount.value) {
    flash('没有未读通知')
    return
  }
  try {
    const res = await markAllNotificationsRead()
    if (res?.code === 200) {
      records.value.forEach((r) => { r.isRead = 1 })
      unreadCount.value = res.data?.unreadCount ?? 0
      broadcastUnread()
      flash(`已把 ${res.data?.markedCount ?? 0} 条标为已读`)
      await load()
    } else {
      errorMsg.value = res?.message || '全部已读失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '全部已读失败'
  }
}

function changePage (p) {
  page.value = p
  load()
}

const fmt = (v) => (v ? String(v).replace('T', ' ').slice(0, 16) : '—')

onMounted(async () => {
  await loadOptions()
  await load()
})
</script>

<template>
  <div class="notifications">
    <header class="page-head">
      <div>
        <h1>
          站内通知
          <span v-if="unreadCount" class="unread-pill">{{ unreadCount }} 条未读</span>
        </h1>
        <p class="sub">
          系统会主动盯着你的投递流水线：非终态且超过
          <b>{{ staleThresholdDays }}</b> 天没有状态变更的投递，会在这里生成一条提醒。
        </p>
        <p class="sub hint-line">
          同一件事只会提醒一次（幂等）—— 已读之后不会被重新推成未读，也不会重复堆同样的提醒。
        </p>
      </div>
      <div class="head-actions">
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
        <el-button size="small" type="primary" :disabled="!unreadCount" @click="readAll">全部标记已读</el-button>
      </div>
    </header>

    <el-alert v-if="errorMsg" type="error" class="mb" @close="errorMsg = ''">
      <template #title>{{ errorMsg }}</template>
    </el-alert>
    <el-alert v-if="successMsg" type="success" :closable="false" class="mb">
      <template #title>{{ successMsg }}</template>
    </el-alert>

    <section v-loading="loading" class="list">
      <p v-if="!loading && !records.length" class="empty">
        还没有通知。当有投递超过 {{ staleThresholdDays }} 天没有进展时，这里会出现提醒
        —— 想先看看自己的流水线，去<a @click="router.push('/seeker/applications')">「我的投递」</a>。
      </p>

      <article
        v-for="n in records"
        :key="n.id"
        class="n-card"
        :class="{ unread: n.isRead === 0 }"
        @click="readOne(n)"
      >
        <div class="dot" :class="{ on: n.isRead === 0 }"></div>
        <div class="n-body">
          <div class="n-head">
            <h3>{{ n.title }}</h3>
            <el-tag size="small" effect="plain" type="warning">
              {{ typeLabels[n.type] || n.type }}
            </el-tag>
          </div>
          <p class="content">{{ n.content }}</p>
          <div class="n-foot">
            <span class="time">生成于 {{ fmt(n.createdAt) }}</span>
            <span v-if="n.isRead === 1" class="read-at">已读 {{ fmt(n.readAt) }}</span>
            <span v-else class="unread-tip">点这条即标为已读</span>
          </div>
        </div>
      </article>
    </section>

    <div v-if="pages > 1" class="pager">
      <el-button size="small" :disabled="page <= 1" @click="changePage(page - 1)">上一页</el-button>
      <span class="pager-text">{{ page }} / {{ pages }}（共 {{ total }} 条）</span>
      <el-button size="small" :disabled="page >= pages" @click="changePage(page + 1)">下一页</el-button>
    </div>
  </div>
</template>

<style scoped>
.notifications {
  max-width: 960px;
  margin: 0 auto;
  /* T71 §B：顶部留白从 32px 提到 96px。
     导航栏是 position:fixed、容器高 64px（滚动后 +1px 下边框 = 底边 65px），
     而原先这里只有 32px 上内边距 ⇒ 标题「站内通知」的 top=32 < 65，
     **被固定导航栏盖掉一半**（实测：标题 top=32，肉眼只看到下半截）。
     96px 是与 JobList.vue 的 .page-header（padding: 96px 0 40px）一致的既有做法 ——
     不新造数值，同站同类页面取同一个留位。 */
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
  display: flex;
  align-items: center;
  gap: 10px;
}

.unread-pill {
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  background: #ef4444;
  border-radius: 9999px;
  padding: 3px 12px;
}

.sub {
  color: #57534e;
  font-size: 14px;
  margin: 0;
  max-width: 640px;
  line-height: 1.6;
}

.hint-line {
  color: #a8a29e;
  font-size: 13px;
  margin-top: 6px;
}

.head-actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}

.mb {
  margin-bottom: 16px;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 80px;
}

.empty {
  color: #a8a29e;
  font-size: 14px;
  background: #ffffff;
  border: 1px dashed #e7e5e4;
  border-radius: 12px;
  padding: 28px;
  text-align: center;
  line-height: 1.8;
}

.empty a {
  color: #f97316;
  cursor: pointer;
}

.n-card {
  display: flex;
  gap: 12px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 16px 18px;
  cursor: pointer;
  transition: all 0.15s;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.n-card:hover {
  border-color: #fdba74;
}

.n-card.unread {
  background: #fffbf5;
  border-color: #fed7aa;
}

.dot {
  flex-shrink: 0;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #e7e5e4;
  margin-top: 8px;
}

.dot.on {
  background: #ef4444;
}

.n-body {
  flex: 1;
  min-width: 0;
}

.n-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.n-head h3 {
  font-size: 15px;
  color: #18181b;
  margin: 0;
  font-weight: 600;
}

.content {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 8px 0 0;
}

.n-foot {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 10px;
  font-size: 12px;
  color: #a8a29e;
}

.read-at {
  color: #22c55e;
}

.unread-tip {
  color: #f97316;
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  margin-top: 20px;
}

.pager-text {
  font-size: 13px;
  color: #57534e;
}
</style>
