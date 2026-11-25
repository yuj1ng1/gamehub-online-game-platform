<script setup lang="ts">
import {
  ArrowLeft,
  BookOpen,
  ClipboardList,
  Gamepad2,
  Monitor,
  UsersRound,
} from '@lucide/vue'
import { computed } from 'vue'
import { RouterLink, useRoute } from 'vue-router'

const route = useRoute()

const sections = [
  { path: '/admin/words', name: '词库管理', icon: BookOpen },
  { path: '/admin/games', name: '游戏目录', icon: Gamepad2 },
  { path: '/admin/rooms', name: '活跃房间', icon: Monitor },
  { path: '/admin/users', name: '用户治理', icon: UsersRound },
  { path: '/admin/audit-logs', name: '审计日志', icon: ClipboardList },
]

const activeSection = computed(() => sections.find((section) => section.path === route.path))
</script>

<template>
  <div class="admin-layout">
    <aside class="admin-navigation">
      <RouterLink class="back-link" to="/">
        <ArrowLeft :size="18" aria-hidden="true" />
        <span>返回大厅</span>
      </RouterLink>
      <nav aria-label="后台导航">
        <RouterLink
          v-for="section in sections"
          :key="section.path"
          :to="section.path"
        >
          <component :is="section.icon" :size="18" aria-hidden="true" />
          {{ section.name }}
        </RouterLink>
      </nav>
    </aside>

    <main class="admin-content">
      <h1>管理后台</h1>
      <section class="panel">
        <h2>{{ activeSection?.name ?? '后台概览' }}</h2>
        <p>管理服务接入后将在此提供管理操作和审计记录。</p>
      </section>
    </main>
  </div>
</template>

<style scoped>
.admin-layout {
  display: grid;
  min-height: 100vh;
  grid-template-columns: 208px minmax(0, 1fr);
  background: var(--admin-canvas);
}

.admin-navigation {
  min-width: 0;
  padding: var(--space-4);
  background: var(--admin-navigation);
  color: var(--bg-surface);
}

nav {
  display: grid;
  gap: var(--space-1);
  margin-top: var(--space-3);
}

a {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  gap: var(--space-2);
  padding-inline: var(--space-2);
  border-radius: var(--radius-control);
  color: inherit;
  text-decoration: none;
  white-space: nowrap;
}

a.router-link-exact-active {
  background: var(--color-primary);
}

a:focus-visible {
  outline-color: var(--bg-surface);
}

.admin-content {
  display: grid;
  align-content: start;
  gap: var(--space-4);
  padding: var(--space-6);
}

@media (max-width: 767.98px) {
  .admin-layout {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto 1fr;
  }

  nav {
    display: flex;
    overflow-x: auto;
    margin-top: var(--space-1);
  }

  .admin-content {
    padding: var(--space-4);
  }
}
</style>
