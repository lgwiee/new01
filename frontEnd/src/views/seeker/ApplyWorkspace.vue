<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import SectionNav from '@/components/common/SectionNav.vue'
import ApplyBatchWorkflow from './ApplyBatchWorkflow.vue'
import ApplyQueue from './ApplyQueue.vue'

const route = useRoute()
const view = computed(() => {
  if (route.query.queueId) return 'history'
  return route.query.view === 'inbound' || route.query.view === 'history' ? route.query.view : 'new'
})

const tabs = computed(() => {
  const batch = typeof route.query.batchId === 'string' ? { batchId: route.query.batchId } : {}
  const link = query => ({ name: 'PlanAiApply', query: { ...batch, ...query } })
  return [
    { id: 'new', label: '新建投递', to: link({}) },
    { id: 'history', label: '历史队列', to: link({ view: 'history' }) },
    { id: 'inbound', label: '对方找来的', to: link({ view: 'inbound' }) }
  ]
})
</script>

<template>
  <div class="apply-workspace">
    <SectionNav label="AI 投递入口" :items="tabs" :active="view" />
    <KeepAlive>
      <ApplyBatchWorkflow v-if="view === 'new'" />
    </KeepAlive>
    <ApplyQueue v-if="view !== 'new'" :source="view === 'inbound' ? 'INBOUND' : 'SEARCH'" />
  </div>
</template>

<style scoped>
.apply-workspace > nav {
  max-width: 1152px;
  margin: 12px auto 0;
  width: calc(100% - 48px);
}

@media (max-width: 600px) {
  .apply-workspace > nav { width: calc(100% - 32px); }
}
</style>
