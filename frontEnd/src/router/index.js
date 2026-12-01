import { createRouter, createWebHistory } from 'vue-router'

const routes = [
  {
    path: '/',
    component: () => import('@/layouts/DefaultLayout.vue'),
    children: [
      {
        path: '',
        redirect: '/seeker/home'
      },
      {
        path: 'seeker/home',
        name: 'SeekerHome',
        component: () => import('@/views/seeker/Home.vue')
      },
      {
        path: 'seeker/jobs',
        name: 'JobList',
        component: () => import('@/views/seeker/JobList.vue')
      },
      {
        path: 'seeker/plan',
        component: () => import('@/views/seeker/Plan.vue'),
        children: [
          {
            path: '',
            name: 'PlanApplications',
            component: () => import('@/views/seeker/MyApplications.vue')
          },
          {
            path: 'ai-apply',
            name: 'PlanAiApply',
            component: () => import('@/views/seeker/ApplyWorkspace.vue')
          },
          {
            path: 'career',
            name: 'PlanCareer',
            component: () => import('@/views/seeker/CareerMap.vue')
          }
        ]
      },
      {
        path: 'seeker/apply-queue',
        name: 'ApplyQueue',
        redirect: to => ({ name: 'PlanAiApply', query: { view: 'history', ...to.query }, hash: to.hash })
      },
      {
        // T190: 整页 JobDetail.vue 已删除，卡片弹窗是唯一实现。
        // 保留这条路由做重定向存根：站内旧链接 / 通知 / 外部收藏不会 404，
        // 由 JobList 读 ?open=<id> 自动弹出对应岗位（关闭时会把 query 去掉）。
        path: 'seeker/jobs/:id',
        name: 'JobDetail',
        redirect: to => ({ path: '/seeker/jobs', query: { open: to.params.id } })
      },
      {
        path: 'seeker/resume',
        name: 'ResumeManage',
        component: () => import('@/views/seeker/ResumeUpload.vue')
      },
      {
        path: 'seeker/match/:resumeId/:jobId',
        name: 'MatchDetail',
        component: () => import('@/views/seeker/MatchDetail.vue')
      },
      {
        path: 'seeker/match',
        name: 'MatchRecommend',
        component: () => import('@/views/seeker/MatchRecommend.vue')
      },
      {
        path: 'seeker/profile',
        name: 'Profile',
        component: () => import('@/views/seeker/Profile.vue')
      },
      {
        path: 'seeker/applications',
        name: 'MyApplications',
        redirect: to => ({ name: 'PlanApplications', query: to.query, hash: to.hash })
      },
      {
        // T16/P3 求职管理面：经历素材库（STAR，面向在校生）
        path: 'seeker/stories',
        name: 'StoryLibrary',
        component: () => import('@/views/seeker/StoryLibrary.vue')
      },
      {
        // T67 §B：面试题库（内置静态题库，零 AI 额度）
        path: 'seeker/questions',
        name: 'QuestionBank',
        component: () => import('@/views/seeker/QuestionBank.vue')
      },
      {
        path: 'seeker/career-map',
        name: 'CareerMap',
        redirect: to => ({ name: 'PlanCareer', query: to.query, hash: to.hash })
      },
      {
        path: 'seeker/capabilities',
        name: 'Capabilities',
        redirect: to => ({ name: 'Tools', query: { ...to.query, tab: 'mcp' }, hash: to.hash })
      },
      {
        // T67 §C：站内通知（铃铛入口 + 列表 + 标记已读）
        path: 'seeker/notifications',
        name: 'Notifications',
        component: () => import('@/views/seeker/Notifications.vue')
      },
      {
        // T86-P1/P2：采集工具下载落地页（极简，复用 ToolDownloadPanel）。
        // P1 的"下载采集工具"按钮跳这里；P2 在顶部导航与首页卡也指向这里。
        path: 'seeker/tools',
        name: 'Tools',
        component: () => import('@/views/seeker/Tools.vue')
      },
    ]
  },
  {
    // T72 §1：后台**独立布局**，刻意**不**挂在 DefaultLayout 下。
    //
    // 原来 admin 是 `path: '/'` 的子路由（`path: 'admin'`），于是 DefaultLayout 会先
    // 渲染一条 64px 固定导航栏，AdminLayout 自己还有一条 60px 顶栏 + 220px 侧栏
    // —— 两套"顶栏"叠在一起，后台的 .admin-header(top=0,bottom=60) 与侧栏品牌区
    // (top=0,bottom=65) 整条压在导航栏(z-index:1000 > 侧栏 100)底下（CDP 实测）。
    //
    // 根治办法不是给后台加 padding-top 顶开 —— 那只是把 65px 的空白永久焊在
    // 后台页面上，滚动时导航栏依然悬在它上面。正确做法是**不做前台布局的子树**：
    // 后台本来就不该有前台导航栏（它是一个自成一体的管理端）。
    //
    // 提为顶层路由后 AdminLayout 的 `top: 0` 就是视口顶部，压住的问题从根上消失。
    // 侧栏底部的「返回前台」链接（→ /seeker/home）保留，出口没丢。
    path: '/admin',
    component: () => import('@/layouts/AdminLayout.vue'),
    children: [
      { path: '', redirect: '/admin/dashboard' },
      {
        path: 'dashboard',
        name: 'AdminDashboard',
        component: () => import('@/views/admin/Dashboard.vue')
      },
      {
        path: 'jobs',
        name: 'AdminJobs',
        component: () => import('@/views/admin/JobManage.vue')
      },
      {
        // T107：标注核实队列（用户上报「岗位已下架」→ 管理员确认/驳回）。
        // 独立一页而不是塞进岗位管理的弹窗：它是**队列型工作台**（有统计、有排序口径、
        // 有待办数量），塞进列表页会变成"点进去才知道有活干"。
        path: 'reports',
        name: 'AdminOfflineReports',
        component: () => import('@/views/admin/OfflineReportQueue.vue')
      },
      {
        path: 'seekers',
        name: 'AdminSeekers',
        component: () => import('@/views/admin/SeekerManage.vue')
      },
      {
        path: 'spider',
        name: 'AdminSpider',
        component: () => import('@/views/admin/SpiderControl.vue')
      },
      {
        path: 'tasks',
        name: 'AdminTasks',
        component: () => import('@/views/admin/TaskMonitor.vue')
      },
      {
        // T128：发布管理（拖 zip 上传 → 服务端校验 → 重写 version.json）。
        // 放在「任务监控」之后、「用户管理」之前：前六项都是"看数据/管数据"，
        // 这页是"发版本"，属于运维动作，挨着任务监控比挨着用户管理更顺。
        path: 'release',
        name: 'AdminRelease',
        component: () => import('@/views/admin/ReleaseManager.vue')
      },
      {
        // T193 §C：管理端「通知发放」（范围 / 标题 / 正文 / 跳转 / 有效期 / 定时 / 撤回）。
        // 与「发布管理」相邻：都是管理员主动向外发布内容的动作。
        path: 'notifications',
        name: 'AdminNotifications',
        component: () => import('@/views/admin/NotificationSend.vue')
      },
      {
        // T218：管理端「审计日志」—— 紧跟「通知发放」，与 T217 的 admin_audit_log 配套。
        // 懒加载 + AdminLayout 子路由，权限靠 /api/admin/** 的 AdminOnlyAuthFilter。
        path: 'audit-logs',
        name: 'AdminAuditLogs',
        component: () => import('@/views/admin/AuditLogs.vue')
      },
      {
        path: 'users',
        name: 'AdminUsers',
        component: () => import('@/views/admin/UserManage.vue')
      }
    ]
  },
  {
    path: '/login',
    name: 'Login',
    component: () => import('@/views/login/Login.vue')
  },
  {
    path: '/forgot-password',
    name: 'ForgotPassword',
    component: () => import('@/views/login/ForgotPassword.vue')
  },
  {
    path: '/oauth/callback',
    name: 'OAuthCallback',
    component: () => import('@/views/login/OAuthCallback.vue')
  },
  {
    path: '/reset-password',
    name: 'ResetPassword',
    component: () => import('@/views/login/ResetPassword.vue')
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/seeker/home'
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

export default router
