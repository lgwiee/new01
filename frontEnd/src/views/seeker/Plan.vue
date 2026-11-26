<script setup>
import { useRoute } from 'vue-router'
import SectionNav from '@/components/common/SectionNav.vue'

const route = useRoute()
const sections = [
  { id: 'PlanApplications', label: '投递记录', to: { name: 'PlanApplications' } },
  { id: 'PlanAiApply', label: 'AI 投递', to: { name: 'PlanAiApply' } },
  { id: 'PlanCareer', label: '求职规划', to: { name: 'PlanCareer' } }
]
</script>

<template>
  <div class="plan-page">
    <header class="plan-page__header">
      <h1>计划</h1>
      <SectionNav label="求职计划" :items="sections" :active="String(route.name)" />
    </header>
    <router-view />
  </div>
</template>

<style scoped>
.plan-page__header {
  max-width: 1200px;
  margin: 0 auto;
  padding: 88px 24px 0;
}

.plan-page__header h1 {
  margin: 0 0 12px;
  color: #18181b;
  font-size: 2rem;
  line-height: 1.2;
}

@media (max-width: 600px) {
  .plan-page__header { padding-inline: 16px; }
}
</style>
