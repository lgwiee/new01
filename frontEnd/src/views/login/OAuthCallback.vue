<script setup>
import { onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus/es/components/message/index.mjs'
import { giteeCallback } from '@/api/user'
import { setToken } from '@/utils/auth'
import { useUserStore } from '@/store/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

onMounted(async () => {
  const code = route.query.code
  if (!code) {
    ElMessage.error('授权失败，未获取到授权码')
    setTimeout(() => {
      router.push({ name: 'Login' })
    }, 2000)
    return
  }

  try {
    const { data } = await giteeCallback(code)
    setToken(data.token)
    userStore.fetchUserInfo()
    ElMessage.success('登录成功')
    setTimeout(() => {
      router.push({ name: 'SeekerHome' })
    }, 500)
  } catch (error) {
    ElMessage.error('授权登录失败，请重试')
    setTimeout(() => {
      router.push({ name: 'Login' })
    }, 2000)
  }
})
</script>

<template>
  <div class="oauth-callback">
    <div style="text-align: center; padding-top: 100px;">
      <p>正在处理授权登录...</p>
    </div>
  </div>
</template>
