<script setup>
import { ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useUserStore } from '@/store/user'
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
  Box
} from '@element-plus/icons-vue'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

const isCollapsed = ref(false)

const menuItems = [
  { path: '/admin/dashboard', label: '数据大盘', icon: Odometer },
  { path: '/admin/jobs', label: '岗位管理', icon: OfficeBuilding },
  // T107：用户标注「岗位已下架」的核实队列。紧跟岗位管理 —— 它处理的对象就是岗位，
  // 放在"求职者管理"后面会让人以为它管的是人。
  { path: '/admin/reports', label: '标注核实', icon: WarningFilled },
  { path: '/admin/seekers', label: '求职者管理', icon: User },
  { path: '/admin/spider', label: '采集控制', icon: Promotion },
  { path: '/admin/tasks', label: '任务监控', icon: Monitor },
  // T128：发布管理。图标用 Box（包裹）而不是 Upload —— 这一页不只是上传，
  // 还包含"当前清单 / 重建清单 / 历史包"三块，Box 更贴近"发布物"这件事。
  { path: '/admin/release', label: '发布管理', icon: Box },
  { path: '/admin/users', label: '用户管理', icon: UserFilled }
]

const handleLogout = () => {
  userStore.logout()
  router.push('/login')
}
</script>

<template>
  <div class="admin-layout" :class="{ 'admin-layout--collapsed': isCollapsed }">
    <!-- 左侧 Sidebar -->
    <aside class="admin-sidebar">
      <!-- Logo -->
      <div class="admin-sidebar__logo">
        <div class="admin-sidebar__logoIcon">
          <svg width="22" height="22" viewBox="0 0 24 24" fill="none">
            <rect x="2" y="2" width="20" height="20" rx="5" fill="#f97316"/>
            <path d="M7 12h10M12 7v10" stroke="#fff" stroke-width="2" stroke-linecap="round"/>
          </svg>
        </div>
        <!-- T72 §2：英文标识位，与前台 Navbar 的 logo 保持一致（中文自称统一为「智能招聘系统」） -->
        <span v-if="!isCollapsed" class="admin-sidebar__logoText">SmartRecruit</span>
      </div>

      <!-- 角色标签 -->
      <div v-if="!isCollapsed" class="admin-sidebar__role">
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
          class="admin-sidebar__menuItem"
          :class="{ 'admin-sidebar__menuItem--active': route.path === item.path }"
        >
          <el-icon class="admin-sidebar__menuIcon"><component :is="item.icon" /></el-icon>
          <span v-if="!isCollapsed" class="admin-sidebar__menuLabel">{{ item.label }}</span>
        </router-link>
      </nav>

      <!-- 底部操作 -->
      <div class="admin-sidebar__footer">
        <router-link to="/seeker/home" class="admin-sidebar__menuItem">
          <el-icon class="admin-sidebar__menuIcon"><ArrowLeft /></el-icon>
          <span v-if="!isCollapsed" class="admin-sidebar__menuLabel">返回前台</span>
        </router-link>
        <button class="admin-sidebar__menuItem admin-sidebar__logout" @click="handleLogout">
          <el-icon class="admin-sidebar__menuIcon"><Promotion /></el-icon>
          <span v-if="!isCollapsed" class="admin-sidebar__menuLabel">退出登录</span>
        </button>
      </div>
    </aside>

    <!-- 右侧内容区 -->
    <div class="admin-main">
      <!-- 顶部 Bar -->
      <header class="admin-header">
        <div class="admin-header__left">
          <el-button
            text
            class="admin-header__collapse"
            @click="isCollapsed = !isCollapsed"
          >
            <el-icon :size="18"><Expand /></el-icon>
          </el-button>
        </div>
        <div class="admin-header__right">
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
  transition: all 0.15s ease;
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
  color: #78716c;
}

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
  padding: 24px;
}

/* 响应式 */
@media (max-width: 768px) {
  .admin-sidebar {
    transform: translateX(-100%);
  }
  .admin-main {
    margin-left: 0;
  }
}
</style>
