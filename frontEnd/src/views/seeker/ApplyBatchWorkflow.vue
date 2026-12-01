<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ResumePicker from '@/components/business/ResumePicker.vue'
import { confirmApplyBatch, getApplyBatch, searchApplyBatchPlatform, startApplyBatch } from '@/api/applyBatch'

const platforms = [
  { id: 'BOSS', label: 'BOSS 直聘' },
  { id: 'ZHILIAN', label: '智联招聘' },
  { id: 'LIEPIN', label: '猎聘' }
]
const salaries = ['3K以下', '3-5K', '5-10K', '10-20K', '20-50K', '50K以上']
const experiences = ['1-3年', '3-5年', '5-10年', '10年以上']
const educations = ['大专', '本科', '硕士', '博士']
const stages = ['设定检索', '筛选岗位', '投递清单']
const phaseLabels = { waiting: '待检索', searching: '检索中', failed: '检索失败' }
const resultLabels = { PLATFORM_REQUIRED: '需在平台提交', LINK_UNAVAILABLE: '缺少岗位链接' }
const router = useRouter()
const route = useRoute()
const form = reactive({
  resumeId: null, keyword: '', city: '', salary: '', experience: '', education: '', limit: 10,
  platforms: platforms.map(p => p.id)
})
const run = ref(null)
const tasks = ref([])
const selectedIds = ref([])
const starting = ref(false)
const loadingBatch = ref(false)
const startError = ref('')
const batchError = ref('')
const reviewError = ref('')
const review = ref(null)
const confirmed = ref(null)
const saving = ref(false)
const showReview = ref(false)
const requestedBatch = computed(() => typeof route.query.batchId === 'string' ? route.query.batchId : '')
const searching = computed(() => starting.value || tasks.value.some(task => task.phase === 'searching'))
const candidates = computed(() =>
  tasks.value.flatMap(task => task.candidates).sort((a, b) => (b.score ?? -1) - (a.score ?? -1))
)
const selected = computed(() => {
  const ids = new Set(selectedIds.value)
  return candidates.value.filter(row => ids.has(row.id))
})
const stage = computed(() => (confirmed.value ? 2 : run.value ? 1 : 0))

function label(code) {
  return platforms.find(p => p.id === code)?.label || code
}

function versionText(resume) {
  return resume.version == null ? '' : `版本 ${resume.version}`
}

function displayDate(value) {
  const date = new Date(value)
  return value && !Number.isNaN(date.getTime()) ? date.toLocaleString('zh-CN', { hour12: false }) : ''
}

function requireData(response, message) {
  if (response?.code === 200 && response.data) return response.data
  throw new Error(response?.message || message)
}

function problem(error, fallback) {
  return error?.response?.data?.message || error?.message || fallback
}

async function lookup(task) {
  const current = run.value?.id
  if (!current || task.phase === 'searching') return
  task.phase = 'searching'
  task.error = ''
  try {
    const result = requireData(await searchApplyBatchPlatform(current, task.id), '未收到该平台的检索结果')
    if (result.error) {
      task.phase = 'failed'
      task.error = result.error
      task.retryable = result.retryable
      return
    }
    task.candidates = result.candidates || []
    task.excluded = result.excluded || 0
    task.phase = 'done'
  } catch (error) {
    task.phase = 'failed'
    task.error = problem(error, '暂时无法检索该平台')
    task.retryable = true
  }
}

async function startSearch() {
  if (searching.value) return
  if (!form.resumeId || !form.keyword.trim() || !form.platforms.length) {
    startError.value = '请选择简历、填写职位关键词并勾选招聘平台。'
    return
  }
  starting.value = true
  startError.value = ''
  try {
    run.value = requireData(await startApplyBatch({
      ...form,
      keyword: form.keyword.trim(),
      city: form.city.trim(),
      platforms: [...form.platforms]
    }), '无法保存本轮检索条件')
    selectedIds.value = []
    tasks.value = run.value.criteria.platforms.map(id => ({
      id, phase: 'waiting', candidates: [], excluded: 0, error: '', retryable: false
    }))
    await Promise.all(tasks.value.map(lookup))
  } catch (error) {
    startError.value = problem(error, '本轮检索未能启动')
  } finally {
    starting.value = false
  }
}

function previewSelection() {
  if (!run.value || !selected.value.length || searching.value) return
  review.value = { id: run.value.id, resume: run.value.resume, jobs: [...selected.value] }
  reviewError.value = ''
  showReview.value = true
}

async function confirmSelection() {
  if (saving.value || !review.value) return
  const proposal = review.value
  saving.value = true
  reviewError.value = ''
  try {
    const selections = proposal.jobs.map(({ platform, id }) => ({ platform, id }))
    confirmed.value = requireData(await confirmApplyBatch(proposal.id, selections), '未收到投递清单确认结果')
    showReview.value = false
    await router.replace({ name: 'PlanAiApply', query: { batchId: confirmed.value.id } })
  } catch (error) {
    reviewError.value = problem(error, '确认投递清单失败')
  } finally {
    saving.value = false
  }
}

function startNew() {
  confirmed.value = null
  batchError.value = ''
  run.value = null
  tasks.value = []
  selectedIds.value = []
  startError.value = ''
  router.replace({ name: 'PlanAiApply' })
}

watch(requestedBatch, async (id) => {
  if (!id) {
    if (confirmed.value) {
      run.value = null
      tasks.value = []
      selectedIds.value = []
    }
    confirmed.value = null
    batchError.value = ''
    loadingBatch.value = false
    return
  }
  if (confirmed.value?.id === id) return
  confirmed.value = null
  loadingBatch.value = true
  batchError.value = ''
  try {
    const result = requireData(await getApplyBatch(id), '未能读取投递清单')
    if (requestedBatch.value === id) confirmed.value = result
  } catch (error) {
    if (requestedBatch.value === id) batchError.value = problem(error, '未能读取投递清单')
  } finally {
    if (requestedBatch.value === id) loadingBatch.value = false
  }
}, { immediate: true })
</script>

<template>
  <section class="batch-workflow">
    <ol class="batch-steps" aria-label="投递计划进度">
      <li v-for="(name, index) in stages" :key="name" :aria-current="index === stage ? 'step' : undefined">
        {{ name }}
      </li>
    </ol>

    <div v-if="loadingBatch" class="batch-panel" role="status">正在读取投递清单…</div>
    <section v-else-if="batchError" class="batch-panel">
      <p role="alert" class="batch-error">{{ batchError }}</p>
      <el-button @click="startNew">开始新一轮</el-button>
    </section>

    <section v-else-if="confirmed" class="batch-panel">
      <header class="batch-heading">
        <div>
          <h2>本批投递清单</h2>
          <div class="batch-meta">
            <strong>{{ confirmed.resume.name }}</strong>
            <span v-if="versionText(confirmed.resume)">{{ versionText(confirmed.resume) }}</span>
            <span>{{ confirmed.jobs.length }} 个岗位</span>
            <span v-if="displayDate(confirmed.confirmedAt)">{{ displayDate(confirmed.confirmedAt) }} 确认</span>
          </div>
        </div>
        <el-button @click="startNew">开始新一轮</el-button>
      </header>
      <ul class="batch-jobs">
        <li v-for="job in confirmed.jobs" :key="job.id" class="batch-job">
          <div>
            <h3>{{ job.title }}</h3>
            <div class="batch-meta"><span>{{ label(job.platform) }}</span><span>{{ job.company }}</span></div>
            <p class="job-detail">{{ job.reason }}</p>
          </div>
          <div class="batch-job__actions">
            <el-tag type="warning">{{ resultLabels[job.status] || '待核实' }}</el-tag>
            <a v-if="job.jobUrl" :href="job.jobUrl" target="_blank" rel="noopener noreferrer">打开原岗位</a>
          </div>
        </li>
      </ul>
    </section>

    <template v-else>
      <form class="batch-panel" @submit.prevent="startSearch">
        <header class="batch-heading">
          <h2>新建投递计划</h2>
          <el-button type="primary" native-type="submit" :loading="starting" :disabled="searching">
            开始多平台检索
          </el-button>
        </header>
        <fieldset class="batch-fields" :disabled="searching">
          <div class="batch-field resume-slot">
            <span>本轮使用的简历</span>
            <ResumePicker v-model="form.resumeId" placeholder="选择用于本轮的简历" :disabled="searching" />
          </div>
          <label class="batch-field">
            <span>职位关键词</span>
            <input v-model="form.keyword" maxlength="100" placeholder="例如 Java 后端" required />
          </label>
          <label class="batch-field">
            <span>城市</span>
            <input v-model="form.city" maxlength="40" placeholder="不限" />
          </label>
          <label class="batch-field">
            <span>薪资</span>
            <select v-model="form.salary" aria-label="薪资">
              <option value="">不限</option>
              <option v-for="salary in salaries" :key="salary">{{ salary }}</option>
            </select>
          </label>
          <label class="batch-field">
            <span>经验</span>
            <select v-model="form.experience" aria-label="经验">
              <option value="">不限</option>
              <option value="应届">应届生</option>
              <option v-for="experience in experiences" :key="experience">{{ experience }}</option>
            </select>
          </label>
          <label class="batch-field">
            <span>学历</span>
            <select v-model="form.education" aria-label="学历">
              <option value="">不限</option>
              <option v-for="education in educations" :key="education">{{ education }}</option>
            </select>
          </label>
          <label class="batch-field">
            <span>每个平台最多</span>
            <input v-model.number="form.limit" type="number" min="1" max="50" required />
          </label>
        </fieldset>
        <fieldset class="source-options" :disabled="searching">
          <legend>招聘平台</legend>
          <div>
            <label v-for="platform in platforms" :key="platform.id">
              <input v-model="form.platforms" type="checkbox" :value="platform.id" />
              {{ platform.label }}
            </label>
          </div>
        </fieldset>
        <p v-if="startError" class="batch-error" role="alert">{{ startError }}</p>
      </form>

      <section v-if="run" class="batch-panel">
        <header class="batch-heading">
          <div>
            <h2>本轮候选岗位</h2>
            <div class="batch-meta">
              <strong>{{ run.resume.name }}</strong>
              <span v-if="versionText(run.resume)">{{ versionText(run.resume) }}</span>
              <span>{{ run.criteria.keyword }}</span>
              <span v-for="filter in [run.criteria.city, run.criteria.salary, run.criteria.experience, run.criteria.education].filter(Boolean)" :key="filter">{{ filter }}</span>
            </div>
          </div>
          <el-button type="primary" :disabled="searching || !selected.length" @click="previewSelection">
            预览所选岗位（{{ selected.length }}）
          </el-button>
        </header>
        <ul class="platform-progress" aria-label="平台检索进度" aria-live="polite">
          <li v-for="task in tasks" :key="task.id">
            <strong>{{ label(task.id) }}</strong>
            <span v-if="task.phase === 'done'">
              {{ task.candidates.length }} 个候选<span v-if="task.excluded"> · 排除 {{ task.excluded }} 条</span>
            </span>
            <span v-else>{{ phaseLabels[task.phase] }}</span>
            <template v-if="task.phase === 'failed'">
              <p class="batch-error">{{ task.error }}</p>
              <el-button v-if="task.retryable" text size="small" @click="lookup(task)">重试</el-button>
            </template>
          </li>
        </ul>
        <p v-if="!searching && !candidates.length" class="job-detail">
          {{ tasks.some(task => task.phase === 'done') ? '已完成的平台没有符合条件的候选岗位。' : '平台未返回候选岗位，请查看上方的检索状态。' }}
        </p>
        <ul v-else class="batch-jobs">
          <li v-for="row in candidates" :key="row.id" class="batch-job batch-candidate">
            <label>
              <input v-model="selectedIds" type="checkbox" :value="row.id" :aria-label="'选择 ' + row.title" />
              <span>
                <strong>{{ row.title }}</strong>
                <span class="batch-meta">
                  <span>{{ label(row.platform) }}</span>
                  <span v-if="row.company">{{ row.company }}</span>
                  <span v-if="row.city">{{ row.city }}</span>
                  <span v-if="row.salary">{{ row.salary }}</span>
                </span>
                <span v-if="row.hitSkills?.length || row.missSkills?.length" class="job-detail">
                  <span v-if="row.hitSkills?.length">命中 {{ row.hitSkills.join('、') }}</span>
                  <span v-if="row.missSkills?.length"> · 缺项 {{ row.missSkills.join('、') }}</span>
                </span>
              </span>
            </label>
            <div class="batch-job__actions">
              <span>{{ row.scored ? `规则匹配 ${row.score} 分` : '未评分' }}</span>
              <a v-if="row.jobUrl" :href="row.jobUrl" target="_blank" rel="noopener noreferrer">查看岗位</a>
            </div>
          </li>
        </ul>
      </section>
    </template>

    <el-dialog v-model="showReview" title="核对投递清单" width="min(620px, 94vw)" :close-on-click-modal="!saving" :show-close="!saving">
      <template v-if="review">
        <div class="batch-meta">
          <strong>{{ review.resume.name }}</strong>
          <span v-if="versionText(review.resume)">{{ versionText(review.resume) }}</span>
          <span>{{ review.jobs.length }} 个岗位</span>
        </div>
        <ul class="review-jobs">
          <li v-for="job in review.jobs" :key="job.id">
            <strong>{{ job.title }}</strong>
            <span>{{ label(job.platform) }} · {{ job.jobUrl ? '需在平台提交' : '缺少岗位链接' }}</span>
          </li>
        </ul>
        <p class="job-detail">确认后保存这份简历和所选岗位。请在各平台打开原岗位提交简历。</p>
        <p v-if="reviewError" class="batch-error" role="alert">{{ reviewError }}</p>
      </template>
      <template #footer>
        <el-button :disabled="saving" @click="showReview = false">返回选岗</el-button>
        <el-button type="primary" :loading="saving" @click="confirmSelection">确认投递清单</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.batch-workflow {
  max-width: 1200px;
  margin: 0 auto;
  padding: 20px 24px 52px;
  color: #292524;
}

.batch-steps, .platform-progress, .batch-jobs, .review-jobs {
  list-style: none;
  padding: 0;
  margin: 0;
}

.batch-steps {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 20px;
  color: #57534e;
  margin-bottom: 16px;
}

.batch-steps li { padding: 5px 0; border-bottom: 2px solid transparent; }
.batch-steps [aria-current] { border-color: #ea580c; color: #9a3412; font-weight: 600; }

.batch-panel {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 20px;
  margin-bottom: 16px;
}

.batch-heading {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 16px;
}

.batch-heading h2 { margin: 0; font-size: 1.22rem; }
.batch-heading > div { min-width: 0; }
.batch-heading > div .batch-meta { margin-top: 6px; }

.batch-fields, .source-options { border: 0; margin: 0; padding: 0; min-width: 0; }
.batch-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr));
  gap: 14px;
}

.batch-field { display: flex; flex-direction: column; gap: 5px; min-width: 0; }
.batch-field > span, .source-options legend { font-size: .9rem; font-weight: 600; }
.batch-field > input, .batch-field > select {
  width: 100%;
  border: 1px solid #d6d3d1;
  border-radius: 5px;
  background: #fff;
  color: inherit;
  min-height: 34px;
  padding: 5px 8px;
}
.batch-field > :disabled { color: #78716c; background: #fafaf9; }
.resume-slot { grid-column: span 2; }
.resume-slot :deep(.resume-picker), .resume-slot :deep(.resume-picker__select) { width: 100%; min-width: 0; }
.source-options { margin-top: 14px; }
.source-options > div { display: flex; flex-wrap: wrap; gap: 4px 16px; }
.source-options label { display: flex; align-items: center; gap: 6px; padding: 6px 0; }
input[type='checkbox'] { accent-color: #c2410c; flex: none; }

.batch-meta {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 4px 12px;
  color: #57534e;
  overflow-wrap: anywhere;
  font-size: .9rem;
}
.batch-meta strong { color: #292524; }
.batch-error { color: #b91c1c; margin: 8px 0; overflow-wrap: anywhere; }
.platform-progress {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 165px), 1fr));
  gap: 8px 16px;
  border-block: 1px solid #e7e5e4;
  padding: 10px 0;
}
.platform-progress li { padding: 2px 0; color: #57534e; overflow-wrap: anywhere; }
.platform-progress li > strong { display: block; color: #292524; }

.batch-job {
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
  padding: 12px 0;
  border-bottom: 1px solid #e7e5e4;
}
.batch-job:last-child { border-bottom: 0; }
.batch-job > div:first-of-type, .batch-candidate label { min-width: 0; }
.batch-job h3 { margin: 0; font-size: 1rem; overflow-wrap: anywhere; }
.batch-candidate label { display: flex; align-items: flex-start; gap: 10px; }
.batch-candidate label input { margin-top: 5px; }
.batch-candidate label > span { min-width: 0; overflow-wrap: anywhere; }
.batch-job__actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: .88rem; }
.batch-job__actions a { color: #9a3412; text-underline-offset: 3px; }
.job-detail { display: block; color: #57534e; margin: 5px 0; font-size: .88rem; overflow-wrap: anywhere; }
.review-jobs { margin: 12px 0; max-height: min(48vh, 420px); overflow: auto; }
.review-jobs li { display: flex; flex-wrap: wrap; gap: 4px 12px; padding: 8px 0; border-bottom: 1px solid #e7e5e4; }
.review-jobs li strong { overflow-wrap: anywhere; }

@media (max-width: 600px) {
  .batch-workflow { padding-inline: 16px; }
  .batch-panel { padding: 14px; }
  .resume-slot { grid-column: 1 / -1; }
}
</style>
