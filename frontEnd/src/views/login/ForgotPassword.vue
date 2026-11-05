<script setup>
import { onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { User } from '@element-plus/icons-vue'
import AnimatedCharacters from '@/components/common/AnimatedCharacters.vue'
import { sendResetLink } from '@/api/user'
import './index.css'

const router = useRouter()
const loading = ref(false)
const error = ref('')
const emailFormRef = ref(null)
const countdown = ref(0)
let countdownTimer = null

const emailForm = reactive({
  email: ''
})

const emailRules = {
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '请输入正确的邮箱格式', trigger: 'blur' }
  ]
}

const startCountDown = () => {
  countdown.value = 180
  countdownTimer = setInterval(() => {
    countdown.value--
    if (countdown.value <= 0) {
      clearInterval(countdownTimer)
      countdownTimer = null
    }
  }, 1000)
}

onUnmounted(() => {
  if (countdownTimer) {
    clearInterval(countdownTimer)
  }
})

const handleSendLink = async (formEl) => {
  if (!formEl) return

  try {
    await formEl.validate()
  } catch {
    return
  }

  loading.value = true
  error.value = ''
  try {
    const res = await sendResetLink({ email: emailForm.email })
    // ── T173：这里必须自己判 code，不能只靠 catch ────────────────────────────────
    // `@/api/request` 的响应拦截器有一条 T170 兼容层：只要响应体里带数字 `code`，
    // 它就把**失败响应也 resolve 出来**（为了让全站 82 处 `res.code === 200` 的
    // 老写法不用改）。所以后端改成真 503 之后，这个请求依然会走"成功"分支 ——
    // 改前这里就是这么把"邮件一封没到"显示成"已发送"的。
    // 判 `!== 200` 而不是 `=== 503`：邮箱格式/频控等分支将来若换码，也不会退回假成功。
    if (res?.code !== 200) {
      error.value = res?.message || '发送失败，请稍后重试'
      return
    }
    ElMessage.success('若该邮箱已注册，重置链接已发送至您的邮箱')
    startCountDown()
  } catch (err) {
    // 走到这里的是"没有统一信封"的真失败：断网、网关 502、超时。
    error.value = err?.response?.data?.message || '发送失败，请稍后重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-container">
    <div class="login-leftPanel">
      <div class="login-leftTop">
        <div class="login-brandMark">
          <svg width="28" height="28" viewBox="0 0 28 28" fill="none">
            <rect width="28" height="28" rx="7" fill="white" fill-opacity="0.15" />
            <path d="M7 14L12 9L17 14L12 19L7 14Z" fill="white" fill-opacity="0.9" />
            <path d="M13 14L18 9L21 12V16L18 19L13 14Z" fill="white" fill-opacity="0.5" />
          </svg>
        </div>
        <!-- T72 §2：模板残留 "Nexus" → 项目自称（全站中文自称统一为「智能招聘系统」） -->
        <span class="login-brandName">智能招聘系统</span>
      </div>

      <div class="login-charactersArea">
        <AnimatedCharacters
          :is-typing="false"
          :show-password="false"
          :password-length="0"
          :is-password-guard-mode="false"
        />
      </div>

      <div class="login-decorBlur1" />
      <div class="login-decorBlur2" />
      <div class="login-decorGrid" />
    </div>

    <div class="login-rightPanel">
      <div class="login-formWrapper">
        <p class="login-panelTag">PASSWORD RECOVERY</p>

        <div class="login-mobileLogo">
          <div class="login-mobileLogoIcon">
            <svg width="20" height="20" viewBox="0 0 28 28" fill="none">
              <!-- T114：与 Login.vue 同一个 logo，同步改成品牌橙 -->
              <path d="M7 14L12 9L17 14L12 19L7 14Z" fill="var(--sr-accent)" fill-opacity="0.95" />
              <path d="M13 14L18 9L21 12V16L18 19L13 14Z" fill="var(--sr-accent)" fill-opacity="0.6" />
            </svg>
          </div>
          <!-- T72 §2：同为模板残留的英文占位名（移动端 Logo 旁）→ 项目自称 -->
          <span>智能招聘系统</span>
        </div>

        <div class="login-formHeader">
          <h1 class="login-formTitle">找回密码</h1>
          <p class="login-formSubtitle">输入注册邮箱，我们将发送重置链接</p>
        </div>

        <el-form
          ref="emailFormRef"
          :model="emailForm"
          :rules="emailRules"
          autocomplete="off"
          size="large"
          class="login-form"
          @submit.prevent="handleSendLink(emailFormRef)"
        >
          <div class="login-fieldLabel">注册邮箱</div>
          <el-form-item prop="email">
            <el-input
              v-model="emailForm.email"
              placeholder="name@example.com"
            >
              <template #prefix>
                <el-icon class="login-prefixIcon"><User /></el-icon>
              </template>
            </el-input>
          </el-form-item>

          <div v-if="error" class="login-errorBox">{{ error }}</div>

          <el-form-item :style="{ marginBottom: 0 }">
            <el-button
              type="primary"
              :loading="loading"
              :disabled="countdown > 0"
              class="login-submitBtn"
              native-type="submit"
            >
              {{ loading ? '发送中...' : countdown > 0 ? `${countdown}s 后可重新发送` : '发送重置链接' }}
            </el-button>
          </el-form-item>
        </el-form>

        <p class="login-toggleRow">
          <span class="login-toggleLink" @click="router.push('/login')">返回登录</span>
        </p>
      </div>
    </div>
  </div>
</template>
