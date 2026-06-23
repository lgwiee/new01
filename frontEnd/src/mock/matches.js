// Mock 数据 - 智能匹配
const matchReasons = {
  '前端开发工程师': ['Vue 3 项目经验匹配度 98%', 'TypeScript 使用经验 2 年', '组件化开发思维契合'],
  'Node.js 后端开发': ['Express/Koa 框架经验', 'MySQL 数据库设计能力', 'RESTful API 设计经验'],
  '全栈工程师': ['Vue + Node.js 全栈项目', '微服务架构理解', 'CI/CD 部署经验'],
  '数据分析师': ['Python 数据处理能力', 'SQL 查询与优化经验', '可视化报告制作经验'],
  '产品经理': ['需求分析与文档编写', 'Axure 原型设计', '跨部门协作经验'],
  'UI设计师': ['Figma/Sketch 使用经验', '设计系统搭建能力', '动效设计与实现'],
  '算法工程师': ['机器学习模型训练经验', 'Python 深度学习框架', '算法优化与落地能力']
}

const companies = [
  { name: '字节跳动', logo: 'ZD', color: '#fe2c55' },
  { name: '美团', logo: 'MT', color: '#07c160' },
  { name: '蚂蚁集团', logo: 'MG', color: '#1677ff' },
  { name: '小红书', logo: 'XHS', color: '#ff2442' },
  { name: '阿里云', logo: 'AY', color: '#00b8ff' },
  { name: '拼多多', logo: 'PDD', color: '#e1251b' },
  { name: '腾讯', logo: 'TX', color: '#07c160' }
]

const titles = ['前端开发工程师', 'Node.js 后端开发', '全栈工程师', '数据分析师', '产品经理', 'UI设计师', '算法工程师']
const locations = ['北京', '上海', '杭州', '深圳']
const salaryRanges = ['25K-40K', '30K-45K', '35K-50K', '40K-60K', '28K-42K']

// 固定匹配度，确保看起来真实可信
const fixedMatches = [94, 87, 81, 76, 72, 68, 63]

export const mockMatches = titles.map((title, i) => ({
  id: i + 1,
  title,
  company: companies[i],
  matchScore: fixedMatches[i],
  salary: salaryRanges[i % salaryRanges.length],
  location: locations[i % locations.length],
  reasons: matchReasons[title] || ['技能标签高度匹配', '工作经验相关度高']
}))

export const mockMatchStats = {
  totalMatches: 156,
  avgScore: 78,
  updatedAt: '刚刚更新'
}
