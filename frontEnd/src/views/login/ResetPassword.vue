<script setup>
import { computed, reactive, ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { Lock, View, Hide } from '@element-plus/icons-vue'
import AnimatedCharacters from '@/components/common/AnimatedCharacters.vue'
import { verifyResetToken, resetPasswordByToken, resetPasswordByTicket } from '@/api/user'
import './index.css'

const route = useRoute()
const router = useRouter()
const loading = ref(false)
const verifying = ref(true)
const usable = ref(false)
const error = ref('')
const formRef = ref(null)
const showPassword = ref(false)
const showConfirmPassword = ref(false)

// ── T174：这个页面现在有**两个入口** ───────────────────────────────────────────
//   ?token=xxx   老链接（邮件里点进来的，凭据是库里的 token，1 小时）
//   ?ticket=xxx  新验证码流程（凭据是 Redis 里的一次性票，10 分钟）
// 两者只差"用哪个接口提交"，页面结构完全一样 —— 所以按参数分支，而不是拆成两个页面：
// 拆开的话两边的密码校验、错误提示、返回登录链接立刻会各走各的。
const token = computed(() => (typeof route.query.token === 'string' ? route.query.token : ''))
const ticket = computed(() => (typeof route.query.ticket === 'string' ? route.query.ticket : ''))
const mode = computed(() => (ticket.value ? 'ticket' : (token.value ? 'token' : 'none')))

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

// 与后端 PasswordPolicy 同口径：6~64 位。
// 前端拦一道只是省一次往返；真正的判定在后端（同样的 6/64，同样的文案）。
const rules = {
  password: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度需为 6~64 位', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请确认新密码', trigger: 'blur' },
    { validator: validateConfirm, trigger: 'blur' }
  ]
}

onMounted(async () => {
  // 票模式下没有"预校验"接口：票是否有效要等提交才知道（后端 GETDEL 是原子的一次性消费，
  // 提前探一次就等于把票用掉了）。所以这里直接放行，让用户在提交时得到准确结果。
  if (mode.value === 'ticket') {
    usable.value = true
    verifying.value = false
    return
  }
  if (mode.value === 'none') {
    usable.value = false
    error.value = '链接无效：缺少 token 或 ticket 参数'
    verifying.value = false
    return
  }

  try {
    const res = await verifyResetToken(token.value)
    // ── T174 顺手修掉的一处：这里原来只看"有没有抛异常" ─────────────────────────
    // `@/api/request` 的拦截器会把 `{code:500,message:"链接已过期或无效"}` 也 resolve 出来
    // （T170 兼容层），所以改前这条链上**失效的链接会被渲染成可改密码的表单**，
    // 用户输完两遍新密码再提交才拿到错误。现在按 body.code 判。
    if (res?.code !== 200) {
      usable.value = false
      error.value = res?.message || '链接已过期或无效'
      return
    }
    usable.value = true
  } catch (err) {
    usable.value = false
    error.value = err?.response?.data?.message || '链接已过期或无效'
  } finally {
    verifying.value = false
  }
})

async function handleReset (formEl) {
  if (!formEl) return

  try {
    await formEl.validate()
  } catch {
    return
  }

  loading.value = true
  error.value = ''
  try {
    // 按入口选接口，其余流程完全一致
    const res = mode.value === 'ticket'
      ? await resetPasswordByTicket({ resetTicket: ticket.value, password: form.password })
      : await resetPasswordByToken({ token: token.value, password: form.password })

    // 同上：失败响应会被拦截器 resolve 出来，必须自己判 code，
    // 否则"票已失效"会被显示成"密码重置成功"。
    if (res?.code !== 200) {
      error.value = res?.message || '重置失败，请稍后重试'
      return
    }

    ElMessage.success('密码重置成功，请使用新密码登录')
    setTimeout(() => {
      router.push('/login')
    }, 1500)
  } catch (err) {
    error.value = err?.response?.data?.message || '重置失败，请稍后重试'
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
          <p class="login-formSubtitle" v-else-if="usable" data-t174="subtitle">
            {{ mode === 'ticket' ? '验证码已验证通过，请设置新密码' : '请设置您的新密码' }}
          </p>
          <p class="login-formSubtitle" v-else>链接无效</p>
        </div>

        <div v-if="verifying" class="login-form" style="text-align:center;padding:40px 0;">
          <el-icon class="is-loading" :size="32"><Lock /></el-icon>
        </div>

        <div v-else-if="usable">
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
                placeholder="请设置 6~64 位新密码"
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

        <p class="login-toggleRow">
          <span class="login-toggleLink" @click="router.push('/forgot-password')">重新获取验证码</span>
        </p>
      </div>
    </div>
  </div>
</template>
