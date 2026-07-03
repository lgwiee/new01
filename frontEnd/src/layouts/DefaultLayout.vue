<script setup>
import Navbar from '@/components/common/Navbar.vue'
</script>

<template>
  <div class="default-layout">
    <Navbar />
    <div class="default-content">
      <router-view />
    </div>
  </div>
</template>

<style scoped>
.default-layout {
  min-height: 100vh;
  background: #fafaf9;
}

.default-content {
  /* Pages handle their own max-width and padding */
}
</style>
