// Mock 数据 - 智能匹配（适配新多维评分算法）
const dimensionLabels = {
  skillScore: '技能匹配',
  salaryScore: '薪资匹配',
  cityScore: '城市匹配',
  experienceScore: '经验匹配',
  educationScore: '学历匹配',
  titleScore: '标题匹配'
}

const companies = [
  { name: '法本', logo: 'FB', color: '#06b6d4' },
  { name: '华为', logo: 'HW', color: '#ef4444' },
  { name: '优网', logo: 'YW', color: '#8b5cf6' },
  { name: '望桥', logo: 'WQ', color: '#10b981' },
  { name: '拓保软件', logo: 'TB', color: '#f59e0b' },
  { name: '海新屹科技', logo: 'HX', color: '#ec4899' }
]

const jobs = [
  {
    id: 3, title: 'Java开发工程师', company: companies[0], location: '长沙', salary: '8-9K',
    matchScore: 88,
    dimensions: { skillScore: 45, salaryScore: 12, cityScore: 10, experienceScore: 8, educationScore: 10, titleScore: 3 }
  },
  {
    id: 4, title: 'Java /Python开发工程师', company: companies[1], location: '长沙', salary: '15-30K·15薪',
    matchScore: 72,
    dimensions: { skillScore: 35, salaryScore: 13, cityScore: 10, experienceScore: 5, educationScore: 7, titleScore: 2 }
  },
  {
    id: 5, title: '初级java软件开发工程师', company: companies[2], location: '长沙', salary: '5-8K',
    matchScore: 84,
    dimensions: { skillScore: 42, salaryScore: 14, cityScore: 10, experienceScore: 8, educationScore: 10, titleScore: 0 }
  },
  {
    id: 6, title: 'Java开发实习工程师', company: companies[3], location: '长沙', salary: '3-8K',
    matchScore: 90,
    dimensions: { skillScore: 45, salaryScore: 14, cityScore: 10, experienceScore: 6, educationScore: 10, titleScore: 5 }
  },
  {
    id: 7, title: '软件Java工程师', company: companies[4], location: '长沙', salary: '9-10K',
    matchScore: 86,
    dimensions: { skillScore: 43, salaryScore: 13, cityScore: 10, experienceScore: 8, educationScore: 10, titleScore: 2 }
  },
  {
    id: 8, title: 'JAVA初级全栈工程师', company: companies[5], location: '长沙', salary: '4-6K·13薪',
    matchScore: 82,
    dimensions: { skillScore: 40, salaryScore: 11, cityScore: 10, experienceScore: 8, educationScore: 10, titleScore: 3 }
  }
]

export const mockMatches = jobs.map(job => ({
  ...job,
  reasons: Object.entries(job.dimensions)
    .filter(([, score]) => score > 0)
    .sort((a, b) => b[1] - a[1])
    .map(([key, score]) => ({
      label: dimensionLabels[key] || key,
      score,
      max: key === 'skillScore' ? 50 : key === 'salaryScore' ? 15 : key === 'cityScore' ? 10 : key === 'experienceScore' ? 10 : key === 'educationScore' ? 10 : 5
    }))
}))

export const mockMatchStats = {
  totalMatches: 6,
  avgScore: 84,
  updatedAt: '刚刚更新'
}
