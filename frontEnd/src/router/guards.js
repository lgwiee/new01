import router from './index'
import { getToken } from '@/utils/auth'

export function setupRouterGuards() {
  router.beforeEach((to, from, next) => {
    const token = getToken()

    // 已登录用户访问登录页时重定向到首页
    if (to.name === 'Login' && token) {
      next({ name: 'SeekerHome' })
      return
    }

    // 未登录用户访问需要认证的页面时重定向到登录页
    const publicRoutes = ['Login', 'ForgotPassword', 'ResetPassword', 'OAuthCallback', 'SeekerHome', 'JobList', 'JobDetail', 'MatchRecommend', 'ResumeManage']
    if (!publicRoutes.includes(to.name) && !token) {
      next({ name: 'Login' })
      return
    }

    next()
  })
}
