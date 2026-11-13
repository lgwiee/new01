<script setup>
/**
 * 经历素材库（T16/P3，面向在校生）
 *
 * 定位说清楚一点：这不是「面试故事库」，是**个人经历素材库**。
 * 课程项目、实训、竞赛、实习、毕设本身，都值得按 STAR 拆一遍存下来，
 * 简历上那句话背后到底做了什么、结果是多少，写在这里，被追问时才答得上来。
 *
 * 关于 AI 草稿，界面上刻意做了两道坎：
 *  1. 草稿只出现在下方草稿区，**标题写明"尚未入库"**；
 *  2. 每条草稿必须点「确认入库」才写库（后端还会再校验 confirmed=true）。
 * 夹带进来的经历第一次被追问就会露馅，所以这一步不能省。
 */
import { ref, reactive, computed, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import {
  getStories,
  createStory,
  updateStory,
  deleteStory,
  draftStories,
  getStoryOptions
} from '@/api/application'
// T105：和智能匹配页共用同一个简历选择器
import ResumePicker from '@/components/business/ResumePicker.vue'

const loading = ref(false)
const errorMsg = ref('')
const successMsg = ref('')

// ── T105：先选简历，再生成草稿 ────────────────────────────────────────
/**
 * 选中的简历 id。
 *
 * <p><b>改前是什么样</b>：点「从简历生成草稿」直接 {@code draftStories({})} ——
 * 后端 {@code StoryDraftRequest.resumeId} 为空时默认取"最新一份简历"。
 * 用户有多份简历时完全不知道 AI 拆的是哪一份，也没得选。
 * 后端本来就支持按 resumeId 生成（草稿里还带 {@code sourceResumeId}），
 * 只是前端从来没传过。
 */
const selectedResumeId = ref(null)

/** 后端返回的可选简历（只用来给"没有可用简历"时一句解释） */
const resumeList = ref([])

const noUsableResume = computed(
  () => resumeList.value.length > 0 && !resumeList.value.some((r) => r.parseStatus === 1)
)

function onResumesLoaded (list) {
  resumeList.value = list || []
}

function onResumeChange (id) {
  selectedResumeId.value = id
}

const stories = ref([])
const questionTypes = ref([])
const activeType = ref('')

const drafts = ref([])
const draftLoading = ref(false)
const draftReason = ref('')

const showEdit = ref(false)
const editSubmitting = ref(false)
const editingId = ref(null)
const form = reactive({
  title: '',
  questionType: 'PROJECT',
  situation: '',
  task: '',
  action: '',
  result: '',
  reflection: '',
  tags: '',
  origin: 'MANUAL',
  sourceResumeId: null
})

/** 按问题类型分组统计，给顶部标签用 */
const typeCount = computed(() => {
  const map = {}
  stories.value.forEach((s) => {
    map[s.questionType] = (map[s.questionType] || 0) + 1
  })
  return map
})

const filledCount = (story) => {
  const fields = [story.situation, story.task, story.action, story.result, story.reflection]
  return fields.filter((f) => f && f.trim() && !f.includes('<待补充>')).length
}

function flash (msg) {
  successMsg.value = msg
  setTimeout(() => { successMsg.value = '' }, 2500)
}

async function loadOptions () {
  try {
    const res = await getStoryOptions()
    if (res?.code === 200 && res.data) questionTypes.value = res.data.questionTypes || []
  } catch (e) {
    console.warn('读取素材字典失败（已降级）:', e)
  }
}

async function loadStories () {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await getStories(activeType.value || undefined)
    if (res?.code === 200) {
      stories.value = res.data || []
    } else {
      errorMsg.value = res?.message || '加载素材失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '加载素材失败，请确认已登录且 match-service 在运行'
  } finally {
    loading.value = false
  }
}

/** 取草稿：只读，不入库 */
async function loadDrafts () {
  // T105：没选简历就不发请求。按钮本身是禁用的，这里再拦一次 ——
  // 免得将来有人从别处调到这个函数，又把"随便拿一份简历生成"放出来。
  if (!selectedResumeId.value) {
    ElMessage.warning('请先选择一份简历')
    return
  }
  draftLoading.value = true
  errorMsg.value = ''
  draftReason.value = ''
  try {
    // T105：把选中的简历带下去（后端 StoryDraftRequest.resumeId 一直支持，
    // 只是改前前端永远传空 → 服务端取"最新一份"）
    const res = await draftStories({ resumeId: selectedResumeId.value })
    if (res?.code === 200 && res.data) {
      drafts.value = (res.data.drafts || []).map((d) => ({ ...d }))
      draftReason.value = res.data.aiAvailable ? '' : (res.data.reason || 'AI 不可用')
      if (!drafts.value.length && draftReason.value) {
        errorMsg.value = draftReason.value
      }
    } else {
      errorMsg.value = res?.message || '生成草稿失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '生成草稿失败'
  } finally {
    draftLoading.value = false
  }
}

/** 确认入库（草稿 → 素材） */
async function confirmDraft (draft, index) {
  errorMsg.value = ''
  try {
    const res = await createStory({
      title: draft.title,
      questionType: draft.questionType,
      situation: draft.situation,
      task: draft.task,
      action: draft.action,
      result: draft.result,
      reflection: draft.reflection,
      tags: draft.tags,
      origin: 'AI_DRAFT',
      sourceResumeId: draft.sourceResumeId || null,
      // 后端 POST /api/story 的确认闸门要求 confirmed 必须显式为 true，
      // 缺了会 400（"必须经用户确认后才能入库"）。这个字段不给默认值是有意的：
      // 默认成 true 就等于"谁都能把 AI 编的经历静默写进库"。
      confirmed: true
    })
    if (res?.code === 200) {
      drafts.value.splice(index, 1)
      flash('草稿已确认并入库')
      await loadStories()
    } else {
      errorMsg.value = res?.message || '入库失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '入库失败'
  }
}

function discardDraft (index) {
  drafts.value.splice(index, 1)
}

function openCreate () {
  editingId.value = null
  Object.assign(form, {
    title: '',
    questionType: questionTypes.value[0]?.code || 'PROJECT',
    situation: '',
    task: '',
    action: '',
    result: '',
    reflection: '',
    tags: '',
    origin: 'MANUAL',
    sourceResumeId: null
  })
  showEdit.value = true
}

function openEdit (story) {
  editingId.value = story.id
  Object.assign(form, {
    title: story.title,
    questionType: story.questionType,
    situation: story.situation || '',
    task: story.task || '',
    action: story.action || '',
    result: story.result || '',
    reflection: story.reflection || '',
    tags: story.tags || '',
    origin: story.origin || 'MANUAL',
    sourceResumeId: story.sourceResumeId || null
  })
  showEdit.value = true
}

async function submitForm () {
  errorMsg.value = ''
  // T70 §A-2：这三个分支原来把提示写进页面顶部的 errorMsg，而「确认入库」按钮在 el-dialog 里，
  // 弹窗遮罩会把顶部提示整个盖住 —— 点了确认却"什么都没发生"。
  // 弹窗内的校验与保存结果一律改走 ElMessage（浮层在最上层，不会被遮罩挡）。
  if (!form.title.trim()) {
    ElMessage.warning('请填写标题')
    return
  }
  if (!form.action.trim()) {
    ElMessage.warning('「具体做了什么」不能为空 —— 只写"参与了某项目"对回答没有价值')
    return
  }
  editSubmitting.value = true
  try {
    // confirmed: true —— 「确认入库」这个按钮本身就是用户的确认动作，
    // 所以手写路径也要显式带上；后端对 MANUAL / AI_DRAFT 一视同仁地校验。
    const payload = { ...form, confirmed: true }
    const res = editingId.value
      ? await updateStory(editingId.value, payload)
      : await createStory(payload)
    if (res?.code === 200) {
      showEdit.value = false
      flash(editingId.value ? '已保存' : '已入库')
      await loadStories()
    } else {
      ElMessage.error(res?.message || '保存失败')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '保存失败')
  } finally {
    editSubmitting.value = false
  }
}

async function removeStory (story) {
  if (!window.confirm(`确定删除素材「${story.title}」吗？`)) return
  try {
    const res = await deleteStory(story.id)
    if (res?.code === 200) {
      flash('已删除')
      await loadStories()
    } else {
      errorMsg.value = res?.message || '删除失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '删除失败'
  }
}

onMounted(async () => {
  await loadOptions()
  await loadStories()
})
</script>

<template>
  <div class="story-library">
    <header class="page-head">
      <div>
        <h1>经历素材库</h1>
        <p class="sub">
          把课程项目、竞赛、实习、毕设按 STAR 拆开存好 —— 被追问时，答的是你真的做过的事。
          共 <b>{{ stories.length }}</b> 条。
        </p>
      </div>
      <div class="head-actions">
        <!-- T105：选简历 → 才能生成草稿。工具提示包一层 span：
             el-button 被 disabled 时自身不派发鼠标事件，提示会永远不出现。 -->
        <ResumePicker
          v-model="selectedResumeId"
          size="default"
          placeholder="选择一份简历"
          class="head-actions__picker"
          @loaded="onResumesLoaded"
          @change="onResumeChange"
        />
        <el-tooltip
          :disabled="!!selectedResumeId"
          content="请先选择一份简历"
          placement="bottom"
        >
          <span class="head-actions__tip">
            <el-button
              :loading="draftLoading"
              :disabled="!selectedResumeId"
              @click="loadDrafts"
            >从简历生成草稿</el-button>
          </span>
        </el-tooltip>
        <el-button type="primary" @click="openCreate">+ 手写一条</el-button>
      </div>
    </header>

    <el-alert v-if="errorMsg" type="error" class="mb" @close="errorMsg = ''">
      <template #title>{{ errorMsg }}</template>
    </el-alert>
    <!-- T105：有简历但一份都没解析成功 —— 说明为什么「从简历生成草稿」是按不动的 -->
    <p v-if="noUsableResume" class="picker-hint">
      你上传的简历还没有一份解析成功，暂时不能从简历生成草稿。去
      <router-link to="/seeker/resume">简历管理</router-link>
      看看那份"待解析 / 未识别 / 解析失败"的简历。
    </p>
    <el-alert v-if="successMsg" type="success" :closable="false" class="mb">
      <template #title>{{ successMsg }}</template>
    </el-alert>

    <!-- ---------- 草稿区（唯一的入口是"确认入库"） ---------- -->
    <section v-if="drafts.length" class="panel draft-panel">
      <div class="panel-head">
        <div>
          <h2>AI 草稿 · <span class="warn-text">尚未入库</span></h2>
          <p class="hint">
            以下内容由 AI 从你的简历整理，<b>还没有成为你的经历</b>。
            留了「&lt;待补充&gt;」的地方必须你自己补完；确认无误后点「确认入库」。
          </p>
        </div>
        <el-button text @click="drafts = []">全部丢弃</el-button>
      </div>

      <div class="draft-list">
        <div v-for="(d, i) in drafts" :key="i" class="draft-card">
          <div class="draft-head">
            <input v-model="d.title" class="title-input" />
            <el-tag size="small" effect="plain">{{ d.questionTypeLabel }}</el-tag>
          </div>
          <div class="star-grid">
            <label>S 情境<textarea v-model="d.situation" rows="2"></textarea></label>
            <label>T 任务<textarea v-model="d.task" rows="2"></textarea></label>
            <label>A 行动<textarea v-model="d.action" rows="3"></textarea></label>
            <label>R 结果<textarea v-model="d.result" rows="2"></textarea></label>
            <label>复盘<textarea v-model="d.reflection" rows="2"></textarea></label>
            <label>标签<input v-model="d.tags" /></label>
          </div>
          <p v-if="d.placeholders?.length" class="placeholder-tip">
            这些字段是 AI 留空/待补充的，请你自己填：{{ d.placeholders.join('、') }}
          </p>
          <div class="draft-actions">
            <el-button type="primary" size="small" @click="confirmDraft(d, i)">确认入库</el-button>
            <el-button size="small" @click="discardDraft(i)">丢弃这条</el-button>
          </div>
        </div>
      </div>
    </section>

    <!-- ---------- 筛选 ---------- -->
    <div class="filters">
      <button class="chip" :class="{ active: activeType === '' }" @click="activeType = ''; loadStories()">
        全部 {{ stories.length }}
      </button>
      <button
        v-for="t in questionTypes"
        :key="t.code"
        class="chip"
        :class="{ active: activeType === t.code }"
        :title="t.description"
        @click="activeType = t.code; loadStories()"
      >{{ t.label }} {{ typeCount[t.code] || 0 }}</button>
    </div>

    <!-- ---------- 素材列表 ---------- -->
    <section v-loading="loading" class="story-list">
      <p v-if="!stories.length" class="empty">
        还没有素材。可以「+ 手写一条」，或者先点「从简历生成草稿」让 AI 帮你起草 —— 草稿确认后才入库。
      </p>

      <article v-for="s in stories" :key="s.id" class="story-card">
        <div class="story-head">
          <h3>{{ s.title }}</h3>
          <div class="badges">
            <el-tag size="small" effect="plain">{{ s.questionTypeLabel }}</el-tag>
            <el-tag size="small" :type="s.origin === 'AI_DRAFT' ? 'warning' : 'info'" effect="plain">
              {{ s.origin === 'AI_DRAFT' ? 'AI 草稿（已确认）' : '手写' }}
            </el-tag>
            <span class="filled">完整度 {{ filledCount(s) }}/5</span>
          </div>
        </div>

        <dl class="star">
          <div><dt>S 情境</dt><dd>{{ s.situation || '—' }}</dd></div>
          <div><dt>T 任务</dt><dd>{{ s.task || '—' }}</dd></div>
          <div><dt>A 行动</dt><dd>{{ s.action || '—' }}</dd></div>
          <div><dt>R 结果</dt><dd>{{ s.result || '—' }}</dd></div>
          <div><dt>复盘</dt><dd>{{ s.reflection || '—' }}</dd></div>
        </dl>

        <div class="story-foot">
          <span v-if="s.tags" class="tags">{{ s.tags }}</span>
          <div class="story-actions">
            <el-button size="small" @click="openEdit(s)">编辑</el-button>
            <el-button size="small" type="danger" text @click="removeStory(s)">删除</el-button>
          </div>
        </div>
      </article>
    </section>

    <!-- ---------- 手写 / 编辑 ---------- -->
    <el-dialog v-model="showEdit" :title="editingId ? '编辑素材' : '手写一条素材'" width="640px">
      <el-form label-width="90px">
        <el-form-item label="标题">
          <el-input v-model="form.title" placeholder="例如：毕设 —— 基于数据采集的岗位筛选与推荐系统" />
        </el-form-item>
        <el-form-item label="能回答">
          <el-select v-model="form.questionType" style="width: 100%">
            <el-option v-for="t in questionTypes" :key="t.code" :label="t.label" :value="t.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="S 情境">
          <el-input v-model="form.situation" type="textarea" :rows="2" placeholder="当时是什么背景" />
        </el-form-item>
        <el-form-item label="T 任务">
          <el-input v-model="form.task" type="textarea" :rows="2" placeholder="你要解决什么问题" />
        </el-form-item>
        <el-form-item label="A 行动">
          <el-input v-model="form.action" type="textarea" :rows="4" placeholder="你具体做了什么（必填，写到能被追问的颗粒度）" />
        </el-form-item>
        <el-form-item label="R 结果">
          <el-input v-model="form.result" type="textarea" :rows="2" placeholder="可量化的产出，没有可以留空" />
        </el-form-item>
        <el-form-item label="复盘">
          <el-input v-model="form.reflection" type="textarea" :rows="2" placeholder="重来一次会怎么改" />
        </el-form-item>
        <el-form-item label="标签">
          <el-input v-model="form.tags" placeholder="逗号分隔，例如 Java,微服务,团队协作" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showEdit = false">取消</el-button>
        <el-button type="primary" :loading="editSubmitting" @click="submitForm">
          {{ editingId ? '保存' : '确认入库' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.story-library {
  max-width: 1080px;
  margin: 0 auto;
  /* T71 §B：同 MyApplications / Notifications —— 32px 上内边距不够，
     首个标题会被固定导航栏（底边 64/65px）压住。统一提到 96px。 */
  padding: 96px 24px 64px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}

.page-head h1 {
  font-size: 26px;
  color: #18181b;
  margin: 0 0 6px;
}

.sub {
  color: #57534e;
  font-size: 14px;
  margin: 0;
  max-width: 640px;
  line-height: 1.6;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  flex-wrap: wrap;
}

/* T105：包一层 span 才能给 disabled 按钮挂 tooltip */
.head-actions__tip {
  display: inline-flex;
}

.head-actions__picker :deep(.resume-picker__select) {
  min-width: 220px;
  max-width: 300px;
}

/* 有简历但没有一份解析成功时的说明 */
.picker-hint {
  margin: 0 0 12px;
  padding: 8px 12px;
  border-radius: 8px;
  background: #fffbeb;
  border: 1px solid #fde68a;
  color: #92400e;
  font-size: 13px;
}

.mb {
  margin-bottom: 16px;
}

.panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px;
  margin-bottom: 20px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.04);
}

.draft-panel {
  border-color: #fdba74;
  background: #fffbf5;
}

.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
}

.panel-head h2 {
  font-size: 16px;
  margin: 0 0 4px;
  color: #18181b;
}

.warn-text {
  color: #ea580c;
}

.hint {
  color: #a8a29e;
  font-size: 13px;
  margin: 0;
  line-height: 1.6;
}

.draft-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
  margin-top: 16px;
}

.draft-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 14px;
}

.draft-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.title-input {
  flex: 1;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  padding: 7px 10px;
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.star-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.star-grid label,
.story-list label {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: #a8a29e;
}

.star-grid textarea,
.star-grid input {
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  padding: 7px 9px;
  font-size: 13px;
  color: #18181b;
  font-family: inherit;
  resize: vertical;
}

.placeholder-tip {
  margin: 10px 0 0;
  font-size: 12px;
  color: #ea580c;
}

.draft-actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.filters {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.chip {
  border: 1px solid #e7e5e4;
  background: #ffffff;
  color: #57534e;
  border-radius: 9999px;
  padding: 6px 14px;
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s;
}

.chip.active {
  background: #f97316;
  border-color: #f97316;
  color: #fff;
}

.story-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-height: 80px;
}

.empty {
  color: #a8a29e;
  font-size: 14px;
  background: #ffffff;
  border: 1px dashed #e7e5e4;
  border-radius: 12px;
  padding: 28px;
  text-align: center;
}

.story-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 18px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.story-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.story-head h3 {
  font-size: 16px;
  margin: 0;
  color: #18181b;
}

.badges {
  display: flex;
  align-items: center;
  gap: 8px;
}

.filled {
  font-size: 12px;
  color: #a8a29e;
}

.star {
  margin: 12px 0 0;
  display: grid;
  gap: 6px;
}

.star div {
  display: grid;
  grid-template-columns: 64px 1fr;
  gap: 10px;
}

.star dt {
  font-size: 12px;
  color: #a8a29e;
}

.star dd {
  margin: 0;
  font-size: 13px;
  color: #57534e;
  line-height: 1.6;
  white-space: pre-wrap;
}

.story-foot {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid #f5f5f4;
}

.tags {
  font-size: 12px;
  color: #a8a29e;
}

.story-actions {
  display: flex;
  gap: 6px;
}
</style>
