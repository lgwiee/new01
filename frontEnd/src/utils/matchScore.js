/**
 * 匹配结果的解析与展示工具（T16 P1）。
 *
 * 背景：后端在 P1 把 scoreDetail 从"扁平对象"升级为"数组 + 档位 + 逐条要求"的结构，
 * 但数据库 match_record 里仍存有旧结构的历史记录。两个页面（推荐列表 / 匹配详情）
 * 都需要读它，所以把兼容解析收在这里，避免各写一份、日后改不齐。
 *
 * ---- 新结构（T16 P1 之后）----
 * {
 *   total: 83.36, band: "B", bandLabel: "推荐",
 *   bandByScore: "B", bandByScoreLabel: "推荐",      // 闸门前的纯分数档
 *   gateApplied: false, cityMatch: true,
 *   dimensions: [ { key:"skill", label:"技能匹配", max:40, score:28.36, reason:"..." }, ... ],
 *   requirements: [ { name:"Java", importance:"critical", evidence:"stated",
 *                     jdQuote:"技能：Java、MySQL、Spring", match:"strong",
 *                     blocking:false, note:"..." }, ... ],
 *   gaps: ["..."], gapNotes: ["..."], highlights: ["..."],
 *   promptInjectionDetected: false, modelNote: "...", calculatedAt: 1789355247241
 * }
 *
 * ---- 旧结构（P0 及以前）----
 * { skillScore:50, salaryScore:15, cityScore:10, experienceScore:10, educationScore:10, titleScore:5 }
 */

/** 五档配色与文案。文案与后端 MatchScoreConstants 保持一致。 */
export const BANDS = {
  A: { label: '强烈推荐', color: '#e11d48', bg: '#fff1f2', border: '#fecdd3' },
  B: { label: '推荐', color: '#f97316', bg: '#fff7ed', border: '#fed7aa' },
  C: { label: '一般', color: '#f59e0b', bg: '#fffbeb', border: '#fde68a' },
  D: { label: '谨慎', color: '#64748b', bg: '#f8fafc', border: '#e2e8f0' },
  E: { label: '不推荐', color: '#94a3b8', bg: '#f8fafc', border: '#e2e8f0' }
}

/** 档位边界（与后端常量一致）：A≥85 / B≥70 / C≥55 / D≥40 / E<40。 */
export const BAND_CUTS = { A: 85, B: 70, C: 55, D: 40 }

/** 由总分推档。用于旧数据没有 band 字段时兜底，保证"五档"永远存在。 */
export function bandOfScore (score) {
  const s = Number(score) || 0
  if (s >= BAND_CUTS.A) return 'A'
  if (s >= BAND_CUTS.B) return 'B'
  if (s >= BAND_CUTS.C) return 'C'
  if (s >= BAND_CUTS.D) return 'D'
  return 'E'
}

/** 取档位的配色与文案，band 非法时回退到按分数推算。 */
export function bandMeta (band, score) {
  const key = BANDS[band] ? band : bandOfScore(score)
  return { key, ...BANDS[key] }
}

/** 旧结构的维度键 → 中文与满分。 */
const LEGACY_DIM = {
  skillScore: { label: '技能匹配', max: 50 },
  salaryScore: { label: '薪资匹配', max: 15 },
  cityScore: { label: '城市匹配', max: 10 },
  experienceScore: { label: '经验匹配', max: 10 },
  educationScore: { label: '学历匹配', max: 10 },
  titleScore: { label: '标题匹配', max: 5 }
}

/** 新结构 key → 中文兜底（后端一般已给 label，这里只防缺字段）。 */
const NEW_DIM_LABEL = {
  skill: '技能匹配',
  city: '城市匹配',
  salary: '薪资匹配',
  experience: '经验匹配',
  education: '学历匹配'
}

/**
 * 把 dimensions 归一化成统一数组：[{key,label,score,max,reason}]。
 * 同时吃下新结构（数组）与旧结构（对象），任一为空时返回 []。
 */
export function normalizeDimensions (dims) {
  if (!dims) return []

  // 新结构：数组
  if (Array.isArray(dims)) {
    return dims
      .filter(d => d && d.key !== undefined)
      .map(d => ({
        key: d.key,
        label: d.label || NEW_DIM_LABEL[d.key] || d.key,
        score: Number(d.score) || 0,
        max: Number(d.max) || 10,
        reason: d.reason || ''
      }))
      .sort((a, b) => b.score - a.score)
  }

  // 旧结构：对象 { skillScore: 50, ... }
  return Object.entries(dims)
    .filter(([key, v]) => v !== null && v !== undefined && !Number.isNaN(Number(v)) && LEGACY_DIM[key])
    .map(([key, v]) => ({
      key,
      label: LEGACY_DIM[key].label,
      score: Math.round(Number(v) * 10) / 10,
      max: LEGACY_DIM[key].max,
      reason: ''
    }))
    .sort((a, b) => b.score - a.score)
}

// ---- 逐条要求的展示元数据 ----

/** importance：critical / high / meaningful / preferred / low_signal（五档，见需求书 4.1 铁律 B） */
export const IMPORTANCE_META = {
  critical: { label: '核心', color: '#e11d48', bg: '#fff1f2' },
  high: { label: '重要', color: '#f97316', bg: '#fff7ed' },
  meaningful: { label: '有意义', color: '#f59e0b', bg: '#fffbeb' },
  preferred: { label: '加分项', color: '#0284c7', bg: '#f0f9ff' },
  low_signal: { label: '参考', color: '#94a3b8', bg: '#f8fafc' }
}

/** evidence：stated（JD 原文）/ structural（结构化字段）/ inferred（推断） */
export const EVIDENCE_META = {
  stated: { label: 'JD 原文', color: '#059669', bg: '#ecfdf5' },
  structural: { label: '结构化字段', color: '#0284c7', bg: '#f0f9ff' },
  inferred: { label: '推断', color: '#a855f7', bg: '#faf5ff' }
}

/** match：strong / partial / missing */
export const MATCH_META = {
  strong: { label: '已具备', color: '#059669', bg: '#ecfdf5' },
  partial: { label: '部分满足', color: '#f59e0b', bg: '#fffbeb' },
  missing: { label: '缺失', color: '#ef4444', bg: '#fef2f2' }
}

/**
 * 兼容解析 scoreDetail：入参可能是 JSON 字符串、对象，或 null。
 * 永远返回一个结构完整的对象，绝不抛异常、绝不返回 null —— 页面据此保证不白屏。
 */
export function parseScoreDetail (raw) {
  let d = raw
  if (typeof raw === 'string' && raw.trim()) {
    try {
      d = JSON.parse(raw)
    } catch (e) {
      console.warn('[matchScore] scoreDetail 不是合法 JSON，按空明细处理', e)
      d = null
    }
  }
  if (!d || typeof d !== 'object') d = {}

  // 旧结构的维度键是**平铺在根上**的（{skillScore:50, salaryScore:15, ...}），
  // 根本没有 dimensions 容器；新结构才有。所以这里要 fallback 到 d 本身，
  // 否则旧数据会解析成"空明细"——不白屏，但等于什么都没降级显示出来。
  // normalizeDimensions 只认 LEGACY_DIM 里的键，把根对象整个传进去是安全的。
  const dimensions = normalizeDimensions(d.dimensions || d)

  return {
    /** 是否为新结构（旧结构没有 dimensions 数组，也没有 band） */
    isNewFormat: Array.isArray(d.dimensions) || !!d.band,
    total: d.total !== undefined ? Number(d.total) : null,
    band: d.band || null,
    bandLabel: d.bandLabel || null,
    bandByScore: d.bandByScore || null,
    bandByScoreLabel: d.bandByScoreLabel || null,
    gateApplied: !!d.gateApplied,
    gateReason: d.gateReason || '',
    cityMatch: d.cityMatch === undefined ? null : !!d.cityMatch,
    dimensions,
    requirements: Array.isArray(d.requirements) ? d.requirements : [],
    gaps: Array.isArray(d.gaps) ? d.gaps : [],
    gapNotes: Array.isArray(d.gapNotes) ? d.gapNotes : [],
    highlights: Array.isArray(d.highlights) ? d.highlights : [],
    promptInjectionDetected: !!d.promptInjectionDetected,
    modelNote: d.modelNote || '',
    modelVersion: d.modelVersion || ''
  }
}
