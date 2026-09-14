<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  User,
  Lock,
  Edit
} from '@element-plus/icons-vue'
import { useUserStore } from '@/store/user'
import { checkOauthStatus, updateEmail, updateUsername, verifyPassword, changePassword } from '@/api/user'
import { storeToRefs } from 'pinia'
import gsap from 'gsap'

const userStore = useUserStore()
const { userInfo } = storeToRefs(userStore)

// Tab 管理
const activeTab = ref('profile')
const tabs = computed(() => {
  const allTabs = [
    { id: 'profile', label: '基本信息', icon: User },
    { id: 'security', label: '账号安全', icon: Lock }
  ]
  return isOauthUser.value ? allTabs.filter(t => t.id !== 'security') : allTabs
})

// 基本信息编辑（邮箱/用户名，均需验证密码）
const isOauthUser = ref(false)
const currentEditField = ref('') // 'email' | 'username'

// 密码验证弹窗（复用）
const passwordDialogVisible = ref(false)
const verifyPwdForm = ref({ password: '' })

// 邮箱修改弹窗
const emailDialogVisible = ref(false)
const newEmail = ref('')

// 用户名修改弹窗
const usernameDialogVisible = ref(false)
const newUsername = ref('')

const openEdit = (field) => {
  currentEditField.value = field
  verifyPwdForm.value.password = ''
  passwordDialogVisible.value = true
}

const submitVerifyPassword = async () => {
  if (!verifyPwdForm.value.password) {
    ElMessage.warning('请输入密码')
    return
  }
  try {
    const res = await verifyPassword(verifyPwdForm.value.password)
    if (res.code === 200 && res.data?.valid) {
      passwordDialogVisible.value = false
      if (currentEditField.value === 'email') {
        newEmail.value = userInfo.value?.email || ''
        emailDialogVisible.value = true
      } else if (currentEditField.value === 'username') {
        newUsername.value = userInfo.value?.username || ''
        usernameDialogVisible.value = true
      }
    } else {
      ElMessage.error('密码错误')
    }
  } catch (e) {
    ElMessage.error('验证失败')
  }
}

const submitUpdateEmail = async () => {
  if (!newEmail.value || !newEmail.value.includes('@')) {
    ElMessage.warning('请输入有效的邮箱地址')
    return
  }
  try {
    await updateEmail(newEmail.value)
    userInfo.value = { ...userInfo.value, email: newEmail.value }
    ElMessage.success('邮箱修改成功')
    emailDialogVisible.value = false
  } catch (e) {
    ElMessage.error('修改失败：' + (e.response?.data?.message || e.message))
  }
}

const submitUpdateUsername = async () => {
  if (!newUsername.value || newUsername.value.trim().length === 0) {
    ElMessage.warning('用户名不能为空')
    return
  }
  try {
    await updateUsername(newUsername.value.trim())
    userInfo.value = { ...userInfo.value, username: newUsername.value.trim() }
    ElMessage.success('用户名修改成功')
    usernameDialogVisible.value = false
  } catch (e) {
    ElMessage.error('修改失败：' + (e.response?.data?.message || e.message))
  }
}

// 密码修改弹窗（账号安全 Tab 用）
const changePasswordVisible = ref(false)
const changePwdForm = ref({
  oldPassword: '',
  newPassword: '',
  confirmPassword: ''
})
const showOldPwd = ref(false)
const showNewPwd = ref(false)
const showConfirmPwd = ref(false)

const openPasswordDialog = () => {
  changePwdForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
  changePasswordVisible.value = true
}

const submitPassword = async () => {
  if (changePwdForm.value.newPassword !== changePwdForm.value.confirmPassword) {
    ElMessage.error('两次输入的密码不一致')
    return
  }
  if (changePwdForm.value.newPassword.length < 6) {
    ElMessage.error('新密码长度不能少于6位')
    return
  }
  try {
    await changePassword({
      oldPassword: changePwdForm.value.oldPassword,
      newPassword: changePwdForm.value.newPassword
    })
    ElMessage.success('密码修改成功')
    changePasswordVisible.value = false
  } catch (e) {
    ElMessage.error(e.response?.data?.message || '修改失败')
  }
}

// GSAP 动画
let ctx = null

onMounted(async () => {
  try {
    const res = await checkOauthStatus()
    if (res.code === 200 && res.data) {
      isOauthUser.value = res.data.isOauthUser
    }
  } catch (e) {
    console.warn('获取 OAuth 状态失败:', e)
  }

  ctx = gsap.context(() => {
    // 页面标题入场
    gsap.from('.profile__header', {
      opacity: 0,
      y: -20,
      duration: 0.5,
      ease: 'power3.out'
    })

    // 侧边栏入场
    gsap.from('.profile__sidebar', {
      opacity: 0,
      x: -24,
      duration: 0.5,
      ease: 'power3.out',
      delay: 0.1
    })

    // 内容区入场
    gsap.from('.profile__content', {
      opacity: 0,
      y: 20,
      duration: 0.5,
      ease: 'power3.out',
      delay: 0.2
    })
  })
})

onUnmounted(() => {
  ctx?.revert()
})

const handleTabChange = (tabId) => {
  activeTab.value = tabId

  // Tab 切换时重新触发动画
  if (ctx) ctx.revert()
  ctx = gsap.context(() => {
    gsap.from(`.profile__content .tab-content`, {
      opacity: 0,
      y: 20,
      duration: 0.4,
      ease: 'power2.out'
    })

    // 卡片交错入场
    gsap.from('.profile__content .motion-card', {
      opacity: 0,
      y: 16,
      duration: 0.4,
      stagger: 0.07,
      ease: 'power2.out',
      delay: 0.1
    })
  })
}

const getInitials = (name) => {
  if (!name) return 'U'
  return name.slice(0, 1).toUpperCase()
}
</script>

<template>
  <div class="profile-page">
    <div class="profile__header">
      <h1 class="profile__title">个人中心</h1>
      <p class="profile__subtitle">管理你的账号信息、安全设置和第三方绑定</p>
    </div>

    <div class="profile__body">
      <!-- 左侧边栏 -->
      <aside class="profile__sidebar">
        <nav class="profile__nav">
          <button
            v-for="tab in tabs"
            :key="tab.id"
            class="profile__navItem"
            :class="{ 'is-active': activeTab === tab.id }"
            @click="handleTabChange(tab.id)"
          >
            <el-icon class="profile__navIcon"><component :is="tab.icon" /></el-icon>
            <span>{{ tab.label }}</span>
          </button>
        </nav>
      </aside>

      <!-- 右侧内容区 -->
      <main class="profile__content">
        <transition name="tab-fade" mode="out-in">

          <!-- 基本信息 -->
          <div v-if="activeTab === 'profile'" class="tab-content" key="profile">
            <!-- 用户卡片 -->
            <div class="profile__userCard">
              <div class="profile__avatarWrap">
                <div class="profile__avatar">
                  {{ getInitials(userInfo?.name || userInfo?.username || 'U') }}
                </div>
              </div>
              <div class="profile__userInfo">
                <h2 class="profile__userName">{{ userInfo?.username || '用户' }}</h2>
              </div>
            </div>

            <!-- 信息列表 -->
            <div class="profile__infoList">
              <div class="profile__infoItem">
                <span class="profile__infoLabel">用户名</span>
                <span class="profile__infoValue">
                  <span>@{{ userInfo?.username || '—' }}</span>
                  <el-icon v-if="!isOauthUser" class="icon-btn" @click="openEdit('username')"><Edit /></el-icon>
                </span>
              </div>

              <div class="profile__infoItem">
                <span class="profile__infoLabel">邮箱</span>
                <span class="profile__infoValue">
                  <span>{{ userInfo?.email || '未绑定' }}</span>
                  <el-icon v-if="!isOauthUser" class="icon-btn" @click="openEdit('email')"><Edit /></el-icon>
                </span>
              </div>
            </div>
          </div>

          <!-- 账号安全 -->
          <div v-else-if="activeTab === 'security'" class="tab-content" key="security">
            <div class="profile__infoList">
              <div v-if="!isOauthUser" class="profile__securityCard motion-card" @click="openPasswordDialog">
                <div class="profile__securityIcon profile__securityIcon--password">
                  <el-icon><Lock /></el-icon>
                </div>
                <div class="profile__securityInfo">
                  <h3 class="profile__securityTitle">登录密码</h3>
                  <p class="profile__securityDesc">已设置，建议定期更换以保护账号安全</p>
                </div>
                <span class="profile__securityAction">修改密码</span>
              </div>
            </div>
          </div>
        </transition>
      </main>
    </div>

    <!-- 修改密码弹窗 -->
    <el-dialog
      v-model="changePasswordVisible"
      title="修改密码"
      width="420px"
      :close-on-click-modal="false"
    >
      <div class="password-form">
        <div class="password-form__row">
          <label>当前密码</label>
          <el-input
            v-model="changePwdForm.oldPassword"
            :type="showOldPwd ? 'text' : 'password'"
            placeholder="请输入当前密码"
            show-password
          />
        </div>
        <div class="password-form__row">
          <label>新密码</label>
          <el-input
            v-model="changePwdForm.newPassword"
            :type="showNewPwd ? 'text' : 'password'"
            placeholder="请输入新密码（至少6位）"
            show-password
          />
        </div>
        <div class="password-form__row">
          <label>确认密码</label>
          <el-input
            v-model="changePwdForm.confirmPassword"
            :type="showConfirmPwd ? 'text' : 'password'"
            placeholder="请再次输入新密码"
            show-password
          />
        </div>
      </div>
      <template #footer>
        <el-button @click="changePasswordVisible = false">取消</el-button>
        <el-button type="primary" @click="submitPassword">确认修改</el-button>
      </template>
    </el-dialog>

    <!-- 密码验证弹窗（修改邮箱前验证身份） -->
    <el-dialog
      v-model="passwordDialogVisible"
      title="验证身份"
      width="380px"
      :close-on-click-modal="false"
    >
      <div class="verify-form">
        <p class="verify-form__hint">{{ currentEditField === 'email' ? '修改邮箱前需要验证当前密码' : '修改用户名前需要验证当前密码' }}</p>
        <el-input
          v-model="verifyPwdForm.password"
          type="password"
          placeholder="请输入登录密码"
          show-password
          @keyup.enter="submitVerifyPassword"
        />
      </div>
      <template #footer>
        <el-button @click="passwordDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="submitVerifyPassword">验证</el-button>
      </template>
    </el-dialog>

    <!-- 邮箱修改弹窗 -->
    <el-dialog
      v-model="emailDialogVisible"
      title="修改邮箱"
      width="380px"
      :close-on-click-modal="false"
    >
      <div class="verify-form">
        <el-input
          v-model="newEmail"
          placeholder="请输入新邮箱地址"
          @keyup.enter="submitUpdateEmail"
        />
      </div>
      <template #footer>
        <el-button @click="emailDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="submitUpdateEmail">确认修改</el-button>
      </template>
    </el-dialog>

    <!-- 用户名修改弹窗 -->
    <el-dialog
      v-model="usernameDialogVisible"
      title="修改用户名"
      width="380px"
      :close-on-click-modal="false"
    >
      <div class="verify-form">
        <el-input
          v-model="newUsername"
          placeholder="请输入新用户名"
          @keyup.enter="submitUpdateUsername"
        />
      </div>
      <template #footer>
        <el-button @click="usernameDialogVisible = false">取消</el-button>
        <el-button type="primary" @click="submitUpdateUsername">确认修改</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.profile-page {
  padding: 80px 24px 0;
  max-width: 1000px;
  margin: 0 auto;
}

.profile__header {
  margin-bottom: 32px;
}

.profile__title {
  font-size: 22px;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0 0 6px;
}

.profile__subtitle {
  font-size: 13px;
  color: #a8a29e;
  margin: 0;
}

.profile__body {
  display: flex;
  gap: 24px;
  align-items: flex-start;
}

/* 侧边栏 */
.profile__sidebar {
  width: 200px;
  flex-shrink: 0;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 12px 8px;
  position: sticky;
  top: 88px;
}

.profile__nav {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.profile__navItem {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 16px;
  border: none;
  border-radius: 10px;
  background: transparent;
  font-size: 14px;
  font-weight: 500;
  color: #57534e;
  cursor: pointer;
  transition: all 0.2s ease;
  text-align: left;
  width: 100%;
}

.profile__navItem:hover {
  background: rgba(0, 0, 0, 0.04);
  color: #18181b;
}

.profile__navItem.is-active {
  background: rgba(249, 115, 22, 0.08);
  color: #f97316;
  font-weight: 600;
}

.profile__navIcon {
  font-size: 16px;
  flex-shrink: 0;
}

/* 内容区 */
.profile__content {
  flex: 1;
  min-width: 0;
}

/* Tab 切换动画 */
.tab-fade-enter-active,
.tab-fade-leave-active {
  transition: opacity 0.3s ease, transform 0.3s ease;
}

.tab-fade-enter-from {
  opacity: 0;
  transform: translateY(16px);
}

.tab-fade-leave-to {
  opacity: 0;
  transform: translateY(-8px);
}

/* 用户卡片 */
.profile__userCard {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 24px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  margin-bottom: 20px;
}

.profile__avatarWrap {
  flex-shrink: 0;
}

.profile__avatar {
  width: 72px;
  height: 72px;
  border-radius: 50%;
  background: linear-gradient(135deg, #f97316 0%, #ea580c 100%);
  color: #fff;
  font-size: 28px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.3);
  transition: transform 0.3s ease;
}

.profile__avatarWrap:hover .profile__avatar {
  transform: scale(1.06) rotate(4deg);
}

.profile__userInfo {
  flex: 1;
}

.profile__userName {
  font-size: 20px;
  font-weight: 700;
  color: #18181b;
  margin: 0;
  letter-spacing: -0.02em;
}

/* 信息列表 */
.profile__infoList {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 16px 20px;
}

.profile__infoItem {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 16px 0;
  border-bottom: 1px solid #f5f5f4;
  transition: background 0.15s ease;
}

.profile__infoItem:last-child {
  border-bottom: none;
}

.profile__infoLabel {
  font-size: 14px;
  color: #a8a29e;
  font-weight: 500;
}

.profile__infoValue {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  color: #18181b;
  font-weight: 500;
}

.icon-btn {
  font-size: 13px;
  color: #a8a29e;
  cursor: pointer;
  transition: color 0.15s ease;
  padding: 2px;
}

.icon-btn:hover {
  color: #f97316;
}

.icon-btn--success:hover {
  color: #22c55e;
}

.icon-btn--danger:hover {
  color: #ef4444;
}

/* 安全卡片 */
.profile__securityCard {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 18px 20px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  margin-bottom: 12px;
  cursor: pointer;
  transition: all 0.2s ease;
}

.profile__securityCard:hover {
  border-color: #f97316;
  box-shadow: 0 4px 16px rgba(249, 115, 22, 0.15);
  transform: translateY(-1px);
}

.profile__securityIcon {
  width: 42px;
  height: 42px;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 18px;
  flex-shrink: 0;
}

.profile__securityIcon--password {
  background: rgba(249, 115, 22, 0.1);
  color: #f97316;
}

.profile__securityInfo {
  flex: 1;
}

.profile__securityTitle {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 3px;
}

.profile__securityDesc {
  font-size: 13px;
  color: #a8a29e;
  margin: 0;
}

.profile__securityAction {
  font-size: 13px;
  font-weight: 600;
  color: #f97316;
  flex-shrink: 0;
}

/* 修改密码表单 */
.password-form {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.password-form__row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.password-form__row label {
  font-size: 13px;
  font-weight: 500;
  color: #57534e;
}

.verify-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.verify-form__hint {
  font-size: 13px;
  color: #78716c;
  margin: 0;
}

/* 响应式 */
@media (max-width: 768px) {
  .profile__body {
    flex-direction: column;
  }

  .profile__sidebar {
    width: 100%;
    position: static;
  }

  .profile__nav {
    flex-direction: row;
    overflow-x: auto;
  }

  .profile__navItem {
    white-space: nowrap;
  }
}
</style>
