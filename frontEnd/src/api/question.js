import request from './request'

// ============================================================
// 面试题库（T67 §B）
//
// 题库是**内置静态种子**（afterEnd/sql/e2_interview_question.sql），后端只有只读接口，
// 所以这里没有任何增删改 —— 想改题目就改那个 SQL 文件并重跑。
//
// 接口要求登录（与其它业务端点一致），身份由 request.js 统一注入 Authorization 头。
// ============================================================

/**
 * 题目列表（分页 + 可按方向/难度筛选）。
 *
 * 注意：返回的每条记录**不含 answer / analysis**，也**不含选项正文** ——
 * 只给一个 `hasOptions` 布尔值（T169），说明这题能不能做选择题。
 * 点开的那道再调 getQuestion 取答案、解析和 A/B/C/D 选项。
 *
 * @param {{page?:number, size?:number, direction?:string, difficulty?:string}} params
 */
export const getQuestions = (params = {}) => request.get('/question', { params })

/**
 * 单题详情：题干 + 参考答案 + 解析 +（T169）选项。
 *
 * `options` 是解析后的数组（`[{key:'A',text:'...'}, ...]`），不是库里的 JSON 字符串；
 * 这题不是选择题时 `options` 与 `correctOption` 均为 null，页面回退到翻卡模式。
 */
export const getQuestion = (id) => request.get(`/question/${id}`)

/** 方向 / 难度字典（中文标签由后端提供，前端不维护第二份）。 */
export const getQuestionOptions = () => request.get('/question/options')

/**
 * 按技能关键词抽题（T214 P1-6，岗位详情「相关面试题」用）。
 *
 * 与 MCP Server 的 question_pick 同一口径：tags 或题干命中 tag（不区分大小写）、
 * direction 精确匹配码、count 1~20。返回 {items, matched, total}，items 不含答案。
 *
 * @param {{tag?:string, direction?:string, count?:number}} params
 */
export const pickQuestions = (params = {}) => request.get('/question/pick', { params })
