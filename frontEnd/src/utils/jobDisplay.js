/**
 * 岗位相关的「展示映射」统一出口（T190 ⑤）。
 *
 * <p>⚠️ 这一轮只做**搬位置**：下面每个函数体都是从原文件逐字复制的，
 * 连兜底字符串（'' / '未知来源' / '未知' / '-' / '—'）都没改。
 * 理由是这些同名 helper 其实不是同一张表的 7 份拷贝 —— 有的是紧凑徽标、
 * 有的是全称、有的是链接检查的命中表、有的查后端动态选项。硬合成一个
 * `sourceLabel()` 会静默改掉多处显示文案，这是本单明令禁止的。
 *
 * <p>所以按语义分别导出；各调用处用 import alias 保持原来的调用名，
 * 模板一行都不用动，改前/改后文本可直接对拍。
 */

// ==================== 岗位来源：紧凑徽标 ====================

/**
 * 原 `views/seeker/JobDetail.vue:76`（整页头部徽标，不含 liepin）。
 * <p>T190 最终方案删掉了整页，这一份映射当前没有调用点；保留定义是为了
 * 不让这张表丢一半 —— 弹窗将来要显示紧凑来源标签时直接 import 即可。
 */
export function sourceLabel(source) {
  if (!source) return ''
  return source === 'boss' ? 'BOSS' : source === 'zhilian' ? '智联' : source
}

/**
 * 原 `views/seeker/JobList.vue:720`（列表卡片 / 筛选 chip / 同重行）。
 * 与上面那份只差 `liepin → 猎聘` 一项；历史差异，本单不擅自统一。
 */
export function sourceLabelForList(source) {
  if (!source) return ''
  return source === 'boss' ? 'BOSS' : source === 'zhilian' ? '智联' : source === 'liepin' ? '猎聘' : source
}

/** 原 `views/seeker/MatchRecommend.vue:149-150`（推荐卡片，兜底是「未知来源」）。 */
const SOURCE_LABEL_MATCH = { boss: 'BOSS', zhilian: '智联', liepin: '猎聘' }
export const sourceLabelForMatch = (s) => SOURCE_LABEL_MATCH[s] || (s || '未知来源')

// ==================== 岗位来源：完整名称 ====================

/**
 * 原 `views/seeker/JobDetail.vue:88` 与 `views/seeker/MatchDetail.vue:328`。
 * 这两份原本逐字相同（MatchDetail 的注释自己写着「同一张映射表」）；
 * 整页删除后由 MatchDetail 继续 import 这一份。
 */
export function sourceFullLabel(source) {
  if (!source) return '外部平台'
  return source === 'boss' ? 'BOSS 直聘' : source === 'zhilian' ? '智联招聘' : source
}

// ==================== 岗位来源：管理端全称 + 配色 ====================

/** 原 `views/admin/JobManage.vue:434-444`。label 与 color 是同一张表，一起搬。 */
export const SOURCE_META = {
  boss: { label: 'BOSS 直聘', color: '#10b981' },
  zhilian: { label: '智联招聘', color: '#3b82f6' },
  user_submit: { label: '用户投稿', color: '#f59e0b' },
  lagou: { label: '拉勾网', color: '#f97316' },
  liepin: { label: '猎聘', color: '#8b5cf6' },
  '51job': { label: '前程无忧', color: '#0ea5e9' }
}

/** 原 `views/admin/JobManage.vue:447`。 */
export const sourceLabelForManage = (source) => SOURCE_META[source]?.label || source || '未知'

/** 原 `views/admin/JobManage.vue:450`。 */
export const sourceTagColor = (source) => SOURCE_META[source]?.color || '#a8a29e'

// ==================== 岗位来源：采集控制台 ====================

/** 原 `views/admin/SpiderControl.vue:354`（全称，兜底 '-'）。 */
export const sourceLabelForSpider = (s) => ({ boss: 'BOSS 直聘', zhilian: '智联招聘', liepin: '猎聘' }[s] || s || '-')

// ==================== 链接检查：命中来源（不是岗位来源平台） ====================

/**
 * 原 `components/business/LinkCheckPanel.vue:142-159`。
 * <p>⚠️ 这里的 source 指「风险结论来自哪张表」（URLhaus / StevenBlack / 自建规则…），
 * 和上面的 job.source 完全不是一回事，只是恰好同名 sourceLabel。
 */
export const LINK_CHECK_SOURCE_LABEL = {
  URLHAUS_URL: 'URLhaus 恶意链接库',
  URLHAUS_HOST: 'URLhaus 恶意主机库',
  STEVENBLACK: 'StevenBlack 域名黑名单',
  SELF_RULE: '自建形态规则',
  SAFE_BROWSING: 'Google Safe Browsing',
  NONE: '未命中任何表'
}
export function linkCheckSourceLabel(s) {
  return LINK_CHECK_SOURCE_LABEL[s] || s || '—'
}

// ==================== 我的投递：后端下发的动态选项 ====================

/**
 * 原 `views/seeker/MyApplications.vue:73-76`。
 * <p>它不是硬编码映射表，而是拿接口返回的 options.sources[].label；
 * 搬过来时把闭包里的 `options.value.sources` 提成参数，行为不变。
 */
export function sourceLabelFromOptions(code, sources) {
  const hit = (sources || []).find((s) => s.code === code)
  return hit ? hit.label : code
}

// ==================== 可信度徽标 ====================

/** 原 `JobDetail.vue:48` 与 `JobList.vue:728`，两份逐字相同。 */
export function credibilityClass(level) {
  return 'cred-badge cred-badge--' + (level || 'L3').toLowerCase()
}
