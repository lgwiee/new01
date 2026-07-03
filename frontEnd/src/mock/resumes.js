// Mock 数据 - 简历管理
export const mockResumes = [
  {
    id: 1,
    name: '张明远_前端工程师_2026.pdf',
    displayName: '张明远 - 前端工程师',
    uploadTime: '2026-06-20 14:32',
    uploadDaysAgo: 2,
    status: 'parsed', // parsed | pending | optimized
    matchCount: 8,
    parseInfo: {
      skills: ['Vue', 'React', 'TypeScript', 'Node.js', 'Webpack'],
      experience: '3 年',
      education: '本科 · 北京大学'
    }
  },
  {
    id: 2,
    name: '张明远_后端简历_v2.pdf',
    displayName: '张明远 - 后端简历（第二版）',
    uploadTime: '2026-06-18 09:15',
    uploadDaysAgo: 4,
    status: 'optimized',
    matchCount: 12,
    parseInfo: {
      skills: ['Java', 'Spring Boot', 'MySQL', 'Redis', 'K8s'],
      experience: '3 年',
      education: '本科 · 北京大学'
    }
  },
  {
    id: 3,
    name: '张明远_实习简历.pdf',
    displayName: '张明远 - 实习申请',
    uploadTime: '2026-06-15 16:48',
    uploadDaysAgo: 7,
    status: 'pending',
    matchCount: 3,
    parseInfo: {
      skills: ['Vue', 'CSS', 'JavaScript', 'Python'],
      experience: '在校',
      education: '本科在读 · 北京大学'
    }
  },
  {
    id: 4,
    name: '张明远_全栈通用版.pdf',
    displayName: '张明远 - 全栈通用版',
    uploadTime: '2026-06-10 11:20',
    uploadDaysAgo: 12,
    status: 'parsed',
    matchCount: 21,
    parseInfo: {
      skills: ['Vue', 'Node.js', 'React', 'MongoDB', 'Docker'],
      experience: '3 年',
      education: '本科 · 北京大学'
    }
  },
  {
    id: 5,
    name: '张明远_数据分析师.pdf',
    displayName: '张明远 - 数据分析师',
    uploadTime: '2026-06-08 20:05',
    uploadDaysAgo: 14,
    status: 'optimized',
    matchCount: 5,
    parseInfo: {
      skills: ['Python', 'SQL', 'Tableau', 'Pandas', 'Excel'],
      experience: '2 年',
      education: '硕士 · 清华大学'
    }
  },
  {
    id: 6,
    name: '张明远_产品经理.pdf',
    displayName: '张明远 - 产品经理',
    uploadTime: '2026-06-05 13:30',
    uploadDaysAgo: 17,
    status: 'parsed',
    matchCount: 6,
    parseInfo: {
      skills: ['需求分析', 'Axure', '数据分析', '项目管理', 'SQL'],
      experience: '2 年',
      education: '本科 · 北京大学'
    }
  },
  {
    id: 7,
    name: '张明远_UI设计师.pdf',
    displayName: '张明远 - UI设计师',
    uploadTime: '2026-06-02 10:00',
    uploadDaysAgo: 20,
    status: 'pending',
    matchCount: 0,
    parseInfo: {
      skills: ['Figma', 'Sketch', 'Principle', 'Photoshop'],
      experience: '1 年',
      education: '本科 · 中央美术学院'
    }
  }
]

export const mockResumeStats = {
  total: 7,
  parsed: 4,
  optimized: 2,
  pending: 1,
  totalMatches: 55
}
