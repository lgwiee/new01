<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { User, Lock, View, Hide } from '@element-plus/icons-vue'
import AnimatedCharacters from '@/components/common/AnimatedCharacters.vue'
import { login, register } from '@/api/user'
import { setToken } from '@/utils/auth'
import { safeRedirectTarget } from '@/router/guards'
import { useUserStore } from '@/store/user'
import './index.css'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/**
 * 登录（或注册）成功后的落点（T68/§A-2）。
 *
 * 正常操作下守卫会把用户被弹走前的地址塞进 `?redirect=`，
 * 这里把它取回来回跳 —— 否则用户每登一次都被丢到首页，
 * 从"某个岗位详情页被弹走"再回来时上下文全丢。
 *
 * 校验复用守卫里的同一份 `safeRedirectTarget`（拒绝站外地址与登录页自身），
 * 所以开放重定向的口子在两处都堵着，不存在"这里松了"的可能。
 */
function redirectTarget() {
  return safeRedirectTarget(route.query?.redirect) || { name: 'SeekerHome' }
}

// 模式切换
const isRegistering = ref(false)

const toggleMode = () => {
  isRegistering.value = !isRegistering.value
  error.value = ''
}

/**
 * 被守卫弹回登录页时，把模式复位到「登录」（2026-10-10 修，T68 遗留）。
 *
 * 现象（用户实测）：「进入登录页后不想注册，但有时会被强制送回注册页」。
 * 根因：`isRegistering` 是**组件本地状态**，而守卫的弹回是 `next({name:'Login'})`
 * —— 目标路由与当前路由相同 ⇒ 组件**不重挂**，本地状态原样留着 ⇒ 用户留在注册表单上。
 * 修法：守卫现在会把原目标放进 `?redirect=`，于是弹回时这个 query 一定变化，
 * 这里监听它并复位到登录表单（用户按返回键也不会再"粘"在注册页）。
 */
watch(() => route.query.redirect, () => {
  isRegistering.value = false
  error.value = ''
})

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
    const res = await login(formState)
    // ── T222 ①：先判业务码，再判成功 ────────────────────────────────────────────
    // request.js 的错误拦截器会把"带业务码的失败响应"照改前的口径 resolve 出去
    // （见该文件「T170 兼容层」一段），所以失败**不会**跳到下面的 catch。
    // 改前这里直接 `const { data } = await login(...)`，于是禁用账号（403/606）
    // 和密码错误（401/602）都会被当成"登录成功"——页面上弹一句"登录成功"、
    // localStorage 里存下一个 undefined，然后被下一个 401 踢回登录页。
    // 现在把业务码摆在前面：非 200 或没有 token，就只显示后端那句人话。
    if (res?.code !== 200 || !res?.data?.token) {
      error.value = res?.message || '账号或密码有误，请重新输入'
      return
    }
    setToken(res.data.token)
    userStore.fetchUserInfo()
    ElMessage.success('登录成功')
    setTimeout(() => {
      // replace 而不是 push：登录页不该留在历史里，否则用户按返回键会回到登录页
      router.replace(redirectTarget())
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
    const res = await register({
      email: regFormState.email,
      password: regFormState.password
    })

    // ── T81/§B：邮箱已被注册（后端回 605）必须在这里显式判 ──────────────
    // 后端口径是 **HTTP 200 + body.code=605**（不是 HTTP 605 —— 605 根本不是合法状态码，
    // 与 T79/F6 的 429 同一套取舍）。而 api/request.js 的响应拦截器只对 HTTP ≥400 走 reject，
    // 200 一律原样 resolve ⇒ 这里**不会**进 catch，反而一路走到下面的 setToken(data.token)，
    // 而 data 是 null ⇒ TypeError ⇒ 被 catch 兜成一句毫不相干的"注册失败，请稍后重试"。
    //
    // 也就是说：后端明明说了"邮箱已被注册"，用户看到的却是"注册失败"。
    // 拦截器只认 401/403 两个 body code，帮不上忙 —— 本页只能自己判。
    if (res?.code === 605) {
      error.value = res.message || '邮箱已被注册'
      return
    }

    // ⚠️ 已知同类问题（本单未修，等确认）：频控的 429 也是 HTTP 200 + body.code=429，
    // 同样会被上面的流程吞掉，显示成"注册失败，请稍后重试"而不是
    // "注册过于频繁：同一 IP 每 10 分钟最多注册 3 个账号，请 X 分钟后再试"。
    // 修法和 605 一样（再加一个分支），但那不在 T81 §B 的范围里，我没有顺手加。
    const { data } = res
    setToken(data.token)
    userStore.fetchUserInfo()
    ElMessage.success('注册成功，已自动登录')
    setTimeout(() => {
      // 同上：注册后也回跳原目标（若这次是被守卫弹来登录页的）
      router.replace(redirectTarget())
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
            <!-- T114：原来两个 path 都是 fill="white" + opacity，那是深色底时代的写法；
                 现在左侧改成暖白底，白色图标会直接消失，所以改用品牌橙。 -->
            <rect width="28" height="28" rx="7" fill="var(--sr-accent)" fill-opacity="0.12" />
            <path d="M7 14L12 9L17 14L12 19L7 14Z" fill="var(--sr-accent)" fill-opacity="0.95" />
            <path d="M13 14L18 9L21 12V16L18 19L13 14Z" fill="var(--sr-accent)" fill-opacity="0.55" />
          </svg>
        </div>
        <!-- T72 §2：品牌名从模板残留的 "Nexus" 改成项目自己的中文自称。
             全站中文自称只允许一个：与 index.html 的 <title>、config/index.js 的
             appTitle 一致，都是「智能招聘系统」。（英文标识 SmartRecruit 保留在
             导航栏 / 侧栏的 Logo 位，那是英文名，不是第二个中文品牌。） -->
        <span class="login-brandName">智能招聘系统</span>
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
              <!-- T114：原来是 1E40AF / 3B82F6 两个蓝，与全站橙系不同族 -->
              <path d="M7 14L12 9L17 14L12 19L7 14Z" fill="var(--sr-accent)" fill-opacity="0.95" />
              <path d="M13 14L18 9L21 12V16L18 19L13 14Z" fill="var(--sr-accent)" fill-opacity="0.6" />
            </svg>
          </div>
          <!-- T72 §2：同为模板残留的英文占位名，一并换成项目自称 -->
          <span>智能招聘系统</span>
        </div>

        <div class="login-formHeader">
          <!-- T72 §2：中文自称统一为「智能招聘系统」。
               上一轮 T71 这里写的是「AI 直聘」——那是为了盖掉冒名的「BOSS直聘」，
               但全站中文自称只能留一个，否则又变成"两处口径不一样"。
               用「登录智能招聘系统」而不是「登录智能招聘系统账号」：
               后者多一个"账号"是冗余，且与注册态「创建智能招聘系统账号」
               放在一起会读成两个不同的东西。 -->
          <h1 class="login-formTitle">{{ isRegistering ? '创建智能招聘系统账号' : '登录智能招聘系统' }}</h1>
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
            <!-- T71 §D：这里原来写的是「BOSS直聘」—— 那是在**冒用第三方平台的名义**
                 做本系统的协议告知，等于对用户谎称"你的账号由 BOSS 直聘管理"。
                 上一轮改成项目自己的名称「AI 直聘」；T72 §2 再把自称统一为
                 「智能招聘系统」（与同一张卡片上的 h1、index.html 的 <title> 一致）。
                 注意：**只改冒充本系统名义的地方**。SpiderControl 的
                 「调度 BOSS 直聘岗位采集」、JobManage 的来源平台配色表里的「Boss直聘」
                 是**数据来源的客观事实**，保留不动。 -->
            已阅读并同意 智能招聘系统 <a href="#" class="login-agreementLink">《用户协议》</a><a href="#" class="login-agreementLink">《隐私政策》</a>，允许 智能招聘系统 统一管理本人账号信息
          </span>
        </label>
      </div>
    </div>
  </div>
</template>
