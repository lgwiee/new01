<script setup>
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElDropdown, ElDropdownMenu, ElDropdownItem } from 'element-plus/es/components/dropdown/index.mjs'
import { ElAvatar } from 'element-plus/es/components/avatar/index.mjs'
import { ElIcon } from 'element-plus/es/components/icon/index.mjs'
import { ElPopover } from 'element-plus/es/components/popover/index.mjs'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import {
  User,
  Document,
  Setting,
  SwitchButton,
  ArrowDown,
  Bell
} from '@element-plus/icons-vue'
import { useUserStore } from '@/store/user'
import { storeToRefs } from 'pinia'
import { getToken } from '@/utils/auth'
import {
  getUnreadCount,
  getNotifications,
  markNotificationRead,
  markAllNotificationsRead
} from '@/api/notification'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const { userInfo } = storeToRefs(userStore)

const isAdmin = computed(() => userInfo.value?.role === 1)

const isLoggedIn = computed(() => !!getToken())

const isScrolled = ref(false)

/**
 * 未读通知数（T67 §C）。
 *
 * <p>为什么单独拉一个数、而不是拉一页通知去数：徽标挂在**每一个页面**上，
 * 它只需要一个整数。后端也为它专门开了一个 /unread-count 接口。
 *
 * <p>为什么失败就当 0：徽标是装饰性的辅助信息，它取不到时不该在导航栏弹错误、
 * 更不该把用户踢去登录页 —— 真正的鉴权失败由页面自己的请求去触发统一处理。
 */
const unreadCount = ref(0)

async function loadUnread () {
  if (!getToken()) {
    unreadCount.value = 0
    return
  }
  try {
    const res = await getUnreadCount()
    if (res?.code === 200 && res.data) {
      unreadCount.value = res.data.unreadCount || 0
    }
  } catch (e) {
    // 静默降级：徽标不显示即可，不影响页面本身
    unreadCount.value = 0
  }
}

const handleScroll = () => {
  isScrolled.value = window.scrollY > 20
}

if (typeof window !== 'undefined') {
  window.addEventListener('scroll', handleScroll)
}

onMounted(() => {
  if (getToken() && !userInfo.value) {
    userStore.fetchUserInfo()
  }
  loadUnread()
  // 通知页读到/读完后会广播一次未读数，这里直接采用广播里的值 ——
  // 不重新发请求，避免"页面已经说 2，徽标还去拉回来一个 3"的竞态。
  window.addEventListener('notification:unread-changed', onUnreadChanged)
  // T204 N2：切回这个标签页时刷新一次。
  // watch(route.path) 只能覆盖"换了页面"，覆盖不到"页面没换、只是把窗口切走又切回来"——
  // 那段时间里别人发来的通知，徽标会一直停在旧数字上。
  // 用 visibilitychange 而不是定时器：不做任何事的时候一次请求都不发。
  document.addEventListener('visibilitychange', onVisibilityChange)
})

onUnmounted(() => {
  window.removeEventListener('notification:unread-changed', onUnreadChanged)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})

/**
 * 标签页由隐藏变为可见时拉一次未读数（T204 N2）。
 *
 * <p>为什么不在 hidden 时也拉：隐藏状态下用户看不到徽标，那一次请求纯属浪费。
 * <p>为什么不做防抖：visibilitychange 的触发频率由用户切窗口主导，不存在连发；
 * 加一层时间窗反而会让"切回来立刻看到新数字"变成"等 1 秒才变"。
 */
function onVisibilityChange () {
  if (document.visibilityState === 'visible') loadUnread()
}

/**
 * 接收通知页广播的未读数。
 *
 * <p>为什么不是"订阅后端推送"：本项目没有 WebSocket/MQ，为一个徽标引一套实时通道
 * 不划算。而"读通知"是**同一个标签页里**发生的动作，用浏览器原生事件在这一页内
 * 同步就够了 —— 零依赖、零新增请求。跨标签页/跨设备不做保证（下次换页会重新拉）。
 */
function onUnreadChanged (e) {
  const v = e?.detail?.unreadCount
  if (typeof v === 'number') unreadCount.value = v
  else loadUnread()
}

// ============================================================
// 站内通知「页中页小卡片」（T70 §B）
//
// 铃铛从"整页跳走"（router.push('/seeker/notifications')）改成就地弹卡片：
// 用户不必离开当前页就能读完最近的通知；整页通知页保留为「全部」视图。
//
// 为什么用 el-popover 而不是 el-dropdown：
//   el-dropdown 的语义是"选一项菜单项"，它按 item 渲染、点击即收起，且不适合承载
//   变长的列表 + 头部操作 + 底部入口这种"一块小页面"。el-popover 装的就是任意内容，
//   还能手动控制开合（点某条通知跳转前需要主动关掉卡片）。
// ============================================================

/** 卡片最多显示几条未读（工单要求 8~10，这里取 8）。 */
const NOTI_CARD_SIZE = 8

/** 通知类型 → 对应业务页（T70 §B-4）。没有映射的类型只做"标记已读"，不跳空白页。 */
const NOTIFICATION_TARGETS = {
  APPLICATION_STALE: '/seeker/plan'
}

const popoverVisible = ref(false)
const notiLoading = ref(false)
const notiRecords = ref([])

/**
 * 某条通知要跳到哪个业务页；没有目标页返回 null。
 *
 * T193：优先用服务端写进 notification.link_url 的深链（岗位标注结果 →
 * /seeker/jobs?open=<id>、公告 → 管理员填的站内路径）。老类型没有这一列，
 * 继续走 NOTIFICATION_TARGETS 的静态映射，行为与改前逐字一致。
 */
function targetOf (n) {
  return n?.linkUrl || NOTIFICATION_TARGETS[n?.type] || null
}

/**
 * 相对时间：卡片里"3 分钟前"比完整时间戳更好读。
 * 解析失败就退回截断后的原始串，不猜。
 */
function relativeTime (v) {
  if (!v) return ''
  const t = new Date(String(v).replace(' ', 'T')).getTime()
  if (Number.isNaN(t)) return String(v).replace('T', ' ').slice(0, 16)
  const min = Math.floor((Date.now() - t) / 60000)
  if (min < 1) return '刚刚'
  if (min < 60) return `${min} 分钟前`
  const h = Math.floor(min / 60)
  if (h < 24) return `${h} 小时前`
  const d = Math.floor(h / 24)
  if (d < 30) return `${d} 天前`
  return String(v).replace('T', ' ').slice(0, 10)
}

/** 把未读数广播出去（与通知页共用同一个 CustomEvent，保证两处徽标一致）。 */
function broadcastUnread () {
  try {
    window.dispatchEvent(new CustomEvent('notification:unread-changed', {
      detail: { unreadCount: unreadCount.value }
    }))
  } catch (e) {
    // 非浏览器环境忽略；徽标本身会随下次换页自愈
  }
}

/** 打开卡片时拉一次最近通知。游客态不发请求（由 openBellGuest 提前拦下）。 */
async function loadNotiCard () {
  if (!getToken()) {
    notiRecords.value = []
    return
  }
  notiLoading.value = true
  try {
    const res = await getNotifications({ page: 1, size: NOTI_CARD_SIZE })
    if (res?.code === 200 && res.data) {
      notiRecords.value = res.data.records || []
      // 列表响应里带的 unreadCount 是"全部未读数"，与徽标共用同一个数
      unreadCount.value = res.data.unreadCount || 0
    }
  } catch (e) {
    // 静默降级：卡片取不到就显示空态，不弹错、不踢登录
    notiRecords.value = []
  } finally {
    notiLoading.value = false
  }
}

/**
 * 游客点铃铛（T70 §B-5）：不请求、不显示徽标，只给一句明确提示，而不是静默。
 * 与 §A-2 的口径一致。
 */
function openBellGuest () {
  ElMessage.warning('请先登录')
}

/** 卡片内「全部已读」（复用 /notification/read-all）。 */
async function readAllInCard () {
  if (!unreadCount.value) {
    ElMessage.info('没有未读通知')
    return
  }
  try {
    const res = await markAllNotificationsRead()
    if (res?.code === 200) {
      notiRecords.value.forEach((r) => { r.isRead = 1 })
      unreadCount.value = res.data?.unreadCount ?? 0
      broadcastUnread()
      ElMessage.success(`已把 ${res.data?.markedCount ?? 0} 条标为已读`)
    } else {
      ElMessage.error(res?.message || '全部已读失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '全部已读失败')
  }
}

/**
 * 点某条通知（T70 §B-4）。
 *
 * 顺序很重要：**先就地标记已读**（无论有没有目标页，点了就算看过），再按类型跳转。
 *  - 有目标页（如 APPLICATION_STALE → /seeker/applications）：关掉卡片后 router.push；
 *    单次 push，不制造多余的历史记录，所以浏览器后退能干净地回到本页。
 *  - 没有目标页：只标记已读并给一句提示，**不跳空白页**。
 */
async function openNotification (n) {
  if (n.isRead === 0) {
    try {
      const res = await markNotificationRead(n.id)
      if (res?.code === 200) {
        n.isRead = 1
        unreadCount.value = Math.max(0, unreadCount.value - 1)
        broadcastUnread()
      }
    } catch (e) {
      // 标记失败不阻断跳转：目标是"把用户送到该去的地方"，不该被这一步卡住
    }
  }
  const target = targetOf(n)
  if (!target) {
    ElMessage.success('已标记为已读')
    return
  }
  popoverVisible.value = false
  router.push(target)
}

/** 卡片底部「查看全部」→ 整页通知视图。 */
function goAllNotifications () {
  popoverVisible.value = false
  router.push('/seeker/notifications')
}

// 换页时刷新徽标：用户可能刚在通知页读完，也可能在别的页面待久了。
// 只按 path 变化触发，不做轮询 —— 轮询会给每个页面都挂一个定时器，
// 对一个"页页都有导航栏"的组件来说代价不成比例。
watch(() => route.path, () => {
  loadUnread()
})

const navLinks = [
  { path: '/seeker/home', label: '首页' },
  { path: '/seeker/jobs', label: '职位' },
  { path: '/seeker/match', label: '智能匹配' },
  { path: '/seeker/plan', label: '计划' },
  { path: '/seeker/stories', label: '经历素材' },
  { path: '/seeker/questions', label: '面试题库' },
  { path: '/seeker/resume', label: '简历管理' },
  { path: '/seeker/tools', label: '工具' }
]

const isActive = (path) => {
  return route.path === path || route.path.startsWith(path + '/')
}

const handleCommand = async (command) => {
  switch (command) {
    case 'profile':
      router.push('/seeker/profile')
      break
    case 'resume':
      router.push('/seeker/resume')
      break
    case 'admin':
      router.push('/admin/dashboard')
      break
    case 'logout':
      userStore.logout()
      router.push('/login')
      break
  }
}

const getInitials = (name) => {
  if (!name) return 'U'
  return name.slice(0, 1).toUpperCase()
}
</script>

<template>
  <header class="navbar" :class="{ 'navbar--scrolled': isScrolled }">
    <div class="navbar__container">
      <!-- Logo -->
      <router-link to="/seeker/home" class="navbar__logo">
        <svg width="32" height="32" viewBox="0 0 32 32" fill="none">
          <rect width="32" height="32" rx="8" fill="#18181b"/>
          <path d="M8 16L14 10L20 16L14 22L8 16Z" fill="#f97316"/>
          <path d="M15 16L21 10L25 14V18L21 22L15 16Z" fill="#fb923c" fill-opacity="0.7"/>
        </svg>
        <!-- T72 §2：LOGO 上的英文标识。
             全站**中文**自称已统一为「智能招聘系统」（index.html 的 <title>、
             config/index.js 的 appTitle、登录页品牌名与 h1、协议文案都一致）。
             这里是**英文标识**位，按 T72 §2 的口径保留 SmartRecruit —— 它和
             「智能招聘系统」是同一个项目的英文名/中文名，不是两个互相打架的品牌。
             将来若要连 Logo 一起换成中文，改这一行 + AdminLayout 的同名 span 即可。 -->
        <span class="navbar__logoText">SmartRecruit</span>
      </router-link>

      <!-- Navigation Links -->
      <nav class="navbar__links" aria-label="主导航">
        <router-link
          v-for="link in navLinks"
          :key="link.path"
          :to="link.path"
          class="navbar__link"
          :aria-current="isActive(link.path) ? 'page' : undefined"
          :class="{ 'navbar__link--active': isActive(link.path) }"
        >
          {{ link.label }}
        </router-link>
      </nav>

      <el-dropdown class="navbar__mobile-menu" trigger="click" @command="router.push($event)">
        <button type="button" class="navbar__menu-button">菜单 <el-icon><ArrowDown /></el-icon></button>
        <template #dropdown>
          <el-dropdown-menu aria-label="主导航">
            <el-dropdown-item v-for="link in navLinks" :key="link.path" :command="link.path">
              {{ link.label }}
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>

      <!-- User Menu -->
      <div class="navbar__user">
        <!-- 已登录：铃铛（页中页通知卡片）+ 头像下拉 -->
        <template v-if="isLoggedIn">
          <el-popover
            v-model:visible="popoverVisible"
            placement="bottom-end"
            :width="360"
            trigger="click"
            popper-class="noti-popper"
            @show="loadNotiCard"
          >
            <template #reference>
              <button class="navbar__bell" title="站内通知">
                <el-badge
                  :value="unreadCount"
                  :hidden="!unreadCount"
                  :max="99"
                  class="navbar__bellBadge"
                >
                  <el-icon :size="18"><Bell /></el-icon>
                </el-badge>
              </button>
            </template>

            <!-- 卡片（T70 §B）：头部未读数 + 全部已读 / 未读列表 / 底部查看全部 -->
            <div class="noti-card">
              <header class="noti-card__head">
                <span class="noti-card__title">
                  站内通知
                  <span v-if="unreadCount" class="noti-card__pill">{{ unreadCount }} 条未读</span>
                </span>
                <button
                  class="noti-card__readall"
                  :disabled="!unreadCount"
                  @click="readAllInCard"
                >全部已读</button>
              </header>

              <div class="noti-card__list">
                <p v-if="notiLoading" class="noti-card__empty">加载中…</p>
                <p v-else-if="!notiRecords.length" class="noti-card__empty">还没有通知</p>
                <button
                  v-for="n in notiRecords"
                  :key="n.id"
                  class="noti-item"
                  :class="{ 'noti-item--unread': n.isRead === 0 }"
                  @click="openNotification(n)"
                >
                  <span class="noti-item__dot" :class="{ on: n.isRead === 0 }"></span>
                  <span class="noti-item__body">
                    <span class="noti-item__title">{{ n.title }}</span>
                    <span class="noti-item__content">{{ n.content }}</span>
                  </span>
                  <span class="noti-item__time">{{ relativeTime(n.createdAt) }}</span>
                </button>
              </div>

              <footer class="noti-card__foot">
                <button class="noti-card__more" @click="goAllNotifications">查看全部</button>
              </footer>
            </div>
          </el-popover>

          <el-dropdown trigger="click" @command="handleCommand">
            <button class="navbar__userBtn">
              <el-avatar :size="32" class="navbar__avatar">
                {{ getInitials(userInfo?.name || userInfo?.username || 'U') }}
              </el-avatar>
              <span class="navbar__username">{{ userInfo?.name || userInfo?.username || '用户' }}</span>
              <el-icon class="navbar__arrow"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile">
                  <el-icon><User /></el-icon>
                  个人中心
                </el-dropdown-item>
                <el-dropdown-item command="resume">
                  <el-icon><Document /></el-icon>
                  我的简历
                </el-dropdown-item>
                <el-dropdown-item v-if="isAdmin" command="admin" divided>
                  <el-icon><Setting /></el-icon>
                  进入后台
                </el-dropdown-item>
                <el-dropdown-item command="logout" divided>
                  <el-icon><SwitchButton /></el-icon>
                  退出登录
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>

        <!-- 未登录：铃铛（点了给"请先登录"，不请求、无徽标）+ 登录/注册按钮 -->
        <template v-else>
          <button class="navbar__bell" title="站内通知" @click="openBellGuest">
            <el-icon :size="18"><Bell /></el-icon>
          </button>
          <router-link to="/login" class="navbar__authBtn">登录 / 注册</router-link>
        </template>
      </div>
    </div>
  </header>
</template>

<style scoped>
.navbar {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  z-index: 1000;
  background: rgba(250, 250, 249, 0.8);
  backdrop-filter: blur(12px);
  -webkit-backdrop-filter: blur(12px);
  border-bottom: 1px solid transparent;
  transition: all 0.3s ease;
}

.navbar--scrolled {
  background: rgba(250, 250, 249, 0.95);
  border-bottom-color: #e7e5e4;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.04);
}

.navbar__container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 0 24px;
  height: 64px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.navbar__logo {
  display: flex;
  align-items: center;
  gap: 10px;
  text-decoration: none;
  transition: opacity 0.2s ease;
}

.navbar__logo:hover {
  opacity: 0.8;
}

.navbar__logoText {
  font-size: 18px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
}

.navbar__links {
  display: flex;
  align-items: center;
  gap: 8px;
}

.navbar__link {
  padding: 8px 16px;
  font-size: 14px;
  font-weight: 500;
  color: #78716c;
  text-decoration: none;
  white-space: nowrap;
  border-radius: 8px;
  transition: all 0.2s ease;
}

.navbar__link:hover {
  color: #18181b;
  background: rgba(0, 0, 0, 0.04);
}

.navbar__link--active {
  color: #18181b;
  background: rgba(0, 0, 0, 0.06);
}

.navbar__user {
  display: flex;
  align-items: center;
  gap: 10px;
}

/* T67 §C：通知铃铛。未读数由 el-badge 显示，没有未读时徽标整体隐藏。 */
.navbar__bell {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border: 1px solid #e7e5e4;
  border-radius: 9999px;
  background: transparent;
  color: #57534e;
  cursor: pointer;
  transition: all 0.2s ease;
}

.navbar__bell:hover {
  color: #18181b;
  border-color: #d6d3d1;
  background: rgba(0, 0, 0, 0.02);
}

/* 徽标贴着铃铛右上角，不把铃铛本身挤大 */
.navbar__bellBadge :deep(.el-badge__content) {
  font-size: 11px;
  height: 16px;
  line-height: 16px;
  padding: 0 5px;
  border: none;
}

.navbar__userBtn {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 12px 6px 6px;
  background: transparent;
  border: 1px solid #e7e5e4;
  border-radius: 9999px;
  cursor: pointer;
  transition: all 0.2s ease;
}

.navbar__userBtn:hover {
  background: rgba(0, 0, 0, 0.02);
  border-color: #d6d3d1;
}

.navbar__avatar {
  background: linear-gradient(135deg, #f97316 0%, #ea580c 100%);
  color: white;
  font-weight: 600;
  font-size: 13px;
}

.navbar__username {
  font-size: 14px;
  font-weight: 500;
  color: #18181b;
}

.navbar__arrow {
  font-size: 12px;
  color: #78716c;
}

.navbar__authBtn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 8px 20px;
  font-size: 14px;
  font-weight: 600;
  color: #ffffff;
  background: #f97316;
  border-radius: 9999px;
  text-decoration: none;
  transition: all 0.2s ease;
  letter-spacing: 0.01em;
}

.navbar__authBtn:hover {
  background: #ea580c;
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.35);
}

.navbar__authBtn:active {
  transform: translateY(0);
  box-shadow: none;
}

:deep(.el-dropdown-menu__item) {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
}

:deep(.el-dropdown-menu__item--divided) {
  margin-top: 4px;
}

/* ===== T70 §B：通知「页中页小卡片」=====
   el-popover 的内容会被 teleport 到 body，但卡片节点仍带本组件的 scope 属性
   （它们是本组件模板编译出来的），所以 scoped 选择器照样命中。 */
.noti-card {
  display: flex;
  flex-direction: column;
}

.noti-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid #f5f5f4;
}

.noti-card__title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.noti-card__pill {
  font-size: 11px;
  font-weight: 600;
  color: #fff;
  background: #ef4444;
  border-radius: 9999px;
  padding: 2px 8px;
}

.noti-card__readall {
  border: none;
  background: none;
  padding: 0;
  font-family: inherit;
  font-size: 13px;
  font-weight: 500;
  color: #f97316;
  cursor: pointer;
}

.noti-card__readall:disabled {
  color: #d6d3d1;
  cursor: not-allowed;
}

.noti-card__list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-height: 340px;
  overflow-y: auto;
  margin: 6px 0;
}

.noti-card__empty {
  margin: 0;
  padding: 26px 0;
  text-align: center;
  font-size: 13px;
  color: #a8a29e;
}

.noti-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  text-align: left;
  border: none;
  background: none;
  border-radius: 10px;
  padding: 10px;
  font-family: inherit;
  cursor: pointer;
  transition: background 0.15s;
}

.noti-item:hover {
  background: #fafaf9;
}

.noti-item--unread {
  background: #fffbf5;
}

.noti-item--unread:hover {
  background: #fff7ed;
}

.noti-item__dot {
  flex: none;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #e7e5e4;
  margin-top: 6px;
}

.noti-item__dot.on {
  background: #ef4444;
}

.noti-item__body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.noti-item__title {
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  line-height: 1.4;
}

.noti-item__content {
  font-size: 12px;
  color: #78716c;
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.noti-item__time {
  flex: none;
  margin-top: 2px;
  font-size: 11px;
  color: #a8a29e;
  white-space: nowrap;
}

.noti-card__foot {
  border-top: 1px solid #f5f5f4;
  padding-top: 8px;
}

.noti-card__more {
  width: 100%;
  padding: 6px 8px;
  border: none;
  background: none;
  border-radius: 8px;
  font-family: inherit;
  font-size: 13px;
  font-weight: 500;
  color: #57534e;
  cursor: pointer;
  transition: all 0.15s;
}

.noti-card__more:hover {
  color: #f97316;
  background: #fafaf9;
}

.navbar__mobile-menu {
  display: none;
}

@media (max-width: 1023px) {
  .navbar__links {
    display: none;
  }

  .navbar__mobile-menu {
    display: inline-flex;
    margin-left: auto;
    margin-right: 12px;
  }

  .navbar__menu-button {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    padding: 6px 9px;
    border: 1px solid #d6d3d1;
    border-radius: 8px;
    background: #fff;
    color: #44403c;
    white-space: nowrap;
    cursor: pointer;
  }
}

@media (max-width: 768px) {
  .navbar__username {
    display: none;
  }
}

@media (max-width: 480px) {
  .navbar__container {
    padding-inline: 12px;
  }

  .navbar__logoText {
    font-size: 14px;
  }
}
</style>
