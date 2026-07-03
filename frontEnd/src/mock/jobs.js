// Mock 数据 - 职位列表
export const mockJobs = [
  {
    id: 1,
    title: '高级前端开发工程师',
    company: '字节跳动',
    logo: 'ZD',
    salary: '35K-50K',
    location: '北京',
    type: '全职',
    industry: '互联网',
    tags: ['Vue', 'React', 'TypeScript'],
    postedDays: 2,
    applicants: 127
  },
  {
    id: 2,
    title: 'Node.js 后端开发',
    company: '美团',
    logo: 'MT',
    salary: '30K-45K',
    location: '上海',
    type: '全职',
    industry: '本地生活',
    tags: ['Node.js', 'Go', 'MySQL'],
    postedDays: 5,
    applicants: 84
  },
  {
    id: 3,
    title: '全栈工程师',
    company: '蚂蚁集团',
    logo: 'MG',
    salary: '40K-60K',
    location: '杭州',
    type: '全职',
    industry: '金融科技',
    tags: ['React', 'Java', 'K8s'],
    postedDays: 1,
    applicants: 203
  },
  {
    id: 4,
    title: 'UI/UX 设计师',
    company: '小红书',
    logo: 'XHS',
    salary: '25K-40K',
    location: '上海',
    type: '全职',
    industry: '社交',
    tags: ['Figma', 'Sketch', '用户研究'],
    postedDays: 3,
    applicants: 56
  },
  {
    id: 5,
    title: 'Java 后端开发',
    company: '阿里云',
    logo: 'AY',
    salary: '35K-55K',
    location: '杭州',
    type: '全职',
    industry: '云计算',
    tags: ['Java', 'Spring Cloud', 'Redis'],
    postedDays: 7,
    applicants: 91
  },
  {
    id: 6,
    title: '数据分析师',
    company: '拼多多',
    logo: 'PDD',
    salary: '28K-42K',
    location: '上海',
    type: '全职',
    industry: '电商',
    tags: ['Python', 'SQL', 'Tableau'],
    postedDays: 4,
    applicants: 162
  },
  {
    id: 7,
    title: '前端开发实习生',
    company: '腾讯',
    logo: 'TX',
    salary: '200-300/天',
    location: '深圳',
    type: '实习',
    industry: '互联网',
    tags: ['Vue', 'CSS', 'JavaScript'],
    postedDays: 6,
    applicants: 318
  }
]

export const filterOptions = {
  location: ['北京', '上海', '杭州', '深圳', '广州', '远程'],
  salary: ['10K以下', '10K-20K', '20K-35K', '35K以上'],
  type: ['全职', '兼职', '实习'],
  industry: ['互联网', '金融科技', '云计算', '电商', '本地生活', '社交']
}
