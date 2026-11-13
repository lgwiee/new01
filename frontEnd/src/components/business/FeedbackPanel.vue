<script setup>
import { ref, reactive, computed } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { submitFeedback } from '@/api/feedback'

/**
 * 问题反馈面板（T78 ②-3）。
 *
 * <p><b>反馈去哪儿了</b>：后端把这条内容写进 {@code notification} 表，
 * 收件人是 {@code role=1} 的管理员 —— 所以管理员打开自己的「站内通知」就能看到，
 * 不需要为它做第二个管理端页面。
 *
 * <p><b>为什么必须把 500 字上限摆在明面上</b>：库列 {@code content varchar(500)} 是硬的，
 * 后端的选择是"超限报错"而不是"截断入库"（R2-3）。
 * 如果前端不显示计数，用户就会在写完一长段之后才发现被拒。
 * 计数与按钮禁用是同一件事的两半：一边拦、一边解释。
 *
 * <p><b>失败提示不许吞</b>：400（类型/正文不合法）、429 之外的失败、500
 * （系统里没有管理员账号时后端如实报错）都要原样显示后端 message ——
 * "提交成功"这四个字只有后端说 200 时才能出现。
 */
const formRef = ref(null)
const submitting = ref(false)
const done = ref(null)
const errorMsg = ref('')

/**
 * 类型白名单，与后端 FeedbackServiceImpl.ALLOWED_TYPES 逐字一致。
 * 放在前端只是为了让用户不用手打；真正的白名单判定在后端。
 */
const TYPES = ['功能建议', '使用问题', '数据问题', '其他']

const form = reactive({
  type: '功能建议',
  content: ''
})

const CONTENT_MAX = 500

const rules = {
  type: [{ required: true, message: '请选择反馈类型', trigger: 'change' }],
  content: [{ required: true, message: '请填写反馈内容', trigger: 'blur' }]
}

const contentLength = computed(() => (form.content || '').length)
const over = computed(() => contentLength.value > CONTENT_MAX)

function resetForm() {
  form.type = '功能建议'
  form.content = ''
  formRef.value?.clearValidate()
}

async function handleSubmit() {
  errorMsg.value = ''
  done.value = null

  if (over.value) {
    errorMsg.value = `反馈内容最多 ${CONTENT_MAX} 个字，当前 ${contentLength.value} 个，请精简后重试`
    return
  }
  try {
    await formRef.value.validate()
  } catch {
    return
  }

  submitting.value = true
  try {
    const res = await submitFeedback({ type: form.type, content: form.content })
    if (res?.code === 200) {
      done.value = res.data || {}
      ElMessage.success('反馈已提交')
      resetForm()
    } else {
      errorMsg.value = res?.message || '提交失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || e?.message || '提交请求失败'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="feedback">
    <div class="feedback__intro">
      <h2>问题反馈</h2>
      <p>
        功能不好用、数据不对、页面报错，或者只是想说点什么 —— 写在这里。
        提交后会直接出现在管理员的站内通知里。
      </p>
      <p class="feedback__hint">
        请随手写清"在哪个页面、做了什么、期望什么"，比一句"有问题"有用得多。
      </p>
    </div>

    <el-alert v-if="errorMsg" type="error" class="mb" :closable="false" show-icon>
      <template #title>{{ errorMsg }}</template>
    </el-alert>

    <el-alert v-if="done" type="success" class="mb" :closable="false" show-icon>
      <template #title>
        {{ done.notice }}（本次送达 {{ done.notified }} 位管理员）
      </template>
    </el-alert>

    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-position="top"
      class="feedback__form"
      @submit.prevent
    >
      <el-form-item label="反馈类型" prop="type">
        <el-select v-model="form.type" class="feedback__select">
          <el-option v-for="t in TYPES" :key="t" :label="t" :value="t" />
        </el-select>
      </el-form-item>

      <el-form-item label="反馈内容" prop="content">
        <el-input
          v-model="form.content"
          type="textarea"
          :rows="6"
          placeholder="例如：职位列表按城市筛选「东莞」时结果为空，但不过滤时能看到东莞的岗位"
        />
        <div class="feedback__counter" :class="{ over }">
          {{ contentLength }} / {{ CONTENT_MAX }}
          <span v-if="over">　已超出上限，后端会拒绝而不是截断</span>
        </div>
      </el-form-item>

      <div class="feedback__actions">
        <el-button type="primary" :loading="submitting" :disabled="over" @click="handleSubmit">提交反馈</el-button>
        <el-button :disabled="submitting" @click="resetForm">清空</el-button>
      </div>
    </el-form>
  </div>
</template>

<style scoped>
.feedback__intro h2 {
  font-size: 16px;
  font-weight: 700;
  color: #18181b;
  margin: 0 0 6px;
}

.feedback__intro p {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 4px;
}

.feedback__hint {
  color: #a8a29e !important;
}

.feedback__form {
  margin-top: 16px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 20px 20px 8px;
}

.feedback__select {
  width: 220px;
}

.feedback__counter {
  font-size: 12px;
  color: #a8a29e;
  text-align: right;
  width: 100%;
  margin-top: 4px;
}

.feedback__counter.over {
  color: #ef4444;
  font-weight: 600;
}

.feedback__actions {
  display: flex;
  gap: 8px;
  padding-bottom: 12px;
}

.mb {
  margin-bottom: 14px;
}
</style>
