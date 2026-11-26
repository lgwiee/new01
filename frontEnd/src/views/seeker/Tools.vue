<script setup>
import { computed, defineAsyncComponent } from 'vue'
import { useRoute } from 'vue-router'
import SectionNav from '@/components/common/SectionNav.vue'
import ToolDownloadPanel from '@/components/business/ToolDownloadPanel.vue'
import LinkCheckPanel from '@/components/business/LinkCheckPanel.vue'

const Capabilities = defineAsyncComponent(() => import('./Capabilities.vue'))
const route = useRoute()
const tabs = [
  { id: 'download', label: '采集工具', to: { name: 'Tools' } },
  { id: 'link-check', label: '链接安全检查', to: { name: 'Tools', query: { tab: 'link-check' } } },
  { id: 'mcp', label: 'MCP', to: { name: 'Tools', query: { tab: 'mcp' } } }
]
const activeTab = computed(() => tabs.find(tab => tab.id === route.query.tab)?.id || 'download')
</script>

<template>
  <div class="tools-page">
    <section class="page-header">
      <div class="container">
        <h1 class="page-title">工具</h1>
        <SectionNav label="工具类别" :items="tabs" :active="activeTab" />
      </div>
    </section>

    <section class="container tools-page__body">
      <ToolDownloadPanel v-if="activeTab === 'download'" />
      <LinkCheckPanel v-else-if="activeTab === 'link-check'" />
      <Capabilities v-else />
    </section>
  </div>
</template>

<style scoped>
.page-header {
  padding: 88px 0 0;
  background: #fafaf9;
}

.container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 0 24px;
}

.page-title {
  font-size: 2.25rem;
  font-weight: 700;
  color: #18181b;
  letter-spacing: -0.03em;
  line-height: 1.1;
  margin: 0 0 12px;
}

.tools-page__body {
  padding-top: 24px;
  padding-bottom: 64px;
}
</style>
