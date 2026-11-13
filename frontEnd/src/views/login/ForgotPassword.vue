<script setup>
import { computed, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { Message, User } from '@element-plus/icons-vue'
import AnimatedCharacters from '@/components/common/AnimatedCharacters.vue'
import { sendResetCode, sendResetLink, verifyResetCode } from '@/api/user'
import './index.css'

const router = useRouter()
const formRef = ref(null)
const error = ref('')
const hint = ref('')

// ── T174：两段式，默认走「验证码」──────────────────────────────────────────────
// 为什么默认验证码而不是链接：演示时点链接要跳出应用（手机收信更明显），
// 而链接本身是"持有即可用"的凭据 —— 被转发一次，别人就能改密码。
// 链接通道**保留**为次选：它已经写在用户来信里，删掉等于让旧邮件全部失效。
const MODE_CODE = 'code'
const MODE_LINK = 'link'
const mode = ref(MODE_CODE)

const form = reactive({
  email: '',
  code: ''
})

const rules = computed(() => ({
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '请输入正确的邮箱格式', trigger: 'blur' }
  ],
  // 只在验证码模式下要求 code：链接模式没有这个字段，
  // 恒定 required 会让"发送重置链接"按钮永远过不了校验（用户看不到那个输入框）。
  code: mode.value === MODE_CODE
    ? [
        { required: true, message: '请输入 6 位验证码', trigger: 'blur' },
        { pattern: /^\d{6}$/, message: '验证码是 6 位数字', trigger: 'blur' }
      ]
    : []
}))

// 两个动作各自 loading：发码慢（同步发信约 2 秒）不能把"下一步"也锁住
const sendingCode = ref(false)
const submitting = ref(false)

// 倒计时：验证码通道 60 秒（与后端 reset:code:cd 的 TTL 对齐）
// 链接通道沿用 180 秒（链接通道后端也是 60 秒频控，前端给宽一点，避免用户卡在按钮上反复点）
const countdown = ref(0)
let countdownTimer = null

const countdownSeconds = computed(() => (mode.value === MODE_CODE ? 60 : 180))

function startCountDown () {
  countdown.value = countdownSeconds.value
  if (countdownTimer) clearInterval(countdownTimer)
  countdownTimer = setInterval(() => {
    countdown.value--
    if (countdown.value <= 0) {
      clearInterval(countdownTimer)
      countdownTimer = null
    }
  }, 1000)
}

onUnmounted(() => {
  if (countdownTimer) clearInterval(countdownTimer)
})

function switchMode () {
  mode.value = mode.value === MODE_CODE ? MODE_LINK : MODE_CODE
  // 切换时把上一模式的提示清掉，否则"验证码已发送"会挂在链接模式的界面上
  error.value = ''
  hint.value = ''
  countdown.value = 0
  if (countdownTimer) {
    clearInterval(countdownTimer)
    countdownTimer = null
  }
  form.code = ''
}

/**
 * 统一的失败文案。
 *
 * <p>为什么必须读 `res.message`：`@/api/request` 的响应拦截器有一条 T170 兼容层 ——
 * 只要响应体里带数字 `code`，它就把**失败响应也 resolve 出来**。
 * 于是后端 503（发信失败）不会进 catch，只会得到一个 `{code:503,message:"..."}`。
 * 这里若写成通用「发送失败」，用户就看不到"验证码邮件发送失败，请稍后重试或联系管理员"
 * 这句真正能指导他动作的话（T173 在这同一个文件里踩过一次）。
 */
function failureMessage (res, fallback) {
  return res?.message || fallback
}

async function handleSendCode () {
  if (!formRef.value) return
  // 只校验邮箱这一项：发码时验证码框还是空的，整表单校验一定不过
  try {
    await formRef.value.validateField('email')
  } catch {
    return
  }

  sendingCode.value = true
  error.value = ''
  hint.value = ''
  try {
    const res = await sendResetCode({ email: form.email })
    if (res?.code !== 200) {
      error.value = failureMessage(res, '验证码发送失败，请稍后重试')
      return
    }
    // 后端对"邮箱不存在"也回同一句话，前端不要试图区分 —— 那正是防枚举的设计
    hint.value = '若该邮箱已注册，验证码已发送（5 分钟内有效）'
    startCountDown()
  } catch (err) {
    // 走到这里的是"没有统一信封"的真失败：断网、网关 502、超时
    error.value = err?.response?.data?.message || '验证码发送失败，请稍后重试'
  } finally {
    sendingCode.value = false
  }
}

async function handleNext () {
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }

  if (mode.value === MODE_LINK) {
    await handleSendLink()
    return
  }

  submitting.value = true
  error.value = ''
  hint.value = ''
  try {
    const res = await verifyResetCode({ email: form.email, code: form.code })
    if (res?.code !== 200) {
      // 后端对"码错"和"码过期"回的是同一句「验证码错误或已过期」，这里原样显示
      error.value = failureMessage(res, '验证码错误或已过期')
      return
    }
    const ticket = res?.data?.resetTicket
    if (!ticket) {
      error.value = '验证码通过但未拿到重置凭证，请重试'
      return
    }
    // 票放 query 而不是 localStorage：刷新还能接着改，关掉标签页就自然消失
    router.push({ path: '/reset-password', query: { ticket } })
  } catch (err) {
    error.value = err?.response?.data?.message || '校验失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}

/** 链接通道（T173 起就在，行为一行没改，只是搬进了两段式的第二个模式） */
async function handleSendLink () {
  submitting.value = true
  error.value = ''
  hint.value = ''
  try {
    const res = await sendResetLink({ email: form.email })
    if (res?.code !== 200) {
      error.value = failureMessage(res, '发送失败，请稍后重试')
      return
    }
    ElMessage.success('若该邮箱已注册，重置链接已发送至您的邮箱')
    hint.value = '请到邮箱点开链接完成重置（链接 1 小时内有效）'
    startCountDown()
  } catch (err) {
    error.value = err?.response?.data?.message || '发送失败，请稍后重试'
  } finally {
    submitting.value = false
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
          <p class="login-formSubtitle" data-t174="subtitle">
            {{ mode === 'code' ? '输入注册邮箱，我们会发送 6 位验证码' : '输入注册邮箱，我们将发送重置链接' }}
          </p>
        </div>

        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          autocomplete="off"
          size="large"
          class="login-form"
          @submit.prevent="handleNext"
        >
          <div class="login-fieldLabel">注册邮箱</div>
          <el-form-item prop="email">
            <el-input
              v-model="form.email"
              placeholder="name@example.com"
            >
              <template #prefix>
                <el-icon class="login-prefixIcon"><User /></el-icon>
              </template>
            </el-input>
          </el-form-item>

          <!-- 验证码模式：码 + 获取验证码（60 秒倒计时） -->
          <template v-if="mode === 'code'">
            <div class="login-fieldLabel">邮箱验证码</div>
            <el-form-item prop="code">
              <el-input
                v-model="form.code"
                maxlength="6"
                placeholder="请输入 6 位数字验证码"
                data-t174="code-input"
              >
                <template #prefix>
                  <el-icon class="login-prefixIcon"><Message /></el-icon>
                </template>
                <template #append>
                  <el-button
                    :disabled="countdown > 0"
                    :loading="sendingCode"
                    data-t174="send-code"
                    @click="handleSendCode"
                  >
                    {{ countdown > 0 ? `${countdown}s 后重发` : '获取验证码' }}
                  </el-button>
                </template>
              </el-input>
            </el-form-item>
          </template>

          <div v-if="error" class="login-errorBox">{{ error }}</div>
          <div v-else-if="hint" class="login-errorBox login-hintBox">{{ hint }}</div>

          <el-form-item :style="{ marginBottom: 0 }">
            <el-button
              type="primary"
              :loading="submitting"
              :disabled="countdown > 0 && mode === 'link'"
              class="login-submitBtn"
              native-type="submit"
            >
              {{ mode === 'code'
                ? (submitting ? '校验中...' : '下一步')
                : (submitting ? '发送中...' : (countdown > 0 ? `${countdown}s 后可重新发送` : '发送重置链接')) }}
            </el-button>
          </el-form-item>
        </el-form>

        <p class="login-toggleRow">
          <span class="login-toggleLink" data-t174="switch-mode" @click="switchMode">
            {{ mode === 'code' ? '改用邮件链接重置' : '改用邮箱验证码重置' }}
          </span>
        </p>
        <p class="login-toggleRow" style="margin-top: 8px;">
          <span class="login-toggleLink" @click="router.push('/login')">返回登录</span>
        </p>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 成功/提示条：与 .login-errorBox 同位置同尺寸，只换色。
   不改 index.css —— 那个文件被 Login/Register 等页面共用，动它要回归整站登录页。 */
.login-hintBox {
  color: #0f766e;
  background: rgba(15, 118, 110, 0.08);
  border-color: rgba(15, 118, 110, 0.25);
}

/* ── "获取验证码"按钮长在输入框右侧（el-input 的 #append）────────────────────────
   Element Plus 默认给 append 段一套自己的边框/内边距，套在登录页这套 50px 高的输入框上
   会突出一个"比输入框还高"的灰块（第一版截图就是这样）。这里把它对齐成同一行、
   同一圆角、同一边框色，视觉上像一个输入框里的尾巴。
   只在本组件生效（scoped + :deep），不影响其它页面的输入框。 */
.login-form :deep(.el-input-group > .el-input__wrapper) {
  border-radius: var(--sr-radius-md) 0 0 var(--sr-radius-md);
  border-right-color: transparent;
}

.login-form :deep(.el-input-group__append) {
  height: 50px;
  padding: 0 14px;
  background: var(--sr-bg-primary);
  border: 1px solid var(--sr-border);
  border-left: 1px solid var(--sr-border);
  border-radius: 0 var(--sr-radius-md) var(--sr-radius-md) 0;
  box-shadow: none;
}

.login-form :deep(.el-input-group__append .el-button) {
  height: 100%;
  margin: 0;
  padding: 0;
  border: 0;
  background: transparent;
  font-size: 13px;
  color: var(--sr-accent-dark);
}

.login-form :deep(.el-input-group__append .el-button.is-disabled) {
  color: var(--sr-text-muted);
  background: transparent;
}
</style>
