/**
 * 系统能力清单（T214 P1-5b）
 *
 * 这是「能力清单页」的唯一数据源，字段刻意与 MCP Server
 * （tools/mcp_server/tsg_mcp_server.py 的 TOOLS）逐条对齐：
 *   name / permission / module / summary / params / returns
 *
 * 为什么不在页面里手写而单独抽一个文件：
 *   tools/mcp_server/verify_capabilities.py 会把本文件的 MCP_TOOLS 与服务端 TOOLS
 *   做对拍（名字集合 + 权限级别）—— 防止「页面说只读、服务端其实可写」这类漂移。
 *   改这里之前，先想清楚是不是该连 MCP Server 的 TOOLS 一起改。
 *
 * 当前 3 个工具全部是只读（permission = read），与服务端一致。
 */
export const MCP_TOOLS = [
  { name: 'job_search',       permission: 'read', module: '岗位检索',
    summary: '按关键词/城市/省份/发布时间窗检索在招岗位',
    params: 'keyword?, city?, province?, publishedWithinDays?(7|14|30), limit?(1-50)',
    returns: '岗位列表（标题/公司/城市/薪资/来源/发布时间）+ 总数' },
  { name: 'resume_diagnose',  permission: 'read', module: '简历诊断',
    summary: '算简历与岗位的技能覆盖率，返回命中/缺失',
    params: 'resumeId*, jobId*',
    returns: 'coverage(0~1|null)、hitSkills[]、missingSkills[]、reason' },
  { name: 'question_pick',    permission: 'read', module: '面试题库',
    summary: '按标签关键词或方向抽题',
    params: 'tag?, direction?, count?(1-20)',
    returns: '题干/方向/难度/标签' }
]
