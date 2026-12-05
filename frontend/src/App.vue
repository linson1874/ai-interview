<script setup lang="ts">
import { useRoute } from 'vue-router'
import AppShell from '@/components/AppShell.vue'

// 版面路由：登录页和正式面试页全屏；工作台页面统一套进内部区外壳。
const route = useRoute()
</script>

<template>
  <AppShell v-if="route.meta.requiresAuth && !route.meta.fullscreen">
    <router-view />
  </AppShell>
  <router-view v-else />
</template>
