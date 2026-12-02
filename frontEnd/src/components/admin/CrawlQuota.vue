<script setup>
defineProps({
  platforms: { type: Array, default: () => [] },
  loading: Boolean,
  stale: Boolean,
  enforcementDisabled: Boolean,
})

const counters = [
  { prefix: 'list', label: '列表页' },
  { prefix: 'detail', label: '详情页' },
]

const amount = (value) => value == null ? '—' : value
</script>

<template>
  <section class="crawl-quota" aria-labelledby="crawl-quota-title">
    <header class="crawl-quota__header">
      <div>
        <h2 id="crawl-quota-title">安全额度</h2>
        <p>各平台按天独立计数。列表页按搜索结果页计，详情页按岗位详情查询计。</p>
      </div>
      <span v-if="enforcementDisabled" class="crawl-quota__notice">额度校验已关闭</span>
    </header>

    <ul v-if="platforms.length" class="crawl-quota__platforms">
      <li v-for="platform in platforms" :key="platform.platform" class="crawl-quota__platform">
        <h3>{{ platform.platformLabel }}</h3>
        <dl class="crawl-quota__counters">
          <div v-for="counter in counters" :key="counter.prefix">
            <dt>{{ counter.label }}</dt>
            <dd>
              <strong :class="{ 'crawl-quota__exhausted': platform[counter.prefix + 'PagesRemaining'] === 0 }">
                剩余 {{ amount(platform[counter.prefix + 'PagesRemaining']) }} 页
              </strong>
              <span>
                上限 {{ amount(platform[counter.prefix + 'PagesLimit']) }} 页，已占 {{ amount(platform[counter.prefix + 'PagesUsed']) }} 页
              </span>
            </dd>
          </div>
        </dl>
      </li>
    </ul>
    <p v-else-if="loading" class="crawl-quota__status">正在读取额度…</p>
    <p v-else class="crawl-quota__status">暂时无法读取额度，可稍后刷新。</p>

    <p v-if="platforms.length" class="crawl-quota__status">
      {{ stale ? '暂时无法更新，当前显示上次读取的额度。' : '已占包含任务预留，任务结束后按实际请求结算。' }}
    </p>
  </section>
</template>

<style scoped>
.crawl-quota {
  margin-bottom: 20px;
  padding: 18px 20px;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  background: #fff;
  min-width: 0;
}

.crawl-quota__header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 13px;
}

.crawl-quota h2, .crawl-quota h3, .crawl-quota p, .crawl-quota dl, .crawl-quota dd {
  margin: 0;
}

.crawl-quota h2 { font-size: 16px; color: #18181b; }
.crawl-quota h3 { font-size: 14px; color: #292524; }
.crawl-quota p { margin-top: 5px; font-size: 13px; color: #78716c; }
.crawl-quota__notice { color: #b45309; font-size: 13px; }

.crawl-quota__platforms {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 260px), 1fr));
  gap: 10px;
  list-style: none;
  margin: 0;
  padding: 0;
}

.crawl-quota__platform {
  padding: 12px;
  border-radius: 8px;
  background: #fafaf9;
}

.crawl-quota .crawl-quota__counters {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 8px;
}

.crawl-quota dt, .crawl-quota dd span {
  font-size: 12px;
  color: #78716c;
}

.crawl-quota dd strong {
  display: block;
  margin: 2px 0;
  font-size: 15px;
  color: #292524;
  font-variant-numeric: tabular-nums;
}

.crawl-quota dd .crawl-quota__exhausted { color: #b91c1c; }
.crawl-quota .crawl-quota__status { margin-top: 10px; min-height: 1.5em; }

@media (max-width: 600px) {
  .crawl-quota { padding: 14px; }
}
</style>
