<script setup>
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import {
  User,
  Lock,
  Edit,
  MagicStick,
  Link,
  Promotion,
  ChatLineSquare,
  Download
} from '@element-plus/icons-vue'
import { useUserStore } from '@/store/user'
// T78：两个用户自助面板 —— 投稿岗位（④）与问题反馈（②）。
// 链接安全检查 / 下载采集工具已收进「工具」页（2026-10-21），这里不再引入。
import JobSubmitPanel from '@/components/business/JobSubmitPanel.vue'
import FeedbackPanel from '@/components/business/FeedbackPanel.vue'
import {
  checkOauthStatus,
  updateEmail,
  updateUsername,
  verifyPassword,
  changePassword,
  getAiConfig,
  getAiQuota,
  // T98：多 Provider 通道（旧 saveAiConfig / testAiConfig 后端仍兼容，新界面不再用）
  saveAiProvider,
  testAiProvider,
  clearAiProviderKey,
  setDefaultAiProvider
} from '@/api/user'
import { storeToRefs } from 'pinia'
import gsap from 'gsap'

const userStore = useUserStore()
const { userInfo } = storeToRefs(userStore)

// Tab 管理
const activeTab = ref('profile')
const tabs = computed(() => {
  const allTabs = [
    { id: 'profile', label: '基本信息', icon: User },
    { id: 'security', label: '账号安全', icon: Lock },
    { id: 'ai', label: 'AI 设置', icon: MagicStick },
    // 2026-10-21：链接安全检查 / 下载采集工具 两个入口都收进「工具」页（/seeker/tools），
    // 这里不再重复放，避免三处入口指向同一件事。
    // T78 ④：投稿岗位（登录即可，落 source=user_submit / status=0，审核后再上线）
    { id: 'jobsubmit', label: '投稿岗位', icon: Promotion },
    // T78 ②：问题反馈（写进管理员的站内通知）
    { id: 'feedback', label: '问题反馈', icon: ChatLineSquare }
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
    const res = await changePassword({
      oldPassword: changePwdForm.value.oldPassword,
      newPassword: changePwdForm.value.newPassword
    })
    // T203：本项目的返回体是「HTTP 200 + body.code」，业务失败（旧密码错 = 602）不会让
    // axios 抛异常 —— request.js 的 T170 兼容层会把带 code 的响应**原样 resolve** 出来，
    // 所以只 await 不判 code 时，旧密码错了也照样走到下面这句"密码修改成功"（实际没改）。
    // 这里把业务失败转成异常，交给同一个 catch 提示后端原文。
    if (res?.code !== 200) {
      throw new Error(res?.message || '修改失败')
    }
    ElMessage.success('密码修改成功')
    changePasswordVisible.value = false
  } catch (e) {
    // 业务失败走上面 throw（只有 message）；网络/网关失败走 e.response
    ElMessage.error(e.response?.data?.message || e.message || '修改失败')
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

  // AI 配置独立加载：失败也不影响基本信息/账号安全两个 Tab
  loadAiConfig()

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

// ==================== AI 设置（T16 / P2 → T98 多 Provider） ====================
// 设计口径：每用户一次免费额度（平台内置 Key）；用完必须自己配 Key。
// T98：DeepSeek / 智谱 / ChatGPT 三家各存一份 Key，互不覆盖；只有「默认通道」参与调用，
// 所以"换服务商"这个动作在界面上就是"换默认"，不再靠覆盖同一个 Key。
// 没填 Key 且免费用尽时，规则匹配照常可用，只是没有 AI 增强文案——所以这里
// 所有请求都是"失败也不影响页面其余部分"的。
const aiConfig = ref(null)
const aiQuota = ref(null)
const aiLoading = ref(false)
// 每个 provider 一份表单：{ provider: { baseUrl, model, apiKey } }
const aiForms = ref({})
const aiSaving = ref('')      // 正在保存的 provider 代码，空串=没有
const aiTesting = ref('')     // 正在测试的 provider 代码
const aiTestResults = ref({}) // provider -> 测试结果对象

const aiProviders = computed(() => aiConfig.value?.providers || [])

const emptyAiForm = (p) => ({
  baseUrl: p?.baseUrl || p?.presetBaseUrl || '',
  model: p?.model || p?.presetModel || '',
  // 永远不回填明文：后端只给脱敏值，留空表示"不修改已保存的 Key"
  apiKey: ''
})

const applyAiConfig = (cfg) => {
  if (!cfg) return
  aiConfig.value = cfg
  const forms = {}
  for (const p of cfg.providers || []) {
    forms[p.provider] = emptyAiForm(p)
  }
  aiForms.value = forms
}

const refreshAiQuota = async () => {
  try {
    const q = await getAiQuota()
    if (q?.code === 200) aiQuota.value = q.data
  } catch (e) {
    console.warn('读取 AI 额度失败（不影响页面其余部分）:', e)
  }
}

const loadAiConfig = async () => {
  aiLoading.value = true
  try {
    const res = await getAiConfig()
    if (res?.code === 200) applyAiConfig(res.data)
  } catch (e) {
    console.warn('读取 AI 配置失败（不影响页面其余部分）:', e)
  } finally {
    aiLoading.value = false
  }
  await refreshAiQuota()
}

/** provider 代码 → 展示名（后端会下发 label，这里只是兜底） */
const providerLabel = (code) => {
  const hit = aiProviders.value.find((p) => p.provider === code)
  if (hit) return hit.label
  if (code === 'zhipu') return '智谱'
  if (code === 'openai') return 'ChatGPT'
  if (code === 'deepseek') return 'DeepSeek'
  return code || '—'
}

/**
 * 顶部「当前通道」文案（T98 用户明确要求改写）。
 * 只描述"这一句调用会走哪里"，不做任何判断，避免和下面的卡片状态打架。
 */
const aiChannelText = computed(() => {
  const cfg = aiConfig.value
  if (!cfg) {
    return aiLoading.value ? '正在读取通道状态…' : '规则匹配始终可用；AI 文案为可选的增强功能。'
  }
  if (cfg.activeChannel === 'own_key') {
    return `当前通道：${providerLabel(cfg.activeProvider)}（你自己的 Key）`
  }
  if (cfg.activeChannel === 'free_trial') {
    return '当前通道：平台免费额度（还剩 1 次）'
  }
  // none：分三种情况说清楚，别一律写"额度用完"——那会把"没配平台 Key"也说成用户的错
  if (cfg.freeUsed) return '当前通道：平台免费额度（已用完）'
  if (!cfg.platformKeyConfigured) return '当前通道：无（平台未配置内置 Key）'
  return '当前通道：无可用通道'
})

/**
 * 额度行后缀。dailyQuota=0 表示「不限」，必须说成"无每日上限"，
 * 否则「今日已用 1 次」+ 一个 0 会让人以为额度被扣光了（这是本次改文案的直接原因）。
 */
const aiDailyQuotaText = computed(() => {
  const quota = aiQuota.value?.dailyQuota ?? aiConfig.value?.dailyQuota ?? 0
  return quota > 0 ? `（每日上限 ${quota} 次）` : '（无每日上限）'
})

const saveAiProviderForm = async (p) => {
  const form = aiForms.value[p.provider] || emptyAiForm(p)
  aiSaving.value = p.provider
  try {
    const res = await saveAiProvider({
      provider: p.provider,
      baseUrl: form.baseUrl,
      model: form.model,
      // 空字符串 = 保持不变（后端约定）；字段必须显式带，缺字段等于"清除 Key"
      apiKey: form.apiKey
    })
    if (res?.code === 200) {
      applyAiConfig(res.data)
      ElMessage.success(`${p.label} 配置已保存`)
      await refreshAiQuota()
    } else {
      ElMessage.error(res?.message || '保存失败')
    }
  } catch (e) {
    ElMessage.error('保存失败：' + (e.response?.data?.message || e.message))
  } finally {
    aiSaving.value = ''
  }
}

const testAiProviderConnection = async (p) => {
  const form = aiForms.value[p.provider] || emptyAiForm(p)
  aiTesting.value = p.provider
  try {
    // apiKey 留空时后端用该通道已保存的 Key（DeepSeek 还会兜底平台内置 Key）
    const payload = { provider: p.provider, baseUrl: form.baseUrl, model: form.model }
    if (form.apiKey) payload.apiKey = form.apiKey
    const res = await testAiProvider(payload)
    if (res?.code === 200) {
      aiTestResults.value = { ...aiTestResults.value, [p.provider]: res.data }
      if (res.data?.ok) {
        ElMessage.success(res.data.message || '连接成功')
      } else {
        // 失败原因如实展示（401 Key 无效 / 402 余额不足 / 429 限流…）
        ElMessage.warning(res.data?.message || '连接失败')
      }
    } else {
      aiTestResults.value = {
        ...aiTestResults.value,
        [p.provider]: { ok: false, message: res?.message || '测试失败' }
      }
      ElMessage.error(res?.message || '测试失败')
    }
  } catch (e) {
    aiTestResults.value = {
      ...aiTestResults.value,
      [p.provider]: { ok: false, message: e.response?.data?.message || e.message }
    }
    ElMessage.error('测试失败：' + (e.response?.data?.message || e.message))
  } finally {
    aiTesting.value = ''
  }
}

const clearAiProviderKeyAction = async (p) => {
  try {
    const res = await clearAiProviderKey(p.provider)
    if (res?.code === 200) {
      applyAiConfig(res.data)
      const next = { ...aiTestResults.value }
      delete next[p.provider]
      aiTestResults.value = next
      ElMessage.success(`已清除 ${p.label} 的 API Key`)
      await refreshAiQuota()
    } else {
      ElMessage.error(res?.message || '清除失败')
    }
  } catch (e) {
    ElMessage.error('清除失败：' + (e.response?.data?.message || e.message))
  }
}

const switchDefaultProvider = async (p) => {
  try {
    const res = await setDefaultAiProvider(p.provider)
    if (res?.code === 200) {
      applyAiConfig(res.data)
      ElMessage.success(`已把 ${p.label} 设为默认通道`)
      await refreshAiQuota()
    } else {
      ElMessage.error(res?.message || '切换失败')
    }
  } catch (e) {
    ElMessage.error('切换失败：' + (e.response?.data?.message || e.message))
  }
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

          <!-- AI 设置（T16 / P2 → T98 多 Provider） -->
          <div v-else-if="activeTab === 'ai'" class="tab-content" key="ai">
            <!-- 通道状态：只回答"这一句调用会走哪里" -->
            <div class="ai-quota motion-card">
              <div class="ai-quota__row">
                <span class="ai-quota__label">AI 增强</span>
                <span
                  class="ai-quota__badge"
                  :class="aiQuota?.canUseAI ? 'ai-quota__badge--ok' : 'ai-quota__badge--off'"
                >{{ aiQuota?.canUseAI ? '可用' : '不可用' }}</span>
              </div>
              <p class="ai-quota__desc">{{ aiChannelText }}</p>
              <div class="ai-quota__meta">
                <span>免费额度：{{ aiQuota?.freeUsed ? '已用完' : '还剩 1 次' }}</span>
                <span>今日调用：{{ aiQuota?.usedToday ?? 0 }} 次{{ aiDailyQuotaText }}</span>
              </div>
              <p v-if="aiQuota?.reason && !aiQuota?.canUseAI" class="ai-quota__warn">
                {{ aiQuota.reason }}
              </p>
              <p v-if="!aiQuota?.platformKeyConfigured" class="ai-quota__warn">
                服务端未配置平台内置 Key，免费体验通道不可用；填自己的 Key 即可正常使用。
              </p>
            </div>

            <!-- 三个通道：每家一份 Key，互不覆盖；只有默认通道参与调用 -->
            <div class="ai-providers">
              <section
                v-for="p in aiProviders"
                :key="p.provider"
                class="ai-provider motion-card"
                :class="{ 'ai-provider--default': p.isDefault }"
              >
                <header class="ai-provider__head">
                  <div class="ai-provider__titleRow">
                    <h3 class="ai-provider__name">{{ p.label }}</h3>
                    <span
                      class="ai-provider__badge"
                      :class="p.hasKey ? 'ai-provider__badge--ok' : 'ai-provider__badge--off'"
                    >{{ p.hasKey ? '已配置' : '未配置' }}</span>
                    <span v-if="p.isDefault" class="ai-provider__badge ai-provider__badge--default">默认通道</span>
                  </div>
                  <el-button
                    v-if="!p.isDefault"
                    text
                    size="small"
                    @click="switchDefaultProvider(p)"
                  >设为默认</el-button>
                </header>

                <p class="ai-provider__key">
                  {{ p.hasKey ? 'API Key：' + (p.apiKeyMasked || '••••') : 'API Key：未填写' }}
                </p>

                <div class="ai-provider__field">
                  <label>Base URL</label>
                  <el-input v-model="aiForms[p.provider].baseUrl" :placeholder="p.presetBaseUrl" />
                </div>
                <div class="ai-provider__field">
                  <label>Model</label>
                  <el-input v-model="aiForms[p.provider].model" :placeholder="p.presetModel" />
                </div>
                <div class="ai-provider__field">
                  <label>API Key</label>
                  <el-input
                    v-model="aiForms[p.provider].apiKey"
                    type="password"
                    show-password
                    :placeholder="p.hasKey
                      ? '已保存（' + (p.apiKeyMasked || '••••') + '），留空表示不修改'
                      : '粘贴你的 ' + p.label + ' API Key'"
                  />
                </div>

                <div class="ai-form__actions">
                  <el-button
                    size="small"
                    :loading="aiTesting === p.provider"
                    @click="testAiProviderConnection(p)"
                  >测试连接</el-button>
                  <el-button
                    size="small"
                    type="primary"
                    :loading="aiSaving === p.provider"
                    @click="saveAiProviderForm(p)"
                  >保存</el-button>
                  <el-button
                    size="small"
                    text
                    type="danger"
                    :disabled="!p.hasKey"
                    @click="clearAiProviderKeyAction(p)"
                  >清除 Key</el-button>
                </div>

                <p
                  v-if="aiTestResults[p.provider]"
                  class="ai-form__result"
                  :class="aiTestResults[p.provider].ok ? 'ai-form__result--ok' : 'ai-form__result--bad'"
                >
                  {{ aiTestResults[p.provider].message }}
                  <span v-if="aiTestResults[p.provider].httpStatus">（HTTP {{ aiTestResults[p.provider].httpStatus }}）</span>
                  <span v-if="aiTestResults[p.provider].latencyMs != null"> · {{ aiTestResults[p.provider].latencyMs }}ms</span>
                  <span v-if="aiTestResults[p.provider].usedOwnKey === false"> · 用的是平台内置 Key</span>
                </p>
              </section>
            </div>

            <p class="ai-form__hint ai-page__hint">
              只有「默认通道」会被调用；切换服务商请点「设为默认」。
              Key 在服务端以 AES/GCM 加密存储，页面与日志都不会回显完整值；Key 输入框留空 = 保持原值不变。
            </p>
          </div>

          <!-- T78 ④：投稿岗位。审核通过前不会出现在公开列表里。 -->
          <div v-else-if="activeTab === 'jobsubmit'" class="tab-content" key="jobsubmit">
            <JobSubmitPanel />
          </div>

          <!-- T78 ②：问题反馈。提交后进的是管理员的站内通知。 -->
          <div v-else-if="activeTab === 'feedback'" class="tab-content" key="feedback">
            <FeedbackPanel />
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

/* AI 设置（T16 / P2） */
.ai-quota {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 18px 20px;
  margin-bottom: 12px;
}

.ai-quota__row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.ai-quota__label {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.ai-quota__badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
  border: 1px solid transparent;
}

.ai-quota__badge--ok {
  color: #15803d;
  background: #f0fdf4;
  border-color: #bbf7d0;
}

.ai-quota__badge--off {
  color: #b45309;
  background: #fffbeb;
  border-color: #fde68a;
}

.ai-quota__desc {
  font-size: 13px;
  color: #78716c;
  margin: 8px 0 0;
  line-height: 1.6;
}

.ai-quota__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 10px;
  font-size: 12px;
  color: #a8a29e;
}

.ai-quota__warn {
  margin: 10px 0 0;
  font-size: 12px;
  color: #b45309;
  background: #fffbeb;
  border: 1px dashed #fde68a;
  border-radius: 8px;
  padding: 8px 10px;
  line-height: 1.6;
}

.ai-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.ai-form__hint {
  font-size: 12px;
  color: #a8a29e;
  margin: 6px 0 0;
  line-height: 1.6;
}

.ai-form__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ai-form__result {
  margin: 0;
  font-size: 13px;
  border-radius: 8px;
  padding: 10px 12px;
  line-height: 1.6;
}

.ai-form__result--ok {
  color: #15803d;
  background: #f0fdf4;
  border: 1px solid #bbf7d0;
}

.ai-form__result--bad {
  color: #b91c1c;
  background: #fef2f2;
  border: 1px solid #fecaca;
}

/* T98：三个 provider 通道卡片
   grid + auto-fit：宽度够就并排三列，不够就自动折行（不写死列数，
   免得 481–900px 这段中间宽度下卡片被挤成"输入框只剩 60px"）。 */
.ai-providers {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 12px;
  align-items: start;
}

.ai-provider {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 16px;
}

/* 默认通道给一条橙色描边：一眼能看出"现在跑的是这家" */
.ai-provider--default {
  border-color: #fdba74;
  box-shadow: inset 0 0 0 1px #fed7aa;
}

.ai-provider__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.ai-provider__titleRow {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ai-provider__name {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.ai-provider__badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 4px;
  border: 1px solid transparent;
  white-space: nowrap;
}

.ai-provider__badge--ok {
  color: #15803d;
  background: #f0fdf4;
  border-color: #bbf7d0;
}

.ai-provider__badge--off {
  color: #a8a29e;
  background: #fafaf9;
  border-color: #e7e5e4;
}

.ai-provider__badge--default {
  color: #c2410c;
  background: #fff7ed;
  border-color: #fed7aa;
}

.ai-provider__key {
  margin: 0;
  font-size: 12px;
  color: #78716c;
  word-break: break-all;
}

.ai-provider__field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ai-provider__field label {
  font-size: 12px;
  font-weight: 500;
  color: #57534e;
}

.ai-page__hint {
  margin-top: 12px;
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

/* T98：手机窄屏（≤480px）三张通道卡竖排，按钮允许折行，别挤出横向滚动条 */
@media (max-width: 480px) {
  .ai-providers {
    grid-template-columns: 1fr;
  }

  .ai-provider {
    padding: 14px;
  }

  .ai-form__actions {
    flex-wrap: wrap;
  }

  .ai-quota__meta {
    gap: 10px;
  }
}
</style>
