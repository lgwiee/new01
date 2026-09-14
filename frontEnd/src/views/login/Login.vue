<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { User, Lock, View, Hide } from '@element-plus/icons-vue'
import AnimatedCharacters from '@/components/common/AnimatedCharacters.vue'
import { login, register } from '@/api/user'
import { setToken } from '@/utils/auth'
import { useUserStore } from '@/store/user'
import './index.css'

const router = useRouter()
const userStore = useUserStore()

// 模式切换
const isRegistering = ref(false)

const toggleMode = () => {
  isRegistering.value = !isRegistering.value
  error.value = ''
}

// 切换模式时重置密码相关状态
watch(isRegistering, () => {
  showPassword.value = false
  regShowPassword.value = false
  regShowConfirmPassword.value = false
  passwordValue.value = ''
  passwordFocused.value = false
  formRef.value?.resetFields()
  regFormRef.value?.resetFields()
})

// 共享状态（驱动左侧角色动画）
const loading = ref(false)
const giteeLoading = ref(false)
const showPassword = ref(false)
const regShowPassword = ref(false)
const regShowConfirmPassword = ref(false)
const isTyping = ref(false)
const passwordFocused = ref(false)
const passwordValue = ref('')
const error = ref('')
const formRef = ref(null)
const regFormRef = ref(null)
const isPasswordGuardMode = computed(() => passwordFocused.value)
const agreed = ref(false)

// Gitee OAuth 配置
// ⚠️ D6：client_id 目前是占位符（未申请到真实应用）。未配置真实值时不渲染第三方登录入口，
// 避免答辩演示时点「Gitee 登录」跳到 Gitee 报 client_id 无效而当场崩。
// 拿到真实 client_id 后填进下一行即可自动恢复入口（GITEE_ENABLED 会随之变 true）。
const GITEE_CLIENT_ID =  'your-gitee-client-id'
const GITEE_ENABLED = !GITEE_CLIENT_ID.includes('your-')
const GITEE_REDIRECT_URI = encodeURIComponent(window.location.origin + '/oauth/callback')

// 登录表单状态
const formState = reactive({
  email: '',
  password: ''
})

const rules = {
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '请输入正确的邮箱格式', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, message: '密码长度不能少于6个字符', trigger: 'blur' }
  ]
}

const onPasswordFocus = () => {
  passwordFocused.value = true
}

const onPasswordBlur = () => {
  passwordFocused.value = false
}

const onPasswordInput = (value) => {
  passwordValue.value = value
}

// 注册表单状态
const regFormState = reactive({
  email: '',
  password: '',
  confirmPassword: ''
})

const validateConfirmPassword = (rule, value) => {
  if (value !== regFormState.password) {
    return Promise.reject('两次输入的密码不一致')
  }
  return Promise.resolve()
}

const regRules = {
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '请输入正确的邮箱格式', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请设置密码', trigger: 'blur' },
    { min: 6, message: '密码长度不能少于6个字符', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请确认密码', trigger: 'blur' },
    { validator: validateConfirmPassword, trigger: 'blur' }
  ]
}

const onRegPasswordInput = (value) => {
  passwordValue.value = value
}

// Gitee 登录
const handleGiteeLogin = () => {
  if (!GITEE_ENABLED) return
  giteeLoading.value = true
  const authUrl = `https://gitee.com/oauth/authorize?client_id=${GITEE_CLIENT_ID}&redirect_uri=${GITEE_REDIRECT_URI}&response_type=code`
  window.location.href = authUrl
}

// 登录
const handleLogin = async (formEl) => {
  if (!formEl) return

  if (!agreed.value) {
    ElMessage.warning('请先阅读并同意用户协议和隐私政策')
    return
  }

  try {
    await formEl.validate()
  } catch {
    return
  }

  loading.value = true
  error.value = ''
  try {
    const { data } = await login(formState)
    setToken(data.token)
    userStore.fetchUserInfo()
    ElMessage.success('登录成功')
    setTimeout(() => {
      router.push({ name: 'SeekerHome' })
    }, 500)
  } catch (err) {
    error.value = err.response?.data?.message || '账号或密码有误，请重新输入'
  } finally {
    loading.value = false
  }
}

// 注册
const handleRegister = async (formEl) => {
  if (!formEl) return

  if (!agreed.value) {
    ElMessage.warning('请先阅读并同意用户协议和隐私政策')
    return
  }

  try {
    await formEl.validate()
  } catch {
    return
  }

  loading.value = true
  error.value = ''
  try {
    const { data } = await register({
      email: regFormState.email,
      password: regFormState.password
    })
    setToken(data.token)
    userStore.fetchUserInfo()
    ElMessage.success('注册成功，已自动登录')
    setTimeout(() => {
      router.push({ name: 'SeekerHome' })
    }, 500)
  } catch (err) {
    error.value = err.response?.data?.message || '注册失败，请稍后重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-container">
    <!-- 左侧面板 -->
    <div class="login-leftPanel">
      <div class="login-leftTop">
        <div class="login-brandMark">
          <svg width="28" height="28" viewBox="0 0 28 28" fill="none">
            <rect width="28" height="28" rx="7" fill="white" fill-opacity="0.15" />
            <path d="M7 14L12 9L17 14L12 19L7 14Z" fill="white" fill-opacity="0.9" />
            <path d="M13 14L18 9L21 12V16L18 19L13 14Z" fill="white" fill-opacity="0.5" />
          </svg>
        </div>
        <span class="login-brandName">Nexus</span>
      </div>

      <!-- 角色动画区域 -->
      <div class="login-charactersArea">
        <AnimatedCharacters
          :is-typing="isTyping"
          :show-password="showPassword"
          :password-length="passwordValue.length"
          :is-password-guard-mode="isPasswordGuardMode"
        />
      </div>

      <div class="login-decorBlur1" />
      <div class="login-decorBlur2" />
      <div class="login-decorGrid" />
    </div>

    <!-- 右侧面板 -->
    <div class="login-rightPanel">
      <div class="login-formWrapper">
        <p class="login-panelTag">{{ isRegistering ? 'GET STARTED' : 'WELCOME BACK' }}</p>

        <!-- 移动端 Logo -->
        <div class="login-mobileLogo">
          <div class="login-mobileLogoIcon">
            <svg width="20" height="20" viewBox="0 0 28 28" fill="none">
              <path d="M7 14L12 9L17 14L12 19L7 14Z" fill="#1E40AF" fill-opacity="0.9" />
              <path d="M13 14L18 9L21 12V16L18 19L13 14Z" fill="#3B82F6" fill-opacity="0.7" />
            </svg>
          </div>
          <span>Nova Console</span>
        </div>

        <div class="login-formHeader">
          <h1 class="login-formTitle">{{ isRegistering ? '创建 AI 直聘账号' : '登录 AI 直聘' }}</h1>
          <p class="login-formSubtitle">{{ isRegistering ? '智能解析简历，精准匹配心仪职位' : 'DeepSeek 智能解析 · 微服务架构 · 岗位精准匹配' }}</p>
        </div>

        <Transition name="login-formSwitch" mode="out-in">
          <!-- 登录表单 -->
          <div v-if="!isRegistering" key="login">
            <el-form
              ref="formRef"
              :model="formState"
              :rules="rules"
              autocomplete="off"
              size="large"
              class="login-form"
              @submit.prevent="handleLogin(formRef)"
            >
              <div class="login-fieldLabel">邮箱</div>
              <el-form-item prop="email">
                <el-input
                  v-model="formState.email"
                  placeholder="name@example.com"
                  @focus="isTyping = true"
                  @blur="isTyping = false"
                >
                  <template #prefix>
                    <el-icon class="login-prefixIcon"><User /></el-icon>
                  </template>
                </el-input>
              </el-form-item>

              <div class="login-fieldLabel">密码</div>
              <el-form-item prop="password">
                <el-input
                  v-model="formState.password"
                  :type="showPassword ? 'text' : 'password'"
                  placeholder="请输入访问密钥"
                  show-password
                  @input="onPasswordInput"
                  @focus="onPasswordFocus"
                  @blur="onPasswordBlur"
                >
                  <template #prefix>
                    <el-icon class="login-prefixIcon"><Lock /></el-icon>
                  </template>
                  <template #suffix>
                    <span class="login-eyeToggle" @click="showPassword = !showPassword">
                      <el-icon><View v-if="showPassword" /><Hide v-else /></el-icon>
                    </span>
                  </template>
                </el-input>
              </el-form-item>

              <div style="text-align: right; margin-bottom: 16px;">
                <router-link to="/forgot-password" class="login-toggleLink">忘记密码？</router-link>
              </div>

              <div v-if="error" class="login-errorBox">{{ error }}</div>

              <el-form-item :style="{ marginBottom: 0 }">
                <el-button
                  type="primary"
                  :loading="loading"
                  class="login-submitBtn"
                  native-type="submit"
                >
                  {{ loading ? '安全验证中...' : '进入工作空间' }}
                </el-button>
              </el-form-item>
            </el-form>
          </div>

          <!-- 注册表单 -->
          <div v-else key="register">
            <el-form
              ref="regFormRef"
              :model="regFormState"
              :rules="regRules"
              autocomplete="off"
              size="large"
              class="login-form"
              @submit.prevent="handleRegister(regFormRef)"
            >
              <div class="login-fieldLabel">邮箱</div>
              <el-form-item prop="email">
                <el-input
                  v-model="regFormState.email"
                  placeholder="name@example.com"
                  @focus="isTyping = true"
                  @blur="isTyping = false"
                >
                  <template #prefix>
                    <el-icon class="login-prefixIcon"><User /></el-icon>
                  </template>
                </el-input>
              </el-form-item>

              <div class="login-fieldLabel">密码</div>
              <el-form-item prop="password">
                <el-input
                  v-model="regFormState.password"
                  :type="regShowPassword ? 'text' : 'password'"
                  placeholder="请设置 6 位以上密码"
                  @input="onRegPasswordInput"
                  @focus="onPasswordFocus"
                  @blur="onPasswordBlur"
                >
                  <template #prefix>
                    <el-icon class="login-prefixIcon"><Lock /></el-icon>
                  </template>
                  <template #suffix>
                    <span class="login-eyeToggle" @click="regShowPassword = !regShowPassword">
                      <el-icon><View v-if="regShowPassword" /><Hide v-else /></el-icon>
                    </span>
                  </template>
                </el-input>
              </el-form-item>

              <div class="login-fieldLabel">确认密码</div>
              <el-form-item prop="confirmPassword">
                <el-input
                  v-model="regFormState.confirmPassword"
                  :type="regShowConfirmPassword ? 'text' : 'password'"
                  placeholder="请再次输入密码"
                >
                  <template #prefix>
                    <el-icon class="login-prefixIcon"><Lock /></el-icon>
                  </template>
                  <template #suffix>
                    <span class="login-eyeToggle" @click="regShowConfirmPassword = !regShowConfirmPassword">
                      <el-icon><View v-if="regShowConfirmPassword" /><Hide v-else /></el-icon>
                    </span>
                  </template>
                </el-input>
              </el-form-item>

              <div v-if="error" class="login-errorBox">{{ error }}</div>

              <el-form-item :style="{ marginBottom: 0 }">
                <el-button
                  type="primary"
                  :loading="loading"
                  class="login-submitBtn"
                  native-type="submit"
                >
                  {{ loading ? '注册中...' : '创建账号' }}
                </el-button>
              </el-form-item>
            </el-form>
          </div>
        </Transition>

        <!-- 第三方登录 -->
        <div v-if="!isRegistering && GITEE_ENABLED" class="login-socialDivider">
          <span class="login-socialDividerLine" />
          <span class="login-socialDividerText">其他登录方式</span>
          <span class="login-socialDividerLine" />
        </div>

        <button v-if="!isRegistering && GITEE_ENABLED" class="login-giteeBtn" :disabled="giteeLoading" @click="handleGiteeLogin">
          <svg class="login-giteeIcon" width="20" height="20" viewBox="0 0 90 90">
            <circle cx="44.854" cy="44.854" r="44.854" fill="#C71D23"/>
            <path d="M67.559 39.871H42.086c-1.223 0-2.215.992-2.216 2.215v5.538c0 1.223.99 2.215 2.214 2.215h15.508c1.223 0 2.215.992 2.215 2.215v3.161c0 3.67-2.975 6.645-6.645 6.645H32.117c-1.224 0-2.215-.992-2.216-2.215V36.549c0-3.67 2.975-6.645 6.645-6.645h31.006c1.223 0 2.215-.992 2.216-2.215v-5.538c.002-1.223-.99-2.216-2.212-2.216H36.548C27.373 19.935 19.935 27.373 19.935 36.549v31.01c0 1.223.992 2.214 2.215 2.214h32.672c8.258 0 14.951-6.693 14.951-14.951V42.086c0-1.223-.992-2.215-2.215-2.215z" fill="#FFF"/>
          </svg>
          <span>{{ giteeLoading ? '跳转中...' : 'Gitee 登录' }}</span>
        </button>

        <!-- 切换登录/注册 -->
        <p class="login-toggleRow">
          {{ isRegistering ? '已有账号？' : '没有账号？' }}
          <span class="login-toggleLink" @click="toggleMode">
            {{ isRegistering ? '去登录' : '立即注册' }}
          </span>
        </p>

        <!-- 协议 -->
        <label class="login-agreementRow">
          <input type="checkbox" v-model="agreed" class="login-agreementCheck" />
          <span class="login-agreementText">
            已阅读并同意BOSS直聘 <a href="#" class="login-agreementLink">《用户协议》</a><a href="#" class="login-agreementLink">《隐私政策》</a>，允许BOSS直聘统一管理本人账号信息
          </span>
        </label>
      </div>
    </div>
  </div>
</template>
