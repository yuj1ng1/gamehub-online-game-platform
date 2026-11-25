<script setup lang="ts">
import { Gamepad2 } from '@lucide/vue'
import { RouterLink } from 'vue-router'
</script>

<template>
  <header class="app-header">
    <div class="header-content">
      <RouterLink class="brand" to="/">
        <Gamepad2 :size="22" aria-hidden="true" />
        <span>聚玩</span>
      </RouterLink>

      <nav aria-label="平台导航">
        <RouterLink to="/">游戏大厅</RouterLink>
        <RouterLink to="/leaderboards">排行榜</RouterLink>
        <RouterLink to="/auth">身份入口</RouterLink>
      </nav>
    </div>
  </header>
</template>

<style scoped>
.app-header {
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border-subtle);
}

.header-content {
  display: flex;
  width: min(100%, var(--page-width));
  min-height: 56px;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  margin-inline: auto;
  padding-inline: var(--space-6);
}

.brand,
nav a {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  text-decoration: none;
  white-space: nowrap;
}

.brand {
  gap: var(--space-2);
  color: var(--color-primary);
  font-size: 16px;
  font-weight: 600;
}

nav {
  display: flex;
  align-items: center;
}

nav a {
  padding-inline: var(--space-3);
  border-radius: var(--radius-control);
  color: var(--text-secondary);
}

nav a.router-link-exact-active {
  color: var(--color-primary);
  font-weight: 600;
}

@media (max-width: 767.98px) {
  .header-content {
    min-height: 44px;
    padding-inline: var(--space-4);
  }

  nav a {
    padding-inline: var(--space-2);
  }
}
</style>
