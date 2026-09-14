<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElDropdown, ElDropdownMenu, ElDropdownItem, ElAvatar, ElIcon } from 'element-plus'
import {
  User,
  Document,
  Setting,
  SwitchButton,
  ArrowDown
} from '@element-plus/icons-vue'
import { useUserStore } from '@/store/user'
import { storeToRefs } from 'pinia'
import { getToken } from '@/utils/auth'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const { userInfo } = storeToRefs(userStore)

const isAdmin = computed(() => userInfo.value?.role === 1)

const isLoggedIn = computed(() => !!getToken())

const isScrolled = ref(false)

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
})

const navLinks = [
  { path: '/seeker/home', label: '首页' },
  { path: '/seeker/jobs', label: '职位' },
  { path: '/seeker/match', label: '智能匹配' },
  { path: '/seeker/applications', label: '我的投递' },
  { path: '/seeker/stories', label: '经历素材' },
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
        <!-- 已登录：显示头像下拉 -->
        <template v-if="isLoggedIn">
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
