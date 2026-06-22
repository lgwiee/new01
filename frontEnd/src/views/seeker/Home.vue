<script setup>
import { useRouter } from 'vue-router'
import { removeToken } from '@/utils/auth'

const router = useRouter()

const handleLogout = () => {
  removeToken()
  router.push('/login')
}
</script>

<template>
  <div class="seeker-home">
    <div style="padding: 40px; text-align: center;">
      <p style="margin-bottom: 20px; color: #666;">求职者首页</p>
      <button
        style="padding: 8px 24px; background: #ef4444; color: #fff; border: none; border-radius: 6px; cursor: pointer;"
        @click="handleLogout"
      >
        退出登录
      </button>
    </div>
  </div>
</template>
