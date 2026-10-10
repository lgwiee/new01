<script setup>
/**
 * 面试题库（T67 §B）
 *
 * 定位：这是一个**练习闭环**，不是一个"资料展示页"。
 * 所以交互刻意做成"先自己答一遍，再看参考答案"：
 *   列表里只给题干（后端也确实不下发答案），点开才调详情接口取答案与解析。
 * 这样做不只是为了界面好看 —— 列表接口不返回答案，是后端层面的设计，
 * 前端想"偷偷把答案一起显示出来"也做不到。
 *
 * 题库内容来自仓库里的静态种子（afterEnd/e2_interview_question.sql，47 题，手写），
 * 全程不调用任何 AI 接口，不消耗任何额度。
 */
import { ref, reactive, computed, onMounted } from 'vue'
import { getQuestions, getQuestion, getQuestionOptions } from '@/api/question'

const loading = ref(false)
const errorMsg = ref('')

const directions = ref([])
const difficulties = ref([])

const questions = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(10)
const pages = ref(1)

const filters = reactive({ direction: '', difficulty: '' })

// 详情：drawer 打开时才有值
const showDetail = ref(false)
const detailLoading = ref(false)
const detail = ref(null)
// 每道题单独记"是否已展开答案"，关掉再开另一道时自动重置
const revealAnswer = ref(false)

const difficultyTagType = (code) => {
  if (code === 'EASY') return 'success'
  if (code === 'HARD') return 'danger'
  return 'warning'
}

async function loadOptions () {
  try {
    const res = await getQuestionOptions()
    if (res?.code === 200 && res.data) {
      directions.value = res.data.directions || []
      difficulties.value = res.data.difficulties || []
    }
  } catch (e) {
    console.warn('读取题库字典失败（已降级，仍可做题）:', e)
  }
}

async function loadQuestions () {
  loading.value = true
  errorMsg.value = ''
  try {
    const params = { page: page.value, size: size.value }
    if (filters.direction) params.direction = filters.direction
    if (filters.difficulty) params.difficulty = filters.difficulty

    const res = await getQuestions(params)
    if (res?.code === 200 && res.data) {
      questions.value = res.data.records || []
      total.value = res.data.total || 0
      pages.value = res.data.pages || 1
      page.value = res.data.page || 1
    } else {
      errorMsg.value = res?.message || '加载题库失败'
    }
  } catch (e) {
    errorMsg.value = e?.response?.data?.message || '加载题库失败，请确认已登录且 match-service 在运行'
  } finally {
    loading.value = false
  }
}

/** 切筛选：回到第 1 页再查（否则会停在一个不存在的页码上，看起来像"没有数据"） */
function applyFilter () {
  page.value = 1
  loadQuestions()
}

function resetFilter () {
  filters.direction = ''
  filters.difficulty = ''
  page.value = 1
  loadQuestions()
}

function changePage (p) {
  page.value = p
  loadQuestions()
}

async function openDetail (row) {
  showDetail.value = true
  detailLoading.value = true
  detail.value = null
  revealAnswer.value = false
  try {
    const res = await getQuestion(row.id)
    if (res?.code === 200) {
      detail.value = res.data
    } else {
      detail.value = { ...row, answer: '', analysis: '', _error: res?.message || '读取答案失败' }
    }
  } catch (e) {
    detail.value = { ...row, _error: e?.response?.data?.message || '读取答案失败' }
  } finally {
    detailLoading.value = false
  }
}

const activeFilterLabel = computed(() => {
  const d = directions.value.find((x) => x.code === filters.direction)
  const f = difficulties.value.find((x) => x.code === filters.difficulty)
  return [d?.label, f?.label].filter(Boolean).join(' · ') || '全部方向 · 全部难度'
})

onMounted(async () => {
  await loadOptions()
  await loadQuestions()
})
</script>

<template>
  <div class="question-bank">
    <header class="page-head">
      <div>
        <h1>面试题库</h1>
        <p class="sub">
          按 <b>Java 基础 / Spring / 数据库 / 项目深挖</b> 四个方向整理的练习题，
          共 <b>{{ total }}</b> 道。建议先自己答一遍，再展开参考答案 —— 直接看答案记不住。
        </p>
        <p class="sub hint-line">
          题目来自仓库内的静态种子，<b>不调用任何 AI 接口</b>，不消耗额度。
        </p>
      </div>
    </header>

    <el-alert v-if="errorMsg" type="error" class="mb" @close="errorMsg = ''">
      <template #title>{{ errorMsg }}</template>
    </el-alert>

    <!-- ---------- 筛选 ---------- -->
    <div class="filters">
      <div class="chips">
        <button class="chip" :class="{ active: filters.direction === '' }" @click="filters.direction = ''; applyFilter()">
          全部方向
        </button>
        <button
          v-for="d in directions"
          :key="d.code"
          class="chip"
          :class="{ active: filters.direction === d.code }"
          :title="d.description"
          @click="filters.direction = d.code; applyFilter()"
        >{{ d.label }}</button>
      </div>

      <div class="right">
        <el-select v-model="filters.difficulty" placeholder="全部难度" clearable size="small" style="width: 130px" @change="applyFilter">
          <el-option v-for="f in difficulties" :key="f.code" :label="f.label" :value="f.code" />
        </el-select>
        <el-button size="small" text @click="resetFilter">重置</el-button>
      </div>
    </div>

    <p class="filter-summary">当前筛选：{{ activeFilterLabel }} · 第 {{ page }}/{{ pages }} 页</p>

    <!-- ---------- 列表 ---------- -->
    <section v-loading="loading" class="list">
      <p v-if="!loading && !questions.length" class="empty">
        这个筛选条件下没有题目。换个方向或难度试试。
      </p>

      <article
        v-for="(q, i) in questions"
        :key="q.id"
        class="q-card"
        @click="openDetail(q)"
      >
        <div class="q-index">{{ (page - 1) * size + i + 1 }}</div>
        <div class="q-body">
          <h3>{{ q.question }}</h3>
          <div class="q-meta">
            <el-tag size="small" effect="plain">{{ q.directionLabel }}</el-tag>
            <el-tag size="small" :type="difficultyTagType(q.difficulty)" effect="plain">
              {{ q.difficultyLabel }}
            </el-tag>
            <span v-if="q.tags" class="tags">{{ q.tags }}</span>
          </div>
        </div>
        <div class="q-open">查看答案 →</div>
      </article>
    </section>

    <div v-if="pages > 1" class="pager">
      <el-button size="small" :disabled="page <= 1" @click="changePage(page - 1)">上一页</el-button>
      <span class="pager-text">{{ page }} / {{ pages }}</span>
      <el-button size="small" :disabled="page >= pages" @click="changePage(page + 1)">下一页</el-button>
    </div>

    <!-- ---------- 详情（先自己想，再展开答案） ---------- -->
    <el-drawer v-model="showDetail" :title="detail?.question || '题目详情'" size="620px">
      <div v-loading="detailLoading" class="detail">
        <template v-if="detail">
          <div class="q-meta">
            <el-tag size="small" effect="plain">{{ detail.directionLabel || detail.direction }}</el-tag>
            <el-tag size="small" :type="difficultyTagType(detail.difficulty)" effect="plain">
              {{ detail.difficultyLabel || detail.difficulty }}
            </el-tag>
            <span v-if="detail.tags" class="tags">{{ detail.tags }}</span>
          </div>

          <el-alert v-if="detail._error" type="error" :closable="false" class="mb">
            <template #title>{{ detail._error }}</template>
          </el-alert>

          <template v-else>
            <div v-if="!revealAnswer" class="think-first">
              <p>先别急着看答案 —— 试着在心里（或纸上）答一遍，再点下面按钮对照。</p>
              <el-button type="primary" @click="revealAnswer = true">我答完了，看参考答案</el-button>
            </div>

            <template v-else>
              <section class="block">
                <h2>参考答案</h2>
                <p class="pre">{{ detail.answer || '（题库里这道题暂时没有答案）' }}</p>
              </section>
              <section v-if="detail.analysis" class="block analysis">
                <h2>解析 · 面试官想听什么</h2>
                <p class="pre">{{ detail.analysis }}</p>
              </section>
            </template>
          </template>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.question-bank {
  max-width: 1000px;
  margin: 0 auto;
  /* T71 §B：同 MyApplications / StoryLibrary / Notifications。
     32px 上内边距 → 首个标题 top=32，被固定导航栏盖住；统一提到 96px。 */
  padding: 96px 24px 64px;
}

.page-head {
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
  max-width: 720px;
  line-height: 1.6;
}

.hint-line {
  color: #a8a29e;
  font-size: 13px;
  margin-top: 6px;
}

.mb {
  margin-bottom: 16px;
}

.filters {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.chips {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.right {
  display: flex;
  align-items: center;
  gap: 6px;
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

.chip:hover {
  border-color: #d6d3d1;
}

.chip.active {
  background: #f97316;
  border-color: #f97316;
  color: #fff;
}

.filter-summary {
  font-size: 12px;
  color: #a8a29e;
  margin: 0 0 14px;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 10px;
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

.q-card {
  display: flex;
  align-items: center;
  gap: 14px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 16px 18px;
  cursor: pointer;
  transition: all 0.15s;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.q-card:hover {
  border-color: #fdba74;
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.12);
}

.q-index {
  flex-shrink: 0;
  width: 30px;
  height: 30px;
  border-radius: 8px;
  background: #fff7ed;
  color: #ea580c;
  font-size: 13px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
}

.q-body {
  flex: 1;
  min-width: 0;
}

.q-body h3 {
  font-size: 15px;
  color: #18181b;
  margin: 0 0 8px;
  line-height: 1.5;
  font-weight: 600;
}

.q-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tags {
  font-size: 12px;
  color: #a8a29e;
}

.q-open {
  flex-shrink: 0;
  font-size: 13px;
  color: #f97316;
  font-weight: 500;
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  margin-top: 20px;
}

.pager-text {
  font-size: 13px;
  color: #57534e;
}

.detail {
  min-height: 120px;
}

.think-first {
  margin-top: 24px;
  padding: 20px;
  background: #fffbf5;
  border: 1px dashed #fdba74;
  border-radius: 12px;
  text-align: center;
}

.think-first p {
  font-size: 13px;
  color: #57534e;
  margin: 0 0 14px;
  line-height: 1.6;
}

.block {
  margin-top: 22px;
}

.block h2 {
  font-size: 14px;
  color: #18181b;
  margin: 0 0 8px;
  padding-left: 8px;
  border-left: 3px solid #f97316;
}

.block.analysis h2 {
  border-left-color: #0ea5e9;
}

.pre {
  font-size: 13px;
  color: #44403c;
  line-height: 1.8;
  margin: 0;
  white-space: pre-wrap;
  background: #fafaf9;
  border-radius: 10px;
  padding: 14px;
}
</style>
