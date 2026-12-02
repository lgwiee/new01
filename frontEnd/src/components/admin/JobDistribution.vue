<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { getIndustryDistribution, getJobTypeDistribution } from '@/api/admin'
import { groupIndustries, rankDistribution } from '@/utils/industryDistribution'

const modes = [
  { key: 'industry', label: '企业行业', request: getIndustryDistribution },
  { key: 'role', label: '岗位类型', request: getJobTypeDistribution },
]
const state = reactive({
  industry: { loading: true, error: false, data: [], expanded: false },
  role: { loading: true, error: false, data: [], expanded: false },
})
const mode = ref('industry')
const current = computed(() => state[mode.value])
const industry = computed(() => groupIndustries(state.industry.data))
const role = computed(() => rankDistribution(state.role.data))
const total = computed(() => mode.value === 'industry'
  ? industry.value.total
  : role.value.reduce((sum, row) => sum + row.value, 0))
const rows = computed(() => mode.value === 'industry' ? industry.value.groups : role.value)
const INITIAL_ROWS = 6
const shown = computed(() => current.value.expanded ? rows.value : rows.value.slice(0, INITIAL_ROWS))
const number = new Intl.NumberFormat('zh-CN')
const percent = new Intl.NumberFormat('zh-CN', { style: 'percent', maximumFractionDigits: 1 })
const ratio = (value) => total.value ? value / total.value : 0

const load = async ({ key, request }) => {
  const target = state[key]
  target.loading = true
  target.error = false
  try {
    const res = await request()
    if (res.code === 200 && Array.isArray(res.data)) target.data = res.data
    else target.error = true
  } catch {
    target.error = true
  } finally {
    target.loading = false
  }
}

onMounted(() => modes.forEach(load))
</script>

<template>
  <section class="job-distribution" aria-labelledby="job-distribution-title">
    <header class="job-distribution__header">
      <h2 id="job-distribution-title">岗位与行业分布</h2>
      <span class="job-distribution__scope">当前在招</span>
    </header>

    <div class="job-distribution__body">
      <div class="job-distribution__modes" aria-label="统计维度">
        <button
          v-for="item in modes"
          :key="item.key"
          type="button"
          :aria-pressed="mode === item.key"
          @click="mode = item.key"
        >{{ item.label }}</button>
      </div>

      <p v-if="current.loading" class="job-distribution__message">正在读取统计…</p>
      <div v-else-if="current.error" class="job-distribution__message">
        暂时无法读取统计。
        <button type="button" class="job-distribution__more" @click="load(modes.find(item => item.key === mode))">重试</button>
      </div>
      <template v-else>
        <div class="job-distribution__totals">
          <span>在招岗位 <strong>{{ number.format(total) }}</strong></span>
          <template v-if="mode === 'industry'">
            <span>已填写行业 <strong>{{ number.format(total - industry.missing) }}</strong></span>
            <span>未填写行业 <strong>{{ number.format(industry.missing) }}</strong></span>
          </template>
        </div>

        <p v-if="!rows.length" class="job-distribution__message">{{ total ? '暂无已填写的行业。' : '暂无在招岗位数据。' }}</p>
        <div v-else :key="mode" class="job-distribution__ranking">
          <component :is="mode === 'industry' ? 'details' : 'div'" v-for="row in shown" :key="row.id ?? row.name" class="job-distribution__row">
            <component :is="mode === 'industry' ? 'summary' : 'div'" class="job-distribution__rowTitle">
              <span class="job-distribution__name">
                <span v-if="mode === 'industry'" class="job-distribution__caret" aria-hidden="true">›</span>
                <span>{{ row.label ?? row.name }}</span>
              </span>
              <span class="job-distribution__numbers">
                <strong>{{ number.format(row.value) }}</strong>
                <span>{{ percent.format(ratio(row.value)) }}</span>
              </span>
              <span class="job-distribution__track" aria-hidden="true">
                <span :style="{ width: ratio(row.value) * 100 + '%' }"></span>
              </span>
            </component>
            <ul v-if="mode === 'industry'" class="job-distribution__subgroups">
              <li v-for="item in row.items" :key="item.name">
                <span>{{ item.name }}</span><strong>{{ number.format(item.value) }}</strong>
              </li>
            </ul>
          </component>
        </div>
        <button
          v-if="rows.length > INITIAL_ROWS"
          type="button"
          class="job-distribution__more"
          :aria-expanded="current.expanded"
          @click="current.expanded = !current.expanded"
        >{{ current.expanded ? '收起' : '查看全部 ' + rows.length + ' 类' }}</button>
      </template>
    </div>
  </section>
</template>

<style scoped>
.job-distribution {
  min-width: 0;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  background: #fff;
  color: #44403c;
}
.job-distribution__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding: 15px 18px;
  border-bottom: 1px solid #f0efed;
}
.job-distribution h2 { font-size: 15px; margin: 0; color: #292524; }
.job-distribution__scope { color: #78716c; font-size: 12px; }
.job-distribution__body { padding: 12px 18px 16px; }
.job-distribution__modes { display: flex; flex-wrap: wrap; gap: 4px; }
.job-distribution__modes button {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  color: #57534e;
  border-radius: 6px;
  cursor: pointer;
  padding: 5px 10px;
  font-size: 12px;
}
.job-distribution__modes [aria-pressed='true'] { color: #9a3412; border-color: #fed7aa; background: #fff7ed; font-weight: 600; }
.job-distribution__message { margin: 12px 0 4px; font-size: 13px; color: #78716c; }
.job-distribution__totals { display: flex; gap: 6px 10px; flex-wrap: wrap; margin: 9px 0 6px; font-size: 12px; color: #78716c; }
.job-distribution__totals strong { color: #292524; }
.job-distribution__row { border-bottom: 1px solid #f0efed; }
.job-distribution summary { cursor: pointer; list-style: none; }
.job-distribution summary::-webkit-details-marker { display: none; }
.job-distribution__rowTitle {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 4px 8px;
  padding: 7px 0 8px;
  align-items: center;
  font-size: 13px;
}
.job-distribution__name { display: flex; align-items: baseline; gap: 4px; min-width: 0; overflow-wrap: anywhere; }
.job-distribution__caret { color: #78716c; font-size: 16px; line-height: 1; }
.job-distribution details[open] .job-distribution__caret { transform: rotate(90deg); }
.job-distribution__numbers { display: flex; align-items: baseline; justify-content: end; gap: 7px; font-variant-numeric: tabular-nums; }
.job-distribution__numbers > span { min-width: 4ch; color: #78716c; text-align: right; font-size: 12px; }
.job-distribution__track { grid-column: 1 / -1; height: 4px; border-radius: 4px; background: #f5f5f4; overflow: hidden; }
.job-distribution__track > span { display: block; height: 100%; border-radius: 4px; background: #ea580c; }
.job-distribution__subgroups { list-style: none; margin: 0 0 7px; padding: 4px 8px; background: #fafaf9; border-radius: 6px; }
.job-distribution__subgroups li { display: flex; justify-content: space-between; gap: 6px; padding: 3px 0; font-size: 12px; overflow-wrap: anywhere; }
.job-distribution__more { border: 0; background: none; padding: 4px 0; margin-top: 6px; color: #9a3412; font-size: 13px; cursor: pointer; }
</style>
