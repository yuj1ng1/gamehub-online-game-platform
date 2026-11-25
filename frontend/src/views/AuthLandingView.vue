<script setup lang="ts">
import { Flag, Grid3X3, MessagesSquare, Paintbrush } from '@lucide/vue'

import PageTabs from '../components/PageTabs.vue'

const tabs = [
  { id: 'guest', name: '游客进入' },
  { id: 'login', name: '账号登录' },
  { id: 'register', name: '新用户注册' },
] as const

const descriptions: Record<string, string> = {
  guest: '游客入口尚未开放。开放后可用临时昵称加入联机房间。',
  login: '账号登录将在鉴权服务接入后开放。',
  register: '账号注册将在鉴权服务接入后开放。',
}
</script>

<template>
  <main class="page auth-page">
    <section class="intro" aria-labelledby="platform-heading">
      <h1 id="platform-heading">聚玩在线联机小游戏平台</h1>
      <ul class="game-list">
        <li><Grid3X3 :size="18" aria-hidden="true" /> 五子棋</li>
        <li><Paintbrush :size="18" aria-hidden="true" /> 你画我猜</li>
        <li><MessagesSquare :size="18" aria-hidden="true" /> 谁是卧底</li>
        <li><Flag :size="18" aria-hidden="true" /> 同图扫雷</li>
      </ul>
    </section>

    <section class="panel auth-panel" aria-labelledby="auth-heading">
      <h2 id="auth-heading">身份入口</h2>
      <PageTabs
        id="auth"
        label="选择进入方式"
        :tabs="tabs"
      >
        <template #default="{ tabId }">
          <p>{{ descriptions[tabId] }}</p>
        </template>
      </PageTabs>
    </section>
  </main>
</template>

<style scoped>
.auth-page {
  align-items: center;
}

.intro {
  padding: var(--space-6);
  background: var(--color-primary-soft);
  border-radius: var(--radius-card);
}

.game-list {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin: var(--space-4) 0 0;
  padding: 0;
  list-style: none;
}

.game-list li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  background: var(--bg-surface);
  border-radius: var(--radius-control);
  color: var(--text-primary);
}

.game-list svg {
  color: var(--color-primary);
}

.auth-panel {
  width: 100%;
  max-width: 440px;
  justify-self: center;
}

.auth-panel p {
  color: var(--text-secondary);
}

@media (min-width: 768px) {
  .auth-page {
    grid-template-columns: minmax(0, 45fr) minmax(0, 55fr);
    min-height: 420px;
  }
}
</style>
