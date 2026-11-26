<script setup>
defineProps({
  label: { type: String, required: true },
  items: { type: Array, required: true },
  active: { type: String, required: true }
})
</script>

<template>
  <nav class="section-nav" :aria-label="label">
    <router-link
      v-for="item in items"
      :key="item.id"
      :to="item.to"
      custom
      v-slot="{ href, navigate }"
    >
      <a :href="href" :aria-current="item.id === active ? 'page' : undefined" @click="navigate">
        {{ item.label }}
      </a>
    </router-link>
  </nav>
</template>

<style scoped>
.section-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  border-bottom: 1px solid #e7e5e4;
}

.section-nav a {
  padding: 12px 8px;
  color: #57534e;
  text-decoration: none;
  font-weight: 600;
  border-bottom: 2px solid transparent;
}

.section-nav a[aria-current='page'] {
  color: #9a3412;
  border-bottom-color: #ea580c;
}

.section-nav a:hover {
  color: #9a3412;
}
</style>
