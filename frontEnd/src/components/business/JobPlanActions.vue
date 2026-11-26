<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { trackApplication } from '@/api/application'
import { addJobToApplyQueue } from '@/api/applyQueue'
import { isBossPosting } from '@/utils/planLinks'

const props = defineProps({
  jobId: { type: [String, Number], required: true },
  jobUrl: String,
  resumeId: [String, Number],
  matchId: [String, Number],
  resolveMatchId: Function,
  showTrack: { type: Boolean, default: true },
  compact: Boolean
})
const router = useRouter()
const active = ref('')

async function currentMatchId () {
  return props.matchId || await props.resolveMatchId?.() || undefined
}

async function addToPlan () {
  if (active.value) return
  active.value = 'track'
  try {
    const res = await trackApplication({
      jobId: props.jobId, matchId: await currentMatchId(), source: props.resumeId ? 'RECOMMEND' : 'MANUAL'
    })
    if (res?.code !== 200 || !res.data?.id) throw new Error(res?.message || '打开投递计划失败')
    await router.push({ name: 'PlanApplications', query: { applicationId: res.data.id } })
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || error.message || '打开投递计划失败')
  } finally {
    active.value = ''
  }
}

async function openQueue () {
  if (active.value) return
  active.value = 'queue'
  try {
    const { jobId, resumeId } = props
    const matchId = await currentMatchId()
    const res = await addJobToApplyQueue(jobId, resumeId)
    if (res?.code !== 200 || !res.data?.id) throw new Error(res?.message || '打开 AI 投递失败')
    await router.push({
      name: 'PlanAiApply',
      query: { queueId: res.data.id, resumeId: resumeId || undefined, matchId: matchId || undefined }
    })
  } catch (error) {
    ElMessage.error(error?.response?.data?.message || error.message || '打开 AI 投递失败')
  } finally {
    active.value = ''
  }
}
</script>

<template>
  <div v-if="showTrack || isBossPosting(jobUrl)" class="job-plan-actions">
    <el-button v-if="showTrack" type="primary" :size="compact ? 'small' : undefined"
               :loading="active === 'track'" :disabled="!!active" @click="addToPlan">
      加入投递计划
    </el-button>
    <el-button v-if="isBossPosting(jobUrl)" :size="compact ? 'small' : undefined"
               :loading="active === 'queue'" :disabled="!!active" @click="openQueue">
      准备 AI 投递
    </el-button>
  </div>
</template>

<style scoped>
.job-plan-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.job-plan-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
