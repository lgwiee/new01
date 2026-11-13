<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { ElMessageBox } from 'element-plus/es/components/message-box/index.mjs'
import { verifyJobCompany, getVerifyQuotaNote } from '@/api/job'

/**
 * 工商主体核验面板（T29 混合方案的落点）。
 *
 * <p>三层成本完全不同的核验方式，在这一块面板里让用户自己选：
 * <ol>
 *   <li><b>本地规则</b> —— 拿到的就是缓存里的结论（可能是"匿名名称不可核验"），
 *       0 次调用；</li>
 *   <li><b>去官方公示系统</b> —— 开新窗口，用户人工核对，<b>不消耗额度</b>；</li>
 *   <li><b>用天眼AI核验</b> —— 消耗账号额度，按钮旁写明，且点之前二次确认。</li>
 * </ol>
 *
 * <p><b>措辞红线</b>：不得出现"假公司"。系统能做的是"查工商登记"，
 * 做不了"判真假" —— 查不到只能叫"查无此企业"，不能叫"这家是假的"。
 * 这个区分不是措辞洁癖：BOSS 对部分岗位隐藏真实公司名，
 * 匿名化 ≠ 虚假，把两者混为一谈会冤枉真实企业。
 *
 * <p>面板只负责"展示 + 触发"，不自己发 credibility 请求 ——
 * 缓存态结论由父组件传进来（父组件已经拿了，再请求一次是浪费）。
 */
const props = defineProps({
  /** 岗位 ID。核验是按岗位发起，因为入口在岗位详情上。 */
  jobId: { type: [Number, String], required: true },
  /** 库内公司名（原样）。与工商全名是两回事，这里显示的是前者。 */
  companyName: { type: String, default: '' },
  /** 已有的核验结论（一般来自 /job/{id}/credibility，读缓存 0 成本）。 */
  verification: { type: Object, default: null }
})

const emit = defineEmits(['updated'])

/** 当前结论。初始取父组件给的缓存态。 */
const result = ref(props.verification || null)
const verifying = ref(false)

/** 额度说明（后端是唯一口径来源，前端不硬编码"10 家""2 次"这类数字）。 */
const quota = ref(null)

watch(
  () => props.verification,
  (v) => {
    // 父组件刷新（比如切了岗位）时跟着换，但不覆盖用户刚点出来的新结果
    if (v && !verifying.value) result.value = v
  }
)

onMounted(async () => {
  try {
    const res = await getVerifyQuotaNote()
    quota.value = res?.data || null
  } catch {
    // 拿不到说明就退回最保守的写法：按钮上只写"会消耗额度"，不承诺具体次数
    quota.value = null
  }
})

const status = computed(() => result.value?.status || 'UNCHECKED')
const hasData = computed(() => !!result.value?.matchedName)
const fromCache = computed(() => !!result.value?.fromCache)

/** 结论 -> 配色。STAFFING 单独给一个显眼的橙色，它是这套里最有价值的那条结论。 */
const STATUS_CLASS = {
  UNCHECKED: 'cv-tag--idle',
  VERIFIED: 'cv-tag--ok',
  STAFFING: 'cv-tag--staffing',
  ABNORMAL: 'cv-tag--bad',
  NOT_FOUND: 'cv-tag--missing',
  UNKNOWN: 'cv-tag--unknown'
}

const statusLabel = computed(() => result.value?.statusLabel || '未核验')
const statusClass = computed(() => STATUS_CLASS[status.value] || 'cv-tag--idle')

/** 工商登记状态异常与否，决定 regStatus 的配色。 */
const regStatusAbnormal = computed(() => status.value === 'ABNORMAL')

function formatDateTime(v) {
  if (!v) return '未知'
  return String(v).replace('T', ' ').slice(0, 19)
}

/** 官方公示系统地址：后端给前缀，前端拼公司名并转义，避免中文/特殊字符出问题。 */
function officialUrl() {
  const base = quota.value?.officialSiteUrl
  if (!base) return 'https://www.gsxt.gov.cn/'
  return base + encodeURIComponent(props.companyName || '')
}

function openOfficial() {
  window.open(officialUrl(), '_blank', 'noopener,noreferrer')
}

const checklist = computed(() => quota.value?.officialChecklist || [])

async function doVerify() {
  if (verifying.value) return
  const name = props.companyName || '该公司'
  const cacheHint = hasData.value
    ? '已有核验记录，会先读缓存，命中缓存则不消耗额度。'
    : '需要调用外部工具，会消耗账号额度。'
  try {
    await ElMessageBox.confirm(
      `将核验「${name}」在工商登记库中的主体信息。${cacheHint}`,
      '用天眼AI核验',
      {
        confirmButtonText: '确认核验',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )
  } catch {
    return
  }

  verifying.value = true
  try {
    const res = await verifyJobCompany(props.jobId, false)
    result.value = res?.data || null
    emit('updated', result.value)

    if (fromCache.value) {
      ElMessage.success('已从本地缓存取出核验结果，本次未消耗额度')
    } else if (status.value === 'UNKNOWN') {
      // 无凭证 / 额度用尽 / 超时都会走到这里。原样转述后端给的原因，不美化
      ElMessage.warning(result.value?.note || '本次未能完成核验')
    } else {
      ElMessage.success(`核验完成：${statusLabel.value}`)
    }
  } catch (e) {
    const msg = e?.response?.data?.message || e?.message || '核验请求失败'
    ElMessage.error(msg)
  } finally {
    verifying.value = false
  }
}
</script>

<template>
  <section class="cv">
    <div class="cv__head">
      <h2 class="cv__title">企业主体核验</h2>
      <span class="cv-tag" :class="statusClass">{{ statusLabel }}</span>
      <span v-if="fromCache" class="cv__cache">来自本地缓存 · 本次 0 次调用</span>
    </div>

    <p class="cv__lead">
      核验的是企业在<b>工商登记库</b>里的主体信息。<b>核验不了"岗位真假"</b>——
      查不到只说明这个名字在工商库中检索不到，不等于这家企业有问题。
    </p>

    <!-- 用工牌照：这是 T29 最有价值的结论，给出原文证据而不是只给一句判断 -->
    <div v-if="result?.staffingLicense" class="cv-license">
      <div class="cv-license__head">
        <span class="cv-license__title">经营范围含用工服务牌照</span>
        <span v-for="t in result.staffingTerms" :key="t" class="cv-license__term">{{ t }}</span>
      </div>
      <p v-if="result.licenseEvidence" class="cv-license__evidence">
        许可项目原文：{{ result.licenseEvidence }}
      </p>
      <p class="cv-license__note">
        持牌本身是合法经营资质。<b>这条信号说明的是"该主体以人力资源服务为业"</b>，
        岗位是否由它直接用人、是否与你签劳动合同，需要另行确认。
      </p>
    </div>

    <!-- 工商登记明细 -->
    <dl v-if="hasData" class="cv-grid">
      <div class="cv-grid__row">
        <dt>工商全名</dt>
        <dd>{{ result.matchedName }}</dd>
      </div>
      <div v-if="result.creditCode" class="cv-grid__row">
        <dt>统一社会信用代码</dt>
        <dd class="cv-grid__mono">{{ result.creditCode }}</dd>
      </div>
      <div v-if="result.regStatus" class="cv-grid__row">
        <dt>登记状态</dt>
        <dd :class="{ 'cv-grid__bad': regStatusAbnormal }">{{ result.regStatus }}</dd>
      </div>
      <div v-if="result.legalPerson" class="cv-grid__row">
        <dt>法定代表人</dt>
        <dd>{{ result.legalPerson }}</dd>
      </div>
      <div v-if="result.establishedAt" class="cv-grid__row">
        <dt>成立日期</dt>
        <dd>{{ result.establishedAt }}</dd>
      </div>
      <div v-if="result.regCapital" class="cv-grid__row">
        <dt>注册资本</dt>
        <dd>{{ result.regCapital }}</dd>
      </div>
      <div v-if="result.staffNumRange" class="cv-grid__row">
        <dt>参保人数</dt>
        <dd>
          {{ result.staffNumRange }}
          <span v-if="result.staffSizeMismatch" class="cv-grid__warn">与岗位声称规模差距较大</span>
        </dd>
      </div>
    </dl>

    <!-- 锚定过程：162 家候选里怎么挑出这一家的，必须可复核 -->
    <div v-if="hasData && (result.candidateCount || result.matchReason)" class="cv-match">
      <span class="cv-match__label">主体锚定</span>
      <span v-if="result.candidateCount" class="cv-match__count">
        命中 {{ result.candidateCount }} 家候选
      </span>
      <span v-if="result.matchReason" class="cv-match__reason">{{ result.matchReason }}</span>
      <span v-if="result.ambiguous" class="cv-match__warn">候选不唯一，结论需保留</span>
    </div>

    <p v-if="result?.nameMismatch" class="cv__warn">
      岗位上的公司名与工商全名差异较大，核验结果可能对应的不是同一主体，请自行比对。
    </p>

    <!-- 说明/错误原文。额度报错就放在这里，原样转述 -->
    <p v-if="result?.note" class="cv__note" :class="{ 'cv__note--warn': status === 'UNKNOWN' }">
      {{ result.note }}
    </p>

    <p v-if="result?.checkedAt" class="cv__time">
      核验时间：{{ formatDateTime(result.checkedAt) }}
      <template v-if="result.source"> · 数据来源：{{ result.source }}</template>
    </p>

    <!-- 两个按钮：左边零成本，右边消耗额度。顺序固定 —— 
         把花钱的那个放在零成本选项之后，用户才有机会先看一眼免费的。 -->
    <div class="cv-actions">
      <button class="cv-btn cv-btn--free" @click="openOfficial">
        去官方公示系统核验
        <span class="cv-btn__cost cv-btn__cost--free">不消耗额度</span>
      </button>
      <button class="cv-btn cv-btn--paid" :disabled="verifying" @click="doVerify">
        <span v-if="verifying">核验中...</span>
        <span v-else>用天眼AI核验</span>
        <!-- 成本必须在按钮上写明，不能藏在提示里 -->
        <span class="cv-btn__cost cv-btn__cost--paid">
          会消耗账号额度{{ hasData ? '（有缓存则不消耗）' : '' }}
        </span>
      </button>
    </div>

    <div v-if="checklist.length" class="cv-checklist">
      <p class="cv-checklist__title">在官方公示系统里重点看这几项：</p>
      <ul>
        <li v-for="(c, i) in checklist" :key="i">{{ c }}</li>
      </ul>
    </div>

    <p class="cv__foot">
      <template v-if="quota">
        单次最多核验 {{ quota.maxBatchPerRequest }} 家，单家最多 {{ quota.maxCallsPerCompany }} 次调用；
        已核验过的公司再次查看为 0 次调用。<br />
      </template>
      {{ quota?.disclaimer || '仅在你主动点击时核验，不做全量、定时或后台核验。' }}
    </p>
  </section>
</template>

<style scoped lang="scss">
.cv {
  background: #fff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 20px 24px;
  margin-bottom: 16px;
}

.cv__head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}

.cv__title {
  font-size: 1rem;
  font-weight: 600;
  color: #18181b;
  margin: 0;
}

.cv__cache {
  font-size: 11px;
  color: #a8a29e;
}

.cv__lead {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 12px;
}

.cv-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 600;
  line-height: 18px;
}

.cv-tag--idle {
  color: #57534e;
  background: #f5f5f4;
  border: 1px solid #e7e5e4;
}
.cv-tag--ok {
  color: #15803d;
  background: #dcfce7;
  border: 1px solid #86efac;
}
.cv-tag--staffing {
  color: #c2410c;
  background: #ffedd5;
  border: 1px solid #fdba74;
}
.cv-tag--bad {
  color: #b91c1c;
  background: #fee2e2;
  border: 1px solid #fca5a5;
}
.cv-tag--missing {
  color: #a16207;
  background: #fef3c7;
  border: 1px solid #fcd34d;
}
.cv-tag--unknown {
  color: #6b7280;
  background: #f3f4f6;
  border: 1px solid #e5e7eb;
}

/* 牌照块 */
.cv-license {
  background: #fff7ed;
  border: 1px solid #fdba74;
  border-radius: 10px;
  padding: 12px 14px;
  margin-bottom: 12px;
}
.cv-license__head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.cv-license__title {
  font-size: 13px;
  font-weight: 700;
  color: #9a3412;
}
.cv-license__term {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  color: #9a3412;
  background: #ffedd5;
  border: 1px solid #fdba74;
}
.cv-license__evidence {
  font-size: 12px;
  color: #7c2d12;
  line-height: 1.7;
  margin: 6px 0 0;
  word-break: break-all;
}
.cv-license__note {
  font-size: 12px;
  color: #9a3412;
  line-height: 1.7;
  margin: 6px 0 0;
}

/* 工商明细 */
.cv-grid {
  margin: 0 0 12px;
  padding: 12px 16px;
  background: #fafaf9;
  border: 1px solid #f0eeec;
  border-radius: 10px;
}
.cv-grid__row {
  display: flex;
  gap: 12px;
  font-size: 13px;
  line-height: 24px;
}
.cv-grid__row dt {
  width: 112px;
  flex: none;
  color: #a8a29e;
}
.cv-grid__row dd {
  margin: 0;
  color: #292524;
  word-break: break-all;
}
.cv-grid__mono {
  font-family: ui-monospace, Consolas, monospace;
}
.cv-grid__bad {
  color: #b91c1c;
  font-weight: 600;
}
.cv-grid__warn {
  margin-left: 6px;
  font-size: 11px;
  padding: 0 5px;
  border-radius: 4px;
  color: #b45309;
  background: #fef3c7;
}

/* 锚定 */
.cv-match {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 12px;
  margin-bottom: 10px;
}
.cv-match__label {
  color: #a8a29e;
}
.cv-match__count {
  color: #4338ca;
  font-weight: 600;
}
.cv-match__reason {
  color: #57534e;
}
.cv-match__warn {
  color: #b45309;
  padding: 0 5px;
  border-radius: 4px;
  background: #fef3c7;
}

.cv__warn {
  font-size: 12px;
  color: #b45309;
  background: #fffbeb;
  border-left: 3px solid #fcd34d;
  padding: 8px 10px;
  border-radius: 0 6px 6px 0;
  line-height: 1.7;
  margin: 0 0 10px;
}

.cv__note {
  font-size: 12px;
  color: #78716c;
  background: #fafaf9;
  border-left: 3px solid #d6d3d1;
  padding: 8px 10px;
  margin: 0 0 10px;
  line-height: 1.7;
  word-break: break-all;
}
.cv__note--warn {
  color: #92400e;
  background: #fffbeb;
  border-left-color: #fbbf24;
}

.cv__time {
  font-size: 12px;
  color: #a8a29e;
  margin: 0 0 12px;
}

/* 按钮 */
.cv-actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.cv-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 8px 14px;
  border-radius: 8px;
  font-size: 13px;
  cursor: pointer;
  border: 1px solid transparent;
  transition: all 0.16s ease;
}
.cv-btn--free {
  color: #3730a3;
  background: #eef2ff;
  border-color: #c7d2fe;
}
.cv-btn--free:hover {
  background: #e0e7ff;
}
.cv-btn--paid {
  color: #9a3412;
  background: #fff7ed;
  border-color: #fdba74;
}
.cv-btn--paid:hover:not(:disabled) {
  background: #ffedd5;
}
.cv-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}
.cv-btn__cost {
  font-size: 11px;
  padding: 0 5px;
  border-radius: 4px;
}
.cv-btn__cost--free {
  color: #15803d;
  background: #dcfce7;
}
.cv-btn__cost--paid {
  color: #b45309;
  background: #fef3c7;
}

.cv-checklist {
  background: #fafaf9;
  border: 1px solid #f0eeec;
  border-radius: 8px;
  padding: 10px 14px;
  margin-bottom: 12px;
}
.cv-checklist__title {
  font-size: 12px;
  color: #57534e;
  font-weight: 600;
  margin: 0 0 6px;
}
.cv-checklist ul {
  margin: 0;
  padding-left: 18px;
}
.cv-checklist li {
  font-size: 12px;
  color: #78716c;
  line-height: 1.8;
}

.cv__foot {
  font-size: 11px;
  color: #a8a29e;
  line-height: 1.8;
  margin: 0;
}
</style>
