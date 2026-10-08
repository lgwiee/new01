import request from './request'

// ============================================================
// 面试题库（T67 §B）
//
// 题库是**内置静态种子**（afterEnd/e2_interview_question.sql），后端只有只读接口，
// 所以这里没有任何增删改 —— 想改题目就改那个 SQL 文件并重跑。
//
// 接口要求登录（与其它业务端点一致），身份由 request.js 统一注入 Authorization 头。
// ============================================================

/**
 * 题目列表（分页 + 可按方向/难度筛选）。
 *
 * 注意：返回的每条记录**不含 answer / analysis** —— 列表只负责"挑一道题"，
 * 点开的那道再调 getQuestion 取答案，这样列表响应不会随着题库变大而变大。
 *
 * @param {{page?:number, size?:number, direction?:string, difficulty?:string}} params
 */
export const getQuestions = (params = {}) => request.get('/question', { params })

/** 单题详情：题干 + 参考答案 + 解析。 */
export const getQuestion = (id) => request.get(`/question/${id}`)

/** 方向 / 难度字典（中文标签由后端提供，前端不维护第二份）。 */
export const getQuestionOptions = () => request.get('/question/options')
