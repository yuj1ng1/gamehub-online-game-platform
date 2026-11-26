<script setup lang="ts">
import { Menu } from '@lucide/vue'
import { NButton, NDrawer, NDrawerContent } from 'naive-ui'
import { ref } from 'vue'
import { RouterView } from 'vue-router'

import { useBreakpoint } from '../../composables/useBreakpoint'
import AdminNavigation from './AdminNavigation.vue'
import './admin.css'

const mobile = useBreakpoint()
const menuOpen = ref(false)
</script>

<template>
  <div class="admin-layout">
    <AdminNavigation v-if="!mobile" desktop />
    <header v-else class="admin-mobile-bar">
      <NButton quaternary aria-label="打开治理菜单" @click="menuOpen = true">
        <Menu :size="22" aria-hidden="true" />
      </NButton>
      <strong>聚玩管理后台</strong>
    </header>
    <NDrawer v-if="mobile" v-model:show="menuOpen" placement="left" :width="240">
      <NDrawerContent :native-scrollbar="false" :body-content-style="{ padding: 0 }">
        <AdminNavigation @navigate="menuOpen = false" />
      </NDrawerContent>
    </NDrawer>
    <main class="admin-content">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.admin-layout {
  display: grid;
  min-height: 100dvh;
  grid-template-columns: 222px minmax(0, 1fr);
  background: #f8fafc;
}

.admin-content {
  display: grid;
  min-width: 0;
  align-content: start;
  gap: var(--space-4);
  padding: clamp(18px, 3vw, 36px);
}

.admin-mobile-bar {
  display: flex;
  min-height: 52px;
  align-items: center;
  gap: var(--space-2);
  padding-inline: 10px;
  color: white;
  background: #0f172a;
}

.admin-mobile-bar :deep(.n-button) { color: inherit; }

@media (max-width: 767.98px) {
  .admin-layout { display: block; }
}
</style>
