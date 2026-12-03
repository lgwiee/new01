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
 * 题库内容来自仓库里的静态种子（afterEnd/sql/e2_interview_question.sql，47 题，手写），
 * 全程不调用任何 AI 接口，不消耗任何额度。
 */
import { ref, reactive, computed, watch, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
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

/**
 * T97：抽屉宽度必须跟着屏幕走。
 *
 * Element Plus 的 `size` 一旦写成 `"620px"` 就是死值 —— 在 375 宽的手机上，
 * 抽屉比屏幕还宽，而它是**右对齐**的，于是左边那一截被顶到屏幕外
 * （实测 x = -242）。这排按钮（上一题 / 下一题）恰恰在左边，结果是看得见、点不到。
 * 所以窄屏直接给 100%，让它铺满屏幕 —— 抽屉内容本来就是竖排，撑满不吃亏。
 */
const drawerSize = ref('620px')
function syncDrawerSize () {
  drawerSize.value = window.innerWidth <= 640 ? '100%' : '620px'
}

/**
 * T97 A：站外题库入口。
 *
 * 本站这 47 题是**手写种子**，覆盖"岗位相关的基础与项目深挖"，量级就是入门；
 * 真正要刷算法/面经得去专业站。与其自己再造一套题库（维护成本无限大），
 * 不如把门指出去 —— 这几个站都是各自领域的既定事实标准。
 *
 * `target="_blank"` 必须配 `rel="noopener noreferrer"`：不加 noopener 时新页面能拿到
 * window.opener 反向操作本站窗口（tabnabbing 钓鱼）。写在外层 <a> 上，模板里不再赘述。
 */
const ONLINE_SITES = [
  {
    key: 'leetcode',
    name: '力扣（LeetCode 中国）',
    url: 'https://leetcode.cn/problemset/',
    badge: 'LC',
    desc: '算法题最全，按标签/难度筛；热题 100 是性价比最高的一份清单'
  },
  {
    key: 'nowcoder',
    name: '牛客面试题',
    url: 'https://www.nowcoder.com/exam/interview',
    badge: '牛客',
    desc: '国内面试节奏：专项练习 + 大厂真题 + 面经，校招岗尤其对口'
  },
  {
    key: 'codetop',
    name: 'CodeTop',
    url: 'https://codetop.cc/',
    badge: 'Top',
    desc: '按「被哪家公司、多高频考过」给题排序，临阵磨枪时比按难度刷更省时间'
  }
]

const difficultyTagType = (code) => {
  if (code === 'EASY') return 'success'
  if (code === 'HARD') return 'danger'
  return 'warning'
}

// ── T97 B：本地练习状态（收藏 / 已掌握）──────────────────────────────────
// 存在 localStorage，不动后端表。理由：后端题库是随仓库走的静态种子 + 只读接口
// （见 api/question.js 注释），为"收藏/已掌握"加一张用户状态表要连带考虑
// 归属用户、清理策略、多端同步 —— 收益远小于代价，这不是毕设要证明的重点。
//
// key 里带项目前缀和版本号：将来口径变了可以按版本整批废弃，
// 也不会跟其它功能的 localStorage 撞车。用户无关（不分用户），本机共享一份。
const LS_PREFIX = 'smart-recruit:qbank:v1:'
const LS_FAV = LS_PREFIX + 'favorite'
const LS_MASTERED = LS_PREFIX + 'mastered'

/**
 * 读 ID 集合。存的形态是 `string[]`（好排查），用的形态是 `{ id: true }`（O(1) 判存在）。
 * localStorage 里的数据是"别人写过的旧数据"，一律按不可信处理：解析失败、历史版本格式不对、
 * 用户手改坏了 —— 都只降级成空集合，绝不让页面白屏。
 */
function readIdMap (key) {
  try {
    const raw = localStorage.getItem(key)
    if (!raw) return {}
    const arr = JSON.parse(raw)
    if (!Array.isArray(arr)) return {}
    const map = {}
    arr.forEach((id) => { map[String(id)] = true })
    return map
  } catch (e) {
    console.warn(`[QuestionBank] localStorage(${key}) 解析失败，按空集合继续（只丢标记，不影响做题）`, e)
    return {}
  }
}

function writeIdMap (key, map) {
  try {
    const ids = Object.keys(map).filter((id) => map[id])
    localStorage.setItem(key, JSON.stringify(ids))
  } catch (e) {
    // 隐私模式 / 存储写满会走到这里。标记丢一次可以接受，炸掉整个页面不行。
    console.warn(`[QuestionBank] localStorage(${key}) 写入失败，本次标记只在当前会话有效`, e)
  }
}

const favorites = ref(readIdMap(LS_FAV))
const mastered = ref(readIdMap(LS_MASTERED))

watch([favorites, mastered], () => {
  writeIdMap(LS_FAV, favorites.value)
  writeIdMap(LS_MASTERED, mastered.value)
}, { deep: true })

const isFav = (id) => !!favorites.value[String(id)]
const isMastered = (id) => !!mastered.value[String(id)]

function toggleFlag (bucket, row) {
  if (!row || row.id == null) return
  const key = String(row.id)
  if (bucket.value[key]) delete bucket.value[key]
  else bucket.value[key] = true
}

const toggleFav = (row) => toggleFlag(favorites, row)
const toggleMastered = (row) => toggleFlag(mastered, row)

/**
 * 进度分母：必须用**全库题数**，不能用当前筛选出的 total。
 * 否则筛「Java 基础」时分母变成十几，"已掌握 3 / 12"看着像 25%，其实相对全库只有 6%。
 * 首次加载（无筛选）时记一次，之后筛选不再覆盖。
 */
const libTotal = ref(0)

const masteredCount = computed(() => Object.values(mastered.value).filter(Boolean).length)
const progressPercent = computed(() => {
  const base = libTotal.value || total.value
  if (!base) return 0
  return Math.min(100, Math.round((masteredCount.value / base) * 100))
})

/** 只看未掌握：纯前端叠加在"方向/难度筛选"之上（服务端再筛要动接口，没必要）。 */
const onlyUnmastered = ref(false)

// ── T169：选择题模式 ───────────────────────────────────────────────────────
// 题库里有些题带 A/B/C/D（后端 hasOptions），有些只有问答形态。
// 两类题的交互**刻意不同**：选择题点选即判对错，问答题仍然是"先自己想再看答案"。
// 这里的状态全部是会话内的：不写库、不落 localStorage（本单明确不做答题持久化）。
const onlyChoice = ref(false)          // 顶部「全部 / 只做选择题」
const pickedKey = ref('')              // 当前题已选的 key，'' = 未作答

/**
 * 本次会话的答题记录：id → 'right' / 'wrong'。
 *
 * <p>只记**第一次作答**：答错后点"重置"再答一遍不会把统计刷成"对"—— 那不是统计，
 * 那是自我安慰。想看真实水平就刷新页面重新开始。
 */
const answered = ref({})
const sessionRight = computed(() => Object.values(answered.value).filter((r) => r === 'right').length)
const sessionWrong = computed(() => Object.values(answered.value).filter((r) => r === 'wrong').length)

/** 当前详情是不是选择题：选项恰好 4 项且知道正确答案，才允许判对错。 */
const isChoiceDetail = computed(() =>
  Array.isArray(detail.value?.options) &&
  detail.value.options.length === 4 &&
  !!detail.value.correctOption
)

const visibleQuestions = computed(() =>
  questions.value.filter((q) => {
    if (onlyUnmastered.value && isMastered(q.id)) return false
    // T169：按 hasOptions 过滤。后端已把坏数据算成 false，前端不再自己猜。
    if (onlyChoice.value && !q.hasOptions) return false
    return true
  })
)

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
      // 无筛选时才更新"全库题数"（进度分母），否则切一次方向分母就被改小了
      if (!filters.direction && !filters.difficulty) {
        libTotal.value = total.value
      }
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
  pickedKey.value = ''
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

/**
 * 点选一个选项：立即判对错，并把答案/解析展开。
 *
 * <p>三个细节：
 * <ol>
 *   <li>已作答后再点不重新判（按钮本身已经 disabled），避免"点着玩"把统计刷乱；</li>
 *   <li>答错不弹窗、不红屏 —— 错选标红、正确项标绿就够，用户要看的是"我错在哪"；</li>
 *   <li>选项里没有正确答案（数据坏了）时后端不会下发 correctOption，这里也不会走到。</li>
 * </ol>
 */
function pickOption (key) {
  if (!isChoiceDetail.value || pickedKey.value) return
  pickedKey.value = key
  // 判完就把参考答案和解析放出来 —— 先答题、再看解析，顺序不能反
  revealAnswer.value = true

  const id = String(detail.value.id)
  if (!answered.value[id]) {
    answered.value[id] = key === detail.value.correctOption ? 'right' : 'wrong'
  }
}

/** 重置：清掉选择、收起答案，回到"未作答"。不影响本次会话的统计口径。 */
function resetAnswer () {
  pickedKey.value = ''
  revealAnswer.value = false
}

/**
 * 选项样式：
 *   is-correct 答对的那项 / 答错时标出正确项（绿）
 *   is-wrong   自己选错的那项（红）
 *   is-dim     已作答后的其余选项（灰，不再抢注意力）
 */
function optionClass (key) {
  if (!pickedKey.value || !isChoiceDetail.value) return ''
  const correct = detail.value.correctOption
  if (key === correct) return 'is-correct'
  if (key === pickedKey.value) return 'is-wrong'
  return 'is-dim'
}

/** 选项右侧的小标记：✓ / ✗，未作答时不显示。 */
function optionMark (key) {
  if (!pickedKey.value || !isChoiceDetail.value) return ''
  const correct = detail.value.correctOption
  if (key === correct) return '✓'
  if (key === pickedKey.value) return '✗'
  return ''
}

/**
 * 随机一题：只从**当前筛选结果**里抽（含"只看未掌握"）。
 * 连续两次必须不是同一题 —— 抽之前把上一题剔出候选池；
 * 池子里只剩一道时没法剔除（点了又没反应更奇怪），允许重复。
 */
const lastRandomId = ref(null)

function pickRandom () {
  const pool = visibleQuestions.value
  if (!pool.length) {
    ElMessage.warning('当前筛选下没有可抽的题目，换个条件试试')
    return
  }
  let candidates = pool.filter((q) => q.id !== lastRandomId.value)
  if (!candidates.length) candidates = pool
  const picked = candidates[Math.floor(Math.random() * candidates.length)]
  lastRandomId.value = picked.id
  openDetail(picked)
}

/** 当前打开的题在（筛选后的）列表里的位置，-1 表示列表里没有它（例如刚被标记为已掌握且开着筛选）。 */
const currentIndex = computed(() =>
  detail.value ? visibleQuestions.value.findIndex((q) => q.id === detail.value.id) : -1
)

const hasPrev = computed(() => currentIndex.value > 0 || page.value > 1)
const hasNext = computed(() =>
  currentIndex.value >= 0 &&
  (currentIndex.value < visibleQuestions.value.length - 1 || page.value < pages.value)
)

/**
 * 上一题 / 下一题：按当前列表顺序走；走到页边界时自动翻页接着走。
 * 题库本来是 10 条一页，抽屉里翻页如果不跟着换页，就只能在本页 10 题里打转。
 */
async function goRelative (delta) {
  if (!detail.value) return
  const list = visibleQuestions.value
  const idx = list.findIndex((q) => q.id === detail.value.id)
  if (idx === -1) return

  const target = idx + delta
  if (target >= 0 && target < list.length) {
    openDetail(list[target])
    return
  }

  // 页边界：先翻页再定位到新页的首/末题
  const nextPage = page.value + (delta > 0 ? 1 : -1)
  if (nextPage < 1 || nextPage > pages.value) {
    ElMessage.info(delta > 0 ? '已经是当前筛选下的最后一题' : '已经是当前筛选下的第一题')
    return
  }
  page.value = nextPage
  await loadQuestions()
  const after = visibleQuestions.value
  if (!after.length) return
  openDetail(delta > 0 ? after[0] : after[after.length - 1])
}

const activeFilterLabel = computed(() => {
  const d = directions.value.find((x) => x.code === filters.direction)
  const f = difficulties.value.find((x) => x.code === filters.difficulty)
  return [d?.label, f?.label].filter(Boolean).join(' · ') || '全部方向 · 全部难度'
})

onMounted(async () => {
  syncDrawerSize()
  window.addEventListener('resize', syncDrawerSize)
  await loadOptions()
  await loadQuestions()
})

onUnmounted(() => window.removeEventListener('resize', syncDrawerSize))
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

    <!-- ---------- T97 A：站外题库入口（新窗口打开） ---------- -->
    <section class="online-links">
      <p class="online-links__tip">
        本站 47 题之外的练习，去这些站（新窗口打开）<b>—— 它们和本站没有任何账号或数据往来</b>
      </p>
      <div class="online-links__grid">
        <a
          v-for="s in ONLINE_SITES"
          :key="s.key"
          class="site-card"
          :href="s.url"
          target="_blank"
          rel="noopener noreferrer"
        >
          <span class="site-card__badge">{{ s.badge }}</span>
          <span class="site-card__main">
            <span class="site-card__name">
              {{ s.name }}
              <svg class="site-card__ext" width="12" height="12" viewBox="0 0 16 16" fill="none" aria-hidden="true">
                <path d="M6 3h7v7M13 3L4 12" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/>
              </svg>
            </span>
            <span class="site-card__desc">{{ s.desc }}</span>
          </span>
        </a>
      </div>
    </section>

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

    <!-- ---------- T97 B：练习进度 / 随机一题 / 只看未掌握 ---------- -->
    <div class="practice-bar">
      <div class="practice-bar__progress">
        <span class="practice-bar__label">
          已掌握 <b>{{ masteredCount }}</b> / {{ libTotal || total }}
          <span class="practice-bar__pct">{{ progressPercent }}%</span>
        </span>
        <div class="practice-bar__track">
          <div class="practice-bar__fill" :style="{ width: progressPercent + '%' }"></div>
        </div>
      </div>
      <div class="practice-bar__actions">
        <!-- T169：全部 / 只做选择题（按后端 hasOptions 过滤） -->
        <div class="seg" role="group" aria-label="题型筛选">
          <button class="seg__btn" :class="{ active: !onlyChoice }" @click="onlyChoice = false">全部</button>
          <button class="seg__btn" :class="{ active: onlyChoice }" @click="onlyChoice = true">只做选择题</button>
        </div>
        <label class="switch-inline">
          <el-switch v-model="onlyUnmastered" size="small" />
          <span>只看未掌握</span>
        </label>
        <el-button size="small" plain @click="pickRandom">随机一题</el-button>
      </div>
    </div>

    <!-- T169：本次会话答题统计（本地，不写库） -->
    <p v-if="sessionRight + sessionWrong > 0" class="quiz-stat">
      本次会话已答 {{ sessionRight + sessionWrong }} 题：对 <b class="ok">{{ sessionRight }}</b> · 错
      <b class="no">{{ sessionWrong }}</b>
      <span class="quiz-stat__tip">（每题只记第一次作答，刷新页面清零）</span>
    </p>

    <p class="filter-summary">
      当前筛选：{{ activeFilterLabel }} · 第 {{ page }}/{{ pages }} 页
      <span v-if="onlyChoice"> · 只做选择题</span>
      <span v-if="onlyUnmastered"> · 只看未掌握（本页筛出 {{ visibleQuestions.length }}/{{ questions.length }} 题）</span>
    </p>

    <!-- ---------- 列表 ---------- -->
    <section v-loading="loading" class="list">
      <p v-if="!loading && !visibleQuestions.length" class="empty">
        <template v-if="onlyChoice && questions.length">
          这一页没有选择题 —— 翻页或切回「全部」。
        </template>
        <template v-else-if="onlyUnmastered && questions.length">
          这一页的题目你都标"已掌握"了 —— 翻页或换个方向继续。
        </template>
        <template v-else>
          这个筛选条件下没有题目。换个方向或难度试试。
        </template>
      </p>

      <article
        v-for="(q, i) in visibleQuestions"
        :key="q.id"
        class="q-card"
        :class="{ 'is-mastered': isMastered(q.id) }"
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
            <!-- T169：让用户一眼看出这题点开是"选项"还是"翻卡" -->
            <el-tag v-if="q.hasOptions" size="small" type="success" effect="plain">选择题</el-tag>
            <span v-if="q.tags" class="tags">{{ q.tags }}</span>
          </div>
        </div>
        <!-- T180：.stop 只挂在"星标 / 已掌握"这两个独立动作上，别挂容器。
             之前挂在 .q-tail 上，把「查看答案」的冒泡一起拦了 → 点它没反应。
             现在「查看答案」显式绑 openDetail，将来谁再往容器上加 .stop 也不会又弄坏。 -->
        <div class="q-tail">
          <button
            class="q-star"
            :class="{ on: isFav(q.id) }"
            :aria-pressed="isFav(q.id)"
            :title="isFav(q.id) ? '取消收藏' : '收藏这道题'"
            @click.stop="toggleFav(q)"
          >{{ isFav(q.id) ? '★' : '☆' }}</button>
          <button
            class="q-master"
            :class="{ on: isMastered(q.id) }"
            :aria-pressed="isMastered(q.id)"
            @click.stop="toggleMastered(q)"
          >{{ isMastered(q.id) ? '已掌握 ✓' : '标记已掌握' }}</button>
          <span class="q-open" @click="openDetail(q)">查看答案 →</span>
        </div>
      </article>
    </section>

    <div v-if="pages > 1" class="pager">
      <el-button size="small" :disabled="page <= 1" @click="changePage(page - 1)">上一页</el-button>
      <span class="pager-text">{{ page }} / {{ pages }}</span>
      <el-button size="small" :disabled="page >= pages" @click="changePage(page + 1)">下一页</el-button>
    </div>

    <!-- ---------- 详情（先自己想，再展开答案） ---------- -->
    <el-drawer v-model="showDetail" :title="detail?.question || '题目详情'" :size="drawerSize">
      <div v-loading="detailLoading" class="detail">
        <template v-if="detail">
          <!-- T97 B：抽屉里的翻页 + 标记条 -->
          <div class="detail-toolbar">
            <el-button size="small" :disabled="!hasPrev" @click="goRelative(-1)">← 上一题</el-button>
            <el-button size="small" :disabled="!hasNext" @click="goRelative(1)">下一题 →</el-button>
            <span class="detail-toolbar__pos">
              <template v-if="currentIndex >= 0">
                第 {{ currentIndex + 1 }} / {{ visibleQuestions.length }} 题
              </template>
              <template v-else>已改变标记，这道题不在当前筛选结果里</template>
              <span v-if="onlyUnmastered"> · 只看未掌握</span>
            </span>
            <span class="detail-toolbar__spacer"></span>
            <el-button
              size="small"
              text
              :type="isFav(detail.id) ? 'warning' : 'default'"
              @click="toggleFav(detail)"
            >{{ isFav(detail.id) ? '★ 已收藏' : '☆ 收藏' }}</el-button>
            <el-button
              size="small"
              plain
              :type="isMastered(detail.id) ? 'success' : 'default'"
              @click="toggleMastered(detail)"
            >{{ isMastered(detail.id) ? '✓ 已掌握' : '标记已掌握' }}</el-button>
          </div>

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
            <!-- T169：选择题 —— 点选项立即判对错，判完自动展开答案与解析 -->
            <section v-if="isChoiceDetail" class="quiz">
              <p class="quiz-hint">选一个你认为正确的选项，选完立即判对错。</p>
              <div class="quiz-options">
                <button
                  v-for="opt in detail.options"
                  :key="opt.key"
                  class="quiz-option"
                  :class="optionClass(opt.key)"
                  :disabled="!!pickedKey"
                  @click="pickOption(opt.key)"
                >
                  <span class="quiz-option__key">{{ opt.key }}</span>
                  <span class="quiz-option__text">{{ opt.text }}</span>
                  <span class="quiz-option__mark">{{ optionMark(opt.key) }}</span>
                </button>
              </div>
              <div class="quiz-actions">
                <span
                  class="quiz-verdict"
                  :class="!pickedKey ? 'muted' : (pickedKey === detail.correctOption ? 'ok' : 'no')"
                >
                  <template v-if="!pickedKey">还没作答</template>
                  <template v-else-if="pickedKey === detail.correctOption">答对了</template>
                  <template v-else>答错了，正确答案是 {{ detail.correctOption }}</template>
                </span>
                <el-button size="small" :disabled="!pickedKey" @click="resetAnswer">重置</el-button>
              </div>
            </section>

            <!-- 问答形态：保持原来的"先自己想，再看答案"（T169 没有改动这一段逻辑） -->
            <div v-if="!isChoiceDetail && !revealAnswer" class="think-first">
              <p>先别急着看答案 —— 试着在心里（或纸上）答一遍，再点下面按钮对照。</p>
              <el-button type="primary" @click="revealAnswer = true">我答完了，看参考答案</el-button>
            </div>

            <template v-if="revealAnswer">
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

/* ---------- T97 A：站外题库入口 ---------- */
.online-links {
  margin-bottom: 18px;
}

.online-links__tip {
  margin: 0 0 8px;
  font-size: 12px;
  color: #78716c;
  line-height: 1.6;
}

.online-links__tip b {
  font-weight: 600;
  color: #a8a29e;
}

.online-links__grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.site-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  text-decoration: none;
  transition: all 0.15s;
}

.site-card:hover {
  border-color: #fdba74;
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.12);
  transform: translateY(-1px);
}

.site-card__badge {
  flex-shrink: 0;
  min-width: 34px;
  height: 24px;
  padding: 0 6px;
  border-radius: 6px;
  background: #fff7ed;
  color: #ea580c;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.site-card__main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.site-card__name {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 13px;
  font-weight: 600;
  color: #18181b;
  line-height: 1.4;
}

.site-card__ext {
  flex-shrink: 0;
  color: #a8a29e;
}

.site-card:hover .site-card__ext {
  color: #f97316;
}

.site-card__desc {
  font-size: 12px;
  color: #78716c;
  line-height: 1.55;
}

/* ---------- T97 B：练习进度条 / 随机 / 只看未掌握 ---------- */
.practice-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.practice-bar__progress {
  flex: 1 1 260px;
  min-width: 220px;
}

.practice-bar__label {
  font-size: 13px;
  color: #57534e;
}

.practice-bar__label b {
  color: #16a34a;
  font-size: 15px;
}

.practice-bar__pct {
  margin-left: 6px;
  font-size: 12px;
  color: #a8a29e;
}

.practice-bar__track {
  margin-top: 6px;
  height: 6px;
  border-radius: 9999px;
  background: #f5f5f4;
  overflow: hidden;
}

.practice-bar__fill {
  height: 100%;
  border-radius: 9999px;
  background: linear-gradient(90deg, #4ade80, #16a34a);
  transition: width 0.25s ease;
}

.practice-bar__actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.switch-inline {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #57534e;
  cursor: pointer;
  user-select: none;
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

.q-card.is-mastered {
  border-color: #bbf7d0;
  background: #f7fef9;
}

.q-card.is-mastered .q-body h3 {
  color: #57534e;
}

/* 卡片右侧：收藏星标 + 已掌握标记 + 查看答案
   （原本只有一个 .q-open，这里把三个动作并成一列，省出横向空间） */
.q-tail {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
}

.q-open {
  font-size: 13px;
  color: #f97316;
  font-weight: 500;
}

.q-star,
.q-master {
  border: 1px solid #e7e5e4;
  background: #ffffff;
  color: #78716c;
  border-radius: 8px;
  font-size: 12px;
  padding: 3px 8px;
  cursor: pointer;
  transition: all 0.15s;
  white-space: nowrap;
  font-family: inherit;
}

.q-star:hover,
.q-master:hover {
  border-color: #d6d3d1;
  color: #292524;
}

.q-star.on {
  background: #fffbeb;
  border-color: #fcd34d;
  color: #b45309;
}

.q-master.on {
  background: #f0fdf4;
  border-color: #86efac;
  color: #15803d;
}

/* ---------- T169：题型开关 / 会话统计 / 选择题 ---------- */
.seg {
  display: inline-flex;
  border: 1px solid #e7e5e4;
  border-radius: 9999px;
  overflow: hidden;
  background: #ffffff;
}

.seg__btn {
  border: 0;
  background: transparent;
  color: #57534e;
  font-size: 12px;
  padding: 5px 12px;
  cursor: pointer;
  font-family: inherit;
  white-space: nowrap;
}

.seg__btn + .seg__btn {
  border-left: 1px solid #e7e5e4;
}

.seg__btn.active {
  background: #f97316;
  color: #fff;
}

.quiz-stat {
  margin: -4px 0 12px;
  font-size: 12px;
  color: #57534e;
}

.quiz-stat b {
  font-size: 14px;
}

.quiz-stat .ok {
  color: #16a34a;
}

.quiz-stat .no {
  color: #dc2626;
}

.quiz-stat__tip {
  color: #a8a29e;
  margin-left: 4px;
}

.quiz {
  margin-top: 20px;
}

.quiz-hint {
  font-size: 13px;
  color: #57534e;
  margin: 0 0 10px;
}

.quiz-options {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.quiz-option {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  text-align: left;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  padding: 11px 13px;
  font-family: inherit;
  font-size: 13px;
  color: #292524;
  cursor: pointer;
  transition: all 0.15s;
  line-height: 1.6;
}

.quiz-option:hover:not(:disabled) {
  border-color: #fdba74;
  background: #fffbf5;
}

.quiz-option:disabled {
  cursor: default;
}

.quiz-option__key {
  flex-shrink: 0;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  background: #f5f5f4;
  color: #57534e;
  font-weight: 700;
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.quiz-option__text {
  flex: 1;
  min-width: 0;
}

.quiz-option__mark {
  flex-shrink: 0;
  font-weight: 700;
  font-size: 14px;
}

/* 答对的那项、以及答错时被标出来的正确项 */
.quiz-option.is-correct {
  border-color: #86efac;
  background: #f0fdf4;
  color: #15803d;
}

.quiz-option.is-correct .quiz-option__key {
  background: #dcfce7;
  color: #15803d;
}

.quiz-option.is-correct .quiz-option__mark {
  color: #16a34a;
}

/* 自己选错的那项 */
.quiz-option.is-wrong {
  border-color: #fca5a5;
  background: #fef2f2;
  color: #b91c1c;
}

.quiz-option.is-wrong .quiz-option__key {
  background: #fee2e2;
  color: #b91c1c;
}

.quiz-option.is-wrong .quiz-option__mark {
  color: #dc2626;
}

.quiz-option.is-dim {
  opacity: 0.6;
}

.quiz-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 12px;
}

.quiz-verdict {
  font-size: 13px;
  font-weight: 600;
}

.quiz-verdict.ok {
  color: #16a34a;
}

.quiz-verdict.no {
  color: #dc2626;
}

.quiz-verdict.muted {
  color: #a8a29e;
  font-weight: 400;
}

/* 抽屉顶部的翻页 / 标记条 */
.detail-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  margin-bottom: 14px;
  border-bottom: 1px solid #f5f5f4;
}

.detail-toolbar__pos {
  font-size: 12px;
  color: #a8a29e;
}

.detail-toolbar__spacer {
  flex: 1 1 auto;
  min-width: 8px;
}

/* 窄屏：三张外链卡改竖排，进度条与按钮各占一行 */
@media (max-width: 720px) {
  .online-links__grid {
    grid-template-columns: 1fr;
  }

  .practice-bar__actions {
    width: 100%;
    justify-content: space-between;
  }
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
