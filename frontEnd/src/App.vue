<template>
  <router-view />
</template>

<script setup>
import { onMounted, onUnmounted } from 'vue'

// ───────────────────────────────────────────────────────────────────────────
// T180：页面正常挂载后，把"刚自动重载过"的时间戳清掉
// 配合 main.js 里的 vite:preloadError 处理：不清的话标记会一直留在 sessionStorage
// 里，下次 rebuild 就救不动了。
//
// 为什么延迟 3 秒而不是 onMounted 里立刻清：
//   立刻清会把"重载后同一个 chunk 仍然取不到"这种情况也放过去 —— 那条路径是
//   reload → 挂载 → 清标记 → 路由懒加载再失败 → 又 reload 的死循环。
//   3 秒足够覆盖"reload → 懒加载 → 再失败"这一跳（实测在 1 秒内完成），
//   3 秒之后才认为这次重载是成功的、可以清标记。
// ───────────────────────────────────────────────────────────────────────────
const CHUNK_RELOAD_KEY = '__chunk_reload_at__'
const CHUNK_RELOAD_CLEAR_DELAY_MS = 3000

let clearTimer = null

onMounted(() => {
  clearTimer = setTimeout(() => {
    try {
      sessionStorage.removeItem(CHUNK_RELOAD_KEY)
    } catch {
      // sessionStorage 不可用时忽略：main.js 里的时间戳会自己过期
    }
  }, CHUNK_RELOAD_CLEAR_DELAY_MS)
})

onUnmounted(() => {
  if (clearTimer) clearTimeout(clearTimer)
})
</script>
