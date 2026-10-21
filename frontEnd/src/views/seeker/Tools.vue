<script setup>
// T86-P1/P2：采集工具下载页（极简）。
// 内容全部复用 T85-P3 的 ToolDownloadPanel（是什么 / 下载 / sha256 校验 / 三步安装），
// 这里只提供一个"一眼看到、一键下载"的落地页，不新增任何复杂逻辑。
//
// 2026-10-21（用户要求）：把「链接安全检查」也收进本页，做成**工具聚合页** ——
// 原来它散在「我的 → 链接安全检查」，同一类"自查工具"分成两处没有道理。
// 同时「我的」里的「下载采集工具」入口删掉，避免三处重复入口。
import ToolDownloadPanel from '@/components/business/ToolDownloadPanel.vue'
import LinkCheckPanel from '@/components/business/LinkCheckPanel.vue'
</script>

<template>
  <div class="tools-page">
    <section class="page-header">
      <div class="container">
        <div class="page-header__content">
          <h1 class="page-title">工具</h1>
          <p class="page-subtitle">
            数据不够？自己采 —— 下载一键安装包把岗位补进平台；投递之前，先用链接安全检查核一下来源。
          </p>
        </div>
      </div>
    </section>

    <section class="container tools-page__body">
      <ToolDownloadPanel />

      <!-- 链接安全检查：与岗位详情页/投稿面板共用同一个组件，零额度、本地比对、不外发 -->
      <div class="tools-page__separator"></div>
      <LinkCheckPanel />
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

.tools-page__separator {
  height: 1px;
  background: #e7e5e4;
  margin: 40px 0;
}

.tools-page__body {
  padding-top: 32px;
  padding-bottom: 64px;
}
</style>
