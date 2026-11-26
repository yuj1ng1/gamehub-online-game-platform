<script setup lang="ts">
import { ArrowLeft, BookOpen, ClipboardList, Gamepad2, Monitor, UsersRound } from '@lucide/vue'
import { RouterLink } from 'vue-router'

defineProps<{ desktop?: boolean }>()
defineEmits<{ navigate: [] }>()

const sections = [
  { path: '/admin/words', name: '词库管理', icon: BookOpen },
  { path: '/admin/games', name: '游戏目录', icon: Gamepad2 },
  { path: '/admin/rooms', name: '活跃房间', icon: Monitor },
  { path: '/admin/users', name: '用户治理', icon: UsersRound },
  { path: '/admin/audit-logs', name: '审计日志', icon: ClipboardList },
]
</script>

<template>
  <aside class="admin-navigation" :class="{ 'admin-navigation-desktop': desktop }">
    <RouterLink class="admin-brand" to="/">
      <Gamepad2 :size="22" aria-hidden="true" />
      聚玩管理后台
    </RouterLink>
    <nav aria-label="后台导航">
      <RouterLink v-for="section in sections" :key="section.path" :to="section.path" @click="$emit('navigate')">
        <component :is="section.icon" :size="18" aria-hidden="true" />
        {{ section.name }}
      </RouterLink>
    </nav>
    <RouterLink class="admin-return" to="/">
      <ArrowLeft :size="17" aria-hidden="true" />
      返回大厅
    </RouterLink>
  </aside>
</template>

<style scoped>
.admin-navigation {
  display: flex;
  min-height: 100dvh;
  flex-direction: column;
  gap: var(--space-4);
  padding: 22px 14px;
  background: #0f172a;
  color: #e2e8f0;
}

.admin-navigation-desktop {
  position: sticky;
  top: 0;
  height: 100dvh;
  overflow-y: auto;
}

nav {
  display: grid;
  gap: 5px;
}

a {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  gap: 10px;
  padding-inline: 10px;
  border-radius: var(--radius-control);
  color: inherit;
  text-decoration: none;
  white-space: nowrap;
}

.admin-brand { color: white; font-weight: 700; }
.admin-return { margin-top: auto; color: #cbd5e1; }
nav a.router-link-exact-active { background: #1d4ed8; color: white; }
nav a:hover:not(.router-link-exact-active), .admin-return:hover { background: #1e293b; }
a:focus-visible { outline-color: #e2e8f0; }
</style>
