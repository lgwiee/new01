<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { checkLink, getLinkCheckStatus, refreshLinkBlocklist } from '@/api/job'
import { useUserStore } from '@/store/user'
// T190: 命中来源表统一到 utils/jobDisplay.js（注意这不是 job.source 的映射）
import { LINK_CHECK_SOURCE_LABEL as SOURCE_LABEL, linkCheckSourceLabel as sourceLabel } from '@/utils/jobDisplay'

/**
 * 链接危险调查面板（T76 ③）。两个入口共用同一个组件：
 *   ① 岗位详情页的「先检查这个链接」（带 url 传入，一键查该岗位的 source_url）
 *   ② 「我的 → 链接安全检查」（空输入，粘贴任意 URL）
 *
 * <p><b>成本模型（和 T29 工商核验完全不同，别混）</b>：零 key、零额度、检查动作不出网。
 * 数据源是两份公开批量 feed（URLhaus + StevenBlack hosts），服务端一次下载、本地比对。
 * 面板上那句「你的链接不会被发送给任何第三方」不是宣传语，是这个功能的实现事实。
 *
 * <p><b>展示上必须做到的三件事（工单点名）</b>：
 * <ol>
 *   <li>可解释：命中要给出<b>是哪张表 + 命中条目原文</b>，用户能拿去自己搜；</li>
 *   <li>不误导：<b>「本次未命中」与「黑名单数据过期」必须分开显示</b>。
 *       这两个都显示绿色"安全"是最容易犯的错 —— 用户会把"没查到"当成"查过且没事"；</li>
 *   <li>诚实：本地黑名单一份都没有时要说"无法判定"，<b>不能说安全</b>。</li>
 * </ol>
 */
const props = defineProps({
  /** 预填的链接（岗位详情页会传岗位的 sourceUrl）。 */
  url: { type: String, default: '' },
  /** 传入 url 后是否自动跑一次（岗位详情页希望点一下就出结论）。 */
  autoCheck: { type: Boolean, default: false }
})

const input = ref(props.url || '')
const loading = ref(false)
const result = ref(null)
const errorMsg = ref('')
const status = ref(null)

watch(() => props.url, (v) => {
  input.value = v || ''
  if (v && props.autoCheck) run()
})

onMounted(async () => {
  loadStatus()
  if (props.url && props.autoCheck) run()
})

/** 读一次数据状况，让用户在检查之前就知道"数据有多新"。 */
async function loadStatus() {
  try {
    const res = await getLinkCheckStatus()
    status.value = res?.data || null
  } catch {
    status.value = null
  }
}

// ── 刷新黑名单（2026-10-21 用户要求）────────────────────────────────────
// 后端 POST /job/link-check/refresh 是**管理员**权限（会出网下载 feed），
// 所以：管理员点了真刷新；普通用户点了给一句明确原因，不静默失败。
const userStore = useUserStore()
const isAdmin = computed(() => Number(userStore.userInfo?.role) === 1)
const refreshing = ref(false)
const refreshMsg = ref('')

async function refresh() {
  if (refreshing.value) return
  if (!isAdmin.value) {
    refreshMsg.value = '刷新黑名单需要管理员权限（该动作会出网下载两份公开 feed）'
    ElMessage.warning('当前账号没有刷新权限，用管理员账号登录后再试')
    return
  }
  refreshing.value = true
  refreshMsg.value = ''
  try {
    const res = await refreshLinkBlocklist()
    if (res?.code === 200) {
      const v = res.data?.blocklistVersion || res.data?.version || ''
      refreshMsg.value = '已刷新' + (v ? '（新版本 ' + v + '）' : '') + '，已重新读取数据状态'
      ElMessage.success('黑名单已刷新')
      await loadStatus()
    } else {
      refreshMsg.value = res?.message || '刷新失败'
    }
  } catch (e) {
    const code = e?.response?.status
    refreshMsg.value = code === 403
      ? '刷新需要管理员权限（后端返回 403）'
      : ('刷新失败：' + (e?.response?.data?.message || e?.message || '未知错误'))
  } finally {
    refreshing.value = false
  }
}

async function run() {
  const u = (input.value || '').trim()
  if (!u) {
    ElMessage.warning('请先粘贴一条要检查的链接')
    return
  }
  if (loading.value) return
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await checkLink(u)
    if (res?.code === 200) {
      result.value = res.data || null
    } else {
      result.value = null
      errorMsg.value = res?.message || '检查失败'
    }
  } catch (e) {
    result.value = null
    errorMsg.value = e?.response?.data?.message || e?.message || '检查请求失败'
  } finally {
    loading.value = false
  }
}

// ==================== 数据新鲜度的三种状态（互相独立，不许合并）====================
// ① 数据可用且未过期  → 什么都不提示
// ② 数据过期          → 橙色提示条 + 结论旁加"（数据可能已过时）"
// ③ 数据完全没加载    → 灰色提示条 + 结论只能是"无法判定"
const dataStale = computed(() => result.value?.dataStale === true)
const blocklistAvailable = computed(() => result.value?.blocklistAvailable !== false)
const notLoaded = computed(() => !!result.value && result.value.blocklistAvailable === false)

/** 是否处于"风险等级需要打折扣"的状态（过期或没数据）。 */
const degraded = computed(() => dataStale.value || notLoaded.value)

const verdictModifier = computed(() => {
  if (!result.value) return ''
  if (notLoaded.value) return '无法判定'
  return dataStale.value ? `${result.value.riskLabel}（数据可能已过时）` : result.value.riskLabel
})

const counts = computed(() => {
  const e = status.value?.entries
  if (!e) return null
  return (e.urlhausUrls || 0) + (e.urlhausHosts || 0) + (e.stevenblackHosts || 0)
})

// T190: 命中来源表已搬到 utils/jobDisplay.js 的 LINK_CHECK_SOURCE_LABEL。

const LEVEL_LABEL = {
  malicious: '恶意',
  suspicious: '可疑',
  safe: '无命中'
}

// T190: sourceLabel 已搬到 utils/jobDisplay.js 的 linkCheckSourceLabel。

function levelLabel(l) {
  return LEVEL_LABEL[l] || l || ''
}

function formatDateTime(v) {
  if (!v) return '未知'
  return String(v).replace('T', ' ').slice(0, 19)
}
</script>

<template>
  <section class="lc">
    <div class="lc__head">
      <h2 class="lc__title">链接安全检查</h2>
      <span class="lc__badge lc__badge--free">零额度</span>
      <span class="lc__badge lc__badge--local">本地比对 · 不外发</span>
      <!-- 2026-10-21：黑名单会过期（>48h 就变橙），给一个显式刷新入口 -->
      <button class="lc__refresh" :disabled="refreshing" @click="refresh">
        {{ refreshing ? '刷新中…' : '刷新黑名单' }}
      </button>
    </div>

    <p v-if="refreshMsg" class="lc__refreshMsg">{{ refreshMsg }}</p>

    <p class="lc__lead">
      把链接与我们本地的两份公开黑名单（URLhaus 恶意链接库 + StevenBlack 域名黑名单）做比对，
      告诉你它<b>有没有被收录过</b>、命中的是哪一条。整个过程在本机完成，
      <b>你粘贴的链接不会被发送给任何第三方站点</b>。
    </p>

    <div class="lc-input">
      <input
        v-model="input"
        class="lc-input__box"
        type="text"
        placeholder="粘贴要检查的链接，例如 https://www.example.com/page"
        @keyup.enter="run"
      />
      <button class="lc-input__btn" :disabled="loading" @click="run">
        {{ loading ? '检查中…' : '开始检查' }}
      </button>
    </div>

    <!-- 数据新鲜度：检查前就先亮出来，别等结论出来才说 -->
    <p v-if="status" class="lc__data" :class="{ 'lc__data--stale': status.dataStale }">
      <template v-if="status.loaded">
        黑名单数据：<b>{{ counts }} 条</b>（URLhaus {{ status.entries?.urlhausUrls }} 条链接 /
        {{ status.entries?.urlhausHosts }} 个主机，StevenBlack {{ status.entries?.stevenblackHosts }} 个域名）
        · 版本 {{ status.blocklistVersion }}
      </template>
      <template v-else>
        本地黑名单尚未加载：检查只会跑自建形态规则，<b>不会做黑名单比对</b>。
      </template>
    </p>

    <p v-if="errorMsg" class="lc__error">{{ errorMsg }}</p>

    <!-- ★ 情况 A：数据过期 —— 与"未命中"分开，单独一条橙色提示 -->
    <div v-if="result && dataStale" class="lc-banner lc-banner--stale">
      <b>黑名单数据已过期。</b>
      当前用的是 {{ result.blocklistAgeHours }} 小时前更新的数据（超过 48 小时阈值）。
      本次比对可能<b>漏掉最近新出现的恶意链接</b>，所以即便显示"未命中"，也不能当成"安全"的证明。
    </div>

    <!-- ★ 情况 B：数据完全没加载 —— 比过期更严重，结论只能是"无法判定" -->
    <div v-if="result && notLoaded" class="lc-banner lc-banner--unknown">
      <b>本地黑名单尚未加载，本次没有做任何黑名单比对。</b>
      只跑了自建形态规则，所以这个结论<b>不能读作"安全"</b>。
    </div>

    <div v-if="result" class="lc-result" :class="'lc-result--' + (notLoaded ? 'unknown' : result.riskLevel)">
      <div class="lc-result__head">
        <span class="lc-verdict">{{ verdictModifier }}</span>
        <span class="lc-result__host">{{ result.host }}</span>
      </div>

      <p class="lc-result__advice">{{ result.advice }}</p>

      <!-- 凭什么这么说：每条命中都摊开，含来源表 / 等级 / 命中条目原文 / 原因 -->
      <div v-if="result.hits && result.hits.length" class="lc-hits">
        <p class="lc-hits__title">凭什么这么说（{{ result.hits.length }} 条命中）</p>
        <ul>
          <li v-for="(h, i) in result.hits" :key="i" class="lc-hits__item">
            <div class="lc-hits__line">
              <span class="lc-hits__src" :class="'lc-hits__src--' + h.source">{{ sourceLabel(h.source) }}</span>
              <span class="lc-hits__lvl" :class="'lc-hits__lvl--' + h.level">{{ levelLabel(h.level) }}</span>
              <code class="lc-hits__entry">{{ h.entry }}</code>
            </div>
            <p class="lc-hits__detail">{{ h.detail }}</p>
          </li>
        </ul>
      </div>

      <dl class="lc-grid">
        <div class="lc-grid__row">
          <dt>风险等级</dt>
          <dd>
            <code class="lc-grid__mono">{{ notLoaded ? 'unknown' : result.riskLevel }}</code>
            <span v-if="notLoaded" class="lc-grid__warn">未能比对</span>
            <span v-else-if="dataStale" class="lc-grid__warn">数据过期</span>
            <span v-else-if="result.riskLevel === 'safe'" class="lc-grid__hint">已比对，未命中</span>
          </dd>
        </div>
        <div class="lc-grid__row">
          <dt>命中来源</dt>
          <dd>{{ sourceLabel(result.matchedSource) }}</dd>
        </div>
        <div v-if="result.matchedEntry" class="lc-grid__row">
          <dt>命中条目</dt>
          <dd class="lc-grid__mono lc-grid__break">{{ result.matchedEntry }}</dd>
        </div>
        <div class="lc-grid__row">
          <dt>检查时间</dt>
          <dd>{{ formatDateTime(result.checkedAt) }}</dd>
        </div>
        <div class="lc-grid__row">
          <dt>黑名单版本</dt>
          <dd class="lc-grid__break">{{ result.blocklistVersion || '未知（本地黑名单未加载）' }}</dd>
        </div>
        <div class="lc-grid__row">
          <dt>数据新旧</dt>
          <dd>
            <template v-if="result.blocklistAgeHours != null">
              {{ result.blocklistAgeHours }} 小时前更新
              <span v-if="dataStale" class="lc-grid__warn">已过期</span>
            </template>
            <template v-else>未知</template>
          </dd>
        </div>
        <div class="lc-grid__row">
          <dt>可选增强</dt>
          <dd>
            Google Safe Browsing：
            <template v-if="result.safeBrowsing?.invoked">
              已启用并已调用（结果 {{ result.safeBrowsing?.verdict }}）
            </template>
            <template v-else>
              未启用（默认关闭 —— 开启后会把你的链接发给 Google，与"不外发"的口径冲突）
            </template>
          </dd>
        </div>
      </dl>

      <ul v-if="result.notes && result.notes.length" class="lc-notes">
        <li v-for="(n, i) in result.notes" :key="i">{{ n }}</li>
      </ul>
    </div>

    <p class="lc__foot">
      判定依据是<b>公开黑名单 + 链接形态规则</b>，不是内容扫描：
      没被收录不代表绝对安全（新注册的钓鱼站不可能在库里），被收录也不代表这条具体链接一定有恶意。
      结论仅供参考，最终请以你对目标域名的判断为准。
    </p>
  </section>
</template>

<style scoped lang="scss">
.lc {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 24px;
  margin-bottom: 16px;
}

.lc__head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

/* 2026-10-21：刷新黑名单按钮（靠右） */
.lc__refresh {
  margin-left: auto;
  padding: 5px 12px;
  font-size: 0.8125rem;
  color: #ea580c;
  background: #fff;
  border: 1px solid #99f6e4;
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.15s, border-color 0.15s;
}

.lc__refresh:hover:not(:disabled) {
  background: #f0fdfa;
  border-color: #2dd4bf;
}

.lc__refresh:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.lc__refreshMsg {
  margin: 0 0 10px;
  font-size: 0.8125rem;
  color: #ea580c;
  background: #f0fdfa;
  border: 1px solid #ccfbf1;
  border-radius: 8px;
  padding: 6px 10px;
}

.lc__title {
  font-size: 1rem;
  font-weight: 600;
  color: #18181b;
  margin: 0;
}

.lc__badge {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 999px;
  line-height: 18px;
}
.lc__badge--free {
  color: #15803d;
  background: #dcfce7;
  border: 1px solid #86efac;
}
.lc__badge--local {
  color: #3730a3;
  background: #eef2ff;
  border: 1px solid #c7d2fe;
}

.lc__lead {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 14px;
}

/* 输入区 */
.lc-input {
  display: flex;
  gap: 8px;
  margin-bottom: 10px;
}
.lc-input__box {
  flex: 1;
  min-width: 0;
  height: 38px;
  padding: 0 12px;
  font-size: 13px;
  color: #292524;
  background: #fafaf9;
  border: 1px solid #d6d3d1;
  border-radius: 8px;
  outline: none;
  transition: border-color 0.16s ease, background 0.16s ease;
}
.lc-input__box:focus {
  background: #fff;
  border-color: #a5b4fc;
}
.lc-input__btn {
  flex: none;
  height: 38px;
  padding: 0 18px;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  background: #4338ca;
  border: 1px solid #4338ca;
  border-radius: 8px;
  cursor: pointer;
  transition: background 0.16s ease;
}
.lc-input__btn:hover:not(:disabled) {
  background: #3730a3;
}
.lc-input__btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.lc__data {
  font-size: 12px;
  color: #78716c;
  line-height: 1.7;
  margin: 0 0 12px;
  word-break: break-all;
}
.lc__data--stale {
  color: #b45309;
}

.lc__error {
  font-size: 12px;
  color: #b91c1c;
  background: #fef2f2;
  border-left: 3px solid #fca5a5;
  padding: 8px 10px;
  border-radius: 0 6px 6px 0;
  margin: 0 0 12px;
}

/* 两种情况各自的提示条 —— 颜色区分：过期=琥珀，未加载=灰 */
.lc-banner {
  font-size: 12px;
  line-height: 1.8;
  padding: 10px 12px;
  border-radius: 8px;
  margin-bottom: 12px;
}
.lc-banner--stale {
  color: #92400e;
  background: #fffbeb;
  border: 1px solid #fcd34d;
}
.lc-banner--unknown {
  color: #44403c;
  background: #f5f5f4;
  border: 1px solid #d6d3d1;
}

/* 结果卡 */
.lc-result {
  border: 1px solid #e7e5e4;
  border-left-width: 4px;
  border-radius: 10px;
  padding: 14px 16px;
  background: #fafaf9;
  margin-bottom: 12px;
}
.lc-result--malicious {
  border-left-color: #dc2626;
  background: #fef2f2;
}
.lc-result--suspicious {
  border-left-color: #f59e0b;
  background: #fffbeb;
}
.lc-result--safe {
  border-left-color: #16a34a;
  background: #f0fdf4;
}
.lc-result--unknown {
  border-left-color: #a8a29e;
  background: #f5f5f4;
}

.lc-result__head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.lc-verdict {
  font-size: 15px;
  font-weight: 700;
  color: #18181b;
}
.lc-result--malicious .lc-verdict {
  color: #b91c1c;
}
.lc-result--suspicious .lc-verdict {
  color: #b45309;
}
.lc-result--safe .lc-verdict {
  color: #15803d;
}
.lc-result__host {
  font-size: 12px;
  color: #78716c;
  font-family: ui-monospace, Consolas, monospace;
  word-break: break-all;
}
.lc-result__advice {
  font-size: 13px;
  color: #44403c;
  line-height: 1.8;
  margin: 0 0 10px;
}

/* 命中清单 */
.lc-hits {
  margin-bottom: 12px;
}
.lc-hits__title {
  font-size: 12px;
  font-weight: 600;
  color: #57534e;
  margin: 0 0 6px;
}
.lc-hits ul {
  list-style: none;
  margin: 0;
  padding: 0;
}
.lc-hits__item {
  padding: 8px 0;
  border-top: 1px dashed #e7e5e4;
}
.lc-hits__item:first-child {
  border-top: none;
}
.lc-hits__line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.lc-hits__src {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  color: #3730a3;
  background: #eef2ff;
  border: 1px solid #c7d2fe;
}
.lc-hits__src--SELF_RULE {
  color: #57534e;
  background: #f5f5f4;
  border-color: #d6d3d1;
}
.lc-hits__lvl {
  font-size: 11px;
  font-weight: 600;
}
.lc-hits__lvl--malicious {
  color: #b91c1c;
}
.lc-hits__lvl--suspicious {
  color: #b45309;
}
.lc-hits__entry {
  font-size: 12px;
  color: #292524;
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 4px;
  padding: 1px 6px;
  word-break: break-all;
  font-family: ui-monospace, Consolas, monospace;
}
.lc-hits__detail {
  font-size: 12px;
  color: #57534e;
  line-height: 1.7;
  margin: 4px 0 0;
}

/* 字段表 */
.lc-grid {
  margin: 0;
  padding: 10px 12px;
  background: #fff;
  border: 1px solid #f0eeec;
  border-radius: 8px;
}
.lc-grid__row {
  display: flex;
  gap: 12px;
  font-size: 12px;
  line-height: 24px;
}
.lc-grid__row dt {
  width: 92px;
  flex: none;
  color: #a8a29e;
}
.lc-grid__row dd {
  margin: 0;
  color: #292524;
}
.lc-grid__mono {
  font-family: ui-monospace, Consolas, monospace;
}
.lc-grid__break {
  word-break: break-all;
}
.lc-grid__warn {
  margin-left: 6px;
  font-size: 11px;
  padding: 0 5px;
  border-radius: 4px;
  color: #b45309;
  background: #fef3c7;
}
.lc-grid__hint {
  margin-left: 6px;
  font-size: 11px;
  color: #15803d;
}

.lc-notes {
  margin: 10px 0 0;
  padding-left: 18px;
}
.lc-notes li {
  font-size: 12px;
  color: #78716c;
  line-height: 1.8;
}

.lc__foot {
  font-size: 11px;
  color: #a8a29e;
  line-height: 1.8;
  margin: 0;
}
</style>
