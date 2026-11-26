<script setup>
import { computed } from 'vue'
import JobPlanActions from './JobPlanActions.vue'

const props = defineProps({ application: { type: Object, required: true } })
const aiLabels = {
  PENDING: '待审阅', APPROVED: '已通过', REJECTED: '已跳过', SENT: '招呼语已发送', FAILED: '发送失败'
}
const aiQueueLink = computed(() => ({
  name: 'PlanAiApply',
  query: {
    queueId: props.application.aiQueueId,
    resumeId: props.application.resumeId || undefined,
    matchId: props.application.resumeId ? props.application.matchId : undefined
  }
}))
</script>

<template>
  <div class="application-job-links">
    <router-link :to="{ name: 'JobList', query: { open: application.jobId } }">查看岗位</router-link>
    <router-link v-if="application.resumeId" :to="{
      name: 'MatchDetail', params: { resumeId: application.resumeId, jobId: application.jobId }
    }">查看匹配</router-link>
    <router-link v-if="application.aiQueueId" :to="aiQueueLink">
      AI 投递 · {{ aiLabels[application.aiQueueStatus] || '查看队列' }}
    </router-link>
    <JobPlanActions v-else :job-id="application.jobId" :job-url="application.jobSourceUrl"
                    :resume-id="application.resumeId" :match-id="application.resumeId ? application.matchId : undefined"
                    :show-track="false" compact />
  </div>
</template>

<style scoped>
.application-job-links {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 10px;
  margin-top: 6px;
  font-size: 13px;
}

.application-job-links a {
  color: #9a3412;
}
</style>
