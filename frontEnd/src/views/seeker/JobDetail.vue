<script setup>
import { ref, onMounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowLeft, Money, Location, Briefcase, Loading } from '@element-plus/icons-vue'
import { getJobDetail, getJobCredibility } from '@/api/job'
import CompanyVerifyPanel from '@/components/business/CompanyVerifyPanel.vue'

/**
 * 岗位详情页。
 *
 * <p><b>本轮（T19）只做到"能打开、能显示"</b>：基本信息 + 招聘方身份 + 可信度信号清单。
 * 完整的岗位详情页（投递、收藏、相似岗位推荐等）不在本轮范围，已归入小问题清单，
 * 这里不做半成品 —— 与其堆一堆点不动的按钮，不如先把"能看"这件事做扎实。
 *
 * <p>注意：列表页（JobList.vue）目前是点卡片开<b>弹窗</b>看详情，不走这个路由。
 * 这个页面是为了补齐"死路由"（/job/:id 直接访问或刷新时是空白页）而做的。
 */
const route = useRoute()
const router = useRouter()

const loading = ref(false)
const error = ref('')
const job = ref(null)
/** T29：企业主体核验结论（来自 /job/{id}/credibility 的 companyVerification 段）。 */
const verification = ref(null)

/** 可信度等级 -> 徽标配色，与 JobList 保持一致 */
function credibilityClass(level) {
  return 'cred-badge cred-badge--' + (level || 'L3').toLowerCase()
}

// ==================== T23/P0：三个时间的口径 ====================
// publishedAt=平台发布于 ｜ createdAt=首次采集（新鲜度口径）｜ updatedAt=行最后被写入的时间
//   ↑ T43：新鲜度按 createdAt 算。updated_at 会被回填、上下线这类非数据写入刷成当天，
//     且入库对重复职位是"已存在则跳过"、重采不回写，所以它根本不代表"又采到了"。
// 缺哪个就显示"未知"，绝不拿另一个顶替 —— 顶替出来的"完整信息"是假信息。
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

function isStale(j) {
  const lv = j?.freshnessLevel
  return lv === 'STALE' || lv === 'VERY_STALE'
}

function sourceLabel(source) {
  if (!source) return ''
  return source === 'boss' ? 'BOSS' : source === 'zhilian' ? '智联' : source
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const res = await getJobDetail(route.params.id)
    job.value = res.data
    // T29：可信度报告里带 companyVerification 段。单独请求是因为它比详情重
    // （要跑信号规则 + 读核验缓存），失败也不该拖垮整个详情页 —— 所以不 await、
    // 不放进 try 的失败路径，拿不到就只是不显示核验区块。
    loadVerification()
  } catch (e) {
    error.value = '岗位信息加载失败，可能已被下架或链接有误。'
  } finally {
    loading.value = false
  }
}

/** T29：读核验缓存。**这个请求不消耗额度**（后端只读 company_verify_cache）。 */
async function loadVerification() {
  try {
    const res = await getJobCredibility(route.params.id)
    verification.value = res?.data?.companyVerification || null
  } catch {
    verification.value = null
  }
}

const skills = computed(() => job.value?.skills || [])

onMounted(load)
</script>

<template>
  <div class="job-detail-page">
    <div class="container">
      <button class="back-btn" @click="router.back()">
        <el-icon><ArrowLeft /></el-icon> 返回
      </button>

      <div v-if="loading" class="state-box">
        <el-icon class="loading-icon" :size="28"><Loading /></el-icon>
        <p>加载中...</p>
      </div>

      <div v-else-if="error" class="state-box">
        <p class="state-error">{{ error }}</p>
        <button class="back-btn" @click="router.push('/jobs')">回到职位列表</button>
      </div>

      <template v-else-if="job">
        <header class="detail-header">
          <h1 class="detail-title">{{ job.title }}</h1>
          <div class="detail-company">{{ job.companyName }}</div>
          <div class="detail-meta-row">
            <span class="detail-meta"><el-icon><Money /></el-icon> {{ job.salaryRange }}</span>
            <span class="detail-meta"><el-icon><Location /></el-icon> {{ job.city }}</span>
            <span v-if="job.experienceRequired" class="detail-meta">
              <el-icon><Briefcase /></el-icon> {{ job.experienceRequired }}
            </span>
            <span v-if="job.educationRequired" class="detail-meta">{{ job.educationRequired }}</span>
          </div>
          <div class="detail-badges">
            <span v-if="job.employerTypeLabel" class="employer-tag">{{ job.employerTypeLabel }}</span>
            <span v-if="job.credibilityLevel" :class="credibilityClass(job.credibilityLevel)">
              {{ job.credibilityLevel }} {{ job.credibilityLabel }}
            </span>
            <span v-if="sourceLabel(job.source)" class="source-tag">{{ sourceLabel(job.source) }}</span>
          </div>

          <!-- T23/P0：三个时间各归各位，不许混用。
               平台发布于 = BOSS 上挂出来的时间；首次采集/最近更新 = 我们自己的动作
               （"数据有多旧"看首次采集，最近更新只说明这一行何时被写过）。
               混在一起会让"这条数据新不新鲜"变成一笔糊涂账。 -->
          <dl class="time-meta">
            <div class="time-meta__row">
              <dt>平台发布于</dt>
              <dd>{{ formatDateTime(job.publishedAt) }}</dd>
            </div>
            <div class="time-meta__row">
              <dt>首次采集</dt>
              <dd>
                {{ formatDateTime(job.createdAt) }}
                <!-- T43：新鲜度徽标挂在这一行 —— 它记的就是采集时间，挂到"最近更新"旁边会让人以为
                     徽标说的是 updatedAt。 -->
                <span v-if="freshnessTextOf(job)" class="time-meta__fresh"
                      :class="{ 'time-meta__fresh--stale': isStale(job) }">
                  · {{ freshnessTextOf(job) }}
                </span>
              </dd>
            </div>
            <!-- 这一行就是"行最后被写入的时间"：回填、上下线切换都会刷它，
                 所以它照实叫"最近更新"，但不再承担"数据有多旧"的口径。 -->
            <div class="time-meta__row">
              <dt>最近更新</dt>
              <dd>{{ formatDateTime(job.updatedAt) }}</dd>
            </div>
          </dl>
        </header>

        <section v-if="job.employerTypeLabel" class="detail-section">
          <h2 class="section-title">
            招聘方身份
            <span class="employer-tag employer-tag--inline">{{ job.employerTypeLabel }}</span>
          </h2>
          <p v-if="job.recruiterTitle" class="cred-meta">
            描述中的招聘者职位：{{ job.recruiterTitle }}
            <template v-if="job.financingStage"> · 融资阶段：{{ job.financingStage }}</template>
          </p>
          <ul v-if="job.employerEvidence?.length" class="cred-evidence">
            <li v-for="(ev, i) in job.employerEvidence" :key="i">
              <span class="cred-evidence__rule">{{ ev.ruleLabel }}</span>
              <span v-if="ev.matchedText" class="cred-evidence__quote">“{{ ev.matchedText }}”</span>
            </li>
          </ul>
        </section>

        <!-- T29：企业主体核验。放在可信度之前 —— 
             "这家公司在工商登记里是不是真的存在、是不是人力服务公司"是比
             信号评分更硬的信息，用户应该先看到它再看规则评分。 -->
        <CompanyVerifyPanel
          v-if="job.companyName"
          :job-id="job.id || route.params.id"
          :company-name="job.companyName"
          :verification="verification"
          @updated="verification = $event"
        />

        <section v-if="job.credibilityLevel" class="detail-section">
          <h2 class="section-title">岗位可信度</h2>
          <p class="cred-disclaimer">
            以下是对<b>已采集文本</b>的规则化分级，<b>不是对岗位真假的判决</b>。每条信号都附原文依据。
          </p>
          <ul v-if="job.credibilitySignals?.length" class="cred-signals">
            <li v-for="(s, i) in job.credibilitySignals" :key="i"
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

        <section v-if="skills.length" class="detail-section">
          <h2 class="section-title">技能要求</h2>
          <div class="skill-chips">
            <span v-for="s in skills" :key="s" class="skill-chip">{{ s }}</span>
          </div>
        </section>

        <section v-if="job.description" class="detail-section">
          <h2 class="section-title">职位描述</h2>
          <div class="detail-desc">{{ job.description }}</div>
        </section>
      </template>
    </div>
  </div>
</template>

<style scoped lang="scss">
.job-detail-page {
  min-height: 100vh;
  background: #fafaf9;
  padding: 96px 0 60px;
}

.container {
  max-width: 880px;
  margin: 0 auto;
  padding: 0 24px;
}

.back-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid #e7e5e4;
  background: #fff;
  border-radius: 8px;
  padding: 6px 12px;
  font-size: 13px;
  color: #57534e;
  cursor: pointer;
  margin-bottom: 20px;
}

.back-btn:hover { border-color: #d6d3d1; }

.state-box {
  text-align: center;
  padding: 60px 0;
  color: #78716c;
}

.state-error { color: #b91c1c; }

.detail-header {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 24px;
  margin-bottom: 16px;
}

.detail-title {
  font-size: 1.5rem;
  font-weight: 700;
  color: #18181b;
  margin: 0 0 6px;
}

.detail-company { color: #57534e; font-size: 15px; margin-bottom: 14px; }

.detail-meta-row {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 12px;
}

.detail-meta {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 14px;
  color: #44403c;
}

.detail-badges { display: flex; gap: 8px; }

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

.source-tag {
  display: inline-block;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 11px;
  line-height: 18px;
  color: #78716c;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}

.detail-section {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 24px;
  margin-bottom: 16px;
}

.section-title {
  font-size: 1rem;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 12px;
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
}

.employer-tag--inline { margin-left: 8px; font-weight: 400; }

.cred-badge {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}

.cred-badge--l1 { color: #15803d; background: #dcfce7; border: 1px solid #86efac; }
.cred-badge--l2 { color: #4d7c0f; background: #ecfccb; border: 1px solid #bef264; }
.cred-badge--l3 { color: #a16207; background: #fef3c7; border: 1px solid #fcd34d; }
.cred-badge--l4 { color: #c2410c; background: #ffedd5; border: 1px solid #fdba74; }
.cred-badge--l5 { color: #b91c1c; background: #fee2e2; border: 1px solid #fca5a5; }

.cred-meta { font-size: 13px; color: #57534e; margin: 0 0 8px; }

.cred-disclaimer {
  font-size: 12px;
  color: #78716c;
  background: #fafaf9;
  border-left: 3px solid #d6d3d1;
  padding: 8px 10px;
  margin: 0 0 10px;
  line-height: 1.6;
}

.cred-evidence { list-style: none; padding: 0; margin: 0; }

.cred-evidence li {
  font-size: 13px;
  color: #44403c;
  padding: 6px 0;
  border-bottom: 1px dashed #e7e5e4;
  line-height: 1.6;
}

.cred-evidence li:last-child { border-bottom: none; }
.cred-evidence__rule { color: #1c1917; }
.cred-evidence__quote { color: #78716c; margin-left: 6px; }

.cred-signals { list-style: none; padding: 0; margin: 0; }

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

.cred-signal__head { display: flex; align-items: center; gap: 8px; margin-bottom: 4px; }
.cred-signal__name { font-size: 13px; font-weight: 600; color: #1c1917; }
.cred-signal__delta { font-size: 12px; font-weight: 600; color: #b91c1c; }
.cred-signal--positive .cred-signal__delta { color: #15803d; }

.cred-signal__tag {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  background: #f5f5f4;
  color: #78716c;
  border: 1px solid #e7e5e4;
}

.cred-signal__tag--quote { color: #4338ca; background: #eef2ff; border-color: #c7d2fe; }
.cred-signal__text { font-size: 12px; color: #57534e; line-height: 1.6; word-break: break-all; }
.cred-signal__note { font-size: 12px; color: #78716c; line-height: 1.6; margin-top: 4px; }

.skill-chips { display: flex; flex-wrap: wrap; gap: 8px; }

.skill-chip {
  padding: 4px 10px;
  border-radius: 6px;
  background: #f5f5f4;
  color: #44403c;
  font-size: 13px;
}

.detail-desc { font-size: 14px; color: #44403c; line-height: 1.8; white-space: pre-wrap; }
</style>
