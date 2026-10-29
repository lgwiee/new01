/**
 * T147 任务1：把采集任务里的「裸码」翻成人话。
 *
 * <h3>为什么在前端做这一步</h3>
 * `crawl_task.error_message` 是一列纯文本（"详情接口返回 HTTP 502：…"、"风控码 36"），
 * 码藏在句子里。要把它变成"标题 + 建议动作"，有两条路：
 *   ① 后端为每条任务返回结构化字段 —— 要改表、改接口、改历史数据；
 *   ② 后端给一份「码 → 人话」字典，前端按码本地翻译 —— 字典几十条、几乎不变，拉一次缓存住。
 * 这里选 ②，字典的唯一来源仍是后端（`common` 里的 `CollectErrorCodes`），前端不自己编文案。
 *
 * <h3>为什么必须带兜底</h3>
 * 采集端的错误码以后还会加（平台改版、扩展升级）。前端没识别出来时，
 * 绝不能显示空白、也不能吞掉 —— 原样显示原文并提示"把这条发给开发者"（工单硬要求）。
 */
import { getCollectErrorDict } from '@/api/admin'

/** 符号型码（后端也有一份，这里只用于"从一句话里认出码"，不参与翻译）。 */
const SYMBOL_CODES = [
  'CAPTCHA', 'STRUCTURE_CHANGED', 'WORKER_RESTARTED',
  'EXTENSION_NOT_FOUND', 'EXTENSION_OUTDATED', 'DAILY_LIMIT', 'NO_MORE_RESULTS',
  'PAGE_LOAD_TIMEOUT', 'TAB_CLOSED', 'BROWSER_REPORT_INVALID',
  'ACCOUNT_RISK', 'UNAUTHORIZED', 'RATE_LIMITED', 'TIMEOUT',
  'EMPTY_RESPONSE', 'NO_DESCRIPTION', 'DETAIL_FAILED',
  'NOT_FOUND', 'TEMPLATE_UNKNOWN', 'BAD_PARAM', 'NETWORK_ERROR', 'PLATFORM_ERROR',
  'AUTH_REQUIRED', 'PLATFORM_DETAIL_NOT_WIRED', 'EMPTY_OUTPUT', 'PARSE_ERROR'
]

/** 字典缓存：一次请求，之后全用内存里的。失败也不重试（下一次进页面自然会重试）。 */
let dictCache = {}
let loading = null

/**
 * 预加载字典（进页面时调用一次）。
 *
 * @returns {Promise<object>} 码 → {code,title,explanation,suggestedAction,retryable,unknown}
 */
export const loadCollectErrorDict = () => {
  if (loading) return loading
  loading = getCollectErrorDict()
    .then((res) => {
      dictCache = (res && res.code === 200 && res.data) ? res.data : {}
      return dictCache
    })
    .catch(() => {
      // 拉不到字典不该让页面报错：`resolveCollectError` 会退回"显示原文"，
      // 也就是改造前的行为 —— 降级但不崩。
      dictCache = {}
      return dictCache
    })
  return loading
}

/**
 * 从一句错误文本里认出码。
 *
 * <p>识别的三种形态（都是后端/采集端真实产出过的写法）：
 * <ul>
 *   <li>{@code HTTP_502} / {@code HTTP 502} → {@code HTTP_502}</li>
 *   <li>{@code 风控码 36} / {@code code 37} / {@code code=9} → {@code 36} / {@code 37} / {@code 9}</li>
 *   <li>{@code CAPTCHA} / {@code RATE_LIMITED} 这类符号码 → 原样</li>
 * </ul>
 *
 * @returns {string|null} 认不出返回 null（调用方退回显示原文）
 */
export const extractCollectCode = (message) => {
  if (!message || typeof message !== 'string') return null

  const http = message.match(/HTTP[_ ]?(\d{3})/i)
  if (http) return 'HTTP_' + http[1]

  const numeric = message.match(/(?:code|码)\s*[=:：]?\s*(\d{1,3})\b/i)
  if (numeric) return numeric[1]

  const upper = message.toUpperCase()
  // 长的先匹配：EXTENSION_OUTDATED 里包含 EXTENSION 但不是同一个码
  const hit = SYMBOL_CODES
    .slice()
    .sort((a, b) => b.length - a.length)
    .find((code) => upper.includes(code))
  return hit || null
}

/**
 * 把一个码翻成结构化条目。
 *
 * @returns {{code:string,title:string,explanation:string,suggestedAction:string,retryable:boolean,unknown:boolean}|null}
 *          null = 这句文本里认不出码（调用方显示原文）
 */
export const describeCollectError = (code) => {
  if (!code) return null
  const key = String(code).trim().toUpperCase()
  const entry = dictCache[key]
  if (entry) return entry

  // `HTTP_502` / `HTTP_404` 这类"带状态码的动态码"没有登记在字典里（几十个状态码，
  // 登记不过来），但**不等于未知**：它们的共同含义很明确 —— 接口回了个非预期状态码。
  // 后端 `CollectErrorCodes.describe()` 有同一条规则；这里必须镜像一份，
  // 否则页面会把一个可解释的错误显示成"未知采集错误 + 请发给开发者"（实测踩到）。
  if (key.startsWith('HTTP_')) {
    const status = key.slice('HTTP_'.length)
    return {
      code: key,
      title: '接口返回 HTTP ' + status,
      explanation: '采集端/采集接口返回了非预期状态码 ' + status,
      suggestedAction: '先重试一次；持续出现就把原始码发给开发者',
      retryable: status.startsWith('5'),
      unknown: false
    }
  }

  // 字典里没有、也不是 HTTP_ 形态：**照样给结构**，只是标题说"未知"。
  // 绝不能 return null —— 那会让未知码退回"一行看不懂的原文"，等于没改造。
  return {
    code: String(code),
    title: '未知采集错误',
    explanation: '把这条原始码发给开发者排查：' + code,
    suggestedAction: '联系开发者并附上原始码',
    retryable: false,
    unknown: true
  }
}

/**
 * 一句话 → 结构化条目（识别 + 翻译）。
 *
 * @returns {{code,title,explanation,suggestedAction,retryable,unknown}|null}
 */
export const resolveCollectError = (message) => {
  const code = extractCollectCode(message)
  if (!code) return null
  return describeCollectError(code)
}
