<script setup>
import { ref, reactive, computed, onMounted, onUnmounted } from 'vue'
import gsap from 'gsap'
import { ScrollTrigger } from 'gsap/ScrollTrigger'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { mockResumes, mockResumeStats } from '@/mock/resumes'
import { uploadResume, getResumeList, deleteResume, updateResume } from '@/api/resume'
import {
  RESUME_NOT_RECOGNIZED,
  RESUME_ALLOWED_EXT,
  RESUME_MAX_UPLOAD_MB
} from '@/constants/resume'
import {
  Upload,
  Document,
  Clock,
  User,
  Check,
  Warning,
  Delete
} from '@element-plus/icons-vue'

gsap.registerPlugin(ScrollTrigger)

const listRef = ref(null)
const ctx = ref(null)
const uploading = ref(false)
const loadingList = ref(false)
const pollTimer = ref(null)

const resumes = ref([])

/**
 * 刚上传的那份简历 id（T105）。
 *
 * <p>用途只有一个：等它解析出结果后，**主动**告诉用户"这不是简历"。
 * 改前的行为是"传上去不吭声"—— 请求 200 就弹一句"上传成功，正在解析"，
 * 之后哪怕解析结果全是空的，界面上也没有任何东西会变（卡片依旧显示"待解析"，
 * 等多久都不会变）。用户不知道自己做错了什么。
 */
const justUploadedId = ref(null)

/** 已经为哪一份简历弹过"不是简历"的提示 —— 避免轮询每 5 秒弹一次。 */
const promptedId = ref(null)

// 后端正忙时兜底用 Mock
const USE_MOCK_FALLBACK = true

// 状态映射：后端 parseStatus -> 前端 status
//
// T105：解析失败（2）必须再分一层。
//   - 「未识别」= 文件里没有简历要素，用户该做的是换文件或手动填写；
//   - 「其它失败」= AI Key 失效 / 超时 / 文件损坏，重传同一份文件也没用。
// 改前两者都显示"待解析"（橙色），用户看到"待解析"会一直等 —— 等到天荒地老，
// 因为那条记录根本不会再被解析。
function mapParseStatus(parseStatus, errorCode) {
  if (parseStatus === 1) return 'parsed'
  if (parseStatus === 2) {
    return errorCode === RESUME_NOT_RECOGNIZED ? 'unrecognized' : 'failed'
  }
  return 'pending' // 0 = 解析中
}

// 从 education 对象生成展示文本
function formatEducation(education) {
  if (!education) return ''
  const parts = [education.schoolName, education.degree, education.major].filter(Boolean)
  return parts.join(' · ')
}

// 从 summary 中简单提取技能关键词
function extractSkills(summary) {
  if (!summary) return []
  const keywords = ['Java', 'Spring', 'Spring Boot', 'MyBatis', 'MySQL', 'Redis',
    'Vue', 'React', 'TypeScript', 'JavaScript', 'Node.js', 'Docker', 'K8s',
    'UniApp', 'Python', 'Linux', 'Git', 'MongoDB', 'Nginx', '微服务']
  return keywords.filter(k => summary.toLowerCase().includes(k.toLowerCase())).slice(0, 5)
}

/**
 * 失败 / 未识别时给用户看的一句话原因（T167）。
 *
 * <p><b>改前</b>：未识别时这里写死了「没有识别到姓名、联系方式、教育与工作经历」。
 * 后端其实已经算清楚了"缺哪一条"（正文太短 / 没有身份线索 / 没有经历线索 /
 * 简历段落不够 3 类）、或者"模型判成什么类型"（documentType=contract），
 * 但前端把这句写死的话盖掉了 —— 用户永远只能看到同一句笼统文案，不知道该怎么办。
 *
 * <p><b>改后</b>：直接展示后端 {@code errorMessage}（已由 Controller 从
 * {@code 码|人话} 里拆出来的干净文本）。只有在拿不到时才退回兜底文案 ——
 * 兜底只用于老版本后端和"解析成功但字段全空"的历史数据。
 */
function resolveReason(status, r) {
  const fromServer = typeof r.errorMessage === 'string' ? r.errorMessage.trim() : ''
  if (status === 'unrecognized') {
    return fromServer || '这份文件里没有读到简历内容（没有姓名 / 联系方式 / 教育或工作经历）'
  }
  if (status === 'failed') {
    return fromServer || '解析失败，请稍后重试'
  }
  return null
}

// 后端 ResumeVO -> 前端展示格式
function transformResume(r) {
  // T105 兜底判据：老版本后端（还没重启的那段时间）不会回 errorCode，
  // 但它会把"什么都没解析出来"的结果标成 parse_status=1（成功）。
  // 这种记录在前端就是一条"没有姓名、没有联系方式、没有简介"的空简历，
  // 判它未识别跟后端的判定口径一致 —— 两个判据是同一件事的两种来源。
  const allEmpty = !r.fullName && !r.email && !r.phone && !r.summary
  const errorCode = r.errorCode
    || (r.parseStatus === 1 && allEmpty ? RESUME_NOT_RECOGNIZED : null)

  const status = mapParseStatus(
    r.parseStatus === 1 && allEmpty ? 2 : r.parseStatus,
    errorCode
  )
  const createdAt = r.createdAt ? new Date(r.createdAt) : new Date()
  const daysAgo = Math.max(0, Math.floor((Date.now() - createdAt.getTime()) / (1000 * 60 * 60 * 24)))
  // fileUrl 是磁盘路径（Windows 反斜杠），两种分隔符都要切 —— 否则卡片上显示整条路径
  const filename = r.fileUrl ? String(r.fileUrl).split(/[\\/]/).pop() : '未知文件'

  return {
    id: r.id,
    fileUrl: r.fileUrl,
    name: filename,
    displayName: r.fullName || filename,
    uploadTime: createdAt.toLocaleString('zh-CN'),
    uploadDaysAgo: daysAgo,
    status,
    // 未识别 / 失败时给界面一句话原因；正常简历为 null（T167：原因来自后端，见 resolveReason）
    reason: resolveReason(status, r),
    matchCount: 0,
    // 原始数据保留，供详情弹窗使用
    raw: {
      fullName: r.fullName,
      email: r.email,
      phone: r.phone,
      expectedCity: r.expectedCity,
      expectedSalary: r.expectedSalary,
      summary: r.summary,
      education: r.education,
      experiences: r.experiences || [],
      skills: r.skills || [],
      errorCode,
      errorMessage: r.errorMessage || null
    },
    parseInfo: {
      skills: r.skills || extractSkills(r.summary),
      experience: r.summary || '',
      education: formatEducation(r.education)
    }
  }
}

async function fetchResumes() {
  loadingList.value = true
  try {
    const res = await getResumeList()
    if (res.code === 200 && Array.isArray(res.data)) {
      resumes.value = res.data.map(transformResume)
      // T105：列表刷新后立刻判刚上传那份的结果（解析是异步的，这里是唯一的回写点）
      checkJustUploaded()
      return
    }
  } catch (e) {
    console.warn('获取简历列表失败:', e.message)
  }
  // 兜底 Mock
  if (USE_MOCK_FALLBACK && resumes.value.length === 0) {
    resumes.value = [...mockResumes]
  }
  loadingList.value = false
}

// ==================== T105：非简历提示 ====================

/**
 * 刚上传的那份有结果了吗？
 *
 * <p>三种结局分开处理，因为它们要用户做的事完全不同：
 * <ul>
 *   <li>已解析 → 成功提示；</li>
 *   <li>未识别 → 弹「这看起来不是一份简历」（本单的核心）；</li>
 *   <li>其它失败 → 原来的错误提示，不掺和"不是简历"的说法。</li>
 * </ul>
 */
function checkJustUploaded() {
  if (justUploadedId.value == null) return
  const target = resumes.value.find((r) => r.id === justUploadedId.value)
  if (!target) return
  if (target.status === 'pending') return // 还在解析，等下一轮轮询
  justUploadedId.value = null
  if (target.status === 'parsed') {
    ElMessage.success('简历解析完成')
    return
  }
  if (target.status === 'unrecognized') {
    promptNotResume(target)
    return
  }
  ElMessage.error('解析失败：' + (target.reason || '请稍后重试'))
}

/**
 * 弹「这看起来不是一份简历」。
 *
 * <p>两个按钮对应两条真实出路：
 * <ul>
 *   <li>重新上传 → 再走一遍文件选择；</li>
 *   <li>手动填写 → 打开手工填写弹窗（后端 PUT /api/resume/{id}），
 *       填完这份记录就能直接拿去匹配，不用再折腾文件。</li>
 * </ul>
 * 右上角 X 关闭 = 什么都不做（记录标着"未识别"，可随时删除或重传）。
 */
async function promptNotResume(resume) {
  if (promptedId.value === resume.id) return
  promptedId.value = resume.id
  // T167：弹窗正文直接用后端给的原因（说清是"正文太短"还是"看起来是合同"），
  // 不再用一句写死的「没有识别到姓名…」。后端没给时才退回兜底。
  const reason = resume.reason || '没有识别到姓名、联系方式、教育与工作经历'
  try {
    await ElMessageBox.confirm(
      reason,
      '这看起来不是一份简历',
      {
        confirmButtonText: '重新上传',
        cancelButtonText: '手动填写',
        type: 'warning',
        // 打叉（close）与"取消"要分开：打叉 = 我再想想，取消 = 我要手动填写
        distinguishCancelAndClose: true,
        closeOnClickModal: false
      }
    )
    // confirm → 重新上传
    handleUpload()
  } catch (action) {
    if (action === 'cancel') {
      openManual(resume)
    } else {
      // 打叉：不改 promptedId，用户再点一次同样的文件仍会提示
      promptedId.value = null
    }
  }
}

// ── 手工填写（T105）────────────────────────────────────────────────
const manualVisible = ref(false)
const manualSaving = ref(false)
const manualTarget = ref(null)
const manualForm = reactive({
  fullName: '',
  phone: '',
  email: '',
  expectedCity: '',
  summary: ''
})

function openManual(resume) {
  manualTarget.value = resume || null
  const raw = resume?.raw || {}
  Object.assign(manualForm, {
    fullName: raw.fullName || '',
    phone: raw.phone || '',
    email: raw.email || '',
    expectedCity: raw.expectedCity || '',
    summary: raw.summary || ''
  })
  manualVisible.value = true
}

async function submitManual() {
  if (!manualTarget.value) return
  if (!manualForm.fullName.trim()) {
    ElMessage.warning('请至少填写姓名')
    return
  }
  manualSaving.value = true
  try {
    const res = await updateResume(manualTarget.value.id, {
      fullName: manualForm.fullName.trim(),
      phone: manualForm.phone.trim(),
      email: manualForm.email.trim(),
      expectedCity: manualForm.expectedCity.trim(),
      summary: manualForm.summary.trim()
    })
    if (res?.code === 200) {
      manualVisible.value = false
      ElMessage.success('已保存，这份简历现在可以用来匹配了')
      await fetchResumes()
    } else {
      ElMessage.error(res?.message || '保存失败')
    }
  } catch (e) {
    ElMessage.error('保存失败：' + (e.response?.data?.message || e.message))
  } finally {
    manualSaving.value = false
  }
}

// 开始轮询：检测是否有待解析的简历
function startPolling() {
  if (pollTimer.value) return // 已在轮询中
  pollTimer.value = setInterval(async () => {
    const hasPending = resumes.value.some(r => r.status === 'pending')
    if (!hasPending) {
      stopPolling()
      return
    }
    await fetchResumes()
  }, 5000)
}

// 停止轮询
function stopPolling() {
  if (pollTimer.value) {
    clearInterval(pollTimer.value)
    pollTimer.value = null
  }
}

// 详情弹窗
const showDetail = ref(false)
const selectedResume = ref(null)

function openDetail(resume) {
  selectedResume.value = resume
  showDetail.value = true
  document.body.style.overflow = 'hidden'
}

function closeDetail() {
  showDetail.value = false
  document.body.style.overflow = ''
}

/**
 * 详情页里的「重新上传」（T167）。
 *
 * <p>顺序先关弹窗再开文件选择框：不关的话文件对话框在浏览器里是模态的，
 * 用户选完文件回来看到的还是那张"未识别"的详情，会以为没生效。
 * 这里**不动**任何已填内容（manualForm 只在 openManual 里按 raw 重新赋值）。
 */
function reuploadFromDetail() {
  closeDetail()
  handleUpload()
}

// 统计数据实时计算
const stats = computed(() => {
  const total = resumes.value.length
  const parsed = resumes.value.filter(r => r.status === 'parsed').length
  const pending = resumes.value.filter(r => r.status === 'pending').length
  // T105：未识别 + 解析失败。这两档以前混在"解析中"里，现在单独计数 ——
  // 否则会出现"总数 3、已解析 2、解析中 0"这种加起来对不上的账面。
  const problem = resumes.value.filter(r => r.status === 'unrecognized' || r.status === 'failed').length
  const totalMatches = resumes.value.reduce((sum, r) => sum + (r.matchCount || 0), 0)
  return { total, parsed, pending, problem, totalMatches }
})

// 状态配置
const statusConfig = {
  parsed: {
    label: '已解析',
    icon: Check,
    color: '#16a34a',
    bg: '#f0fdf4'
  },
  pending: {
    label: '待解析',
    icon: Clock,
    color: '#d97706',
    bg: '#fffbeb'
  },
  // T105：这两档以前都挤在 pending 里显示"待解析" —— 但它们**永远不会再变**，
  // 用户盯着"待解析"等下去只会以为系统卡了。分开标出来，并给出下一步动作。
  unrecognized: {
    label: '未识别 · 不是简历',
    icon: Warning,
    color: '#dc2626',
    bg: '#fef2f2'
  },
  failed: {
    label: '解析失败',
    icon: Warning,
    color: '#b45309',
    bg: '#fffbeb'
  }
}

// 按状态分组
const groupedByStatus = computed(() => {
  const groups = { parsed: [], pending: [] }
  resumes.value.forEach(r => {
    if (groups[r.status]) groups[r.status].push(r)
  })
  return groups
})

function getStatusCfg(status) {
  return statusConfig[status] || statusConfig.pending
}

function getRelativeTime(daysAgo) {
  if (daysAgo === 0) return '今天'
  if (daysAgo === 1) return '1 天前'
  return `${daysAgo} 天前`
}

/**
 * 上传前预检（T105）。返回一句人话原因，没问题返回 null。
 *
 * <p>为什么必须有这一层：{@code input.accept} 只是**文件选择框的过滤器**，
 * 用户在系统对话框里切到"所有文件"就能绕过；绕过之后文件会一路走到解析，
 * 最后只得到一句"解析失败"。这里拦下能省一次网络往返（更重要：省一次付费解析）。
 *
 * <p>三道检查的顺序是"越便宜的越前面"：空文件 → 扩展名 → 体积。
 */
function precheckFile(file) {
  const name = file.name || ''
  if (file.size === 0) {
    return '这个文件是空的（0 字节），请确认文件没有导出失败'
  }
  const dot = name.lastIndexOf('.')
  const ext = dot >= 0 ? name.slice(dot + 1).toLowerCase() : ''
  if (!ext) {
    return `无法识别文件类型（没有扩展名）：${name}。请上传 PDF / Word 格式的简历`
  }
  if (!RESUME_ALLOWED_EXT.includes(ext)) {
    return `不支持的格式 .${ext}：请上传 PDF / Word（doc、docx）/ txt / 图片（jpg、png）`
  }
  const maxBytes = RESUME_MAX_UPLOAD_MB * 1024 * 1024
  if (file.size > maxBytes) {
    return `文件 ${(file.size / 1024 / 1024).toFixed(1)}MB，超过 ${RESUME_MAX_UPLOAD_MB}MB 上限，请压缩后再上传`
  }
  return null
}

function handleUpload() {
  const input = document.createElement('input')
  input.type = 'file'
  // T84 跟进（2026-10-17）：后端已支持 jpg/jpeg/png（走 OCR 兜底），文件选择器必须同步放行 ——
  // 否则就是"功能做完了但 UI 选不到文件"，也正是 T84 交付报告 §⑤-7 自己标出的半可用点。
  input.accept = RESUME_ALLOWED_EXT.map((e) => '.' + e).join(',')
  input.onchange = async (e) => {
    const file = e.target.files[0]
    if (!file) return

    // T105：先用白名单/体积/空文件挡一道（用户仍可通过"所有文件"绕过系统过滤）
    const problem = precheckFile(file)
    if (problem) {
      ElMessage.warning(problem)
      return
    }

    uploading.value = true
    try {
      const formData = new FormData()
      formData.append('file', file)
      const res = await uploadResume(formData)
      if (res.code === 200) {
        // T105：记下这份 id，等它解析出结果再决定要不要弹"不是简历"
        justUploadedId.value = res.data?.resumeId ?? null
        promptedId.value = null
        ElMessage.success('上传成功，正在解析简历...')
        await fetchResumes()
        startPolling()
      } else {
        ElMessage.error(res.message || '上传失败')
      }
    } catch (e) {
      ElMessage.error('上传失败：' + (e.response?.data?.message || e.message))
    } finally {
      uploading.value = false
    }
  }
  input.click()
}

async function handleDelete(id) {
  const resume = resumes.value.find(r => r.id === id)
  if (!resume) return
  try {
    await deleteResume(id)
    ElMessage.success('删除成功')
    await fetchResumes()
  } catch (e) {
    ElMessage.error('删除失败：' + (e.response?.data?.message || e.message))
  }
}

function initAnimation() {
  if (!listRef.value) return
  const prefersReduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
  if (prefersReduced) return

  ctx.value = gsap.context(() => {
    const cards = listRef.value.querySelectorAll('.resume-card')
    gsap.fromTo(
      cards,
      { opacity: 0, y: 24 },
      {
        opacity: 1,
        y: 0,
        duration: 0.55,
        ease: 'power3.out',
        stagger: 0.07,
        scrollTrigger: {
          trigger: listRef.value,
          start: 'top 88%',
          once: true
        }
      }
    )
  }, listRef.value)
}

onMounted(() => {
  fetchResumes()
  initAnimation()
})

onUnmounted(() => {
  stopPolling()
  ctx.value?.revert()
})
</script>

<template>
  <div class="resume-page">
    <!-- Page Header -->
    <section class="page-header">
      <div class="container">
        <div class="page-header__row">
          <div class="page-header__content">
            <div class="page-icon">
              <Document style="width:28px;height:28px;color:#f97316;" />
            </div>
            <h1 class="page-title">简历管理</h1>
            <p class="page-subtitle">统一管理多版本简历，追踪匹配情况</p>
          </div>
          <button class="upload-btn" :disabled="uploading" @click="handleUpload">
            <el-icon><Upload /></el-icon>
            {{ uploading ? '上传中...' : '上传简历' }}
          </button>
        </div>
      </div>
    </section>

    <!-- Stats -->
    <section class="stats-section">
      <div class="container">
        <div class="stats-grid">
          <div class="stat-card stat-card--total">
            <div class="stat-card__num">{{ stats.total }}</div>
            <div class="stat-card__label">简历总数</div>
          </div>
          <div class="stat-card stat-card--parsed">
            <div class="stat-card__icon" style="color:#16a34a;background:#f0fdf4;">
              <Check />
            </div>
            <div class="stat-card__num" style="color:#16a34a;">{{ stats.parsed }}</div>
            <div class="stat-card__label">已解析</div>
          </div>
          <div class="stat-card stat-card--pending">
            <div class="stat-card__icon" style="color:#d97706;background:#fffbeb;">
              <Warning />
            </div>
            <div class="stat-card__num" style="color:#d97706;">{{ stats.pending }}</div>
            <div class="stat-card__label">
              解析中
              <!-- T105：把"未识别/失败"单独列出来，否则 总数 ≠ 已解析+解析中，账面静默对不上 -->
              <span v-if="stats.problem" class="stat-card__note"> · 另有 {{ stats.problem }} 份需处理</span>
            </div>
          </div>
          <div class="stat-card stat-card--matches">
            <div class="stat-card__icon" style="color:#f97316;background:#fff7ed;">
              <User />
            </div>
            <div class="stat-card__num" style="color:#f97316;">{{ stats.totalMatches }}</div>
            <div class="stat-card__label">总匹配职位</div>
          </div>
        </div>
      </div>
    </section>

    <!-- Resume List -->
    <section class="resume-section">
      <div class="container">
        <div ref="listRef" class="resume-list">
          <article
            v-for="resume in resumes"
            :key="resume.id"
            class="resume-card"
            @click="openDetail(resume)"
          >
            <!-- Status indicator bar -->
            <div
              class="resume-card__statusBar"
              :style="{ background: getStatusCfg(resume.status).color }"
            />

            <div class="resume-card__body">
              <!-- Left: Icon -->
              <div class="resume-card__iconWrap">
                <div class="resume-icon">
                  <Document style="width:24px;height:24px;color:#78716c;" />
                </div>
              </div>

              <!-- Middle: Info -->
              <div class="resume-card__info">
                <div class="resume-card__top">
                  <h3 class="resume-card__name">{{ resume.displayName }}</h3>
                  <span
                    class="resume-card__status"
                    :style="{
                      background: getStatusCfg(resume.status).bg,
                      color: getStatusCfg(resume.status).color
                    }"
                  >
                    <el-icon>
                      <component :is="getStatusCfg(resume.status).icon" />
                    </el-icon>
                    {{ getStatusCfg(resume.status).label }}
                  </span>
                </div>

                <div class="resume-card__meta">
                  <span class="meta-item">
                    <el-icon><Clock /></el-icon>
                    {{ getRelativeTime(resume.uploadDaysAgo) }}
                  </span>
                  <span class="meta-sep">·</span>
                  <span class="meta-item">
                    {{ resume.uploadTime }}
                  </span>
                </div>

                <!-- Skills -->
                <div class="resume-card__skills">
                  <span
                    v-for="skill in resume.parseInfo.skills.slice(0, 5)"
                    :key="skill"
                    class="skill-chip"
                  >{{ skill }}</span>
                  <span v-if="resume.parseInfo.skills.length > 5" class="skill-chip skill-chip--more">
                    +{{ resume.parseInfo.skills.length - 5 }}
                  </span>
                </div>

                <!-- Tags row -->
                <!-- T105：未识别/失败的简历没有任何字段，这一行原来会渲染出一个空的图标行 -->
                <div
                  v-if="resume.parseInfo.experience || resume.parseInfo.education || resume.matchCount > 0"
                  class="resume-card__tags"
                >
                  <span class="info-tag">
                    <el-icon><User /></el-icon>
                    {{ resume.parseInfo.experience }}
                  </span>
                  <span class="info-tag">
                    {{ resume.parseInfo.education }}
                  </span>
                  <span v-if="resume.matchCount > 0" class="info-tag info-tag--accent">
                    匹配 {{ resume.matchCount }} 个职位
                  </span>
                </div>

                <!-- T105：未识别 / 失败的记录必须说清原因，并给出下一步动作。
                     T167：原因由后端给（说清缺哪一条 / 模型判成什么类型），
                     动作给两个 ——「重新上传」是主路径，「手动填写」是兜底路径。
                     两个按钮都 click.stop：卡片本身点了会开详情。 -->
                <p v-if="resume.reason" class="resume-card__reason" @click.stop>
                  <el-icon><Warning /></el-icon>
                  <span class="resume-card__reason-text" :title="resume.reason">{{ resume.reason }}</span>
                  <button
                    v-if="resume.status === 'unrecognized' || resume.status === 'failed'"
                    class="resume-card__reason-btn"
                    @click.stop="handleUpload"
                  >重新上传</button>
                  <button
                    v-if="resume.status === 'unrecognized'"
                    class="resume-card__reason-btn"
                    @click.stop="openManual(resume)"
                  >手动填写</button>
                </p>
              </div>

              <!-- Right: Actions -->
              <div class="resume-card__actions">
                <button
                  class="action-icon-btn action-icon-btn--delete"
                  title="删除"
                  @click.stop="handleDelete(resume.id)"
                >
                  <Delete />
                </button>
              </div>
            </div>
          </article>
        </div>

        <!-- Empty -->
        <div v-if="resumes.length === 0" class="empty-state">
          <div class="empty-icon">
            <svg width="72" height="72" viewBox="0 0 72 72" fill="none">
              <rect x="14" y="8" width="44" height="56" rx="4" stroke="#e7e5e4" stroke-width="2" fill="none"/>
              <path d="M26 28h20M26 36h14M26 44h10" stroke="#d6d3d1" stroke-width="2" stroke-linecap="round"/>
              <circle cx="54" cy="54" r="14" fill="#f97316"/>
              <path d="M54 48v12M48 54h12" stroke="white" stroke-width="2" stroke-linecap="round"/>
            </svg>
          </div>
          <h3 class="empty-state__title">还没有简历</h3>
          <p class="empty-state__desc">上传第一份简历，开始智能匹配</p>
          <button class="empty-state__btn" :disabled="uploading" @click="handleUpload">
            <el-icon><Upload /></el-icon>
            {{ uploading ? '上传中...' : '上传简历' }}
          </button>
        </div>
      </div>
    </section>

    <!-- Detail Modal -->
    <Teleport to="body">
      <Transition name="detail-fade">
        <div v-if="showDetail" class="resume-detail-overlay" @click.self="closeDetail">
          <div class="detail-panel">
            <button class="detail-close" @click="closeDetail">
              <svg width="20" height="20" viewBox="0 0 20 20" fill="none">
                <path d="M15 5L5 15M5 5l10 10" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
              </svg>
            </button>

            <!-- Header -->
            <div class="detail-header">
              <div class="detail-name">
                {{ selectedResume?.raw.fullName || selectedResume?.displayName }}
              </div>
              <span
                class="detail-status"
                :style="{
                  background: getStatusCfg(selectedResume?.status).bg,
                  color: getStatusCfg(selectedResume?.status).color
                }"
              >
                <el-icon>
                  <component :is="getStatusCfg(selectedResume?.status).icon" />
                </el-icon>
                {{ getStatusCfg(selectedResume?.status).label }}
              </span>
            </div>

            <div class="detail-body">
              <!-- T167：详情页也要说清失败原因。原来点开一张「未识别」的卡片，这里只有
                   一屏"未填写"，用户看不出为什么、也不知道下一步点哪。 -->
              <div v-if="selectedResume?.reason" class="detail-reason">
                <el-icon class="detail-reason__icon"><Warning /></el-icon>
                <div class="detail-reason__main">
                  <p class="detail-reason__text">{{ selectedResume.reason }}</p>
                  <div class="detail-reason__actions">
                    <button class="detail-reason__btn" @click="reuploadFromDetail">重新上传</button>
                    <button
                      v-if="selectedResume.status === 'unrecognized'"
                      class="detail-reason__btn detail-reason__btn--ghost"
                      @click="openManual(selectedResume)"
                    >手动填写</button>
                  </div>
                </div>
              </div>
              <!-- Basic Info -->
              <section class="detail-section">
                <h4 class="detail-section__title">基本信息</h4>
                <div class="detail-grid">
                  <div class="detail-field">
                    <span class="detail-field__label">邮箱</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.email || '未填写' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">电话</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.phone || '未填写' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">期望城市</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.expectedCity || '未填写' }}</span>
                  </div>
                  <div class="detail-field">
                    <span class="detail-field__label">期望薪资</span>
                    <span class="detail-field__value">{{ selectedResume?.raw.expectedSalary || '未填写' }}</span>
                  </div>
                </div>
              </section>

              <!-- Summary -->
              <section v-if="selectedResume?.raw.summary" class="detail-section">
                <h4 class="detail-section__title">自我评价</h4>
                <p class="detail-summary">{{ selectedResume?.raw.summary }}</p>
              </section>

              <!-- Education -->
              <section v-if="selectedResume?.raw.education" class="detail-section">
                <h4 class="detail-section__title">教育背景</h4>
                <div class="detail-edu-card">
                  <div class="detail-edu-card__main">
                    <span class="detail-edu-card__school">{{ selectedResume?.raw.education.schoolName }}</span>
                    <span class="detail-edu-card__sep">·</span>
                    <span class="detail-edu-card__major">{{ selectedResume?.raw.education.major }}</span>
                  </div>
                  <div class="detail-edu-card__meta">
                    <span class="detail-edu-meta-tag">{{ selectedResume?.raw.education.degree }}</span>
                    <span class="detail-edu-card__sep">·</span>
                    <span>{{ selectedResume?.raw.education.duration }}</span>
                  </div>
                  <p v-if="selectedResume?.raw.education.description" class="detail-edu-card__desc">
                    {{ selectedResume?.raw.education.description }}
                  </p>
                </div>
              </section>

              <!-- Work Experiences -->
              <section v-if="selectedResume?.raw.experiences?.length" class="detail-section">
                <h4 class="detail-section__title">工作 / 实践经历</h4>
                <div
                  v-for="(exp, idx) in selectedResume?.raw.experiences"
                  :key="idx"
                  class="detail-exp-card"
                >
                  <div class="detail-exp-card__top">
                    <span class="detail-exp-card__company">{{ exp.companyName }}</span>
                    <span class="detail-exp-card__position">{{ exp.position }}</span>
                  </div>
                  <div class="detail-exp-card__duration">{{ exp.duration }}</div>
                  <p class="detail-exp-card__desc">{{ exp.description }}</p>
                </div>
              </section>

              <!-- Skills -->
              <section v-if="selectedResume?.raw.skills?.length" class="detail-section">
                <h4 class="detail-section__title">技能标签</h4>
                <div class="detail-skills">
                  <span
                    v-for="skill in selectedResume?.raw.skills"
                    :key="skill"
                    class="detail-skill-chip"
                  >{{ skill }}</span>
                </div>
              </section>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>

    <!--
      手动填写（T105）。
      入口只有一个：识别为非简历时的那句提示（「手动填写」按钮），以及未识别卡片上的同名按钮。
      只写主表 5 个基础字段 —— 教育/工作/技能由解析产出，这里不硬造。
    -->
    <el-dialog
      v-model="manualVisible"
      title="手动填写简历信息"
      width="520px"
      :close-on-click-modal="false"
    >
      <p class="manual-hint">
        这份文件没有识别出简历内容。把基本信息填上，<b>这份简历就能用于智能匹配</b>；
        教育经历、工作经历、技能这些还是建议上传一份正式的 PDF/Word 简历让系统解析。
      </p>
      <el-form label-width="88px" label-position="right">
        <el-form-item label="姓名" required>
          <el-input v-model="manualForm.fullName" maxlength="20" placeholder="必填" />
        </el-form-item>
        <el-form-item label="手机号">
          <el-input v-model="manualForm.phone" maxlength="20" placeholder="选填" />
        </el-form-item>
        <el-form-item label="邮箱">
          <el-input v-model="manualForm.email" maxlength="50" placeholder="选填" />
        </el-form-item>
        <el-form-item label="期望城市">
          <el-input v-model="manualForm.expectedCity" maxlength="20" placeholder="选填" />
        </el-form-item>
        <el-form-item label="一句话简介">
          <el-input
            v-model="manualForm.summary"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
            placeholder="选填，例如：Java 后端方向，熟悉 Spring Boot / MySQL"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="manualVisible = false">取消</el-button>
        <el-button type="primary" :loading="manualSaving" @click="submitManual">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.resume-page {
  min-height: 100vh;
  background: #fafaf9;
}

/* Header */
.page-header {
  padding: 96px 0 32px;
  background: #fafaf9;
}

.container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 0 24px;
}

.page-header__row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24px;
}

.page-header__content {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.page-icon {
  width: 56px;
  height: 56px;
  background: #fff7ed;
  border-radius: 14px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
}

.page-title {
  font-size: 2.25rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  line-height: 1.1;
  margin: 0;
}

.page-subtitle {
  font-size: 1.0625rem;
  color: #78716c;
  margin: 0;
  line-height: 1.5;
}

.upload-btn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 24px;
  background: #f97316;
  color: white;
  border: none;
  border-radius: 10px;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
  white-space: nowrap;
  flex-shrink: 0;
  align-self: flex-start;
  margin-top: 8px;
}

.upload-btn:hover {
  background: #ea580c;
  transform: translateY(-1px);
  box-shadow: 0 4px 14px rgba(249,115,22,0.3);
}

.upload-btn:active {
  transform: translateY(0) scale(0.98);
}

.upload-btn:disabled {
  opacity: 0.65;
  cursor: not-allowed;
  transform: none;
}

/* Stats */
.stats-section {
  padding: 0 0 24px;
}

.stats-grid {
  display: grid;
  grid-template-columns: 2fr 1fr 1fr 1fr;
  gap: 12px;
}

.stat-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  transition: all 0.2s ease;
}

.stat-card:hover {
  box-shadow: 0 4px 12px rgba(0,0,0,0.06);
  transform: translateY(-1px);
}

.stat-card--total {
  background: #18181b;
  border-color: #27272a;
}

.stat-card__num {
  font-size: 2rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.04em;
  line-height: 1;
}

.stat-card--total .stat-card__num {
  color: #ffffff;
}

.stat-card__label {
  font-size: 12px;
  color: #a8a29e;
  font-weight: 500;
}

/* T105：解析中卡片后面的"另有 N 份需处理" —— 红一点，但不抢主数字 */
.stat-card__note {
  color: #dc2626;
  font-weight: 500;
}

.stat-card--total .stat-card__label {
  color: #71717a;
}

.stat-card__icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 4px;
}

/* Resume List */
.resume-section {
  padding: 8px 0 80px;
}

.resume-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.resume-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  overflow: hidden;
  transition: all 0.22s ease;
  cursor: pointer;
}

.resume-card:hover {
  border-color: #d6d3d1;
  box-shadow: 0 4px 16px rgba(0,0,0,0.06);
  transform: translateY(-1px);
}

.resume-card:active {
  transform: scale(0.995);
}

.resume-card__statusBar {
  height: 3px;
  width: 100%;
  transition: height 0.2s ease;
}

.resume-card:hover .resume-card__statusBar {
  height: 4px;
}

.resume-card__body {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  padding: 20px 24px;
}

.resume-card__iconWrap {
  flex-shrink: 0;
}

.resume-icon {
  width: 48px;
  height: 48px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.resume-card__info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.resume-card__top {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.resume-card__name {
  font-size: 1rem;
  font-weight: 600;
  color: #18181b;
  margin: 0;
  letter-spacing: -0.01em;
}

.resume-card__status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  flex-shrink: 0;
}

.resume-card__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #a8a29e;
}

.meta-item {
  display: flex;
  align-items: center;
  gap: 4px;
}

.meta-sep {
  color: #d6d3d1;
}

.resume-card__skills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.skill-chip {
  padding: 3px 8px;
  border-radius: 4px;
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  font-size: 11px;
  color: #57534e;
  font-weight: 500;
}

.skill-chip--more {
  color: #a8a29e;
  border-color: transparent;
  background: transparent;
}

.resume-card__tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.info-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: #78716c;
  padding: 2px 0;
}

.info-tag--accent {
  color: #f97316;
  font-weight: 500;
}

/* T105：未识别 / 解析失败的原因行。整行 click.stop —— 卡片本身点了会开详情，
   这条提示里的「手动填写」按钮不能被卡片点击吃掉。 */
.resume-card__reason {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 8px 0 0;
  padding: 6px 10px;
  border-radius: 8px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  font-size: 12px;
  line-height: 1.5;
}

.resume-card__reason-text {
  flex: 1;
  min-width: 0;
  /* T167：原因不再是固定的一句短语，而是"缺哪一条/模型判成什么"的完整说明。
     单行截断等于又把原因藏起来，所以放开到两行，超出再用 title 兜底。 */
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.resume-card__reason-btn {
  flex-shrink: 0;
  border: 1px solid #fca5a5;
  background: #ffffff;
  color: #b91c1c;
  font-size: 12px;
  padding: 2px 10px;
  border-radius: 6px;
  cursor: pointer;
  transition: background 0.15s ease;
}

.resume-card__reason-btn:hover {
  background: #fee2e2;
}

/* T167：详情页顶部的失败原因块。卡片上只有两行摘要，完整原因在这里给全。 */
.detail-reason {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 20px;
  padding: 12px 14px;
  border-radius: 10px;
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
}

.detail-reason__icon {
  flex-shrink: 0;
  margin-top: 2px;
}

.detail-reason__main {
  flex: 1;
  min-width: 0;
}

.detail-reason__text {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: #7f1d1d;
}

.detail-reason__actions {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}

.detail-reason__btn {
  border: 1px solid #fca5a5;
  background: #ffffff;
  color: #b91c1c;
  font-size: 12px;
  padding: 4px 12px;
  border-radius: 6px;
  cursor: pointer;
  transition: background 0.15s ease;
  font-family: inherit;
}

.detail-reason__btn:hover {
  background: #fee2e2;
}

.detail-reason__btn--ghost {
  background: transparent;
  border-color: #fecaca;
  color: #7f1d1d;
}

.manual-hint {
  margin: 0 0 14px;
  padding: 10px 12px;
  border-radius: 8px;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  color: #9a3412;
  font-size: 13px;
  line-height: 1.7;
}

/* Actions */
.resume-card__actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.action-icon-btn {
  width: 34px;
  height: 34px;
  border-radius: 8px;
  border: 1px solid #e7e5e4;
  background: transparent;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: #a8a29e;
  font-size: 14px;
  transition: all 0.18s ease;
}

.action-icon-btn:hover {
  background: #fafaf9;
  border-color: #d6d3d1;
  color: #57534e;
}

.action-icon-btn--delete:hover {
  background: #fef2f2;
  border-color: #fca5a5;
  color: #ef4444;
}

.action-icon-btn:active {
  transform: scale(0.92);
}

/* ========== Detail Modal ========== */
/* T204 C10：类名从 .detail-overlay 改为 .resume-detail-overlay —— 原来它和
   岗位详情弹窗 / 投稿弹窗共用同一个类名，grep 出来分不清是谁的样式。
   视觉声明一字未改。 */
.resume-detail-overlay {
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
  max-width: 680px;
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

/* Header */
.detail-header {
  padding: 28px 28px 0;
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.detail-name {
  font-size: 1.375rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.02em;
}

.detail-status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 12px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
}

/* Body */
.detail-body {
  padding: 20px 28px 32px;
}

/* Sections */
.detail-section {
  margin-bottom: 24px;
}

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

/* Grid fields */
.detail-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.detail-field {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.detail-field__label {
  font-size: 12px;
  color: #a8a29e;
  font-weight: 500;
}

.detail-field__value {
  font-size: 14px;
  color: #292524;
  font-weight: 500;
}

/* Summary */
.detail-summary {
  font-size: 14px;
  color: #44403c;
  line-height: 1.7;
  margin: 0;
}

/* Education card */
.detail-edu-card {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 16px;
}

.detail-edu-card__main {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}

.detail-edu-card__school {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.detail-edu-card__sep {
  color: #d6d3d1;
  font-size: 12px;
}

.detail-edu-card__major {
  font-size: 14px;
  color: #57534e;
}

.detail-edu-card__meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #78716c;
  margin-bottom: 8px;
}

.detail-edu-meta-tag {
  padding: 1px 8px;
  border-radius: 4px;
  background: #f97316;
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
}

.detail-edu-card__desc {
  font-size: 13px;
  color: #78716c;
  line-height: 1.6;
  margin: 0;
}

/* Experience card */
.detail-exp-card {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  padding: 16px;
  margin-bottom: 10px;
}

.detail-exp-card:last-child {
  margin-bottom: 0;
}

.detail-exp-card__top {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 4px;
}

.detail-exp-card__company {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
}

.detail-exp-card__position {
  padding: 1px 8px;
  border-radius: 4px;
  background: #fef3c7;
  color: #92400e;
  font-size: 11px;
  font-weight: 600;
}

.detail-exp-card__duration {
  font-size: 12px;
  color: #a8a29e;
  margin-bottom: 8px;
}

.detail-exp-card__desc {
  font-size: 13px;
  color: #57534e;
  line-height: 1.65;
  margin: 0;
}

/* Skills */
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

/* Transition */
.detail-fade-enter-active,
.detail-fade-leave-active {
  transition: opacity 0.25s ease;
}

.detail-fade-enter-active .detail-panel,
.detail-fade-leave-active .detail-panel {
  transition: transform 0.25s cubic-bezier(0.4, 0, 0.2, 1), opacity 0.25s ease;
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

/* Empty State */
.empty-state {
  text-align: center;
  padding: 80px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.empty-icon {
  margin-bottom: 8px;
  opacity: 0.6;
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

.empty-state__btn {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 28px;
  background: #f97316;
  color: white;
  border: none;
  border-radius: 10px;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s ease;
  font-family: inherit;
}

.empty-state__btn:hover {
  background: #ea580c;
}

/* Responsive */
@media (max-width: 1024px) {
  .stats-grid {
    grid-template-columns: repeat(3, 1fr);
  }

  .stat-card--total {
    grid-column: 1 / -1;
  }
}

@media (max-width: 768px) {
  .page-header {
    padding: 80px 0 24px;
  }

  .page-header__row {
    flex-direction: column;
  }

  .upload-btn {
    width: 100%;
    justify-content: center;
  }

  .page-title {
    font-size: 1.75rem;
  }

  .stats-grid {
    grid-template-columns: repeat(2, 1fr);
  }

  .stat-card--total {
    grid-column: 1 / -1;
  }

  .resume-card__body {
    padding: 16px;
    gap: 12px;
  }

  .resume-card__iconWrap {
    display: none;
  }

  .resume-card__actions {
    flex-direction: row;
    width: 100%;
    justify-content: flex-end;
    padding-top: 8px;
    border-top: 1px solid #f5f5f4;
  }
}
</style>
