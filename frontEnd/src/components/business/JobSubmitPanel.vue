<script setup>
import { ref, reactive, computed } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { submitJob } from '@/api/job'

// T86-P1：从碰壁处（自定义行业无匹配 / 搜索 0 结果）点「提交这个岗位或行业」进来时，
// 把用户刚才的输入预填进岗位名称，别让他把"老师"这类词重打一遍。
// 个人中心 tab 用法不传此 prop，行为不变。
const props = defineProps({
  prefillTitle: { type: String, default: '' }
})

/**
 * 用户投稿岗位面板（T78 ④-2）。
 *
 * <p><b>为什么落在「个人中心」的一个 tab，而不是新开一个路由页</b>：
 * <ol>
 *   <li>项目里已有同样的先例 —— T76 ③「链接安全检查」就是挂在 Profile 的 tab 上
 *       （{@code LinkCheckPanel}），同类"用户自助低频动作"用同一种入口，不用为
 *       一次点击再教育用户"这个功能在哪儿"；</li>
 *   <li>新开路由要同步改 {@code router/index.js} 与 {@code guards.js} 的 {@code publicRoutes}
 *       口径（T71 后公开页只剩首页），而"投稿"是必须登录的动作 ——
 *       挂在已受守卫保护的 Profile 下，**零路由改动、零新增暴露面**；</li>
 *   <li>顶栏导航的菜单项也会因此膨胀，而投稿不是高频入口。</li>
 * </ol>
 *
 * <p><b>成本与后果必须说清楚</b>：投稿受理 ≠ 上线。后端落 {@code source=user_submit}、
 * {@code status=0}，进的是管理端的<b>待审队列</b>；审核结果会以站内通知的形式发回来。
 * 面板上把这句话写在提交按钮上方，避免用户投完就以为全网可见了。
 *
 * <p><b>校验分层</b>：这里的前端校验只为了"少一次往返"，<b>服务端才是权威</b>
 * （长度上限、URL 形态、频控都在后端判）。所以提交失败时原样显示后端 message，
 * 不自己编一句"提交失败"。
 */
const formRef = ref(null)
const submitting = ref(false)
const lastResult = ref(null)
const errorMsg = ref('')

const form = reactive({
  title: '',
  companyName: '',
  city: '',
  salaryRange: '',
  description: '',
  sourceUrl: ''
})

// T86-P1：预填（仅在未手动填写时）。弹窗每次打开会重新挂载本组件，预填只在打开时执行一次。
if (props.prefillTitle && !form.title) {
  form.title = props.prefillTitle
}

const DESC_MAX = 4000

// 与后端 JobSubmitServiceImpl 的上限逐条对齐（改一处必须改两处，已在注释里标注来源）。
const rules = {
  title: [
    { required: true, message: '请填写岗位名称', trigger: 'blur' },
    { max: 100, message: '岗位名称最多 100 个字', trigger: 'blur' }
  ],
  companyName: [
    { required: true, message: '请填写公司名称', trigger: 'blur' },
    { max: 50, message: '公司名称最多 50 个字', trigger: 'blur' }
  ],
  city: [
    { required: true, message: '请填写工作城市', trigger: 'blur' },
    { max: 20, message: '城市最多 20 个字', trigger: 'blur' }
  ],
  salaryRange: [
    { max: 30, message: '薪资范围最多 30 个字', trigger: 'blur' }
  ],
  description: [
    { required: true, message: '请粘贴职位描述正文', trigger: 'blur' }
  ],
  sourceUrl: [
    { required: true, message: '请填写岗位原始链接（审核时要能点开核对）', trigger: 'blur' },
    {
      // 只认 http/https：javascript: / data: 这类"看着像链接"的值一旦被渲染成 <a href>，
      // 点一下就是 XSS/钓鱼。后端有同样的判定，这里是同一口径的前置提示。
      pattern: /^https?:\/\/\S+$/i,
      message: '链接必须以 http:// 或 https:// 开头，且不能含空格',
      trigger: 'blur'
    }
  ]
}

const descLength = computed(() => (form.description || '').length)
const descOver = computed(() => descLength.value > DESC_MAX)

/** 提交后的"回执"：把 jobId 与后端给的 notice 一并留在页面上，方便对账。 */
function resetForm() {
  form.title = ''
  form.companyName = ''
  form.city = ''
  form.salaryRange = ''
  form.description = ''
  form.sourceUrl = ''
  formRef.value?.clearValidate()
}

async function handleSubmit() {
  errorMsg.value = ''
  lastResult.value = null

  if (descOver.value) {
    errorMsg.value = `职位描述最多 ${DESC_MAX} 个字，当前 ${descLength.value} 个`
    return
  }
  try {
    await formRef.value.validate()
  } catch {
    // el-form 自己会把错误提示挂在字段下方，这里不用再弹一次
    return
  }

  submitting.value = true
  try {
    const res = await submitJob({
      title: form.title.trim(),
      companyName: form.companyName.trim(),
      city: form.city.trim(),
      salaryRange: form.salaryRange.trim() || null,
      description: form.description,
      sourceUrl: form.sourceUrl.trim()
    })
    if (res?.code === 200) {
      lastResult.value = res.data || {}
      ElMessage.success('投稿已受理，等待管理员审核')
      resetForm()
    } else if (res?.code === 429) {
      // 频控是"我们主动拒绝受理"，与参数写错是不同的用户动作，提示也不一样
      errorMsg.value = res?.message || '投稿过于频繁，请稍后再试'
    } else {
      errorMsg.value = res?.message || '投稿失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || e?.message || '投稿请求失败'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="job-submit">
    <div class="job-submit__intro">
      <h2>投稿岗位</h2>
      <p>
        把你看到的招聘信息投给我们 —— 审核通过后会出现在职位列表里，其他同学也能看到。
        投稿<b>不会直接上线</b>：先进入管理端的待审队列，结果会以站内通知发给你。
      </p>
      <p class="job-submit__hint">
        为了能核对信息来源，<b>原始链接是必填的</b>；描述请粘贴纯文本（HTML 标签会被过滤）。
      </p>
    </div>

    <el-alert v-if="errorMsg" type="error" class="mb" :closable="false" show-icon>
      <template #title>{{ errorMsg }}</template>
    </el-alert>

    <el-alert v-if="lastResult?.jobId" type="success" class="mb" :closable="false" show-icon>
      <template #title>
        投稿已受理（岗位 ID：{{ lastResult.jobId }}）—— {{ lastResult.notice }}
      </template>
    </el-alert>

    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-position="top"
      class="job-submit__form"
      @submit.prevent
    >
      <div class="job-submit__grid">
        <el-form-item label="岗位名称" prop="title">
          <el-input v-model="form.title" placeholder="如：Java 开发工程师" maxlength="100" show-word-limit clearable />
        </el-form-item>
        <el-form-item label="公司名称" prop="companyName">
          <el-input v-model="form.companyName" placeholder="如：某某科技有限公司" maxlength="50" show-word-limit clearable />
        </el-form-item>
        <el-form-item label="工作城市" prop="city">
          <el-input v-model="form.city" placeholder="如：长沙" maxlength="20" clearable />
        </el-form-item>
        <el-form-item label="薪资范围（选填）" prop="salaryRange">
          <el-input v-model="form.salaryRange" placeholder="如：8-12K（没写就留空）" maxlength="30" clearable />
        </el-form-item>
      </div>

      <el-form-item label="岗位原始链接" prop="sourceUrl">
        <el-input v-model="form.sourceUrl" placeholder="https://…（招聘页地址，审核时要能点开核对）" clearable />
      </el-form-item>

      <el-form-item label="职位描述" prop="description">
        <el-input
          v-model="form.description"
          type="textarea"
          :rows="8"
          placeholder="把岗位职责、任职要求等正文粘贴进来（最多 4000 字）"
        />
        <div class="job-submit__counter" :class="{ over: descOver }">
          {{ descLength }} / {{ DESC_MAX }}
          <span v-if="descOver">　已超出，请精简后再提交</span>
        </div>
      </el-form-item>

      <div class="job-submit__actions">
        <el-button type="primary" :loading="submitting" @click="handleSubmit">提交投稿</el-button>
        <el-button :disabled="submitting" @click="resetForm">清空</el-button>
      </div>
    </el-form>
  </div>
</template>

<style scoped>
.job-submit__intro h2 {
  font-size: 16px;
  font-weight: 700;
  color: #18181b;
  margin: 0 0 6px;
}

.job-submit__intro p {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 4px;
}

.job-submit__hint {
  color: #a8a29e !important;
}

.job-submit__form {
  margin-top: 16px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 20px 20px 8px;
}

.job-submit__grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 16px;
}

.job-submit__counter {
  font-size: 12px;
  color: #a8a29e;
  text-align: right;
  width: 100%;
  margin-top: 4px;
}

.job-submit__counter.over {
  color: #ef4444;
  font-weight: 600;
}

.job-submit__actions {
  display: flex;
  gap: 8px;
  padding-bottom: 12px;
}

.mb {
  margin-bottom: 14px;
}

@media (max-width: 768px) {
  .job-submit__grid {
    grid-template-columns: 1fr;
  }
}
</style>
