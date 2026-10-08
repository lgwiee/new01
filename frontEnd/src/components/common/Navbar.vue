<script setup>
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElDropdown, ElDropdownMenu, ElDropdownItem, ElAvatar, ElIcon } from 'element-plus'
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
import { getUnreadCount } from '@/api/notification'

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
})

onUnmounted(() => {
  window.removeEventListener('notification:unread-changed', onUnreadChanged)
})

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
  { path: '/seeker/applications', label: '我的投递' },
  { path: '/seeker/stories', label: '经历素材' },
  { path: '/seeker/questions', label: '面试题库' },
  { path: '/seeker/resume', label: '简历管理' }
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
        <span class="navbar__logoText">SmartRecruit</span>
      </router-link>

      <!-- Navigation Links -->
      <nav class="navbar__links">
        <router-link
          v-for="link in navLinks"
          :key="link.path"
          :to="link.path"
          class="navbar__link"
          :class="{ 'navbar__link--active': isActive(link.path) }"
        >
          {{ link.label }}
        </router-link>
      </nav>

      <!-- User Menu -->
      <div class="navbar__user">
        <!-- 已登录：铃铛（未读徽标）+ 头像下拉 -->
        <template v-if="isLoggedIn">
          <button
            class="navbar__bell"
            title="站内通知"
            @click="router.push('/seeker/notifications')"
          >
            <el-badge
              :value="unreadCount"
              :hidden="!unreadCount"
              :max="99"
              class="navbar__bellBadge"
            >
              <el-icon :size="18"><Bell /></el-icon>
            </el-badge>
          </button>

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

        <!-- 未登录：显示登录/注册按钮 -->
        <template v-else>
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

@media (max-width: 768px) {
  .navbar__links {
    display: none;
  }

  .navbar__username {
    display: none;
  }
}
</style>
