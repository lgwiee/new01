<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { getJobList, getFilterOptions, getJobDetail, getJobCredibility, getMyOfflineReport, reportJobOffline } from '@/api/job'
import JobSubmitPanel from '@/components/business/JobSubmitPanel.vue'
// T211：简历诊断要"选一份简历"再算覆盖率 —— 复用素材库/智能匹配同一个选择器，
// 免得这里再写一份"解析中置灰、默认选第一份可用"的判据（T105 的教训）。
import ResumePicker from '@/components/business/ResumePicker.vue'
import { diagnoseResume } from '@/api/match'
// T214 P1-6：岗位详情「相关面试题」——按岗位 top2 技能抽题 + 点开取答案
import { getQuestion, pickQuestions } from '@/api/question'
// T104：信任度 L1–L5 解释悬窗（筛选标签行末尾，文字形态）
import CredibilityLegend from '@/components/business/CredibilityLegend.vue'
// T190 ①：整页删除后，原本只在整页里的三块搬进弹窗
import CompanyVerifyPanel from '@/components/business/CompanyVerifyPanel.vue'
import LinkCheckPanel from '@/components/business/LinkCheckPanel.vue'
import JobPlanActions from '@/components/business/JobPlanActions.vue'
// T190 ⑤：展示映射统一到 utils/jobDisplay.js
// T204 A1：补 sourceFullLabel —— 弹窗「该岗位来自 X」原先直接打印 selectedJob.source（zhilian），
// 必须走这份全称映射（boss→BOSS 直聘 / zhilian→智联招聘），与已删整页同一张表。
import { sourceLabelForList as sourceLabel, sourceFullLabel, credibilityClass } from '@/utils/jobDisplay'
// T192：官方行政区划是唯一显示源；DB 原值只用于计数与映射，不再直接显示。
import {
  aggregateRegionCounts, resolveRawCity, cityOptionsOf, districtOptionsOf,
  hotCityOptions as buildHotCityOptions
} from '@/utils/officialRegions'
import {
  Search,
  Location,
  Money,
  Briefcase,
  Clock,
  ArrowRight
} from '@element-plus/icons-vue'

const route = useRoute()
const router = useRouter()

// 数据状态
const jobs = ref([])
const loading = ref(false)
// T91 任务2：请求失败的原因。非空 → 渲染错误态（带重试），
// 不再和"库里真的没岗位"共用一张空状态卡。
const loadError = ref('')
const total = ref(0)
const currentPage = ref(1)
const pageSize = ref(10)

// 详情弹窗
const showDetail = ref(false)
const selectedJob = ref(null)
const detailLoading = ref(false)

// ==================== T211：简历诊断（JD 覆盖率） ====================
// 三个状态分开存，是为了让"算不出来"和"你 0 分"在界面上也分开：
//   diagnoseResult.reason === 'no_job_skill' → 岗位没有技能标签，覆盖率无意义；
//   diagnoseResult.coverage === 0           → 算得出来，就是一项没命中。
const diagnoseResumeId = ref(null)
const diagnoseLoading = ref(false)
const diagnoseResult = ref(null)
const diagnoseError = ref('')

function resetDiagnose () {
  diagnoseResult.value = null
  diagnoseError.value = ''
  diagnoseLoading.value = false
}

async function runDiagnose () {
  const jobId = selectedJob.value?.id
  const resumeId = diagnoseResumeId.value
  if (!jobId) return
  if (!resumeId) {
    // 只在弹窗内用 ElMessage 之外的可见提示（detail panel 内已有 diagnose__hint）
    diagnoseError.value = '请先选择一份已解析的简历'
    return
  }
  diagnoseLoading.value = true
  diagnoseError.value = ''
  diagnoseResult.value = null
  try {
    const res = await diagnoseResume(resumeId, jobId)
    if (res?.code === 200) {
      diagnoseResult.value = res.data || {}
    } else {
      diagnoseError.value = res?.message || '诊断失败'
    }
  } catch (e) {
    // 失败不能白屏：面板留在原地，给一句原因 + 重试入口
    diagnoseError.value = e?.response?.data?.message || '诊断请求失败，请稍后重试'
  } finally {
    diagnoseLoading.value = false
  }
}

/** 覆盖率百分比（后端给的是 0~1 的小数，保留两位）。 */
const diagnosePercent = computed(() => {
  const c = diagnoseResult.value?.coverage
  if (typeof c !== 'number') return null
  return Math.round(c * 100)
})

/** 建议区只在后端真的给了 advice 时才渲染（v1 不调模型，通常为空）。 */
const diagnoseAdvice = computed(() => diagnoseResult.value?.advice || [])

// T86-P1：碰壁处出口 —— 用户自定义行业无匹配 / 搜索 0 结果时，给"自己补数据"的两条路。
const showSubmitDialog = ref(false)
const submitPrefill = ref('')
// 库里在招岗位总数（实时，从已有的 getJobList 无筛选取 total；取不到就保持 null，不写数字）。
const globalJobTotal = ref(null)

// T117：已展开"同城还有 N 条"的卡片 id。
// 用 Set 而不是每张卡片一个布尔：展开状态是"用户临时想看"，切页/换筛选后应当收起
// （fetchJobs 成功后会 clear），放在一个集合里一次清掉最省事。
const expandedIds = ref(new Set())

// 筛选状态
const activeFilters = ref({
  industry: '',
  // T191：省 → 市 → 区三级 + 时间筛选。province 是省级行政区全称（广东省），
  // publishedWithinDays 是 '7' / '14' / '30' / ''（不限）。
  province: '',
  publishedWithinDays: '',
  city: '',
  // T72 §3：二级「下级地区」。存的是 **job.city 原值**（东莞南城街道 / 长沙县），
  // 原样回传给后端做前缀匹配。只有选中了某个城市之后再点地区才会被赋值。
  district: '',
  experience: '',
  education: '',
  companyScale: '',
  // T19：招聘方身份与可信度。默认空 = 返回全部 —— "筛掉可疑"必须由用户主动选择，
  // 系统不替用户决定他不该看哪些岗位（我们的分级只是信号提示，不是真假判决）。
  employerType: '',
  credibilityLevel: '',
  // T23/P3：数据来源（boss / zhilian）。值来自 SELECT DISTINCT source，
  // 目前库里只有 boss 一项 —— 智联真实入库后会自动变成两项。
  // 不做"只有一个值就隐藏"的处理：否则等第二项出现时筛选栏会突然多一行。
  source: ''
})
const searchKeyword = ref('')

// ==================== T201：搜索相关性「判定 + 标记 + 排序 + 可选筛选」 ====================
// 搜索范围：all（默认，= 改造前的三字段 OR，结果集一条不少）/ title / title_company。
// 刻意不把默认改成 title —— 本单不删结果，只给每条结果加 matchScope/relevance 并排序。
const searchScope = ref('all')
// 「只看标题命中」：默认不勾 = 全部显示。勾上才是用户主动发起的可选筛选。
const onlyTitleMatch = ref(false)
// 后端返回的**行口径**统计（岗位条数）。注意不是分页 total：
// total 从 T117 起是聚合后的卡片数，两种口径不能直接相减。
const titleHitCount = ref(0)
const contentOnlyCount = ref(0)

const filterInput = ref({
  industry: '', city: '', experience: '', salary: '', education: '', companyScale: '',
  employerType: '', credibilityLevel: '', source: ''
})

// 筛选选项（从接口获取）
const filterOptions = ref({
  industry: [],
  // T191：34 个省级行政区 [{name, cities}]。旧 city / districtsByCity 原样保留。
  provinces: [],
  city: [],
  // T72 §3：二级下级地区，key = 一级城市，value = 该城市的下级地区原值数组（按岗位数倒序）。
  // 一次拿全，点开城市时本地取用，不再打请求。
  districtsByCity: {},
  experience: [],
  salary: [],
  education: [],
  companyScale: [],
  employerType: [],
  credibilityLevel: [],
  source: []
})

// T192：DB 原值 → 在招岗位数。后端 filter-options 追加的字段（旧字段一个没删）。
// 名字来自官方表，数字来自这里 —— 两者分工就是本单的核心边界。
// 旧实例/旧缓存没给这个字段时保持 null，aggregateRegionCounts 会退回内置 DB 快照，
// 页面不会因此空掉（但数字是 2026-11-09 的快照，报告里如实标注）。
const regionCounts = ref(null)
// T143 §5 排查结论：这里**不需要**请求序号 —— 它只有 onMounted 一个调用点，
// 页面生命周期内不会再发第二次，不存在"旧响应盖新结果"的前提。
// （它内部的 withTimeout 是"不等了"，不是"取消了"，迟到的数据仍会赋值；
//   对配角来说那是加分：晚一点多几个标签，不会造成状态错乱。）
async function fetchFilterOptions() {
  try {
    // T91 任务3：3s 不回来就先放弃等它（页面主体是列表，不能让选项卡住整页）
    const res = await withTimeout(getFilterOptions(), 3000, '筛选选项')
    filterOptions.value = res.data || {
      industry: [], provinces: [], city: [], districtsByCity: {}, experience: [], salary: [], education: [],
      companyScale: [], employerType: [], credibilityLevel: [], source: []
    }
    regionCounts.value = res.data?.regionCounts || null
  } catch (e) {
    console.error('获取筛选选项失败', e)
  }
}

// ==================== T68/§C：筛选栏溢出修复 ====================
// 背景（CDP 真渲染实测）：筛选栏卡片右边界 1356px，而「行业」组末个标签右边界 3880px、
// 「城市」组 3000px —— 77 / 61 个标签统统被卡片右边界裁掉，看不见也点不到。
//
// 根因不在 .filter-tags（它本来就有 flex-wrap: wrap），而在内层 .filter-group：
// 它是 display:flex 却没有 flex-wrap，于是作为父容器的一个 flex 子项无法收缩，
// 整组只能横向撑出去（CSS 里补的 flex-wrap: wrap 就是修这一条）。
//
// 但"全平铺"本身也不对：138 个标签会把筛选栏铺成十几行、把首屏挤没。
// 所以行业/城市两组改「前 N 个 + 更多▾」，收起态只显示前 12 个。
//
// 为什么选"就地展开"而不是下拉选择：筛选栏里其余 6 组都是"点标签即筛"的平铺交互，
// 这两组若换成下拉，同一根筛选栏里会出现两种操作方式（答辩问"为什么这两个不一样"
// 很难解释）；而且下拉要多一次点击才看得到可选项，前 12 个常用项本可以直接可见。
const COLLAPSE_LIMIT = 12

/** 只有行业/城市两组需要折叠（实测 77 / 61 个；其余 6 组都 ≤ 12，保持平铺）。 */
const expandedGroups = ref({ industry: false, city: false })

/**
 * 某一组"当前应该显示哪些标签"。
 *
 * 收起态 = 前 {@link COLLAPSE_LIMIT} 个。但**已选中的那一项必须始终可见**
 * （工单 §C-2 的硬要求）：它若排在第 13 位之后，就补到可见列表末尾。
 * 不这么做的话，用户会陷入"筛选明明生效了，却看不到选中态、也点不掉它"的困境。
 */
function visibleOptions(key) {
  const all = filterOptions.value[key] || []
  if (all.length <= COLLAPSE_LIMIT || expandedGroups.value[key]) {
    return all
  }
  const head = all.slice(0, COLLAPSE_LIMIT)
  const active = activeFilters.value[key]
  if (active && !head.includes(active)) {
    return [...head, active]
  }
  return head
}

/** 收起态下被折叠了几个（用于"更多 N ▾"上的数字）。 */
function collapsedCount(key) {
  const all = filterOptions.value[key] || []
  if (all.length <= COLLAPSE_LIMIT) return 0
  return all.length - visibleOptions(key).length
}

function toggleGroup(key) {
  expandedGroups.value[key] = !expandedGroups.value[key]
}

// ==================== T72 §3：城市两级筛选 ====================
// 形态：一级城市平铺（可折叠），**选中某个城市后才在它下面展开**该城市的二级区/镇。
// 默认收起 —— 40 个城市 × 平均 2~3 个地区全平铺会铺成几十行，正是用户点名不要的。
//
// 二级行的显隐**完全由 activeFilters.city 决定**（选了城市才有二级），不另设开关：
// 多一个"展开状态"就多出一种"选了城市、二级却被收起"的中间态，用户得猜它在哪。
//
// 为什么不给二级也做"更多▾"折叠：二级列表天然很短（多数城市 ≤ 5 个），
// 再套一层折叠只会让"点开城市→还要点更多→才看到区"变成三次点击。

/**
 * 点一级城市。
 *
 * <p>再点已选中的城市 = 取消（二级随之消失）。这是标签栏既有交互
 * （{@code setFilter} 也是"再点一次取消"），城市这一组不能例外，
 * 否则同一根筛选栏里会出现两种取消方式。
 */
// ==================== T191：省 → 市 → 区三级 + URL 同步 ====================
// 三行标签条：省（34 个，横向滚动）→ 该省的市 → 该市的区。
// 任一级清空都要把下级一起重置，否则会拼出「省 A + 城市 B 的地区」这种无主条件。

/** 时间筛选固定枚举。空串 = 不限，不写进 URL。 */
const TIME_FILTER_OPTIONS = [
  { value: '', label: '不限' },
  { value: '30', label: '最近30天' },
  { value: '14', label: '最近14天' },
  { value: '7', label: '最近7天' }
]
/** 悬停说明：口径必须写清，否则「最近 30 天」会被理解成「系统什么时候采到的」。 */
const TIME_FILTER_TIP = '按岗位在招聘平台的发布时间（published_at）筛选，不是本系统的采集时间或更新时间；发布时间为空的岗位不参与。'

// ==================== T192：官方行政区划三级（显示源唯一） ====================
// T191 的 bug：未选省时市行 = visibleOptions('city')，而 filterOptions.city 是
// DB DISTINCT 后的原值（68 个，含「佛山顺德区 / 合肥高新区 / 内江市中区」），
// 于是区县和开发区被当成城市铺给用户，还带一个「收起 ▴」。
//
// 现在三级全部由 utils/officialRegions.js 的官方表驱动：
//   省行 = 34 个省级行政区；市行 = 该省官方地级市 ∩ DB 有岗位；
//   区行 = 该市官方区县 ∩ DB 有岗位；数字来自 regionCounts（DB 原值计数）。
// filterOptions.city / districtsByCity 仍在响应里（T191 旧字段不破），
// 但本页不再拿它们当标签文字 —— DB 原值只用于计数与映射。

/** 官方三级树（带每个节点的岗位数）。computed 缓存，切省切市不重算全量映射。 */
const regionData = computed(() => aggregateRegionCounts(regionCounts.value))

/** 省行：34 个省级行政区，带岗位数。 */
const provinceOptions = computed(() => regionData.value.tree)

const provinceNode = computed(() =>
  provinceOptions.value.find((x) => x.name === activeFilters.value.province) || null
)

/** 选省后市行：官方地级市 ∩ DB，按岗位数倒序（广东省 = 广州 304 / 深圳 170 / …）。 */
const provinceCityOptions = computed(() => cityOptionsOf(provinceNode.value))

/** 当前选中的市节点；未选省或自定义城市时为 null，区行随之不出现。 */
const cityNode = computed(() =>
  provinceNode.value?.cities.find((c) => c.name === activeFilters.value.city) || null
)

/** 选市后区行：官方区县 ∩ DB，每项 {name, value, count}；value 是回传后端的 DB 原值。 */
const districtOptions = computed(() => districtOptionsOf(cityNode.value))

/** 未选省时的热门 Top10 官方地级市（绝不含区县/新区/开发区串）。 */
const hotCityOptions = computed(() => buildHotCityOptions(regionData.value.tree))

/** 点省。再点已选中的省 / 点「全部地区」= 取消，并把市、区一并清空。 */
function pickProvince(name) {
  if (activeFilters.value.province === name) {
    activeFilters.value.province = ''
  } else {
    activeFilters.value.province = name
  }
  activeFilters.value.city = ''
  activeFilters.value.district = ''
  currentPage.value = 1
  fetchJobs()
}

/**
 * T192：点下方「热门城市」。
 * 同时把省和市写进 activeFilters —— 三级联选里「市」必须挂在某个省下面，
 * 只设 city 会让省行仍是「全部地区」、市行又不显示该市，用户看不到选中态。
 * 两个字段一起写，URL 同步（T191）自然带上 province + city。
 */
function pickHotCity(hot) {
  activeFilters.value.province = hot.province
  activeFilters.value.city = hot.city
  activeFilters.value.district = ''
  currentPage.value = 1
  fetchJobs()
}

/** 点时间单选。「不限」和再点同一项都回到不筛。 */
function pickTime(value) {
  activeFilters.value.publishedWithinDays =
    activeFilters.value.publishedWithinDays === value ? '' : value
  currentPage.value = 1
  fetchJobs()
}

// ---- URL 同步：刷新 / 浏览器返回 / 分享链接都能还原 ----
const T191_QUERY_KEYS = ['province', 'city', 'district', 'publishedWithinDays']

/** 把三级地区 + 时间写进 URL；其它 query（q / open / T190 弹窗深链）原样保留。 */
function syncUrl() {
  const q = { ...route.query }
  let changed = false
  for (const key of T191_QUERY_KEYS) {
    const v = activeFilters.value[key] || ''
    if (v) {
      if (q[key] !== v) { q[key] = v; changed = true }
    } else if (q[key] !== undefined) {
      delete q[key]; changed = true
    }
  }
  if (changed) router.replace({ path: route.path, query: q })
}

/** 开局从 URL 回填；非法天数直接忽略（后端只认 7/14/30）。 */
function applyUrlFilters() {
  const q = route.query
  if (q.province) activeFilters.value.province = String(q.province)
  if (q.city) activeFilters.value.city = String(q.city)
  if (q.district) activeFilters.value.district = String(q.district)
  if (q.publishedWithinDays && ['7', '14', '30'].includes(String(q.publishedWithinDays))) {
    activeFilters.value.publishedWithinDays = String(q.publishedWithinDays)
  }
}

// 筛选状态一变就同步 URL（一处收口，省得每个 pickXxx 里都记得写一遍）
watch(activeFilters, () => syncUrl(), { deep: true })

// 浏览器前进/后退：query 变了但本地 state 没变时回填并重查。
// syncUrl 自己写的 query 与 state 一致 ⇒ diff 为 false ⇒ 直接 return，不会来回打请求。
watch(() => route.query, (q) => {
  const next = {}
  for (const key of T191_QUERY_KEYS) next[key] = q[key] ? String(q[key]) : ''
  const cur = activeFilters.value
  const diff = T191_QUERY_KEYS.some((k) => (cur[k] || '') !== (next[k] || ''))
  if (!diff) return
  for (const key of T191_QUERY_KEYS) cur[key] = next[key]
  currentPage.value = 1
  fetchJobs()
})

function pickCity(city) {
  if (activeFilters.value.city === city) {
    activeFilters.value.city = ''
    // 取消城市必须连二级一起清 —— 留着"地区"却没有"城市"，会拼出一个无主的前缀条件
    activeFilters.value.district = ''
  } else {
    activeFilters.value.city = city
    // 换城市同样清二级，否则会拼出"城市 A + 城市 B 的地区"这种跨城市条件
    activeFilters.value.district = ''
  }
  currentPage.value = 1
  fetchJobs()
}

/** 点二级地区。再点同一个 = 取消地区、退回"整个城市"。 */
function pickDistrict(district) {
  activeFilters.value.district = activeFilters.value.district === district ? '' : district
  currentPage.value = 1
  fetchJobs()
}

// T192：区行选项改成上面的 districtOptions computed（官方区县 + 岗位数），
// 不再读 filterOptions.districtsByCity 的 DB 原值。
// 下面这个函数只留给「已选条件 chips」做展示兜底：从旧书签/URL 带进来的
// district 仍是 DB 原值，chips 上要显示成官方名（见 activeFilterChips）。

/**
 * 从 DB 原值里剥出地区片段，供 chips 兜底显示。
 * 正常路径下 chips 优先用 resolveRawCity(value).district（官方名）。
 * 去前缀后剩余不足 2 个字时保留原值（如「长沙县」去掉「长沙」只剩「县」）。
 * 这只是展示，回传给后端的始终是原值（见 activeFilters.district）。
 */
function districtLabel(city, district) {
  if (!district || !city || !district.startsWith(city)) return district
  const rest = district.slice(city.length)
  return rest.length >= 2 ? rest : district
}

// 自定义筛选输入
// T70 §A：空值回车原先什么都不做（`if (val)` 不成立就静默返回）——用户观感就是"回车没反应"。
// 现在显式提示，且文案按分组给出语境（"请输入城市关键词"），不是全站一句"操作失败"。
const CUSTOM_FILTER_LABELS = {
  industry: '行业',
  city: '城市',
  experience: '经验',
  salary: '薪资',
  education: '学历',
  companyScale: '公司规模'
}

function applyCustomFilter(key) {
  const val = filterInput.value[key]?.trim()
  if (!val) {
    ElMessage.warning(`请输入${CUSTOM_FILTER_LABELS[key] || ''}关键词`)
    return
  }
  activeFilters.value[key] = val
  // T72 §3：自定义城市名是自由输入，不属于任何一个已知城市 ⇒ 必须把二级清干净，
  // 否则会留下"自定义城市 A + 上一个白名单城市 B 的地区"这种自相矛盾的条件。
  if (key === 'city') {
    activeFilters.value.district = ''
  }
  filterInput.value[key] = ''
  currentPage.value = 1
  fetchJobs()
}

// 获取职位列表
/**
 * T91 任务3：非主内容请求的超时兜底。
 *
 * ⚠️ 只给「筛选项 / 全局总数」这类配角用，**主列表 fetchJobs 不加**——
 * 列表超时了用户就只能看到错误态，等于把一次慢请求变成一次白等。
 * 配角超时的后果可控：筛选栏少几个标签、空态里少一个数字，页面照常能用。
 *
 * 注意这里只是"不等了"，不是真的取消请求；迟到的数据回来照样会赋值，
 * 对配角来说那是加分（晚一点多几个选项），不会有状态错乱。
 */
function withTimeout(promise, ms, label) {
  return Promise.race([
    promise,
    new Promise((_, reject) => setTimeout(() => reject(new Error(`${label} 超时（${ms}ms）`)), ms))
  ])
}

/** 当前是否挂了任何筛选/关键词 —— 决定 list 返回的 total 能不能当"库里总数"用。 */
function hasAnyFilter() {
  return Object.values(activeFilters.value).some(Boolean) || !!searchKeyword.value.trim()
}

// ==================== T143：连点筛选的竞态（旧响应盖掉新结果）====================
// 现象（T141 实测 → 本单复现）：连点 3 次筛选，第 2 击把筛选取消，于是发出一个
// **无筛选的全量请求**（1592 条，最慢）。它最后到达，直接把第 3 击的结果盖掉 ——
// 界面标签写着「在校/应届」，分页却是 160 页（全量），用户看到的就是"筛选点了没用"。
//
// 根因：`await getJobList()` 之后**无条件写回** jobs/total/loading/loadError，
// 没有任何"我是不是最后一次请求"的判定。请求的**到达顺序与发出顺序不一致**，
// 谁最后到达谁说了算 —— 这是典型的 last-write-wins 竞态。
//
// 两道措施同时上，缺一都不够稳：
//   ① 请求序号 reqSeq —— 逻辑上的最终裁决。await 回来后若发现自己不是最新序号，直接丢弃。
//      它覆盖 "abort 来不及生效" 的所有边界（响应已到、abort 信号才发出）。
//   ② AbortController —— 物理上取消在途请求，省掉一次没用的响应，也让"取消"语义更真实。
//      abort **只是优化，不能只靠它**：请求已经飞出去、响应已经在路上时，abort 未必拦得住。
let reqSeq = 0
let listAbort = null

/**
 * 这次异常是不是"我们自己取消的"。
 *
 * <p>⚠️ axios 取消请求时抛的是 `CanceledError`（`name='CanceledError'`、`code='ERR_CANCELED'`），
 * **不是** DOM 的 `AbortError` —— 工单里建议的 `err.name === 'AbortError'` 在 axios 1.x 下判不到，
 * 照抄会把"用户主动连点"当成"加载失败"弹错误态。三种判据都写上，两种来源都覆盖。
 */
function isCanceled(e, controller) {
  return e?.name === 'CanceledError' ||
    e?.code === 'ERR_CANCELED' ||
    e?.name === 'AbortError' ||
    controller?.signal?.aborted === true
}

async function fetchJobs() {
  const seq = ++reqSeq
  // 先取消上一次还在飞的列表请求（同一时刻只允许一个列表请求存活）
  if (listAbort) listAbort.abort()
  const controller = new AbortController()
  listAbort = controller

  loading.value = true
  // T91 任务2：失败态必须和"真的没有岗位"分开。原来 catch 里 jobs.value = [] 之后，
  // 401/500/超时/后端没起 全都渲染成"没有找到匹配的职位"——库里有 892 条也照样显示空，
  // 用户根本分不清是"没数据"还是"没拿到数据"。现在失败只置 loadError，由模板分流。
  loadError.value = ''
  try {
    const res = await getJobList({
      page: currentPage.value,
      size: pageSize.value,
      keyword: searchKeyword.value || undefined,
      // T201：范围默认 all；「只看标题命中」只有勾选时才传，默认全部显示。
      // 不写进 URL（T191 的 syncUrl 只管省/市/区/时间），避免碰那批未提交改动。
      keywordScope: searchScope.value || 'all',
      onlyTitleMatch: onlyTitleMatch.value || undefined,
      industry: activeFilters.value.industry || undefined,
      // T191：省 + 平台发布时间。都不传时后端不拼任何 SQL，旧行为不变。
      province: activeFilters.value.province || undefined,
      publishedWithinDays: activeFilters.value.publishedWithinDays || undefined,
      city: activeFilters.value.city || undefined,
      // T72 §3：二级地区，原值（东莞南城街道）。后端对它做前缀匹配，不与 city 拼接。
      district: activeFilters.value.district || undefined,
      experience: activeFilters.value.experience || undefined,
      // T134：薪资按档位传后端（5K以下 / 5-10K / 10-15K / 15-25K / 25K以上），区间换算在 SQL 侧
      salary: activeFilters.value.salary || undefined,
      education: activeFilters.value.education || undefined,
      companyScale: activeFilters.value.companyScale || undefined,
      employerType: activeFilters.value.employerType || undefined,
      credibilityLevel: activeFilters.value.credibilityLevel || undefined,
      source: activeFilters.value.source || undefined
    }, controller.signal)
    // T143：更晚的请求已经发出了 —— 这份结果已经过期，一个字段都不许写。
    if (seq !== reqSeq) return
    jobs.value = res.data.records || []
    // T117：total 是**聚合后的卡片数**，分页组件必须用它（否则末页会出现空白页）。
    total.value = res.data.total || 0
    // T117：库里总条数要用 rawTotal（聚合前行数）—— 用 total 会让"库里有 N 条岗位"
    // 这个文案凭空变少几百，而用户会以为数据丢了。
    if (!hasAnyFilter()) globalJobTotal.value = res.data.rawTotal ?? total.value
    // T201：行口径统计，供结果头部那句「标题命中 N 条 · 仅内容命中 M 条」。
    titleHitCount.value = res.data.titleHitCount ?? 0
    contentOnlyCount.value = res.data.contentOnlyCount ?? 0
    // 换页/换筛选后收起所有展开区：上一页展开的那张卡已经不在这一页了
    expandedIds.value = new Set()
  } catch (e) {
    // T143：被我们自己 abort 掉的那一次不算失败 —— 不写错误态、不弹提示、不动列表。
    if (isCanceled(e, controller)) return
    // T143：旧请求的失败同样不许覆盖新请求的状态（否则"新请求成功、界面却显示旧的报错"）。
    if (seq !== reqSeq) return
    console.error('获取职位列表失败', e)
    jobs.value = []
    total.value = 0
    // T201：请求失败时统计不能留着上一次的旧数字，否则会显示"标题命中 923 条"却是空列表。
    titleHitCount.value = 0
    contentOnlyCount.value = 0
    loadError.value = pickListError(e)
  } finally {
    // T143：只有最新那次请求有权关掉骨架屏。
    // 否则旧请求先结束时会把 loading 置 false —— 新请求还在跑，骨架屏却先消失了。
    if (seq === reqSeq) loading.value = false
  }
}

/**
 * 把异常翻译成用户看得懂的一句话。
 *
 * T91 任务2：不区分的话，用户只会看到"加载失败"，既不知道要不要等重试，
 * 也不知道该找谁。401 是登录过期（重试没用，得重新登录），
 * Connection refused / 超时 才是"后端没起/网不好，可以重试"。
 */
function pickListError(e) {
  const status = e?.response?.status
  const msg = e?.response?.data?.message || e?.message || ''
  if (status === 401 || status === 403) return '登录状态已失效，请重新登录后查看'
  if (status >= 500) return `服务暂时不可用（${status}），请稍后重试`
  if (/Connection refused|ECONNREFUSED|Network Error|timeout/i.test(msg)) {
    return '无法连接到岗位服务，请确认后端已启动后再重试'
  }
  return msg || '加载失败，请重试'
}

// 激活的筛选器数量
// T72 §3：district（下级地区）**不单独计数** —— 它依附于 city，是"同一个城市维度"的
// 更细一档。选了「东莞 + 南城街道」却显示"2 个筛选"，用户会以为多选了一个不相干的维度。
const activeFilterCount = computed(() => {
  return Object.entries(activeFilters.value)
    .filter(([key, value]) => Boolean(value) && key !== 'district')
    .length
})

// ==================== T121/C：筛选栏整体折叠 ====================
// 8 组筛选全展开时首屏约 2/3 被吃掉，而且**没有折叠入口**。这里只负责"显示 / 不显示"，
// 一个字都不碰筛选逻辑：请求参数、清空、城市二级联动一律复用上面既有的函数。
const FILTER_OPEN_KEY = 'joblist:filters.expanded'
/** 窄屏断点。≤768px 不继承上次的展开态（手机上把 8 组全摊开就是灾难）。 */
const NARROW_MQ = '(max-width: 768px)'

const filtersExpanded = ref(false)
const isNarrow = ref(false)

function readStoredExpand() {
  try {
    return localStorage.getItem(FILTER_OPEN_KEY) === '1'
  } catch {
    // 隐私模式 / 存储被禁时 localStorage 会直接抛异常。
    // "记住上次状态"是个锦上添花的功能，不能因为它把整个筛选栏搞崩。
    return false
  }
}

function writeStoredExpand(open) {
  try {
    localStorage.setItem(FILTER_OPEN_KEY, open ? '1' : '0')
  } catch {
    // 同上：写不进去就算了，本次会话内的展开/收起照样可用。
  }
}

function toggleFilters() {
  filtersExpanded.value = !filtersExpanded.value
  // 窄屏下的展开是"临时看一眼"，不回写存储 ——
  // 否则手机上看一次，回到桌面端就变成常驻展开，等于悄悄改掉用户设过的偏好。
  if (!isNarrow.value) {
    writeStoredExpand(filtersExpanded.value)
  }
}

/** 当前实际渲染出来的筛选组数（选项为空的不算，与模板里的 v-if 严格对齐）。 */
const filterGroupTotal = computed(() => {
  const o = filterOptions.value || {}
  return ['industry', 'city', 'experience', 'education',
    'companyScale', 'employerType', 'credibilityLevel', 'source']
    .filter((k) => Array.isArray(o[k]) && o[k].length > 0)
    .length + 1   // T191：发布时间是固定枚举，恒有一组（不依赖 filterOptions）
})

/** chip 里的分组前缀。取短词 —— 收起态这一行要塞下多个条件，长名字会把行撑爆。 */
const FILTER_CHIP_LABELS = {
  industry: '行业',
  province: '省份',
  city: '城市',
  district: '地区',
  publishedWithinDays: '发布时间',
  experience: '经验',
  salary: '薪资',
  education: '学历',
  companyScale: '规模',
  employerType: '身份',
  credibilityLevel: '可信度',
  source: '来源'
}

/**
 * 收起态要展示的已选条件。
 *
 * <p>显示名必须和展开时标签栏里那一模一样：来源是「BOSS / 智联」而不是库里的
 * {@code boss / zhilian}，地区要去掉城市前缀。否则收起后 chip 上写着 "zhilian"，
 * 用户会以为自己选错了东西。
 */
const activeFilterChips = computed(() =>
  Object.entries(activeFilters.value)
    .filter(([, value]) => Boolean(value))
    .map(([key, value]) => ({
      key,
      value,
      groupLabel: FILTER_CHIP_LABELS[key] || key,
      label: key === 'source'
        ? (sourceLabel(value) || value)
        : key === 'district'
          // T192：优先给官方区县名（天河区），不要再把 DB 原值片段「天河」摆到 chip 上
          ? (resolveRawCity(value).district || districtLabel(activeFilters.value.city, value))
          : key === 'publishedWithinDays'
            ? (TIME_FILTER_OPTIONS.find((o) => o.value === value)?.label || value)
            : value
    }))
)

/**
 * 点 chip 上的 × 取消这一条。
 *
 * <p>刻意**不直接写 activeFilters**：城市/地区的取消必须走 pickCity / pickDistrict，
 * 否则会留下"city 清了、district 还在"的无主前缀条件（原因见 pickCity 注释）。
 * 其余维度走 setFilter —— 它对同一个值再作用一次就是取消。
 */
function removeFilterChip(chip) {
  if (chip.key === 'province') {
    pickProvince('')          // 清空省必须连市、区一起重置
  } else if (chip.key === 'city') {
    pickCity(chip.value)
  } else if (chip.key === 'district') {
    pickDistrict(chip.value)
  } else if (chip.key === 'publishedWithinDays') {
    pickTime('')
  } else {
    setFilter(chip.key, chip.value)
  }
}

function setFilter(key, value) {
  activeFilters.value[key] = activeFilters.value[key] === value ? '' : value
  currentPage.value = 1
  fetchJobs()
}

/** 只重置筛选与关键词状态，**不发请求** —— 给需要"重置 + 换条件"的调用方用。 */
function resetFilterState() {
  activeFilters.value = {
    industry: '', province: '', publishedWithinDays: '', city: '', district: '',
    experience: '', education: '', companyScale: '',
    employerType: '', credibilityLevel: '', source: ''
  }
  searchKeyword.value = ''
  // T201：「清除筛选」把两个搜索偏好也回默认（全文 / 不勾），
  // 否则用户清完关键词还留着「只看标题命中」，下次搜索会莫名其妙少结果。
  searchScope.value = 'all'
  onlyTitleMatch.value = false
  // T72 §3：district 也在上面一并清空 —— 二级行由 city 驱动，city 清了二级自然收起
  currentPage.value = 1
}

function clearAll() {
  resetFilterState()
  fetchJobs()
}

/**
 * 搜索（点「搜索」按钮 / 输入框回车）。
 *
 * T70 §A：空关键词点「搜索」原来直接 `fetchJobs()` —— 用空条件把同一份列表又取了一遍，
 * 界面上没有任何变化，用户观感就是"点了没反应"。现在空值先提示再 return，不发请求。
 */
function handleSearch() {
  if (!searchKeyword.value.trim()) {
    ElMessage.warning('请输入职位、公司或技能关键词')
    return
  }
  currentPage.value = 1
  fetchJobs()
}

/**
 * 清空搜索框（el-input 的 clear 图标）。
 *
 * ⚠️ T70 §A：这里**必须与「搜索」拆成两个函数**。原先 `@clear` 也绑在 `handleSearch` 上，
 * 一旦给 handleSearch 加了空值提示，用户点清空图标就会被弹一句"请输入关键词"——
 * 而清空本来是正常操作（把关键词置空、退回全量列表），不该被警告。
 */
function handleClear() {
  searchKeyword.value = ''
  currentPage.value = 1
  fetchJobs()
}

/**
 * T201：切换「搜索范围」。回第 1 页重查 —— 换了范围还停在第 8 页，
 * 用户会看到一片空白并以为数据被删了。
 * 默认 all 与改造前的结果集完全一致，只是多了判定字段和相关性排序。
 */
function handleScopeChange() {
  currentPage.value = 1
  fetchJobs()
}

/** T201：勾/取消「只看标题命中」。取消即恢复全部结果（不删数据）。 */
function handleOnlyTitleChange() {
  currentPage.value = 1
  fetchJobs()
}

function handlePageChange(page) {
  currentPage.value = page
  fetchJobs()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

// ==================== T117：同城重复 / 跨城同名的两条出口 ====================

/**
 * 展开 / 收起"同城还有 N 条相同岗位"。
 *
 * ⚠️ 事件必须 stop：整张卡片绑了 @click="openDetail(job.id)"，
 * 不拦的话点"展开"会同时跳进详情页，用户根本看不到展开区。
 */
function toggleDuplicates(jobId) {
  const next = new Set(expandedIds.value)
  if (next.has(jobId)) {
    next.delete(jobId)
  } else {
    next.add(jobId)
  }
  expandedIds.value = next
}

/**
 * "另有 N 个城市也在招" → 按岗位标题重新搜一遍。
 *
 * <p><b>为什么是"改关键词重查"而不是"跳到某个筛选视图"</b>：现有列表页没有
 * "同名岗位按城市分布"这种视图，新造一个属于本单之外的页面。用关键词重查是
 * 零新增页面的最小实现：用户点完就看到这条岗位在所有城市的挂出情况，
 * 再自己点城市筛选收窄 —— 与"跳到按城市筛选的视图"的效果一致。
 *
 * <p>必须**先清空其它筛选**：残留的城市/行业条件会和标题关键词交叉，
 * 结果可能一条都没有，用户会以为"点了个空链接"。
 *
 * <p>用 resetFilterState 而不是 clearAll：后者会立刻按空条件再请求一次全量列表，
 * 于是点一下会连发两个请求、中间还闪一次全量结果。
 */
function goOtherCities(job) {
  resetFilterState()
  searchKeyword.value = job.title
  fetchJobs()
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

// ==================== T86-P1：碰壁处的两条出路 ====================
// 用户想找的行业/岗位库里没有是必然（数据来自采集）—— 这一刻必须告诉他"这里没有，但你能自己补"，
// 而不是让他在头像菜单里翻三层才找到工具。
function openSubmit(prefill) {
  submitPrefill.value = prefill || ''
  showSubmitDialog.value = true
  document.body.style.overflow = 'hidden'
}
function closeSubmit() {
  showSubmitDialog.value = false
  document.body.style.overflow = ''
}
// 跳到采集工具下载页（P2 会在顶部导航 / 首页卡也指向这里）。
// ⚠️ 必须按 name 或完整路径 '/seeker/tools' 跳：路由是相对父路由 '/' 的 'seeker/tools'，
// 写 '/tools' 不会匹配任何路由，会被 catch-all 重定向到首页（实测踩过）。
function goTools() {
  router.push({ name: 'Tools' })
}
// 开局无筛选取一次全局在招总数，供 0 结果时写"库里有 N 条"（取不到就 null，不编数字）。
// T91 任务3：无筛选时 fetchJobs 已经能从 list 的 total 拿到这个数，只有"开局就带着
// 条件进来"（比如从首页带 ?q= 跳过来）才需要这一条；同样加 3s 超时，不拖累首屏。
async function fetchGlobalTotal() {
  try {
    const res = await withTimeout(getJobList({ page: 1, size: 1 }), 3000, '全局总数')
    // T117：rawTotal = 聚合前的行数，这才对得上"库里有 N 条岗位"这句话
    globalJobTotal.value = res.data?.rawTotal ?? res.data?.total ?? null
  } catch (e) {
    globalJobTotal.value = null
  }
}

// 空状态文案：按"用户刚才在做什么"分流（自定义行业 / 搜关键词 / 普通无结果）。
const emptyHasCustomIndustry = computed(() => {
  const ind = activeFilters.value.industry
  return !!ind && !(filterOptions.value.industry || []).includes(ind)
})
const emptyKeyword = computed(() => searchKeyword.value.trim())
const emptyTitle = computed(() => {
  if (emptyHasCustomIndustry.value) return `没找到「${activeFilters.value.industry}」？`
  if (emptyKeyword.value) return `没有匹配「${emptyKeyword.value}」的职位`
  return '没有找到匹配的职位'
})
const emptyDesc = computed(() => {
  if (emptyHasCustomIndustry.value) {
    return '库里的行业标签来自已采集的岗位，没覆盖到你想要的很正常 —— 你可以自己补一条。'
  }
  if (emptyKeyword.value) {
    const n = globalJobTotal.value
    const head = n != null ? `当前库里有 ${n} 条岗位，` : ''
    return `${head}没有匹配「${emptyKeyword.value}」的 —— 这不代表市场上没有，只代表我们还没采到。`
  }
  return '试试调整筛选条件或搜索关键词'
})
// 点「提交」时预填进投稿面板的词：自定义行业优先，否则用搜索词。
const emptyPrefill = computed(() => {
  if (emptyHasCustomIndustry.value) return activeFilters.value.industry
  return emptyKeyword.value || ''
})

// ==================== T214 P1-6：相关面试题 ====================
// 取岗位 top2 技能，各抽 5 题，合并去重后展示；没匹配到就整块不渲染（不留空态）。
// 竞态：与详情弹窗共用 detailSeq —— 连开两个岗位时，旧岗位的抽题结果不许串进来。
const relatedQuestions = ref([])
const relatedLoading = ref(false)
/** 当前展开答案的题 id（null = 全部收起）；答案走既有 getQuestion 按需取。 */
const expandedQuestionId = ref(null)
const questionDetail = ref(null)
const questionDetailLoading = ref(false)

function resetRelatedQuestions () {
  relatedQuestions.value = []
  relatedLoading.value = false
  expandedQuestionId.value = null
  questionDetail.value = null
  questionDetailLoading.value = false
}

/**
 * 按岗位技能抽题。top2 技能各调一次 /api/question/pick?count=5，
 * 按 id 去重合并（一个技能可能同时命中同一道题）。任一失败都静默跳过 ——
 * 这是详情里的加分块，拿不到不该拖累正文，更不该弹错。
 */
async function loadRelatedQuestions (job, seq) {
  const skills = (job?.skills || []).filter((s) => typeof s === 'string' && s.trim()).slice(0, 2)
  if (!skills.length) return
  relatedLoading.value = true
  try {
    const results = await Promise.all(skills.map((skill) =>
      pickQuestions({ tag: skill.trim(), count: 5 }).catch(() => null)
    ))
    if (seq !== detailSeq) return
    const merged = []
    const seen = new Set()
    for (const res of results) {
      for (const q of (res?.data?.items || [])) {
        if (q.id != null && !seen.has(q.id)) {
          seen.add(q.id)
          merged.push(q)
        }
      }
    }
    relatedQuestions.value = merged
  } finally {
    if (seq === detailSeq) relatedLoading.value = false
  }
}

/** 点题目：展开则按需取答案/选项，再点收起（同一时刻只展开一道）。 */
async function toggleQuestion (q) {
  if (expandedQuestionId.value === q.id) {
    resetQuestionDetail()
    return
  }
  expandedQuestionId.value = q.id
  questionDetail.value = null
  questionDetailLoading.value = true
  try {
    const res = await getQuestion(q.id)
    // 题目可能已被切走：只认当前展开的那道，避免串答案
    if (expandedQuestionId.value !== q.id) return
    questionDetail.value = res?.code === 200 ? res.data
      : { ...q, _error: res?.message || '读取答案失败' }
  } catch (e) {
    if (expandedQuestionId.value !== q.id) return
    questionDetail.value = { ...q, _error: e?.response?.data?.message || '读取答案失败' }
  } finally {
    if (expandedQuestionId.value === q.id) questionDetailLoading.value = false
  }
}

function resetQuestionDetail () {
  expandedQuestionId.value = null
  questionDetail.value = null
  questionDetailLoading.value = false
}

// ==================== T143：详情弹窗的同一类竞态 ====================
// 点开 A 卡片 → 还没回来就点开 B（或者连点两张卡片），B 先回、A 后回 ⇒ 弹窗里显示的是 A，
// 而用户明明最后点的是 B。与列表完全同源的 last-write-wins 问题，只是症状轻一些。
// 处理方式照抄列表：序号裁决 + 取消在途请求。
let detailSeq = 0
let detailAbort = null

async function openDetail(id) {
  const seq = ++detailSeq
  if (detailAbort) detailAbort.abort()
  const controller = new AbortController()
  detailAbort = controller

  showDetail.value = true
  detailLoading.value = true
  selectedJob.value = null
  // T190：弹窗是常驻组件，切岗位时必须把三块的局部状态一起重置 ——
  // 整页是每次 mount 新建不会有这问题，这里不重置会把上一条岗位的「已标注」串过来。
  verification.value = null
  linkCheckVisible.value = false
  reportDialogVisible.value = false
  // T211：切岗位必须清掉上一条的覆盖率与错误态，否则弹窗里会显示"上一个岗位的诊断结果"
  resetDiagnose()
  // T214：相关面试题也是弹窗局部状态，切岗位必须一起清掉
  resetRelatedQuestions()
  reportState.value = {
    reported: false, status: null, remainingToday: 10,
    banned: false, bannedForever: false, bannedUntil: null, message: ''
  }
  document.body.style.overflow = 'hidden'
  try {
    const res = await getJobDetail(id, controller.signal)
    if (seq !== detailSeq) return
    selectedJob.value = res.data
    const jobId = res.data?.id || id
    // 这几块只影响次要区域，不 await：拿不到也不该拖慢正文渲染
    loadDetailVerification(jobId, seq)
    loadReportState(jobId, seq)
    // T214：按岗位 top2 技能抽相关面试题（无技能岗位内部直接跳过）
    loadRelatedQuestions(res.data, seq)
  } catch (e) {
    if (isCanceled(e, controller)) return
    if (seq !== detailSeq) return
    console.error('获取职位详情失败', e)
    showDetail.value = false
    // T190：失败分支原来漏了这一句 —— 弹窗关了但背景滚动仍被锁死（深链 id 不存在时会踩到）
    document.body.style.overflow = ''
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

function closeDetail() {
  showDetail.value = false
  selectedJob.value = null
  resetDiagnose()
  resetRelatedQuestions()
  document.body.style.overflow = ''
  clearOpenQuery()
}

// ==================== T190 ①：整页删除后搬进弹窗的三块 ====================
// 数据来源与整页完全一致：verification 来自 /job/{id}/credibility 的
// companyVerification 段（只读 company_verify_cache，0 次天眼调用）；
// 标注入口的状态 / 提交也沿用整页那三个接口，不改后端。

/** 企业主体核验结论（CompanyVerifyPanel 的 props）。 */
const verification = ref(null)

/** T76 ③：点「先检查这个链接」后才懒挂载 LinkCheckPanel。 */
const linkCheckVisible = ref(false)
function openLinkCheck() {
  linkCheckVisible.value = true
}

/**
 * 读核验缓存。优先复用列表侧悬停预取过的 credibilityCache，避免重复请求；
 * 没有再单独取一次 —— 这个请求同样**不消耗额度**。
 */
async function loadDetailVerification(jobId, seq) {
  const cached = credibilityCache.value[jobId]
  if (cached) {
    if (seq === detailSeq) verification.value = cached.companyVerification || null
    return
  }
  try {
    const res = await getJobCredibility(jobId)
    if (seq === detailSeq) verification.value = res?.data?.companyVerification || null
  } catch {
    if (seq === detailSeq) verification.value = null
  }
}

/** CompanyVerifyPanel 里用户主动点了「用天眼AI核验」后回写，顺手更新列表缓存。 */
function onVerificationUpdated(v) {
  verification.value = v
  const id = selectedJob.value?.id
  if (id) {
    credibilityCache.value[id] = { ...(credibilityCache.value[id] || {}), companyVerification: v }
  }
}

// ---- 标注「这个岗位已下架」：三态文案、弹窗、提交逻辑，逐字搬自整页 ----
const REPORT_REASONS = [
  { value: 'page_unreachable', label: '页面打不开' },
  { value: 'filled', label: '已招满' },
  { value: 'cancelled', label: '职位取消' },
  { value: 'other', label: '其它' }
]

const reportState = ref({
  reported: false,
  status: null,
  remainingToday: 10,
  banned: false,
  bannedForever: false,
  bannedUntil: null,
  message: ''
})
const reportDialogVisible = ref(false)
const reportReason = ref('page_unreachable')
const reportNote = ref('')
const reportSubmitting = ref(false)

/** 按钮文案：三态各说各的，别用一句"标注"糊过去。 */
const reportButtonText = computed(() => {
  if (reportState.value.banned) return '标注功能已被限制'
  if (reportState.value.reported) return '已标注，等待核实'
  return '标注：这个岗位已下架'
})

/** 按钮下方的补充说明（已标注/被封禁时才出现）。 */
const reportHint = computed(() => {
  const s = reportState.value
  if (s.banned) return s.message || '你当前的标注功能已被限制'
  if (s.reported) return `管理员核实前无法重复提交；今天还能标注 ${s.remainingToday} 个岗位`
  return `发现岗位已下架、长期招满或页面打不开时告诉我们（每人每天最多 10 条）`
})

/** 读服务端状态。失败就保持默认值 —— 不猜、不编。 */
async function loadReportState(jobId, seq) {
  try {
    const res = await getMyOfflineReport(jobId)
    if (seq === detailSeq && res?.code === 200 && res.data) {
      reportState.value = { ...reportState.value, ...res.data }
    }
  } catch {
    // 拿不到状态时不显示"已标注"也不显示"被封禁"，保持可点 + 由提交时的后端判定兜底
  }
}

function openReportDialog() {
  const s = reportState.value
  if (s.banned) {
    ElMessage.warning(s.message || '你当前的标注功能已被限制')
    return
  }
  if (s.reported) {
    ElMessage.info(`已标注，等待管理员核实。今天还能标注 ${s.remainingToday} 个岗位`)
    return
  }
  reportReason.value = 'page_unreachable'
  reportNote.value = ''
  reportDialogVisible.value = true
}

async function submitReport() {
  if (reportSubmitting.value) return
  const jobId = selectedJob.value?.id
  const opt = REPORT_REASONS.find((r) => r.value === reportReason.value)
  const note = reportNote.value.trim()
  // 后端只有一个 reason 字段（varchar 100），所以把"下拉选项 + 备注"合成一句中文
  const label = opt ? opt.label : reportReason.value
  const reason = note ? `${label}：${note}` : label

  reportSubmitting.value = true
  try {
    const res = await reportJobOffline(jobId, reason)
    if (res?.code === 200 && res.data) {
      const data = res.data
      reportState.value.reported = true
      reportState.value.status = data.status
      reportState.value.remainingToday = data.remainingToday
      reportDialogVisible.value = false
      ElMessage.success(data.duplicate
        ? '你之前已经标注过这个岗位，正在等管理员核实'
        : '已标注，等待核实')
    } else if (res?.code === 429) {
      reportState.value.remainingToday = 0
      ElMessage.warning(res.message || '今日标注已达上限（10 条），明天再来')
    } else if (res?.code === 403) {
      reportState.value.banned = true
      reportState.value.message = res.message || '你当前的标注功能已被限制'
      reportDialogVisible.value = false
      ElMessage.error(reportState.value.message)
    } else {
      ElMessage.error(res?.message || '标注失败，请稍后再试')
    }
  } catch (e) {
    ElMessage.error(e?.response?.data?.message || '标注失败，请稍后再试')
  } finally {
    reportSubmitting.value = false
  }
}

/** 关闭弹窗时把 ?open= 去掉，避免刷新又自动弹出同一个岗位。 */
function clearOpenQuery() {
  if (route.query.open === undefined) return
  const q = { ...route.query }
  delete q.open
  router.replace({ path: route.path, query: q })
}

// 计算距离发布天数
function daysAgo(dateStr) {
  if (!dateStr) return ''
  const pub = new Date(dateStr)
  const now = new Date()
  const diff = Math.floor((now - pub) / (1000 * 60 * 60 * 24))
  if (diff <= 0) return '今天发布'
  if (diff === 1) return '1天前发布'
  return `${diff}天前发布`
}

// 公司名取前两字做logo
function companyLogo(name) {
  if (!name) return '??'
  return name.slice(0, 2)
}

// ==================== T23/P0：数据新鲜度 ====================
// 三个时间必须分开说，不能混用：
//   publishedAt = 平台发布于（BOSS 上挂出来的时间，可能是一年前的岗位）
//   createdAt   = 首次采集（我们第一次入库）—— T43 起，"数据有多旧"看的是它
//   updatedAt   = 行最后被写入的时间（回填、上下线切换都会刷它）—— 不做新鲜度口径
//     ↑ 为什么不能拿它当"多旧"：入库对重复职位是"已存在则跳过"，重采不会回写这一行，
//       所以 updated_at 永远不会因为"又采到了"而变新；反过来它会被非数据写入刷成当天
//       （S6 回填只改了两个字段，就把 159 行的 updated_at 刷成当天）。
// 卡片上已有的 daysAgo(publishedAt) 不动，这里加的是第二条、且不抢眼。

/** 采集时间文案。days 为 null 时如实说"未知"，不填 0 天。 */
function freshnessText(job) {
  const d = job.freshnessDays
  if (d === null || d === undefined) return '采集时间未知'
  if (d <= 0) return '数据采集于今天'
  if (d === 1) return '数据采集于 1 天前'
  return `数据采集于 ${d} 天前`
}

/**
 * 是否给轻微提示色。
 *
 * <p>只到"轻微"为止 —— 理由与 T19 的中性灰原则一致：数据旧是<b>我们的采集节奏</b>问题，
 * 不是这个岗位有问题。做成红色警告等于把"我们没刷新"的责任拍到招聘方身上。
 */
function isStale(job) {
  const lv = job.freshnessLevel
  return lv === 'STALE' || lv === 'VERY_STALE'
}

// ==================== T204 C9：整页 time-meta 用到的两个 helper ====================
// 逐字搬自已删除的 JobDetail.vue（formatDateTime:57 / freshnessTextOf:64），
// 一行没改。**不要**与上面的 freshnessText() 合并 —— 那是列表卡片的短句
// （「数据采集于 3 天前」），这里是详情的时间行后缀（「3 天前采集」），
// 两处文案当初就是分开写的，合并会静默改掉其中一处的显示文本。
function formatDateTime(v) {
  if (!v) return '未知'
  // 后端返回的是 LocalDateTime，形如 "2026-09-15T15:39:12"
  return String(v).replace('T', ' ').slice(0, 19)
}

/** T43：文案必须说"采集" —— 后端 freshnessDays 记的是采集时间，说成"更新"就是撒谎。 */
function freshnessTextOf(j) {
  const d = j?.freshnessDays
  if (d === null || d === undefined) return ''
  if (d <= 0) return '今天采集'
  return `${d} 天前采集`
}

/** 来源标签文案。T23/P3：智联接入后这里会显示"智联"。 */
// T190 ⑤：sourceLabel 已收进 utils/jobDisplay.js（顶部 import），文案与兜底逐字未改。

// ==================== T19：招聘方身份与岗位可信度 ====================

/** 可信度等级 -> 徽标配色。L1 绿 -> L5 红，与"越靠后越要留意"的直觉一致。 */
// T190 ⑤：credibilityClass 已收进 utils/jobDisplay.js（顶部 import），逐字未改。

/**
 * 徽标上的悬浮说明。
 *
 * <p>列表接口只返回等级不返回信号清单（避免每条岗位都带上十几条信号把响应撑大），
 * 所以这里在**鼠标移上去时**才去拉单条报告，并按 jobId 缓存 ——
 * 既不拖慢列表，又能让用户悬停即看到"为什么是这个等级"。
 */
const credibilityCache = ref({})
const credibilityLoading = ref({})

async function loadCredibility(jobId) {
  if (!jobId || credibilityCache.value[jobId] || credibilityLoading.value[jobId]) return
  credibilityLoading.value[jobId] = true
  try {
    const res = await getJobCredibility(jobId)
    credibilityCache.value[jobId] = res.data
  } catch (e) {
    // 拿不到就只显示等级，不让徽标变成报错入口
    credibilityCache.value[jobId] = null
  } finally {
    credibilityLoading.value[jobId] = false
  }
}

/** 悬浮框里的信号摘要（最多 3 条，完整的在点开详情里看）。 */
function credibilityTip(job) {
  const report = credibilityCache.value[job.id]
  const head = `${job.employerTypeLabel || '未识别'} · ${job.credibilityLevel || '-'}`
  if (!report) return head + '（信号加载中…）'
  const negatives = (report.signals || []).filter(s => s.delta < 0)
  const body = negatives.length
    ? negatives.slice(0, 3).map(s => s.codeLabel).join('、') +
      (negatives.length > 3 ? ` 等 ${negatives.length} 条` : '')
    : '未命中任何负面信号'

  // T71 §F：顺带把**企业核验结论**也放进这条悬浮提示里。
  // 用的是同一次懒加载拿到的报告（/job/{id}/credibility 的返回里本来就带
  // companyVerification 段），**不新增任何请求**。
  //
  // ⚠️ 为什么不做成列表卡片上的常显徽标：一页 10 条岗位 ⇒ 常显就要 10 次
  // /credibility 请求。而"页面级请求数"恰恰是本单 §A 刚以"服务器负担"为由
  // 收掉游客放行的原因 —— 为了一个徽标每页多打 10 发，方向是反的。
  // 所以列表侧走"悬停即见"（复用已有懒加载，边际成本 0），常显徽标放在详情页。
  const cv = report.companyVerification
  const verifyLine = cv?.status
    ? `企业核验：${cv.statusLabel}${cv.matchedName ? '（' + cv.matchedName + '）' : ''}`
    : ''
  return [head + '：' + body, verifyLine].filter(Boolean).join('\n')
}

// 公司配色 - 基于公司名
function companyColor(name) {
  if (!name) return '#6366f1'
  const colors = ['#f97316', '#6366f1', '#07c160', '#1677ff', '#e1251b', '#00b8ff', '#ff2442', '#fe2c55']
  let hash = 0
  for (let i = 0; i < name.length; i++) hash = name.charCodeAt(i) + ((hash << 5) - hash)
  return colors[Math.abs(hash) % colors.length]
}

/** T121/C：跨过 768px 断点时重判一次 —— 进入窄屏就收起。 */
let narrowMq = null
const onNarrowChange = (e) => {
  isNarrow.value = e.matches
  // 进窄屏强制收起，但**不写存储**：桌面端记住的偏好要原样留着，
  // 用户下次在电脑上打开还是他上次的样子。
  if (e.matches) filtersExpanded.value = false
}

onMounted(() => {
  if (route.query.q) searchKeyword.value = route.query.q
  // T191：刷新 / 分享链接进来时把三级地区与时间从 URL 还原，
  // 必须放在 fetchJobs 之前，否则第一次请求发的还是无筛选条件。
  applyUrlFilters()
  fetchFilterOptions()
  fetchJobs()
  // T190 ②：旧链接 /seeker/jobs/:id 已被重定向成 /seeker/jobs?open=<id>，
  // 这里自动弹出对应岗位（弹窗自己取详情，不依赖列表数据是否回来）。
  if (route.query.open) openDetail(route.query.open)
  // T91 任务3：开局就带条件（首页带 ?q= 跳过来等）才需要单独求总数；
  // 无筛选时 fetchJobs 已经顺手把 total 写进 globalJobTotal 了。
  if (hasAnyFilter()) fetchGlobalTotal()

  // T121/C：默认收起。只有"桌面端 + 上次是展开的"才恢复展开态。
  narrowMq = window.matchMedia(NARROW_MQ)
  isNarrow.value = narrowMq.matches
  filtersExpanded.value = narrowMq.matches ? false : readStoredExpand()
  narrowMq.addEventListener('change', onNarrowChange)
})

onBeforeUnmount(() => {
  if (narrowMq) narrowMq.removeEventListener('change', onNarrowChange)
  // T143：离页时把在途请求一起取消 —— 组件都卸载了，迟到的响应再写 ref 只是白做功。
  // 这里不涉及"谁对不对"的判定，纯粹是收尾，所以直接 abort 即可，不用走序号。
  if (listAbort) listAbort.abort()
  if (detailAbort) detailAbort.abort()
})
</script>

<template>
  <div class="job-list-page">
    <!-- Page Header -->
    <section class="page-header">
      <div class="container">
        <div class="page-header__content">
          <h1 class="page-title">探索职位</h1>
          <p class="page-subtitle">找到最适合自己的机会</p>
        </div>
      </div>
    </section>

    <!-- Search & Filter -->
    <section class="filter-section">
      <div class="container">
        <div class="filter-bar">
          <!-- Search -->
          <div class="search-wrap">
            <!-- T201：搜索范围。默认「全文」= 改造前的三字段 OR，结果集一条不少；
                 选「标题」才是用户主动收紧范围。本单不做"默认删结果"。 -->
            <el-select
              v-model="searchScope"
              class="search-scope"
              size="large"
              placeholder="搜索范围"
              @change="handleScopeChange"
            >
              <el-option label="全文" value="all" />
              <el-option label="标题" value="title" />
              <el-option label="标题+公司" value="title_company" />
            </el-select>
            <el-input
              v-model="searchKeyword"
              placeholder="搜索职位、公司或技能..."
              size="large"
              class="search-input"
              clearable
              @keyup.enter="handleSearch"
              @clear="handleClear"
            >
              <template #prefix>
                <el-icon><Search /></el-icon>
              </template>
              <template #append>
                <el-button type="primary" @click="handleSearch">搜索</el-button>
              </template>
            </el-input>
          </div>

          <!-- Filter Tags -->
          <div class="filter-tags">
            <!-- T121/C：折叠摘要行。
                 收起时只留这一行：已选条件（每个都可单独 ×）+「共 N 个筛选」+「展开筛选」。
                 有已选条件时**必须**把它显示出来 —— 收起了却看不见自己选了什么，
                 用户只能靠猜列表为什么变短了。 -->
            <div class="filter-summary">
              <template v-if="!filtersExpanded">
                <span class="filter-label">筛选：</span>
                <button
                  v-for="chip in activeFilterChips"
                  :key="chip.key"
                  class="filter-chip"
                  :title="'取消：' + chip.groupLabel + ' ' + chip.label"
                  @click="removeFilterChip(chip)"
                ><span class="filter-chip__k">{{ chip.groupLabel }}</span>{{ chip.label }}<span class="filter-chip__x">×</span></button>
                <button
                  v-if="activeFilterChips.length"
                  class="clear-btn clear-btn--inline"
                  @click="clearAll"
                >清空</button>
                <span v-else class="filter-summary__hint">未选择条件</span>
              </template>
              <span class="filter-summary__count">共 {{ filterGroupTotal }} 个筛选</span>
              <button
                class="filter-summary__toggle"
                :aria-expanded="filtersExpanded ? 'true' : 'false'"
                @click="toggleFilters"
              >{{ filtersExpanded ? '收起筛选 ▴' : '展开筛选 ▾' }}</button>
            </div>
            <div v-show="filtersExpanded" class="filter-body">
              <!-- 行业 / 公司规模 两组加了 v-if：库里存量 159 行这两列还是 NULL
                   （新采集覆盖前接口返回空数组），不判 length 会多出两条空标签栏 -->
              <div v-if="filterOptions.industry?.length" class="filter-group">
                <span class="filter-group__title">行业</span>
                <button
                  v-for="ind in visibleOptions('industry')"
                  :key="ind"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.industry === ind }"
                  @click="setFilter('industry', ind)"
                >{{ ind }}</button>
                <!-- T68/§C：行业 77 个标签，收起态只铺前 12 个（选中的那个始终可见）。
                     展开开关刻意不用 .filter-tag 的 class —— 验收判据量的是
                     "每个 .filter-group 的末个 .filter-tag 右边界"，把开关混进去
                     会让那条判据指向一个根本不是标签的元素。 -->
                <button
                  v-if="filterOptions.industry.length > COLLAPSE_LIMIT"
                  class="filter-toggle"
                  @click="toggleGroup('industry')"
                >{{ expandedGroups.industry ? '收起 ▴' : `更多 ${collapsedCount('industry')} ▾` }}</button>
                <input
                  v-model="filterInput.industry"
                  class="filter-input"
                  placeholder="自定义..."
                  @keyup.enter="applyCustomFilter('industry')"
                />
              </div>

              <!-- T192：官方行政区划三级（省 → 地级市 → 区县）。
                   显示源只有 utils/officialRegions.js；DB 原值（filterOptions.city /
                   districtsByCity）只用于计数与映射，不再当标签文字渲染。
                   未选省：市行只给一句引导，下方单独一行「热门」Top10 官方地级市。
                   旧接口字段与 T191 的 URL 同步、时间筛选一个没动。 -->
              <div v-if="provinceOptions.length" class="filter-group filter-group--region">
                <span class="filter-group__title">地区</span>

                <!-- 第一行：省。34 个横向滚动（标签文字与 T191 逐字一致，不挂数字）。 -->
                <div class="region-row region-row--province">
                  <span class="region-row__label">省</span>
                  <button
                    class="filter-tag"
                    :class="{ 'filter-tag--active': !activeFilters.province }"
                    @click="pickProvince('')"
                  >全部地区</button>
                  <button
                    v-for="p in provinceOptions"
                    :key="p.name"
                    class="filter-tag"
                    :class="{ 'filter-tag--active': activeFilters.province === p.name }"
                    @click="pickProvince(p.name)"
                  >{{ p.name }}</button>
                </div>

                <!-- 第二行：市。选省 = 该省官方地级市 ∩ DB，带岗位数；
                     未选省 = 不铺任何 DB 原值，只给一句引导（工单截图 1 的 DOM 断言）。 -->
                <div class="region-row region-row--city">
                  <span class="region-row__label">市</span>
                  <template v-if="activeFilters.province">
                    <button
                      v-for="c in provinceCityOptions"
                      :key="c.name"
                      class="filter-tag"
                      :class="{ 'filter-tag--active': activeFilters.city === c.name }"
                      @click="pickCity(c.name)"
                    >{{ c.name }} <span class="filter-tag__count">{{ c.count }}</span></button>
                    <span v-if="!provinceCityOptions.length" class="region-row__empty">
                      该省暂无在招岗位
                    </span>
                  </template>
                  <span v-else class="region-row__hint">先选省份，或点下方热门城市</span>
                </div>

                <!-- 第三行：区。官方区县 ∩ DB，官方名 + 数字。
                     value 仍是 DB 原值（广州天河区），后端 districtPrefix 去后缀后
                     一条 LIKE 覆盖「广州天河 / 广州天河区」两种写法 = 97 条。 -->
                <div v-if="activeFilters.city && districtOptions.length" class="region-row region-row--district">
                  <span class="region-row__label">区</span>
                  <button
                    v-for="d in districtOptions"
                    :key="d.value"
                    class="filter-tag filter-tag--sub"
                    :class="{ 'filter-tag--active': activeFilters.district === d.value }"
                    @click="pickDistrict(d.value)"
                  >{{ d.name }} <span class="filter-tag__count">{{ d.count }}</span></button>
                </div>

                <!-- 未选省时的热门 Top10：单独一行，不混进「市」行。
                     标签全是官方地级市短名，绝不会出现 区/县/新区/开发区。 -->
                <div v-if="!activeFilters.province" class="region-row region-row--hot">
                  <span class="region-row__label">热门</span>
                  <button
                    v-for="h in hotCityOptions"
                    :key="`${h.province}-${h.city}`"
                    class="filter-tag"
                    @click="pickHotCity(h)"
                  >{{ h.city }} <span class="filter-tag__count">{{ h.count }}</span></button>
                </div>

                <input
                  v-model="filterInput.city"
                  class="filter-input"
                  placeholder="自定义城市..."
                  @keyup.enter="applyCustomFilter('city')"
                />
              </div>

              <div class="filter-group">
                <span class="filter-group__title">经验</span>
                <button
                  v-for="exp in filterOptions.experience"
                  :key="exp"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.experience === exp }"
                  @click="setFilter('experience', exp)"
                >{{ exp }}</button>
                <input
                  v-model="filterInput.experience"
                  class="filter-input"
                  placeholder="自定义..."
                  @keyup.enter="applyCustomFilter('experience')"
                />
              </div>

              <!-- T134：薪资筛选（经验之后、学历之前，符合"岗位条件"的阅读顺序） -->
              <div class="filter-group">
                <span class="filter-group__title">薪资</span>
                <button
                  v-for="sal in filterOptions.salary"
                  :key="sal"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.salary === sal }"
                  @click="setFilter('salary', sal)"
                >{{ sal }}</button>
              </div>

              <div class="filter-group">
                <span class="filter-group__title">学历</span>
                <button
                  v-for="edu in filterOptions.education"
                  :key="edu"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.education === edu }"
                  @click="setFilter('education', edu)"
                >{{ edu }}</button>
                <input
                  v-model="filterInput.education"
                  class="filter-input"
                  placeholder="自定义..."
                  @keyup.enter="applyCustomFilter('education')"
                />
              </div>

              <div v-if="filterOptions.companyScale?.length" class="filter-group">
                <span class="filter-group__title">公司规模</span>
                <button
                  v-for="scale in filterOptions.companyScale"
                  :key="scale"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.companyScale === scale }"
                  @click="setFilter('companyScale', scale)"
                >{{ scale }}</button>
                <input
                  v-model="filterInput.companyScale"
                  class="filter-input"
                  placeholder="自定义..."
                  @keyup.enter="applyCustomFilter('companyScale')"
                />
              </div>

              <!-- T19：招聘方身份 / 可信度 两组追加在既有 5 组之后。
                   顺序不动（行业→城市→经验→学历→公司规模是用户认可过的顺序），
                   新增的两组只能排在后面。 -->
              <div v-if="filterOptions.employerType?.length" class="filter-group">
                <span class="filter-group__title">招聘方身份</span>
                <button
                  v-for="type in filterOptions.employerType"
                  :key="type"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.employerType === type }"
                  @click="setFilter('employerType', type)"
                >{{ type }}</button>
              </div>

              <div v-if="filterOptions.credibilityLevel?.length" class="filter-group">
                <span class="filter-group__title">可信度</span>
                <button
                  v-for="lv in filterOptions.credibilityLevel"
                  :key="lv"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.credibilityLevel === lv }"
                  @click="setFilter('credibilityLevel', lv)"
                >{{ lv }}</button>
                <!-- T104：L1–L5 是什么意思。标签本身只有四个字母，用户没有解释入口。 -->
                <CredibilityLegend variant="link" />
              </div>

              <!-- T23/P3：来源。T17 时因只有 boss 一个值被去掉，智联接入后重新有意义。
                   注意：在真实采到智联数据之前，这个数组仍只有 ["boss"] 一项。 -->
              <div v-if="filterOptions.source?.length" class="filter-group">
                <span class="filter-group__title">来源</span>
                <button
                  v-for="src in filterOptions.source"
                  :key="src"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.source === src }"
                  @click="setFilter('source', src)"
                >{{ sourceLabel(src) || src }}</button>
              </div>

              <!-- T191：按平台发布时间筛选。放在筛选条末尾，
                   文案与悬停说明都写清口径（published_at，不是采集/更新时间）。 -->
              <div class="filter-group">
                <span class="filter-group__title">发布时间</span>
                <button
                  v-for="opt in TIME_FILTER_OPTIONS"
                  :key="opt.value"
                  class="filter-tag"
                  :class="{ 'filter-tag--active': activeFilters.publishedWithinDays === opt.value }"
                  :title="TIME_FILTER_TIP"
                  @click="pickTime(opt.value)"
                >{{ opt.label }}</button>
                <span class="filter-time-note" :title="TIME_FILTER_TIP">按平台发布时间</span>
              </div>

              <button
                v-if="activeFilterCount > 0"
                class="clear-btn"
                @click="clearAll"
              >清除筛选</button>
            </div>
          </div>
        </div>

        <!-- 收起态不显示：摘要行已有「共 N 个筛选」，两个数并排会让人分不清 -->
        <div v-if="activeFilterCount > 0 && filtersExpanded" class="result-meta">
          <span class="filter-badge">{{ activeFilterCount }} 个筛选</span>
        </div>
      </div>
    </section>

    <!-- Job List -->
    <section class="job-list-section">
      <div class="container">
        <!-- T201：相关性统计 + 可选筛选。
             这两个数字是「岗位条数（行口径）」，不是分页 total（T117 聚合后的卡片数）；
             默认不勾 = 一条结果都不删，只是把标题命中的排在前面。 -->
        <div v-if="searchKeyword.trim()" class="relevance-bar">
          <span class="relevance-bar__stat">
            标题命中 <b>{{ titleHitCount }}</b> 条 · 仅内容命中 <b>{{ contentOnlyCount }}</b> 条
          </span>
          <el-checkbox
            v-model="onlyTitleMatch"
            class="relevance-bar__switch"
            @change="handleOnlyTitleChange"
          >只看标题命中</el-checkbox>
        </div>
        <!-- Loading：T91 任务2 骨架屏。
             原来是「转圈 + 加载中...」——列表区高度瞬间塌成一小块，数据回来又撑开，
             整页抖一下。骨架屏用跟卡片一样的网格占位，高度不跳。 -->
        <div v-if="loading" class="job-grid" aria-busy="true">
          <div v-for="n in 4" :key="n" class="skeleton-card">
            <div class="skeleton-card__header">
              <div class="skeleton-block skeleton-logo"></div>
              <div class="skeleton-card__metaLines">
                <div class="skeleton-block skeleton-line" style="width: 40%"></div>
                <div class="skeleton-block skeleton-line" style="width: 25%"></div>
              </div>
            </div>
            <div class="skeleton-block skeleton-line skeleton-line--title"></div>
            <div class="skeleton-block skeleton-line" style="width: 55%"></div>
            <div class="skeleton-block skeleton-line" style="width: 35%"></div>
            <div class="skeleton-card__tags">
              <div class="skeleton-block skeleton-tag"></div>
              <div class="skeleton-block skeleton-tag"></div>
            </div>
          </div>
        </div>

        <!-- 错误态：T91 任务2 —— 只有"请求没拿到"才走这里，和空态彻底分开 -->
        <div v-else-if="loadError" class="load-error-state">
          <div class="empty-state__icon">
            <svg width="64" height="64" viewBox="0 0 64 64" fill="none">
              <circle cx="32" cy="32" r="30" stroke="#fecaca" stroke-width="2"/>
              <path d="M32 20v16M32 42h.01" stroke="#ef4444" stroke-width="2.5" stroke-linecap="round"/>
            </svg>
          </div>
          <h3 class="empty-state__title">岗位列表加载失败</h3>
          <p class="empty-state__desc">{{ loadError }}</p>
          <div class="empty-state__actions">
            <button class="empty-state__btn empty-state__btn--primary" @click="fetchJobs">↻ 重试</button>
          </div>
        </div>

        <!-- Job Grid -->
        <div v-else class="job-grid">
          <!-- 卡片默认全部展示：不按可信度隐藏任何一条。
               隐藏 L4/L5 等于替用户做决定，而我们的分级只是信号提示。 -->
          <article
            v-for="job in jobs"
            :key="job.id"
            class="job-card"
            @click="openDetail(job.id)"
          >
            <!-- Card Header -->
            <div class="job-card__header">
              <div
                class="job-card__logo"
                :style="{ background: companyColor(job.companyName) }"
              >{{ companyLogo(job.companyName) }}</div>
              <div class="job-card__meta">
                <div class="job-card__badges">
                  <el-tooltip
                    v-if="job.employerTypeLabel"
                    :content="credibilityTip(job)"
                    placement="top"
                    @show="loadCredibility(job.id)"
                  >
                    <span class="employer-tag">{{ job.employerTypeLabel }}</span>
                  </el-tooltip>
                  <el-tooltip
                    v-if="job.credibilityLevel"
                    :content="credibilityTip(job)"
                    placement="top"
                    @show="loadCredibility(job.id)"
                  >
                    <span :class="credibilityClass(job.credibilityLevel)">{{ job.credibilityLevel }}</span>
                  </el-tooltip>
                </div>
                <div class="job-card__posted">
                  <el-icon><Clock /></el-icon>
                  {{ daysAgo(job.publishedAt) }}
                </div>
                <!-- T23/P0：第二条时间 —— 我们什么时候采的/更新过。
                     刻意做成不抢眼的小字：它是"数据有多新"的说明，不是岗位的属性。 -->
                <div class="job-card__freshness" :class="{ 'job-card__freshness--stale': isStale(job) }">
                  {{ freshnessText(job) }}
                </div>
                <span v-if="sourceLabel(job.source)" class="source-tag">{{ sourceLabel(job.source) }}</span>
              </div>
            </div>

            <!-- Card Body -->
            <div class="job-card__body">
              <h3 class="job-card__title">{{ job.title }}</h3>
              <div class="job-card__company">{{ job.companyName }}</div>
              <div class="job-card__salary">
                <el-icon><Money /></el-icon>
                {{ job.salaryRange }}
              </div>
            </div>

            <!-- Card Tags -->
            <!-- T91 任务2：文字单独包一层 —— inline-flex 里的文字是匿名 flex item，
                 直接在 .job-tag 上写 text-overflow 是无效的（不会出省略号）。 -->
            <div class="job-card__tags">
              <span class="job-tag job-tag--location">
                <el-icon><Location /></el-icon><span class="job-tag__text">{{ job.city }}</span>
              </span>
              <span v-if="job.experienceRequired" class="job-tag job-tag--type">
                <el-icon><Briefcase /></el-icon><span class="job-tag__text">{{ job.experienceRequired }}</span>
              </span>
              <span v-if="job.educationRequired" class="job-tag job-tag--industry">
                <span class="job-tag__text">{{ job.educationRequired }}</span>
              </span>
            </div>

            <!-- Card Footer -->
            <div class="job-card__footer">
              <div class="job-card__skillTags">
                <span
                  v-for="tag in (job.skills || []).slice(0, 4)"
                  :key="tag"
                  class="skill-tag"
                >{{ tag }}</span>
              </div>
              <!-- T117：聚合提示放在箭头左边（卡片右下角）。它是"这张卡背后还有几条"的注解，
                   位置放在这里而不是标题区：用户先看岗位本身，再看"还有几条一样的"。
                   两种提示互不排斥（既可能同城有重复、又可能别的城市也在招）。 -->
              <div class="job-card__footerTail">
                <div
                  v-if="(job.groupCount || 1) > 1 || job.otherCityCount > 0"
                  class="job-card__agg"
                >
                  <button
                    v-if="(job.groupCount || 1) > 1"
                    type="button"
                    class="agg-hint"
                    :class="{ 'agg-hint--open': expandedIds.has(job.id) }"
                    @click.stop="toggleDuplicates(job.id)"
                  >
                    同城还有 {{ job.groupCount - 1 }} 条相同岗位
                    <span class="agg-hint__caret">▾</span>
                  </button>
                  <button
                    v-if="job.otherCityCount > 0"
                    type="button"
                    class="agg-hint"
                    @click.stop="goOtherCities(job)"
                  >
                    另有 {{ job.otherCityCount }} 个城市也在招
                  </button>
                </div>
                <span class="job-card__arrow">
                  <ArrowRight />
                </span>
              </div>
            </div>

            <!-- T117：展开区 —— 同城被合并掉的那几条。
                 @click.stop 放在容器上：整卡点了会进详情，在展开区里点空白处不该跳走。
                 每一行单独可点，进的是那一行自己的详情（不是代表行）。 -->
            <div
              v-if="expandedIds.has(job.id) && (job.duplicates || []).length"
              class="job-card__dups"
              @click.stop
            >
              <div class="dups-title">同城的其它 {{ job.duplicates.length }} 条</div>
              <div
                v-for="dup in job.duplicates"
                :key="dup.id"
                class="dup-row"
                @click="openDetail(dup.id)"
              >
                <span class="dup-row__source">{{ sourceLabel(dup.source) || dup.source }}</span>
                <span class="dup-row__city">{{ dup.city }}</span>
                <span class="dup-row__salary">{{ dup.salaryRange || '薪资面议' }}</span>
                <span class="dup-row__time">{{ daysAgo(dup.publishedAt) }}</span>
              </div>
            </div>
          </article>
        </div>

        <!-- Pagination -->
        <div v-if="total > pageSize" class="pagination-wrap">
          <el-pagination
            v-model:current-page="currentPage"
            :page-size="pageSize"
            :total="total"
            layout="prev, pager, next"
            background
            @current-change="handlePageChange"
          />
        </div>

        <!-- Empty State（T86-P1：碰壁处出口 —— 两条自己补数据的路）
             T91 任务2：加 !loadError —— 请求失败时不能落到这里，
             否则"后端没起"会被显示成"没有找到匹配的职位"。 -->
        <div v-if="!loading && !loadError && jobs.length === 0" class="empty-state">
          <div class="empty-state__icon">
            <svg width="64" height="64" viewBox="0 0 64 64" fill="none">
              <circle cx="32" cy="32" r="30" stroke="#e7e5e4" stroke-width="2"/>
              <path d="M24 28h16M24 36h10" stroke="#d6d3d1" stroke-width="2" stroke-linecap="round"/>
            </svg>
          </div>
          <h3 class="empty-state__title">{{ emptyTitle }}</h3>
          <p class="empty-state__desc">{{ emptyDesc }}</p>
          <div class="empty-state__actions">
            <button class="empty-state__btn empty-state__btn--primary" @click="openSubmit(emptyPrefill)">＋ 提交这个岗位或行业</button>
            <button class="empty-state__btn" @click="goTools">↓ 下载采集工具，自己采</button>
          </div>
          <button class="empty-state__link" @click="clearAll">清除筛选 / 重置搜索</button>
        </div>
      </div>
    </section>

    <!-- Job Detail Modal -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="showDetail" class="detail-overlay" @click.self="closeDetail">
          <div class="detail-panel">
            <button class="detail-close" @click="closeDetail">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>

            <!-- T190 ④：骨架屏。点卡片瞬间就有内容占位，不再等请求回来才出现一块转圈。 -->
            <div v-if="detailLoading" class="detail-body detail-skeleton" aria-busy="true">
              <div class="skeleton-block detail-skeleton__logo"></div>
              <div class="skeleton-block detail-skeleton__title"></div>
              <div class="skeleton-block detail-skeleton__company"></div>
              <div class="skeleton-block detail-skeleton__tags"></div>
              <div class="skeleton-block detail-skeleton__btn"></div>
              <div class="skeleton-block detail-skeleton__line"></div>
              <div class="skeleton-block detail-skeleton__line detail-skeleton__line--short"></div>
            </div>

            <template v-if="selectedJob && !detailLoading">
              <div class="detail-header">
                <div
                  class="detail-company-logo"
                  :style="{ background: companyColor(selectedJob.companyName) }"
                >{{ companyLogo(selectedJob.companyName) }}</div>
                <div class="detail-header-info">
                  <h2 class="detail-title">{{ selectedJob.title }}</h2>
                  <div class="detail-company-name">{{ selectedJob.companyName }}</div>
                </div>
              </div>

              <div class="detail-body">
                <section class="detail-section">
                  <div class="detail-info-row">
                    <span class="detail-salary">
                      <el-icon><Money /></el-icon> {{ selectedJob.salaryRange }}
                    </span>
                    <span class="detail-info-item">
                      <el-icon><Location /></el-icon> {{ selectedJob.city }}
                    </span>
                    <span v-if="selectedJob.experienceRequired" class="detail-info-item">
                      <el-icon><Briefcase /></el-icon> {{ selectedJob.experienceRequired }}
                    </span>
                  </div>
                  <div v-if="selectedJob.educationRequired" class="detail-info-row">
                    <span class="detail-info-item detail-edu">{{ selectedJob.educationRequired }}</span>
                  </div>
                </section>

                <!-- T204 C9 ①：整页的 detail-badges 搬进来 —— 可信度徽标 + 「L1–L5 是什么意思」
                     图例入口 + 来源标签。数据和样式与已删整页逐字相同。
                     employer-tag 没搬：弹窗下面已有独立的「招聘方身份」小节展示同一个值，
                     再放一处等于同屏重复同一句话，不是"搬内容"而是"内容翻倍"。 -->
                <div class="detail-badges">
                  <span v-if="selectedJob.credibilityLevel" :class="credibilityClass(selectedJob.credibilityLevel)">
                    {{ selectedJob.credibilityLevel }} {{ selectedJob.credibilityLabel }}
                  </span>
                  <CredibilityLegend v-if="selectedJob.credibilityLevel" variant="icon" />
                  <span v-if="sourceLabel(selectedJob.source)" class="source-tag">{{ sourceLabel(selectedJob.source) }}</span>
                </div>

                <!-- T204 C9 ②：整页的 time-meta 搬进来。三个时间各归各位、不许混用：
                     平台发布于 = BOSS 上挂出来的时间；首次采集 = 我们第一次入库（新鲜度口径）；
                     最近更新 = 这一行最后被写入的时间（回填/上下线都会刷它，不承担新鲜度口径）。 -->
                <dl class="time-meta">
                  <div class="time-meta__row">
                    <dt>平台发布于</dt>
                    <dd>{{ formatDateTime(selectedJob.publishedAt) }}</dd>
                  </div>
                  <div class="time-meta__row">
                    <dt>首次采集</dt>
                    <dd>
                      {{ formatDateTime(selectedJob.createdAt) }}
                      <span v-if="freshnessTextOf(selectedJob)" class="time-meta__fresh"
                            :class="{ 'time-meta__fresh--stale': isStale(selectedJob) }">
                        · {{ freshnessTextOf(selectedJob) }}
                      </span>
                    </dd>
                  </div>
                  <div class="time-meta__row">
                    <dt>最近更新</dt>
                    <dd>{{ formatDateTime(selectedJob.updatedAt) }}</dd>
                  </div>
                </dl>

                <!-- T85 追加（2026-10-17）：弹窗补「去官网投递」。
                     T190：整页 JobDetail.vue 已删除，卡片弹窗是唯一实现；
                     数据不用另取：selectedJob 就是 JobDetailResponse（含 sourceUrl）。 -->
                <div v-if="selectedJob.sourceUrl" class="detail-apply-row">
                  <a class="detail-apply-btn" :href="selectedJob.sourceUrl" target="_blank" rel="noopener noreferrer">
                    ↗ 去官网投递
                  </a>
                  <!-- T190 ①：整页的「先检查这个链接」搬进弹窗（与整页同一个组件、同一个 url） -->
                  <button class="linkcheck-btn" @click="openLinkCheck">
                    <el-icon><Search /></el-icon> 先检查这个链接
                  </button>
                  <span class="detail-apply-note">
                    该岗位来自 {{ sourceFullLabel(selectedJob.source) }}，投递在对方官网完成
                  </span>
                </div>
                <div v-else class="detail-apply-row">
                  <span class="detail-apply-note detail-apply-note--muted">该岗位未提供官网链接，无法一键跳转投递</span>
                </div>
                <JobPlanActions :job-id="selectedJob.id" :job-url="selectedJob.sourceUrl" />
                <LinkCheckPanel v-if="linkCheckVisible && selectedJob.sourceUrl"
                                :url="selectedJob.sourceUrl" auto-check />

                <!-- T211：简历诊断（JD 覆盖率）。
                     放在「去官网投递」下面而不是弹窗顶部：它不是投递的必要步骤，
                     抢了顶部就等于把"看看我差什么"当成了主行动。
                     三种结论在界面上必须能区分：算不出来（no_job_skill）/ 0 分 / 有覆盖率。 -->
                <section class="detail-section diagnose">
                  <h4 class="detail-section__title">简历诊断</h4>
                  <div class="diagnose__bar">
                    <ResumePicker v-model="diagnoseResumeId" size="small" placeholder="选择一份已解析的简历" />
                    <button
                      class="diagnose__btn"
                      :disabled="!diagnoseResumeId || diagnoseLoading"
                      @click="runDiagnose"
                    >{{ diagnoseLoading ? '诊断中…' : '诊断我的简历' }}</button>
                  </div>
                  <p v-if="!diagnoseResumeId" class="diagnose__hint">
                    还没有可用简历：先在「简历上传」里传一份并等解析完成，再回来诊断。
                  </p>

                  <div v-if="diagnoseLoading" class="diagnose__loading" aria-busy="true">
                    正在按岗位技能逐项比对…
                  </div>

                  <div v-if="diagnoseError && !diagnoseLoading" class="diagnose__error">
                    <span>{{ diagnoseError }}</span>
                    <button class="diagnose__retry" @click="runDiagnose">重试</button>
                  </div>

                  <template v-if="diagnoseResult && !diagnoseLoading">
                    <!-- ① 岗位没有技能标签：覆盖率算不出来（不是 0 分） -->
                    <p v-if="diagnoseResult.reason === 'no_job_skill'" class="diagnose__nojob">
                      该岗位缺少技能信息，无法诊断。换一个带技能标签的岗位试试。
                    </p>
                    <template v-else>
                      <div class="diagnose__coverage">
                        <div class="diagnose__coverage-head">
                          <span class="diagnose__coverage-label">岗位技能覆盖率</span>
                          <span class="diagnose__coverage-value">{{ diagnosePercent }}%</span>
                        </div>
                        <div class="diagnose__progress" role="progressbar"
                             :aria-valuenow="diagnosePercent" aria-valuemin="0" aria-valuemax="100">
                          <div class="diagnose__progress-fill" :style="{ width: (diagnosePercent || 0) + '%' }"></div>
                        </div>
                        <div class="diagnose__coverage-meta">
                          命中 {{ (diagnoseResult.hitSkills || []).length }} 项 ·
                          缺 {{ (diagnoseResult.missingSkills || []).length }} 项
                        </div>
                      </div>

                      <div v-if="(diagnoseResult.hitSkills || []).length" class="diagnose__group">
                        <div class="diagnose__group-title diagnose__group-title--hit">
                          已命中 {{ diagnoseResult.hitSkills.length }} 项
                        </div>
                        <div class="diagnose__chips">
                          <span
                            v-for="s in diagnoseResult.hitSkills"
                            :key="'hit-' + s.id"
                            class="diagnose__chip diagnose__chip--hit"
                            :title="'岗位权重 ' + s.weight"
                          >{{ s.name }}</span>
                        </div>
                      </div>

                      <div v-if="(diagnoseResult.missingSkills || []).length" class="diagnose__group">
                        <div class="diagnose__group-title diagnose__group-title--miss">
                          缺 {{ diagnoseResult.missingSkills.length }} 项
                        </div>
                        <div class="diagnose__chips">
                          <span
                            v-for="s in diagnoseResult.missingSkills"
                            :key="'miss-' + s.id"
                            class="diagnose__chip diagnose__chip--miss"
                            :title="'岗位权重 ' + s.weight"
                          >{{ s.name }}</span>
                        </div>
                      </div>

                      <!-- 建议区：后端没给 advice 就整块不出现（v1 不调模型，通常为空） -->
                      <ul v-if="diagnoseAdvice.length" class="diagnose__advice">
                        <li v-for="(line, i) in diagnoseAdvice" :key="i">{{ line }}</li>
                      </ul>
                    </template>

                    <p class="diagnose__disclaimer">{{ diagnoseResult.disclaimer }}</p>
                  </template>
                </section>

                <!-- T214 P1-6：相关面试题（top2 技能抽题）。没匹配到就整块不渲染，不留空态 -->
                <section v-if="relatedQuestions.length" class="detail-section related-questions">
                  <h4 class="detail-section__title">
                    相关面试题
                    <span class="related-questions__hint">根据该岗位技能抽取 · 点击展开答案</span>
                  </h4>
                  <div class="rq-list">
                    <div v-for="q in relatedQuestions" :key="q.id" class="rq-item">
                      <button class="rq-q" @click="toggleQuestion(q)">
                        <span class="rq-q__mark">{{ expandedQuestionId === q.id ? '−' : '+' }}</span>
                        <span class="rq-q__text">{{ q.question }}</span>
                        <span class="rq-q__tags">
                          <span v-if="q.direction" class="rq-tag">{{ q.direction }}</span>
                          <span v-if="q.difficulty" class="rq-tag rq-tag--diff">{{ q.difficulty }}</span>
                        </span>
                      </button>
                      <div v-if="expandedQuestionId === q.id" class="rq-answer">
                        <p v-if="questionDetailLoading" class="rq-answer__loading">加载答案中…</p>
                        <template v-else-if="questionDetail">
                          <p v-if="questionDetail._error" class="rq-answer__error">{{ questionDetail._error }}</p>
                          <template v-else>
                            <!-- 选择题：列出 A/B/C/D 选项并标出正确答案 -->
                            <div v-if="questionDetail.options?.length" class="rq-options">
                              <div
                                v-for="opt in questionDetail.options"
                                :key="opt.key"
                                class="rq-option"
                                :class="{ 'is-correct': opt.key === questionDetail.correctOption }"
                              >
                                <b>{{ opt.key }}.</b> {{ opt.text }}
                              </div>
                            </div>
                            <div class="rq-answer__block">
                              <b>参考答案</b>
                              <p>{{ questionDetail.answer || '（题库里这道题暂时没有答案）' }}</p>
                            </div>
                            <div v-if="questionDetail.analysis" class="rq-answer__block">
                              <b>解析 · 面试官想听什么</b>
                              <p>{{ questionDetail.analysis }}</p>
                            </div>
                          </template>
                        </template>
                      </div>
                    </div>
                  </div>
                </section>

                <!-- T190 ①：企业主体核验（含「用天眼AI核验」），原本只有整页有 -->
                <CompanyVerifyPanel
                  v-if="selectedJob.companyName"
                  :job-id="selectedJob.id"
                  :company-name="selectedJob.companyName"
                  :verification="verification"
                  @updated="onVerificationUpdated"
                />

                <!-- T19：招聘方身份。把"凭什么这么判"直接摊开，
                     让用户能自己核对 matchedText 原文，而不是只信一个标签。 -->
                <section v-if="selectedJob.employerTypeLabel" class="detail-section">
                  <h4 class="detail-section__title">
                    招聘方身份
                    <span class="employer-tag employer-tag--inline">{{ selectedJob.employerTypeLabel }}</span>
                  </h4>
                  <div v-if="selectedJob.recruiterTitle" class="cred-meta">
                    描述中的招聘者职位：{{ selectedJob.recruiterTitle }}
                    <template v-if="selectedJob.financingStage"> · 融资阶段：{{ selectedJob.financingStage }}</template>
                  </div>
                  <ul v-if="selectedJob.employerEvidence?.length" class="cred-evidence">
                    <li v-for="(ev, i) in selectedJob.employerEvidence" :key="i">
                      <span class="cred-evidence__rule">{{ ev.ruleLabel }}</span>
                      <span v-if="ev.matchedText" class="cred-evidence__quote">“{{ ev.matchedText }}”</span>
                    </li>
                  </ul>
                </section>

                <!-- T19：可信度信号清单。每条都带原文引用，可逐条核对。 -->
                <section v-if="selectedJob.credibilityLevel" class="detail-section">
                  <h4 class="detail-section__title">
                    岗位可信度
                    <span :class="credibilityClass(selectedJob.credibilityLevel)">
                      {{ selectedJob.credibilityLevel }} {{ selectedJob.credibilityLabel }}
                    </span>
                  </h4>
                  <p class="cred-disclaimer">
                    以下是对<b>已采集文本</b>的规则化分级，<b>不是对岗位真假的判决</b>。
                    每条信号都附原文依据，可自行核对。
                  </p>
                  <ul v-if="selectedJob.credibilitySignals?.length" class="cred-signals">
                    <li v-for="(s, i) in selectedJob.credibilitySignals" :key="i"
                        :class="'cred-signal cred-signal--' + (s.riskLevel || '').toLowerCase()">
                      <div class="cred-signal__head">
                        <span class="cred-signal__name">{{ s.codeLabel }}</span>
                        <span class="cred-signal__delta">{{ s.delta > 0 ? '+' + s.delta : s.delta }}</span>
                        <span v-if="s.evidenceType === 'ABSENCE'" class="cred-signal__tag">信息缺失</span>
                        <span v-else class="cred-signal__tag cred-signal__tag--quote">原文命中</span>
                      </div>
                      <div class="cred-signal__text">{{ s.matchedText }}</div>
                      <div v-if="s.note" class="cred-signal__note">{{ s.note }}</div>
                    </li>
                  </ul>
                  <p v-else class="cred-meta">未命中任何信号。</p>
                </section>

                <section v-if="selectedJob.skills && selectedJob.skills.length" class="detail-section">
                  <h4 class="detail-section__title">技能要求</h4>
                  <div class="detail-skills">
                    <span v-for="skill in selectedJob.skills" :key="skill" class="detail-skill-chip">{{ skill }}</span>
                  </div>
                </section>

                <!-- T103：读 jdText（真 JD 正文）。description 是标签串
                     （行业/规模/招聘者），显示在"职位描述"下面等于没写。 -->
                <section v-if="selectedJob.jdText" class="detail-section">
                  <h4 class="detail-section__title">职位描述</h4>
                  <!-- T78 §0-3（R4-2）：这里原本是
                       v-html="selectedJob.description.replace(/\n/g, '<br>')"
                       —— 直接把 description 当 HTML 解析。用户投稿一旦审核通过进入列表，
                       描述里的 <script>/<img onerror> 就会在**每个打开列表页的人**浏览器里执行，
                       是标准的存储型 XSS。

                       改成插值（{{ }}）后 Vue 会把内容转义成文本，换行交给 CSS 的
                       white-space: pre-line 处理（见 .detail-desc），
                       所以"原来的换行观感"没丢，丢掉的只有"能执行标签"这件事。
                       这是双保险的第二层；第一层在后端入库前净化
                       （job-service PlainTextSanitizer）。 -->
                  <div class="detail-desc">{{ selectedJob.jdText }}</div>
                </section>

                <section v-if="selectedJob.welfare" class="detail-section">
                  <h4 class="detail-section__title">福利待遇</h4>
                  <p class="detail-welfare">{{ selectedJob.welfare }}</p>
                </section>

                <!-- T190 ①：标注「这个岗位已下架」。放底部、次要样式，与整页一致 ——
                     这一页的主行动仍是「去官网投递」。 -->
                <section class="report-entry">
                  <button class="report-link" :class="{ 'report-link--disabled': reportState.banned }"
                          :disabled="reportState.banned"
                          @click="openReportDialog">
                    {{ reportButtonText }}
                  </button>
                  <span class="report-entry__hint">{{ reportHint }}</span>
                </section>

                <!-- 弹窗：原因下拉 + 选填备注。用 el-dialog 而不是自定义遮罩，键盘可达性由组件库保证。 -->
                <el-dialog v-model="reportDialogVisible" title="标注这个岗位已下架" width="420px"
                           :close-on-click-modal="!reportSubmitting">
                  <div class="report-form">
                    <label class="report-form__label">原因</label>
                    <el-select v-model="reportReason" class="report-form__select" placeholder="请选择原因">
                      <el-option v-for="r in REPORT_REASONS" :key="r.value" :label="r.label" :value="r.value" />
                    </el-select>

                    <label class="report-form__label">备注（选填）</label>
                    <el-input v-model="reportNote" type="textarea" :rows="3" maxlength="60" show-word-limit
                              placeholder="例如：打开提示岗位已删除 / 该岗位已连续两周无法投递" />

                    <p class="report-form__tip">
                      我们会把这个岗位送进管理端核实队列，<b>不会直接下架</b>。
                      虚假标注会影响其他求职者，连续恶意标注会被限制该功能。
                    </p>
                  </div>
                  <template #footer>
                    <button class="report-btn report-btn--ghost" :disabled="reportSubmitting"
                            @click="reportDialogVisible = false">取消</button>
                    <button class="report-btn" :disabled="reportSubmitting" @click="submitReport">
                      {{ reportSubmitting ? '提交中…' : '提交标注' }}
                    </button>
                  </template>
                </el-dialog>
              </div>
            </template>
          </div>
        </div>
      </Transition>
    </Teleport>

    <!-- T86-P1：碰壁处「提交这个岗位或行业」弹窗（复用详情弹窗样式） -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="showSubmitDialog" class="submit-overlay" @click.self="closeSubmit">
          <!-- T97：投稿弹窗用的是 `detail-panel--form` 修饰类（不是裸 detail-panel）。
               原因见样式区的注释：裸面板 padding 为 0、关闭按钮绝对定位浮在最上层，
               表单塞进去会被 X 压住标题、长文案贴边被裁。 -->
          <div class="detail-panel detail-panel--form">
            <button class="detail-close" aria-label="关闭投稿面板" @click="closeSubmit">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>
            <div class="detail-panel__scroll">
              <JobSubmitPanel :prefill-title="submitPrefill" />
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style scoped lang="scss">
@import '@/assets/styles/variables.scss';

.job-list-page {
  min-height: 100vh;
  background: #fafaf9;
}

/* Header */
.page-header {
  padding: 96px 0 40px;
  background: #fafaf9;
}

.container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 0 24px;
}

.page-header__content {
  max-width: 480px;
}

.page-title {
  font-size: 2.25rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  line-height: 1.1;
  margin: 0 0 12px;
}

.page-subtitle {
  font-size: 1.0625rem;
  color: #78716c;
  margin: 0;
  line-height: 1.5;
}

/* ==================== T19：身份标签 / 可信度徽标 / 信号清单 ==================== */

.job-card__badges {
  display: flex;
  gap: 6px;
  align-items: center;
  margin-bottom: 6px;
}

.employer-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  line-height: 18px;
  color: #4338ca;
  background: #eef2ff;
  border: 1px solid #c7d2fe;
  white-space: nowrap;
}

.employer-tag--inline {
  margin-left: 8px;
  font-weight: 400;
}

/* L1 绿 → L5 红：颜色只表达"需要多留意"，不表达真假 */
.cred-badge {
  display: inline-block;
  min-width: 26px;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
  text-align: center;
  white-space: nowrap;
}

.cred-badge--l1 { color: #15803d; background: #dcfce7; border: 1px solid #86efac; }
.cred-badge--l2 { color: #4d7c0f; background: #ecfccb; border: 1px solid #bef264; }
.cred-badge--l3 { color: #a16207; background: #fef3c7; border: 1px solid #fcd34d; }
.cred-badge--l4 { color: #c2410c; background: #ffedd5; border: 1px solid #fdba74; }
.cred-badge--l5 { color: #b91c1c; background: #fee2e2; border: 1px solid #fca5a5; }

.cred-meta {
  font-size: 13px;
  color: #57534e;
  margin: 0 0 8px;
}

.cred-disclaimer {
  font-size: 12px;
  color: #78716c;
  background: #fafaf9;
  border-left: 3px solid #d6d3d1;
  padding: 8px 10px;
  margin: 0 0 10px;
  line-height: 1.6;
}

.cred-evidence {
  list-style: none;
  padding: 0;
  margin: 0;
}

.cred-evidence li {
  font-size: 13px;
  color: #44403c;
  padding: 6px 0;
  border-bottom: 1px dashed #e7e5e4;
  line-height: 1.6;
}

.cred-evidence li:last-child { border-bottom: none; }

.cred-evidence__rule { color: #1c1917; }

.cred-evidence__quote {
  color: #78716c;
  font-style: normal;
  margin-left: 6px;
}

.cred-signals {
  list-style: none;
  padding: 0;
  margin: 0;
}

.cred-signal {
  padding: 10px 12px;
  border-radius: 10px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  margin-bottom: 8px;
}

.cred-signal--high { border-left: 3px solid #dc2626; }
.cred-signal--medium { border-left: 3px solid #f59e0b; }
.cred-signal--low { border-left: 3px solid #a8a29e; }
.cred-signal--positive { border-left: 3px solid #16a34a; }

.cred-signal__head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.cred-signal__name {
  font-size: 13px;
  font-weight: 600;
  color: #1c1917;
}

.cred-signal__delta {
  font-size: 12px;
  font-weight: 600;
  color: #b91c1c;
}

.cred-signal--positive .cred-signal__delta { color: #15803d; }

.cred-signal__tag {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f5f5f4;
  color: #78716c;
  border: 1px solid #e7e5e4;
}

.cred-signal__tag--quote {
  color: #4338ca;
  background: #eef2ff;
  border-color: #c7d2fe;
}

.cred-signal__text {
  font-size: 12px;
  color: #57534e;
  line-height: 1.6;
  word-break: break-all;
}

.cred-signal__note {
  font-size: 12px;
  color: #78716c;
  line-height: 1.6;
  margin-top: 4px;
}

/* Filter */
.filter-section {
  background: #fafaf9;
  padding-bottom: 8px;
  position: sticky;
  top: 64px;
  z-index: 100;
}

.filter-bar {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
  box-shadow: 0 1px 3px rgba(0,0,0,0.04);
}

/* T201：搜索框旁多了「搜索范围」下拉，容器改横向 flex。 */
.search-wrap {
  max-width: 640px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.search-scope {
  width: 128px;
  flex: 0 0 128px;
}

.search-input {
  flex: 1 1 auto;
  min-width: 0;
  --el-input-bg-color: #fafaf9;
  --el-input-border-color: #e7e5e4;
  --el-input-hover-border-color: #d6d3d1;
  --el-input-focus-border-color: #f97316;
}

/* T201：结果头部的相关性统计行 + 「只看标题命中」开关 */
.relevance-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
  padding: 10px 16px;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  border-radius: 10px;
  color: #7c2d12;
  font-size: 14px;
}

.relevance-bar__stat b {
  color: #c2410c;
  font-weight: 600;
}

:deep(.search-input .el-input__wrapper) {
  border-radius: 10px;
  box-shadow: none !important;
  border: 1px solid #e7e5e4;
  transition: all 0.2s;
}

:deep(.search-input .el-input__wrapper:hover) {
  border-color: #d6d3d1;
}

:deep(.search-input .el-input__wrapper.is-focus) {
  border-color: #f97316;
}

/* T121/C：外层改成纵向两段 —— 摘要行 + 可折叠的主体。
   横向换行布局原样搬进 .filter-body，8 组标签的排布不受影响。 */
.filter-tags {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

/* 展开后的标签主体：这才是从前的 .filter-tags 行为。 */
.filter-body {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

/* 折叠摘要行：收起时唯一可见的一行。 */
.filter-summary {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.filter-summary__hint {
  font-size: 13px;
  color: #a8a29e;
}

.filter-summary__count {
  font-size: 12px;
  color: #a8a29e;
  white-space: nowrap;
}

/* 「展开筛选 ▾ / 收起筛选 ▴」。
   刻意不复用 .filter-tag：它是动作，不是筛选项，虚线边框 + 灰字区分开
   （与 T68 的「更多 N ▾」同一套视觉语言）。 */
.filter-summary__toggle {
  padding: 5px 12px;
  border-radius: 9999px;
  border: 1px dashed #d6d3d1;
  background: transparent;
  font-size: 13px;
  color: #78716c;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1;
  white-space: nowrap;
}

.filter-summary__toggle:hover {
  border-color: #f97316;
  color: #f97316;
  background: #fff7ed;
}

/* 收起态的已选条件 chip。配色只用库里已有的暖橙三件套
   （#f97316 主色 / #ea580c 深一档 / #fff7ed 浅底），不引入新颜色。 */
.filter-chip {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  border-radius: 9999px;
  border: 1px solid #f97316;
  background: #fff7ed;
  color: #ea580c;
  font-size: 12px;
  font-family: inherit;
  line-height: 1.2;
  cursor: pointer;
  transition: all 0.18s ease;
}

/* hover 就整块翻成实心橙 —— 点下去是"取消这条"，用一个明显的色变先把意图说清楚。 */
.filter-chip:hover {
  background: #f97316;
  border-color: #f97316;
  color: #ffffff;
}

.filter-chip__k {
  color: #a8a29e;
  margin-right: 4px;
}

.filter-chip__x {
  margin-left: 5px;
  font-size: 13px;
  line-height: 1;
  color: #a8a29e;
}

.filter-chip:hover .filter-chip__k,
.filter-chip:hover .filter-chip__x {
  color: #ffffff;
}

/* 摘要行里的「清空」比展开态那个小一号，免得和 chip 抢视觉重心。 */
.clear-btn--inline {
  padding: 4px 10px;
  font-size: 12px;
  line-height: 1.2;
}

.filter-label {
  font-size: 13px;
  color: #a8a29e;
  font-weight: 500;
  white-space: nowrap;
}

.filter-group {
  display: flex;
  align-items: center;
  gap: 6px;
  /* T68/§C 溢出根因就在这里：改前没有 flex-wrap，内层这一组作为
     .filter-tags 的单个 flex 子项无法收缩，行业 77 个标签把整组撑到 3880px
     （卡片右边界只有 1356），末标签与"自定义"输入框一起被裁掉。
     补上换行后，组内标签可以折行，组的最小宽度回落到"最宽的一个标签"。 */
  flex-wrap: wrap;
}

.filter-group__title {
  font-size: 12px;
  color: #a8a29e;
  white-space: nowrap;
  padding-right: 2px;
}

.filter-tag {
  padding: 5px 12px;
  border-radius: 9999px;
  border: 1px solid #e7e5e4;
  background: transparent;
  font-size: 13px;
  color: #57534e;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1;
}

.filter-tag:hover {
  border-color: #f97316;
  color: #f97316;
  background: #fff7ed;
}

.filter-tag--active {
  border-color: #f97316;
  color: #ffffff;
  background: #f97316;
}

.filter-tag--active:hover {
  background: #ea580c;
  border-color: #ea580c;
  color: #ffffff;
}

/* T68/§C：「更多 N ▾ / 收起 ▴」开关。
   视觉上与标签同高便于对齐，但用虚线边框 + 灰字区分"这是个动作、不是筛选项"；
   刻意不复用 .filter-tag（理由见模板里的注释：会污染"末个 .filter-tag"这条验收判据）。 */
.filter-toggle {
  padding: 5px 12px;
  border-radius: 9999px;
  border: 1px dashed #d6d3d1;
  background: transparent;
  font-size: 13px;
  color: #a8a29e;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1;
  white-space: nowrap;
}

.filter-toggle:hover {
  border-color: #f97316;
  color: #f97316;
  background: #fff7ed;
}

/* T72 §3：城市二级「下级地区」行。
   嵌在一级城市标签之后，必须 width:100% 独占一行 —— .filter-group 是 flex-wrap:wrap，
   不给 100% 它会和一级标签挤在同一行，"两级"就失去了视觉层次。
   左侧一道浅橙竖线 + 缩进，表示"这些是一级那个城市的下一层"。 */
.filter-subgroup {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 2px;
  padding-left: 10px;
  border-left: 2px solid #fed7aa;
}

.filter-subgroup__title {
  font-size: 12px;
  color: #a8a29e;
  white-space: nowrap;
  padding-right: 2px;
}

/* T72 §3：二级标签。只调字号与内边距（比一级略小），
   刻意**不设** color / border-color —— 那两项由 .filter-tag 与 .filter-tag--active 管；
   在这里重设会因选择器顺序把激活态的"橙底白字"压回灰字（同优先级、后写的胜）。 */
.filter-tag--sub {
  font-size: 12px;
  padding: 3px 10px;
}

.filter-input {
  width: 80px;
  padding: 4px 8px;
  border-radius: 9999px;
  border: 1px dashed #d6d3d1;
  background: transparent;
  font-size: 12px;
  color: #57534e;
  outline: none;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1.4;
}

.filter-input::placeholder {
  color: #d6d3d1;
}

.filter-input:focus {
  border-style: solid;
  border-color: #f97316;
  width: 100px;
}

.clear-btn {
  padding: 5px 14px;
  border-radius: 9999px;
  border: 1px solid #e7e5e4;
  background: transparent;
  font-size: 13px;
  color: #78716c;
  cursor: pointer;
  transition: all 0.18s ease;
  font-family: inherit;
  line-height: 1;
}

.clear-btn:hover {
  color: #ef4444;
  border-color: #fca5a5;
  background: #fef2f2;
}

.result-meta {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 0;
}

.filter-badge {
  padding: 2px 10px;
  border-radius: 9999px;
  background: #fff7ed;
  color: #f97316;
  font-size: 12px;
  font-weight: 500;
}

/* Job List Section */
.job-list-section {
  padding: 16px 0 80px;
  background: #fafaf9;
}

/* Loading */
.loading-state {
  text-align: center;
  padding: 80px 0;
  color: #a8a29e;
}

/* ---------- T91 任务2：骨架屏 ---------- */
/* 占位块按真实卡片的结构排：header(logo+两行) / 标题 / 两行文本 / 两个 tag，
   这样数据回来时高度基本不跳。动画只做 opacity 呼吸——
   几十个占位块一起做位移动画，低端机上比请求本身还卡。 */
@keyframes skeleton-breath {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.45; }
}
.skeleton-card {
  background: #ffffff;
  border: 1px solid #f5f5f4;
  border-radius: 14px;
  padding: 20px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  animation: skeleton-breath 1.4s ease-in-out infinite;
}
.skeleton-block {
  background: #f0efee;
  border-radius: 6px;
}
.skeleton-card__header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 4px;
}
.skeleton-logo {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  flex-shrink: 0;
}
.skeleton-card__metaLines {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.skeleton-line { height: 10px; }
.skeleton-line--title { height: 16px; width: 70%; }
.skeleton-card__tags {
  display: flex;
  gap: 8px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid #f5f5f4;
}
.skeleton-tag {
  width: 72px;
  height: 24px;
  border-radius: 6px;
}

/* ---------- T91 任务2：错误态 ---------- */
.load-error-state {
  text-align: center;
  padding: 80px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.loading-icon {
  animation: spin 0.8s linear infinite;
}

@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.job-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px;
}

/* Job Card */
.job-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 24px;
  cursor: pointer;
  transition: all 0.25s cubic-bezier(0.16, 1, 0.3, 1);
  display: flex;
  flex-direction: column;
  gap: 16px;
  position: relative;
  overflow: hidden;
}

.job-card::before {
  content: '';
  position: absolute;
  inset: 0;
  border-radius: 16px;
  opacity: 0;
  transition: opacity 0.25s ease;
  background: linear-gradient(135deg, rgba(249,115,22,0.04) 0%, rgba(249,115,22,0.01) 100%);
}

.job-card:hover {
  border-color: #fdba74;
  transform: translateY(-3px);
  box-shadow: 0 12px 32px rgba(249,115,22,0.10), 0 4px 12px rgba(0,0,0,0.06);
}

.job-card:hover::before {
  opacity: 1;
}

.job-card:active {
  transform: translateY(-1px) scale(0.99);
  box-shadow: 0 4px 16px rgba(249,115,22,0.08);
}

.job-card__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}

.job-card__logo {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
  font-weight: 700;
  font-size: 14px;
  letter-spacing: 0.02em;
  flex-shrink: 0;
}

.job-card__meta {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
  /* T91 任务2：不给 min-width:0 的话，右侧这列会被长内容顶宽，把标题挤变形 */
  min-width: 0;
  overflow: hidden;
}

.job-card__posted {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: #a8a29e;
}

/* T23/P0：采集时间。刻意比上面那条更小更淡 —— 它是说明，不是岗位属性。 */
.job-card__freshness {
  margin-top: 2px;
  font-size: 11px;
  color: #b8b2ac;
}

/* 只给"轻微提示色"，不用红色：数据旧是我们的采集节奏问题，不是岗位有问题。
   用琥珀色文字而不是红底，避免用户读成"这个岗位有风险"。 */
.job-card__freshness--stale {
  color: #b45309;
}

/* T23/P3：来源标签 */
.source-tag {
  display: inline-block;
  margin-top: 3px;
  padding: 0 5px;
  border-radius: 4px;
  font-size: 10px;
  line-height: 16px;
  color: #78716c;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}

.job-card__body {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

/* T91 任务2：卡片是定宽网格，超长标题/公司名会把格子撑破（用户说的"溢出"）。
   标题截 2 行（纯单行会让长职位名看不出是什么岗位），公司名/薪资单行省略。
   ⚠️ flex 子项必须给 min-width: 0，否则 flex 默认 min-width:auto 会把 ellipsis 顶掉，
   加了 overflow:hidden 也不生效——这是单行省略最常见的失效原因。 */
.job-card__title {
  font-size: 1.0625rem;
  font-weight: 600;
  color: #18181b;
  letter-spacing: -0.01em;
  margin: 0;
  line-height: 1.3;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}

.job-card__company {
  font-size: 14px;
  color: #78716c;
  font-weight: 500;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-card__salary {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 15px;
  font-weight: 700;
  color: #f97316;
  margin-top: 4px;
  letter-spacing: -0.01em;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-card__tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  /* T91 任务2：城市/经验/学历三个 tag 遇到长值（"东莞南城街道"）换行后会把卡片撑高。
     改成不换行 + 超长截断，高度稳定；完整值在详情弹窗里看。 */
  flex-wrap: nowrap;
  overflow: hidden;
  min-width: 0;
}

.job-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  /* T91 任务2：单个 tag 最多占 40%，三个 tag 加起来不会把卡片撑破 */
  max-width: 40%;
  min-width: 0;
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 500;
  line-height: 1;
}

/* 文字单包一层才能出省略号（见模板注释） */
.job-tag__text {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-tag--location {
  background: #f0fdf4;
  color: #16a34a;
}

.job-tag--type {
  background: #eff6ff;
  color: #2563eb;
}

.job-tag--industry {
  background: #faf5ff;
  color: #9333ea;
}

.job-card__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 12px;
  border-top: 1px solid #f5f5f4;
}

.job-card__skillTags {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.skill-tag {
  padding: 3px 8px;
  border-radius: 4px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  font-size: 11px;
  color: #78716c;
  font-weight: 500;
}

.job-card__arrow {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #a8a29e;
  font-size: 14px;
  transition: all 0.2s ease;
  flex-shrink: 0;
}

.job-card:hover .job-card__arrow {
  background: #f97316;
  border-color: #f97316;
  color: #ffffff;
  transform: translateX(2px);
}

/* ==================== T117：同城重复 / 跨城同名提示 ====================
   配色全部取自本页既有的暖橙系（#f97316 / #ea580c / #a8a29e / #fde3c4），
   不引入新色值 —— 这类"注解型"文字必须比岗位标题、薪资更弱，否则会抢视线。 */

.job-card__footerTail {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

/* 两块提示竖着叠（同城重复 + 跨城同名可能同时出现），整块右对齐贴在箭头左侧 */
.job-card__agg {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 3px;
}

/* 用 <button> 而不是 <span>：这是可点击控件，键盘 Tab 要能聚焦到。
   但外观必须是"一行小字"，所以把浏览器默认的按钮描边/背景/内边距全部清掉。 */
.agg-hint {
  margin: 0;
  padding: 0;
  border: 0;
  background: none;
  font-family: inherit;
  font-size: 11px;
  line-height: 1.5;
  color: #a8a29e;
  white-space: nowrap;
  cursor: pointer;
  transition: color 0.18s ease;
}

.agg-hint:hover {
  color: #f97316;
  text-decoration: underline;
  text-underline-offset: 2px;
}

.agg-hint:focus-visible {
  outline: 2px solid #fdba74;
  outline-offset: 2px;
  border-radius: 3px;
}

.agg-hint--open {
  color: #ea580c;
  font-weight: 500;
}

.agg-hint__caret {
  display: inline-block;
  font-size: 9px;
  transition: transform 0.18s ease;
}

.agg-hint--open .agg-hint__caret {
  transform: rotate(180deg);
}

/* 展开区：视觉上要明显是"卡片的附属信息"，不是又一张卡 ——
   所以用极浅暖底 + 虚线边框，圆角比卡片(16px)小一档(10px)。 */
.job-card__dups {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #fffbf5;
  border: 1px dashed #fde3c4;
}

.dups-title {
  font-size: 11px;
  font-weight: 500;
  color: #a8a29e;
  margin-bottom: 2px;
}

.dup-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 5px 6px;
  border-radius: 6px;
  font-size: 12px;
  color: #57534e;
  cursor: pointer;
  transition: background 0.15s ease;
}

.dup-row:hover {
  background: #fef3e2;
}

.dup-row__source {
  flex-shrink: 0;
  font-size: 11px;
  font-weight: 500;
  color: #78716c;
}

.dup-row__city {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dup-row__salary {
  flex-shrink: 0;
  font-weight: 600;
  color: #ea580c;
}

.dup-row__time {
  flex-shrink: 0;
  font-size: 11px;
  color: #a8a29e;
}

/* Pagination */
.pagination-wrap {
  display: flex;
  justify-content: center;
  padding: 32px 0 16px;
}

:deep(.el-pagination.is-background .el-pager li:not(.is-disabled).is-active) {
  background-color: #f97316;
}

/* Empty State */
.empty-state {
  text-align: center;
  padding: 80px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.empty-state__icon {
  margin-bottom: 8px;
  opacity: 0.5;
}

.empty-state__title {
  font-size: 1.125rem;
  font-weight: 600;
  color: #18181b;
  margin: 0;
}

.empty-state__desc {
  font-size: 14px;
  color: #a8a29e;
  margin: 0;
}

.empty-state__actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  margin-top: 14px;
}

.empty-state__btn {
  margin-top: 0;
  padding: 10px 24px;
  background: #fff;
  color: #57534e;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
}

.empty-state__btn:hover {
  border-color: #f97316;
  color: #f97316;
}

.empty-state__btn--primary {
  background: #f97316;
  color: #fff;
  border-color: #f97316;
}

.empty-state__btn--primary:hover {
  background: #ea580c;
  border-color: #ea580c;
  color: #fff;
}

.empty-state__link {
  display: inline-block;
  margin-top: 14px;
  background: none;
  border: none;
  color: #a8a29e;
  font-size: 13px;
  cursor: pointer;
  text-decoration: underline;
  font-family: inherit;
}

.empty-state__link:hover {
  color: #78716c;
}

/* ========== Detail Modal ========== */
/* T204 C10：岗位详情弹窗用 .detail-overlay；投稿弹窗改用 .submit-overlay。
   两者视觉完全一致，所以共用同一份声明（并列选择器），不复制第二份 —— 复制会漂移。 */
.detail-overlay,
.submit-overlay {
  position: fixed;
  inset: 0;
  z-index: 1000;
  background: rgba(0, 0, 0, 0.35);
  backdrop-filter: blur(4px);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.detail-panel {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 20px;
  width: 100%;
  max-width: 720px;
  max-height: calc(100vh - 80px);
  overflow-y: auto;
  position: relative;
  box-shadow: 0 24px 64px rgba(0, 0, 0, 0.14);
}

.detail-close {
  position: absolute;
  top: 16px;
  right: 16px;
  width: 36px;
  height: 36px;
  border-radius: 8px;
  border: 1px solid #e7e5e4;
  background: #ffffff;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: #78716c;
  transition: all 0.18s ease;
  z-index: 1;
}

.detail-close:hover {
  background: #fafaf9;
  border-color: #d6d3d1;
  color: #292524;
}

/* ── T97：给「弹窗里放表单」专用的一层安全区 ────────────────────────────────
   为什么不在 JobSubmitPanel 根节点上加 padding-right（另一个备选方案）：
     ① 那个组件还挂在 Profile 的 tab 上（那里没有关闭按钮），加 56px 右内边距
        会让 tab 里凭空空出一块，等于用一个入口的 bug 去换另一个入口的 bug；
     ② 只加右内边距救不了"标题贴顶"和"X 跟着内容一起滚走" —— 这两件事必须由
        容器负责（padding-top + 把滚动轴从面板下沉到内层 __scroll）。
   所以这里的实现是：
     - 面板本身不再滚动（overflow: hidden），滚动交给内层 __scroll；
       → 绝对定位的关闭按钮留在面板上，内容再多也不会被卷上去；
     - 内层给 padding 做安全区，右侧多留到 56px，把 36px 宽的 X（right:16）让开；
     - word-break / overflow-wrap 保证长 URL、长英文单词不会被横向裁切。
   ──────────────────────────────────────────────────────────────────────── */
.detail-panel--form {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.detail-panel--form .detail-close {
  z-index: 2;
  flex-shrink: 0;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.06);
}

.detail-panel__scroll {
  flex: 1 1 auto;
  /* flex 子项默认 min-height:auto，不写这行它会撑破面板、导致 max-height 失效 */
  min-height: 0;
  overflow-y: auto;
  padding: 28px 28px 32px;
  padding-right: 56px;
  word-break: break-word;
  overflow-wrap: anywhere;
}

/* 窄屏：面板吃满高度、内边距收窄，但关闭按钮那 52px 的让位不能省 */
@media (max-width: 480px) {
  .detail-overlay,
  .submit-overlay {
    padding: 16px;
  }

  .detail-panel--form {
    max-height: calc(100vh - 32px);
  }

  .detail-panel__scroll {
    padding: 20px 18px 24px;
    padding-right: 52px;
  }
}

.detail-loading {
  text-align: center;
  padding: 80px 0;
  color: #a8a29e;
}

.detail-loading .loading-icon {
  animation: spin 0.8s linear infinite;
}

.detail-header {
  padding: 28px 28px 0;
  display: flex;
  align-items: center;
  gap: 16px;
}

.detail-company-logo {
  width: 52px;
  height: 52px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
  font-weight: 700;
  font-size: 16px;
  flex-shrink: 0;
}

.detail-header-info {
  flex: 1;
  min-width: 0;
}

.detail-title {
  font-size: 1.375rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
  margin: 0;
  line-height: 1.3;
}

.detail-company-name {
  font-size: 14px;
  color: #78716c;
  font-weight: 500;
  margin-top: 4px;
}

.detail-body {
  padding: 20px 28px 32px;
}

.detail-section {
  margin-bottom: 24px;
}

/* ===== T204 C9：整页搬来的 detail-badges / time-meta，样式逐字复制，未做视觉改动 ===== */
/* T104：align-items:center —— 16px 的 ⓘ 与 20px 的徽标同一基线，否则图标会贴顶 */
.detail-badges {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin: 16px 0 0;
}

/* T23/P0：三个时间并排列出，dt 是固定宽度的标签，dd 是值。 */
.time-meta {
  margin-top: 14px;
  padding: 12px 16px;
  background: #fafaf9;
  border: 1px solid #f0eeec;
  border-radius: 10px;
}
.time-meta__row {
  display: flex;
  gap: 12px;
  font-size: 13px;
  line-height: 22px;
}
.time-meta__row dt {
  width: 76px;
  flex: none;
  color: #a8a29e;
}
.time-meta__row dd {
  margin: 0;
  color: #57534e;
}
.time-meta__fresh { color: #b8b2ac; }
.time-meta__fresh--stale { color: #b45309; }

.detail-section:last-child {
  margin-bottom: 0;
}

.detail-section__title {
  font-size: 13px;
  font-weight: 600;
  color: #78716c;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  margin: 0 0 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid #f5f5f4;
}

/* ---------- T214 P1-6：相关面试题 ---------- */
.related-questions__hint {
  font-size: 11px;
  font-weight: 400;
  color: #a8a29e;
  letter-spacing: 0;
  text-transform: none;
  margin-left: 8px;
}

.rq-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.rq-item {
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  background: #ffffff;
  overflow: hidden;
}

.rq-q {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  text-align: left;
  padding: 11px 13px;
  border: none;
  background: none;
  font-family: inherit;
  font-size: 13px;
  color: #292524;
  cursor: pointer;
  line-height: 1.6;
  transition: background 0.15s;
}

.rq-q:hover {
  background: #fffbf5;
}

.rq-q__mark {
  flex-shrink: 0;
  width: 18px;
  height: 18px;
  border-radius: 5px;
  background: #fff7ed;
  color: #ea580c;
  font-size: 14px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  line-height: 1;
}

.rq-q__text {
  flex: 1;
  min-width: 0;
}

.rq-q__tags {
  flex-shrink: 0;
  display: inline-flex;
  gap: 6px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.rq-tag {
  font-size: 11px;
  color: #ea580c;
  background: #fff7ed;
  border-radius: 9999px;
  padding: 2px 8px;
  white-space: nowrap;
}

.rq-tag--diff {
  color: #0e7490;
  background: #ecfeff;
}

.rq-answer {
  padding: 4px 13px 13px 41px;
  border-top: 1px solid #f5f5f4;
  background: #fafaf9;
}

.rq-answer__loading,
.rq-answer__error {
  font-size: 12px;
  margin: 8px 0 0;
  color: #a8a29e;
}

.rq-answer__error {
  color: #b91c1c;
}

.rq-options {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin: 10px 0;
}

.rq-option {
  font-size: 12px;
  color: #44403c;
  line-height: 1.6;
  padding: 7px 10px;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  background: #ffffff;
}

.rq-option.is-correct {
  border-color: #86efac;
  background: #f0fdf4;
  color: #15803d;
}

.rq-answer__block {
  margin-top: 10px;
}

.rq-answer__block b {
  font-size: 12px;
  color: #78716c;
}

.rq-answer__block p {
  font-size: 12px;
  color: #44403c;
  line-height: 1.75;
  margin: 4px 0 0;
  white-space: pre-wrap;
}

.detail-info-row {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

.detail-info-row:last-child {
  margin-bottom: 0;
}

.detail-salary {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 18px;
  font-weight: 700;
  color: #f97316;
}

.detail-info-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 13px;
  background: #fafaf9;
  color: #57534e;
  font-weight: 500;
}

.detail-edu {
  background: #faf5ff;
  color: #9333ea;
}

.detail-skills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.detail-skill-chip {
  padding: 5px 14px;
  border-radius: 6px;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  font-size: 13px;
  color: #c2410c;
  font-weight: 500;
}

.detail-desc {
  font-size: 14px;
  color: #44403c;
  line-height: 1.7;
  /* T78 §0-3：改插值渲染之后，原来靠 replace(/\n/g,'<br>') 换的行要由 CSS 兜住。
     pre-line = 保留换行、合并多余空格 —— 与 <br> 的观感一致，
     同时**不会**把内容当标记解析（HTML 标记在文本节点里天生无效）。 */
  white-space: pre-line;
  word-break: break-word;
  /* T190 ④：JD 正文常很长，一次性整块渲染是弹窗"完全稳定 1438ms"的大头。
     content-visibility:auto 让离屏段落延后渲染；600px 是跳过渲染时的占位高度。 */
  content-visibility: auto;
  contain-intrinsic-size: 600px;
}

.detail-welfare {
  font-size: 14px;
  color: #44403c;
  line-height: 1.6;
  margin: 0;
  /* T91 任务2：福利是从平台原样抓的长串（"五险一金,年底双薪,..."），
     中间没有空格时浏览器不会断行，会把弹窗撑出横向滚动条。
     ⚠️ 这里**不做单行省略** —— 用户点开详情就是想看完整福利，
     截掉等于白点；改成允许任意位置断行，既不溢出也不丢信息。 */
  overflow-wrap: anywhere;
  word-break: break-word;
}

/* Transition */
/* T190 ④：入场动画 0.25s -> 0.16s（工单口径写的是 0.3s，实测代码是 0.25s）。
   两个弹窗共用这套 transition，所以投稿弹窗也一起提速。 */
.detail-fade-enter-active,
.detail-fade-leave-active {
  transition: opacity 0.16s ease;
}

.detail-fade-enter-active .detail-panel,
.detail-fade-leave-active .detail-panel {
  transition: transform 0.16s cubic-bezier(0.4, 0, 0.2, 1), opacity 0.16s ease;
}

@media (prefers-reduced-motion: reduce) {
  .detail-fade-enter-active,
  .detail-fade-leave-active,
  .detail-fade-enter-active .detail-panel,
  .detail-fade-leave-active .detail-panel {
    transition: none;
  }
}

.detail-fade-enter-from {
  opacity: 0;
}

.detail-fade-enter-from .detail-panel {
  transform: scale(0.95) translateY(8px);
  opacity: 0;
}

.detail-fade-leave-to {
  opacity: 0;
}

.detail-fade-leave-to .detail-panel {
  transform: scale(0.95) translateY(8px);
  opacity: 0;
}

/* Responsive */
@media (max-width: 768px) {
  .page-header {
    padding: 80px 0 24px;
  }

  .page-title {
    font-size: 1.75rem;
  }

  .filter-section {
    top: 64px;
  }

  .filter-bar {
    padding: 16px;
    border-radius: 12px;
  }

  .filter-group {
    overflow-x: auto;
    -webkit-overflow-scrolling: touch;
  }

  .filter-group::-webkit-scrollbar {
    display: none;
  }

  .job-grid {
    grid-template-columns: 1fr;
  }

  .detail-overlay {
    padding: 16px;
  }

  .detail-panel {
    max-height: calc(100vh - 32px);
    border-radius: 16px;
  }

  .detail-header {
    padding: 24px 20px 0;
  }

  .detail-body {
    padding: 16px 20px 24px;
  }
}

/* T85 追加（2026-10-17）：弹窗里的「去官网投递」行（与详情页的 apply-box 呼应） */
.detail-apply-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 14px 0 4px;
  padding: 10px 12px;
  background: #f4f8ff;
  border: 1px solid #d6e4ff;
  border-radius: 10px;
}
.detail-apply-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 7px 16px;
  border-radius: 8px;
  background: #2f6bff;
  color: #fff;
  font-weight: 600;
  font-size: 14px;
  text-decoration: none;
}
.detail-apply-btn:hover { background: #1d55e0; }
.detail-apply-note { color: #5b6b82; font-size: 12px; }
.detail-apply-note--muted { color: #9aa7bd; }

/* ===== T211：简历诊断面板 =====
   绿 = 已命中（能力项），橙 = 该补（缺口项）。两档都用设计变量
   （--sr-success-* / --sr-accent-*），本文件不新增任何硬编码色值 ——
   T114 的 check-colors 对 .vue 里的新色值是零配额，新色该加到 variables.scss。

   配色只表达"有没有"，不表达"好坏"：缺 3 项不等于差，所以橙色取自品牌橙的深一档，
   而不是把缺失画成告警红。 */
.diagnose__bar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.diagnose__btn {
  padding: 8px 16px;
  border-radius: 8px;
  border: 1px solid var(--sr-accent-wash-strong);
  background: var(--sr-accent-wash);
  color: var(--sr-accent-dark);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.18s ease;
}
.diagnose__btn:hover:not(:disabled) { border-color: var(--sr-accent); }
.diagnose__btn:disabled { opacity: 0.55; cursor: not-allowed; }
.diagnose__hint { margin: 4px 0 0; color: var(--sr-text-muted); font-size: 12px; }
.diagnose__loading { margin-top: 10px; color: var(--sr-text-body); font-size: 13px; }
.diagnose__error {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--sr-danger-bg);
  border: 1px solid var(--sr-danger-border);
  color: var(--sr-danger-text);
  font-size: 13px;
}
.diagnose__retry {
  padding: 3px 10px;
  border-radius: 6px;
  border: 1px solid var(--sr-danger-border);
  background: var(--sr-bg-card);
  color: var(--sr-danger-text);
  font-size: 12px;
  cursor: pointer;
}
.diagnose__nojob {
  margin: 10px 0 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--sr-bg-secondary);
  color: var(--sr-text-body);
  font-size: 13px;
}
.diagnose__coverage { margin-top: 12px; }
.diagnose__coverage-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}
.diagnose__coverage-label { color: var(--sr-text-body); font-size: 13px; }
.diagnose__coverage-value {
  color: var(--sr-text-strong);
  font-size: 20px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.diagnose__progress {
  height: 8px;
  margin-top: 6px;
  border-radius: 999px;
  background: var(--sr-border);
  overflow: hidden;
}
.diagnose__progress-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--sr-success-text);
  transition: width 0.3s ease;
}
.diagnose__coverage-meta { margin-top: 6px; color: var(--sr-text-muted); font-size: 12px; }
.diagnose__group { margin-top: 12px; }
.diagnose__group-title { font-size: 12px; font-weight: 600; margin-bottom: 6px; }
.diagnose__group-title--hit { color: var(--sr-success-text); }
.diagnose__group-title--miss { color: var(--sr-accent-dark); }
.diagnose__chips { display: flex; flex-wrap: wrap; gap: 6px; }
.diagnose__chip {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  line-height: 18px;
  border: 1px solid transparent;
}
.diagnose__chip--hit {
  background: var(--sr-success-bg);
  border-color: var(--sr-success-border);
  color: var(--sr-success-text);
}
.diagnose__chip--miss {
  background: var(--sr-accent-wash);
  border-color: var(--sr-accent-wash-strong);
  color: var(--sr-accent-dark);
}
.diagnose__advice {
  margin: 12px 0 0;
  padding-left: 18px;
  color: var(--sr-text-body);
  font-size: 13px;
  line-height: 1.7;
}
.diagnose__disclaimer {
  margin: 12px 0 0;
  color: var(--sr-text-muted);
  font-size: 12px;
  line-height: 1.6;
}

/* ===== T190 ④：弹窗骨架屏（复用列表骨架的呼吸动画，不新增视觉语言）===== */
.detail-skeleton {
  display: flex;
  flex-direction: column;
  gap: 12px;
  animation: skeleton-breath 1.4s ease-in-out infinite;
}
.detail-skeleton__logo { width: 52px; height: 52px; border-radius: 12px; }
.detail-skeleton__title { width: 55%; height: 26px; }
.detail-skeleton__company { width: 32%; height: 16px; }
.detail-skeleton__tags { width: 70%; height: 22px; }
.detail-skeleton__btn { width: 140px; height: 36px; border-radius: 8px; }
.detail-skeleton__line { width: 100%; height: 14px; }
.detail-skeleton__line--short { width: 62%; }

/* ===== T190 ①：「先检查这个链接」按钮（样式逐字搬自已删除的整页）===== */
.linkcheck-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 18px;
  border-radius: 10px;
  background: #eef2ff;
  color: #3730a3;
  border: 1px solid #c7d2fe;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.18s ease;
}

.linkcheck-btn:hover {
  background: #e0e7ff;
  border-color: #a5b4fc;
}

/* ===== T190 ①：标注「这个岗位已下架」（样式逐字搬自已删除的整页）=====
   次要样式：虚线描边 + 灰字，hover 才变红。它回答的是"这条岗位可能有问题"，
   不该和橙色的「去官网投递」抢视觉权重。 */
.report-entry {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 4px 0 40px;
  padding: 14px 4px 0;
  border-top: 1px dashed #e7e5e4;
}

.report-link {
  border: 1px dashed #d6d3d1;
  background: transparent;
  color: #78716c;
  font-size: 13px;
  padding: 6px 14px;
  border-radius: 8px;
  cursor: pointer;
  transition: all 0.18s ease;
}

.report-link:hover:not(:disabled) {
  color: #b91c1c;
  border-color: #fca5a5;
  background: #fef2f2;
}

.report-link:disabled,
.report-link--disabled {
  cursor: not-allowed;
  color: #c7c2bd;
  border-color: #e7e5e4;
  background: transparent;
}

.report-entry__hint {
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}

.report-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.report-form__label {
  font-size: 13px;
  color: #57534e;
}

.report-form__select {
  width: 100%;
}

.report-form__tip {
  margin: 4px 0 0;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.7;
}

.report-btn {
  background: #f97316;
  color: #fff;
  border: none;
  border-radius: 8px;
  padding: 8px 18px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  margin-left: 8px;
}

.report-btn:disabled { opacity: 0.6; cursor: not-allowed; }

.report-btn--ghost {
  background: #fff;
  color: #57534e;
  border: 1px solid #e7e5e4;
}

/* ===== T191：地区三级标签条 + 时间筛选 =====
   .filter-group 本来就有 flex-wrap: wrap（T68/§C 修的），
   region-row 用 width:100% 各自占一行，不需要覆盖 flex-direction。 */
.region-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  width: 100%;
  padding: 2px 0;
}
/* 第一行 34 个省：横向滚动，不把筛选栏撑成十几行 */
.region-row--province {
  flex-wrap: nowrap;
  overflow-x: auto;
  padding-bottom: 6px;
  scrollbar-width: thin;
}
.region-row--province .filter-tag { flex: 0 0 auto; white-space: nowrap; }
.region-row__label {
  flex: 0 0 auto;
  min-width: 18px;
  color: #94a3b8;
  font-size: 12px;
  font-weight: 600;
}
.region-row__empty { color: #94a3b8; font-size: 12px; }
/* T192：市/区/热门标签上的岗位数。数字比文字淡一档，但仍在标签内可读，
   不与「收起 ▴」这类操作按钮混淆（它是 span，不是 button.filter-tag）。 */
.filter-tag__count {
  margin-left: 2px;
  font-size: 11px;
  font-weight: 600;
  color: #64748b;
  font-variant-numeric: tabular-nums;
}
.filter-tag--active .filter-tag__count { color: inherit; opacity: 0.8; }
.region-row__hint {
  color: #94a3b8;
  font-size: 12px;
  padding: 2px 4px;
}
.region-row--hot { padding-top: 4px; }
.region-row--hot .region-row__label { color: #cbd5e1; }
.filter-time-note {
  color: #94a3b8;
  font-size: 12px;
  margin-left: 4px;
  border-bottom: 1px dotted #cbd5e1;
  cursor: help;
}
</style>
