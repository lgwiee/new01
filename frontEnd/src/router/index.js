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
        path: 'seeker/jobs/:id',
        name: 'JobDetail',
        component: () => import('@/views/seeker/JobDetail.vue')
      },
      {
        path: 'seeker/resume',
        name: 'ResumeManage',
        component: () => import('@/views/seeker/ResumeUpload.vue')
      },
      {
        path: 'seeker/resume/edit',
        name: 'ResumeEdit',
        component: () => import('@/views/seeker/ResumeEdit.vue')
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
        path: 'seeker/match/history',
        name: 'MatchHistory',
        component: () => import('@/views/seeker/MatchHistory.vue')
      },
      {
        path: 'seeker/match/optimize',
        name: 'Optimize',
        component: () => import('@/views/seeker/Optimize.vue')
      },
      {
        path: 'seeker/profile',
        name: 'Profile',
        component: () => import('@/views/seeker/Profile.vue')
      },
      {
        path: 'admin',
        component: () => import('@/layouts/AdminLayout.vue'),
        children: [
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
            path: 'seekers',
            name: 'AdminSeekers',
            component: () => import('@/views/admin/SeekerManage.vue')
          }
        ]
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
