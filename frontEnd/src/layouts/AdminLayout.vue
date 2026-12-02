<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useUserStore } from '@/store/user'
import {
  getUnreadCount,
  getNotifications,
  markNotificationRead,
  markAllNotificationsRead,
  markNotificationsReadByType
} from '@/api/notification'
import {
  Odometer,
  OfficeBuilding,
  User,
  UserFilled,
  Monitor,
  Grid,
  Operation,
  Promotion,
  ArrowLeft,
  Expand,
  WarningFilled,
  Box,
  Bell,
  BellFilled,
  Document
} from '@element-plus/icons-vue'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const isCollapsed = ref(false)
const menuOpen = ref(false)
const sidebar = ref(null)
const navigationTrigger = ref(null)
const narrowMedia = window.matchMedia('(max-width: 768px)')
const isNarrow = ref(narrowMedia.matches)
const updateViewport = (event) => {
  isNarrow.value = event.matches
  menuOpen.value = false
}

const toggleNavigation = () => {
  if (isNarrow.value) menuOpen.value = !menuOpen.value
  else isCollapsed.value = !isCollapsed.value
}

watch(menuOpen, (open) => {
  requestAnimationFrame(() => {
    if (!isNarrow.value || open !== menuOpen.value) return
    const target = open
      ? sidebar.value?.querySelector('[aria-current="page"]') || sidebar.value?.querySelector('nav a')
      : navigationTrigger.value
    target?.focus()
  })
}, { flush: 'post' })

onMounted(() => narrowMedia.addEventListener('change', updateViewport))
onBeforeUnmount(() => narrowMedia.removeEventListener('change', updateViewport))

const menuItems = [
  { path: '/admin/dashboard', label: '数据大盘', icon: Odometer },
  { path: '/admin/jobs', label: '岗位管理', icon: OfficeBuilding },
  // T107：用户标注「岗位已下架」的核实队列。紧跟岗位管理 —— 它处理的对象就是岗位，
  // 放在"求职者管理"后面会让人以为它管的是人。
  // T193：badgeKey 决定这一项右侧显示哪个服务端未读数。
  { path: '/admin/reports', label: '标注核实', icon: WarningFilled, badgeKey: 'reportTodo' },
  { path: '/admin/seekers', label: '求职者管理', icon: User },
  { path: '/admin/spider', label: '采集控制', icon: Promotion },
  { path: '/admin/tasks', label: '任务监控', icon: Monitor },
  // T128：发布管理。图标用 Box（包裹）而不是 Upload —— 这一页不只是上传，
  // 还包含"当前清单 / 重建清单 / 历史包"三块，Box 更贴近"发布物"这件事。
  { path: '/admin/release', label: '发布管理', icon: Box },
  // T193 §C：管理端唯一的通知发放入口
  { path: '/admin/notifications', label: '通知发放', icon: Bell },
  // T218：审计日志 —— 工单指定放在「通知发放」之后；Document 图标对应"记录/台账"。
  { path: '/admin/audit-logs', label: '审计日志', icon: Document },
  { path: '/admin/users', label: '用户管理', icon: UserFilled }
]

// ── T193：未读角标 + 管理员通知中心 ─────────────────────────────────
// 两个数字都来自服务端 /notification/unread-count：
//   unreadCount      → 顶栏铃铛（与用户端铃铛同一个数）
//   reportTodoCount  → 「标注核实」菜单角标（未读的 JOB_REPORT_PENDING 行数）
// 角标不是本地计数：新标注时后端给每个管理员写一行未读待办，打开核实队列时
// 把这一类型标为已读 ⇒ 数字天然等于"上次查看之后新增的条数"。
const unreadCount = ref(0)
const reportTodoCount = ref(0)
const badgeValue = (key) => (key === 'reportTodo' ? reportTodoCount.value : 0)

const notiVisible = ref(false)
const notiRecords = ref([])

async function loadBadges () {
  try {
    const res = await getUnreadCount()
    if (res?.code === 200 && res.data) {
      unreadCount.value = res.data.unreadCount || 0
      reportTodoCount.value = res.data.reportTodoCount || 0
    }
  } catch {
    // 后端没起来时保持 0，不编一个数字出来
  }
}

async function loadNotiCard () {
  try {
    const res = await getNotifications({ page: 1, size: 8 })
    if (res?.code === 200 && res.data) {
      notiRecords.value = res.data.records || []
      unreadCount.value = res.data.unreadCount || 0
    }
  } catch {
    notiRecords.value = []
  }
}

async function openNotification (n) {
  if (n.isRead === 0) {
    try {
      const res = await markNotificationRead(n.id)
      if (res?.code === 200) {
        n.isRead = 1
        unreadCount.value = Math.max(0, unreadCount.value - 1)
        await loadBadges()
      }
    } catch { /* 标记失败不阻断跳转 */ }
  }
  if (n.linkUrl) {
    notiVisible.value = false
    router.push(n.linkUrl)
  }
}

async function readAllInCard () {
  try {
    const res = await markAllNotificationsRead()
    if (res?.code === 200) {
      notiRecords.value.forEach(r => { r.isRead = 1 })
      await loadBadges()
      await loadNotiCard()
    }
  } catch { /* 静默降级 */ }
}

watch(() => route.path, async (path) => {
  await loadBadges()
  if (path === '/admin/reports') {
    // 看过队列就把待办角标清零；之后新标注再累加。
    try {
      await markNotificationsReadByType('JOB_REPORT_PENDING')
      await loadBadges()
    } catch { /* 失败保留原角标，不假装已读 */ }
  }
})

onMounted(loadBadges)

const handleLogout = () => {
  userStore.logout()
  router.push('/login')
}
</script>

<template>
  <div
    class="admin-layout"
    :class="{ 'admin-layout--collapsed': isCollapsed, 'admin-layout--menu-open': menuOpen }"
    @keydown.esc="menuOpen = false"
  >
    <button v-if="menuOpen" type="button" class="admin-backdrop" aria-label="关闭管理菜单" @click="menuOpen = false" />
    <!-- 左侧 Sidebar -->
    <aside id="admin-sidebar" ref="sidebar" class="admin-sidebar">
      <!-- Logo -->
      <div class="admin-sidebar__logo">
        <div class="admin-sidebar__logoIcon">
          <svg width="22" height="22" viewBox="0 0 24 24" fill="none">
            <rect x="2" y="2" width="20" height="20" rx="5" fill="#f97316"/>
            <path d="M7 12h10M12 7v10" stroke="#fff" stroke-width="2" stroke-linecap="round"/>
          </svg>
        </div>
        <!-- T72 §2：英文标识位，与前台 Navbar 的 logo 保持一致（中文自称统一为「智能招聘系统」） -->
        <span v-if="!isCollapsed || menuOpen" class="admin-sidebar__logoText">SmartRecruit</span>
      </div>

      <!-- 角色标签 -->
      <div v-if="!isCollapsed || menuOpen" class="admin-sidebar__role">
        <span class="admin-sidebar__roleIcon">
          <el-icon><Operation /></el-icon>
        </span>
        管理员
      </div>

      <!-- 导航菜单 -->
      <nav class="admin-sidebar__nav">
        <router-link
          v-for="item in menuItems"
          :key="item.path"
          :to="item.path"
          :aria-label="item.label"
          class="admin-sidebar__menuItem"
          :class="{ 'admin-sidebar__menuItem--active': route.path === item.path }"
          @click="menuOpen = false"
        >
          <el-icon class="admin-sidebar__menuIcon"><component :is="item.icon" /></el-icon>
          <span v-if="!isCollapsed || menuOpen" class="admin-sidebar__menuLabel">{{ item.label }}</span>
          <!-- T193：待核实未读角标（服务端 reportTodoCount，不是本地猜的数） -->
          <span
            v-if="item.badgeKey && badgeValue(item.badgeKey)"
            class="admin-sidebar__menuBadge"
            :title="`上次查看后新增 ${badgeValue(item.badgeKey)} 条待核实`"
          >{{ badgeValue(item.badgeKey) }}</span>
        </router-link>
      </nav>

      <!-- 底部操作 -->
      <div class="admin-sidebar__footer">
        <router-link to="/seeker/home" class="admin-sidebar__menuItem" aria-label="返回前台">
          <el-icon class="admin-sidebar__menuIcon"><ArrowLeft /></el-icon>
          <span v-if="!isCollapsed || menuOpen" class="admin-sidebar__menuLabel">返回前台</span>
        </router-link>
        <button class="admin-sidebar__menuItem admin-sidebar__logout" aria-label="退出登录" @click="handleLogout">
          <el-icon class="admin-sidebar__menuIcon"><Promotion /></el-icon>
          <span v-if="!isCollapsed || menuOpen" class="admin-sidebar__menuLabel">退出登录</span>
        </button>
      </div>
    </aside>

    <!-- 右侧内容区 -->
    <div class="admin-main" :inert="isNarrow && menuOpen">
      <!-- 顶部 Bar -->
      <header class="admin-header">
        <div class="admin-header__left">
          <button
            ref="navigationTrigger"
            type="button"
            class="admin-header__collapse"
            aria-label="切换管理菜单"
            aria-controls="admin-sidebar"
            :aria-expanded="isNarrow ? menuOpen : !isCollapsed"
            @click="toggleNavigation"
          >
            <el-icon :size="18"><Expand /></el-icon>
          </button>
        </div>
        <div class="admin-header__right">
          <!-- T193：管理员通知中心（含「有 N 条岗位标注待核实」系统消息） -->
          <el-popover
            v-model:visible="notiVisible"
            :width="360"
            trigger="click"
            placement="bottom-end"
            @show="loadNotiCard"
          >
            <template #reference>
              <el-badge :value="unreadCount" :hidden="!unreadCount" class="admin-header__badge">
                <el-button text class="admin-header__bell" aria-label="通知中心">
                  <el-icon :size="18"><BellFilled /></el-icon>
                </el-button>
              </el-badge>
            </template>
            <div class="admin-noti">
              <div class="admin-noti__head">
                <b>通知中心 <span v-if="unreadCount" class="admin-noti__count">{{ unreadCount }} 条未读</span></b>
                <el-button link type="primary" size="small" :disabled="!unreadCount" @click="readAllInCard">全部已读</el-button>
              </div>
              <div v-if="notiRecords.length" class="admin-noti__list">
                <div
                  v-for="n in notiRecords"
                  :key="n.id"
                  class="admin-noti__item"
                  :class="{ 'admin-noti__item--unread': n.isRead === 0 }"
                  @click="openNotification(n)"
                >
                  <div class="admin-noti__title">{{ n.title }}</div>
                  <div class="admin-noti__content">{{ n.content }}</div>
                </div>
              </div>
              <p v-else class="admin-noti__empty">暂无通知</p>
            </div>
          </el-popover>
          <span class="admin-header__user">{{ userStore.userInfo?.username || '管理员' }}</span>
          <div class="admin-header__avatar">
            {{ (userStore.userInfo?.username || 'A')[0].toUpperCase() }}
          </div>
        </div>
      </header>

      <!-- 页面内容 -->
      <main class="admin-content">
        <router-view />
      </main>
    </div>
  </div>
</template>

<style scoped>
/*
 * T72 §1：本布局现在是**顶层路由**（/admin/**，见 router/index.js），
 * 不再是 DefaultLayout 的子路由。
 *
 * 改之前：DefaultLayout 先渲染前台固定导航栏（height 64px + 1px 边框 = 底边 65px，
 * z-index 1000），本布局紧接着渲染自己的顶栏（sticky, top:0, height 60px）与
 * 固定侧栏（top:0, height:100vh, z-index 100）—— 两者都从视口 y=0 开始画，
 * 于是后台顶栏、侧栏 Logo 与「管理员」标签**整条压在导航栏底下**，既看不见也点不到
 * （CDP 实测：/admin/dashboard 与 /admin/jobs 的 .admin-header top=0/bottom=60）。
 *
 * 所以下面这些 top: 0 是**正确值**，不需要为了避开导航栏改成 65px：
 * 后台已经不在前台布局里了，它的 0 就是视口顶部。
 * 一旦有人再把 admin 挂回 DefaultLayout，这两个 0 会立刻重新被压住 —— 别这么做。
 */
.admin-layout {
  display: flex;
  min-height: 100vh;
  background: #fafaf9;
}

/* Sidebar */
.admin-sidebar {
  width: 220px;
  background: #ffffff;
  border-right: 1px solid #e7e5e4;
  display: flex;
  flex-direction: column;
  position: fixed;
  top: 0;
  left: 0;
  height: 100vh;
  z-index: 100;
  transition: width 0.3s ease;
}

.admin-layout--collapsed .admin-sidebar {
  width: 64px;
}

/* Logo */
.admin-sidebar__logo {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 20px 16px;
  border-bottom: 1px solid #f5f5f4;
}

.admin-sidebar__logoIcon {
  flex-shrink: 0;
  display: flex;
  align-items: center;
}

.admin-sidebar__logoText {
  font-size: 16px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  white-space: nowrap;
}

/* 角色标签 */
.admin-sidebar__role {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 16px;
  font-size: 12px;
  color: #a8a29e;
  font-weight: 500;
  border-bottom: 1px solid #f5f5f4;
}

.admin-sidebar__roleIcon {
  color: #f97316;
  display: flex;
}

/* 导航 */
.admin-sidebar__nav {
  flex: 1;
  padding: 12px 8px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.admin-sidebar__menuItem {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  color: #57534e;
  font-size: 14px;
  font-weight: 500;
  text-decoration: none;
  transition: background-color 0.15s ease, color 0.15s ease;
  cursor: pointer;
  border: none;
  background: none;
  width: 100%;
  text-align: left;
}

.admin-sidebar__menuItem:hover {
  background: #f5f5f4;
  color: #18181b;
}

.admin-sidebar__menuItem--active {
  background: rgba(249, 115, 22, 0.08);
  color: #f97316;
}

.admin-sidebar__menuItem--active:hover {
  background: rgba(249, 115, 22, 0.12);
  color: #f97316;
}

.admin-sidebar__menuIcon {
  font-size: 16px;
  flex-shrink: 0;
  width: 20px;
  display: flex;
  justify-content: center;
}

.admin-sidebar__menuLabel {
  white-space: nowrap;
  overflow: hidden;
}

/* T193：待核实未读角标 */
.admin-sidebar__menuBadge {
  margin-left: auto;
  flex-shrink: 0;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9999px;
  background: #ef4444;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 18px;
  text-align: center;
}

/* 底部 */
.admin-sidebar__footer {
  padding: 8px 8px 16px;
  border-top: 1px solid #f5f5f4;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.admin-sidebar__logout {
  color: #78716c;
}

.admin-sidebar__logout:hover {
  background: #fef2f2;
  color: #ef4444;
}

/* Main */
.admin-main {
  flex: 1;
  min-width: 0;
  margin-left: 220px;
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  transition: margin-left 0.3s ease;
}

.admin-layout--collapsed .admin-main {
  margin-left: 64px;
}

/* Header */
.admin-header {
  background: #ffffff;
  border-bottom: 1px solid #e7e5e4;
  padding: 0 24px;
  height: 60px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  position: sticky;
  top: 0;
  z-index: 50;
}

.admin-header__collapse {
  display: grid;
  place-items: center;
  padding: 8px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: #78716c;
  cursor: pointer;
}

.admin-header__collapse:hover { background: #f5f5f4; }

.admin-header__right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.admin-header__user {
  font-size: 14px;
  color: #57534e;
  font-weight: 500;
}

/* T193：管理员通知中心 */
.admin-header__badge {
  margin-right: 6px;
  line-height: 1;
}

.admin-header__bell {
  color: #78716c;
  padding: 6px;
}

.admin-noti__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 10px;
  border-bottom: 1px solid #f5f5f4;
  font-size: 14px;
}

.admin-noti__count {
  margin-left: 6px;
  color: #ef4444;
  font-size: 12px;
}

.admin-noti__list {
  max-height: 320px;
  overflow-y: auto;
}

.admin-noti__item {
  padding: 10px 4px;
  border-bottom: 1px solid #f5f5f4;
  cursor: pointer;
}

.admin-noti__item:hover {
  background: #fafaf9;
}

.admin-noti__item--unread .admin-noti__title {
  color: #ea580c;
  font-weight: 600;
}

.admin-noti__title {
  font-size: 13px;
  color: #18181b;
}

.admin-noti__content {
  margin-top: 4px;
  font-size: 12px;
  color: #78716c;
  line-height: 1.6;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.admin-noti__empty {
  margin: 0;
  padding: 24px 0;
  text-align: center;
  color: #a8a29e;
  font-size: 13px;
}

.admin-header__avatar {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: linear-gradient(135deg, #f97316 0%, #ea580c 100%);
  color: #fff;
  font-size: 13px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
}

/* Content */
.admin-content {
  flex: 1;
  min-width: 0;
  padding: 24px;
}

.admin-backdrop { display: none; }

/* 响应式 */
@media (max-width: 768px) {
  .admin-sidebar, .admin-layout--collapsed .admin-sidebar {
    width: min(220px, calc(100vw - 48px));
    height: 100dvh;
    overflow-y: auto;
    overscroll-behavior: contain;
    transform: translateX(-100%);
    visibility: hidden;
  }
  .admin-layout--menu-open .admin-sidebar {
    transform: translateX(0);
    visibility: visible;
  }
  .admin-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 90;
    border: 0;
    padding: 0;
    background: rgb(28 25 23 / 30%);
  }
  .admin-main, .admin-layout--collapsed .admin-main {
    margin-left: 0;
  }
  .admin-header, .admin-content { padding-inline: 14px; }
}
</style>
