/**
 * 信任度（credibility）档位口径 —— 前端唯一出处，T104 新增。
 *
 * 口径来源：job-service `CredibilityConstants.L1_MIN…L4_MIN`，改一处必须同步另一处。
 * 后端原文件：afterEnd/job-service/src/main/java/com/smartrecruit/job/credibility/CredibilityConstants.java
 * （L1_MIN=90 / L2_MIN=70 / L3_MIN=55 / L4_MIN=40，低于 40 即 L5；BASE_SCORE=100，MIN/MAX=0/100）
 *
 * 为什么要单独一个常量文件，而不是把阈值写在悬窗组件里：
 * 悬窗是"给用户解释这个 L3 到底什么意思"的地方，一旦数字和后端算分口径错位，
 * 它就会变成**最有说服力的错误信息** —— 用户会拿悬窗里的 90 分去对页面上的徽标，
 * 对不上时会认为分级本身坏了。所以数字只允许有一个来源，组件只负责渲染。
 *
 * 前后端同步责任：后端改常量必须连同本文件一起改（含 hint 文案里提到的"一条中风险"
 * 这类与 PENALTY_HIGH=-20 / PENALTY_MEDIUM=-10 强相关的措辞）。
 */

/** 起始分：从满分往下扣（后端 BASE_SCORE）。 */
export const CREDIBILITY_BASE_SCORE = 100

/** 分数下限（后端 MIN_SCORE）。 */
export const CREDIBILITY_SCORE_MIN = 0

/** 分数上限（后端 MAX_SCORE）。 */
export const CREDIBILITY_SCORE_MAX = 100

/**
 * 五个档位。min/max 为闭区间，与后端 `>= Lx_MIN` 的判定方式一一对应：
 * L1 90–100、L2 70–89、L3 55–69、L4 40–54、L5 0–39。
 */
export const CREDIBILITY_LEVELS = [
  {
    level: 'L1',
    min: 90,
    max: 100,
    label: '信息完整，可信',
    hint: '最多容忍一条中风险信号'
  },
  {
    level: 'L2',
    min: 70,
    max: 89,
    label: '基本可信',
    hint: '有一条中风险或两条轻微缺失'
  },
  {
    level: 'L3',
    min: 55,
    max: 69,
    label: '需留意',
    hint: '多条风险信号叠加'
  },
  {
    level: 'L4',
    min: 40,
    max: 54,
    label: '信号可疑',
    hint: '高风险信号命中（如匿名公司名 + 猎头代招）'
  },
  {
    level: 'L5',
    min: 0,
    max: 39,
    label: '高度可疑',
    hint: '多条高风险叠加信号'
  }
]

/** 分数区间文本，如 "90–100"（用 en dash，和悬窗里其它区间保持一致）。 */
export function credibilityRangeText(item) {
  return `${item.min}–${item.max}`
}
