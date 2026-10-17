<script setup>
// T86-P1/P2：采集工具下载页（极简）。
// 内容全部复用 T85-P3 的 ToolDownloadPanel（是什么 / 下载 / sha256 校验 / 三步安装），
// 这里只提供一个"一眼看到、一键下载"的落地页，不新增任何复杂逻辑。
import ToolDownloadPanel from '@/components/business/ToolDownloadPanel.vue'
</script>

<template>
  <div class="tools-page">
    <section class="page-header">
      <div class="container">
        <div class="page-header__content">
          <h1 class="page-title">采集工具</h1>
          <p class="page-subtitle">数据不够？自己采 —— 下载一键安装包，把招聘网站的岗位补进平台。</p>
        </div>
      </div>
    </section>

    <section class="container tools-page__body">
      <ToolDownloadPanel />
    </section>
  </div>
</template>

<style scoped>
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

.tools-page__body {
  padding-top: 32px;
  padding-bottom: 64px;
}
</style>
