<script setup>
import { reactive, ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Lock, View, Hide } from '@element-plus/icons-vue'
import AnimatedCharacters from '@/components/common/AnimatedCharacters.vue'
import { verifyResetToken, resetPasswordByToken } from '@/api/user'
import './index.css'

const route = useRoute()
const router = useRouter()
const loading = ref(false)
const verifying = ref(true)
const tokenValid = ref(false)
const error = ref('')
const formRef = ref(null)
const showPassword = ref(false)
const showConfirmPassword = ref(false)

const form = reactive({
  password: '',
  confirmPassword: ''
})

const validateConfirm = (rule, value) => {
  if (value !== form.password) {
    return Promise.reject('两次输入的密码不一致')
  }
  return Promise.resolve()
}

const rules = {
  password: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, message: '密码长度不能少于6个字符', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请确认新密码', trigger: 'blur' },
    { validator: validateConfirm, trigger: 'blur' }
  ]
}

const token = route.query.token || ''

onMounted(async () => {
  if (!token) {
    tokenValid.value = false
    error.value = '无效的链接'
    verifying.value = false
    return
  }

  try {
    await verifyResetToken(token)
    tokenValid.value = true
  } catch (err) {
    tokenValid.value = false
    error.value = err.response?.data?.message || '链接已过期或无效'
  } finally {
    verifying.value = false
  }
})

const handleReset = async (formEl) => {
  if (!formEl) return

  try {
    await formEl.validate()
  } catch {
    return
  }

  loading.value = true
  error.value = ''
  try {
    await resetPasswordByToken({ token, password: form.password })
    ElMessage.success('密码重置成功，请使用新密码登录')
    setTimeout(() => {
      router.push('/login')
    }, 1500)
  } catch (err) {
    error.value = err.response?.data?.message || '重置失败，请稍后重试'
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
        <p class="login-panelTag">RESET PASSWORD</p>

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
          <h1 class="login-formTitle">重置密码</h1>
          <p class="login-formSubtitle" v-if="verifying">正在验证链接...</p>
          <p class="login-formSubtitle" v-else-if="tokenValid">请设置您的新密码</p>
          <p class="login-formSubtitle" v-else>链接无效</p>
        </div>

        <div v-if="verifying" class="login-form" style="text-align:center;padding:40px 0;">
          <el-icon class="is-loading" :size="32"><Lock /></el-icon>
        </div>

        <div v-else-if="tokenValid">
          <el-form
            ref="formRef"
            :model="form"
            :rules="rules"
            autocomplete="off"
            size="large"
            class="login-form"
            @submit.prevent="handleReset(formRef)"
          >
            <div class="login-fieldLabel">新密码</div>
            <el-form-item prop="password">
              <el-input
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                placeholder="请设置 6 位以上新密码"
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

            <div class="login-fieldLabel">确认密码</div>
            <el-form-item prop="confirmPassword">
              <el-input
                v-model="form.confirmPassword"
                :type="showConfirmPassword ? 'text' : 'password'"
                placeholder="请再次输入新密码"
              >
                <template #prefix>
                  <el-icon class="login-prefixIcon"><Lock /></el-icon>
                </template>
                <template #suffix>
                  <span class="login-eyeToggle" @click="showConfirmPassword = !showConfirmPassword">
                    <el-icon><View v-if="showConfirmPassword" /><Hide v-else /></el-icon>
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
                {{ loading ? '重置中...' : '重置密码' }}
              </el-button>
            </el-form-item>
          </el-form>
        </div>

        <div v-else class="login-errorBox">{{ error }}</div>
      </div>
    </div>
  </div>
</template>
