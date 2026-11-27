<script setup lang="ts">
import { Gamepad2, LogOut, Menu } from '@lucide/vue'
import { NButton, NDropdown, useMessage } from 'naive-ui'
import { computed, ref } from 'vue'
import { RouterLink, useRouter } from 'vue-router'

import { logout } from '../../api/auth'
import { errorMessage } from '../../api/http'
import { useAuthStore } from '../../stores/auth'
import PlayerAvatar from '../identity/PlayerAvatar.vue'
import FriendMenuButton from '../social/FriendMenuButton.vue'

const auth = useAuthStore()
const router = useRouter()
const message = useMessage()
const submitting = ref(false)

const links = computed(() => {
  const options = [
    { key: '/', label: '游戏大厅' },
    { key: '/leaderboards', label: '排行榜' },
  ]
  if (auth.role === 'USER' || auth.role === 'ADMIN') {
    options.push({ key: '/profile', label: '个人中心' })
  }
  if (auth.role === 'ADMIN') {
    options.push({ key: '/admin', label: '管理后台' })
  }
  return options
})

const roleLabels = { GUEST: '游客', USER: '正式玩家', ADMIN: '管理员' }

async function signOut() {
  submitting.value = true
  try {
    await logout()
    auth.setSession(null)
    await router.replace({ name: 'auth' })
  } catch (error) {
    message.error(errorMessage(error))
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <header class="app-header">
    <div class="header-content">
      <RouterLink class="brand" to="/">
        <Gamepad2 :size="22" aria-hidden="true" />
        <span>聚玩</span>
      </RouterLink>

      <nav aria-label="平台导航">
        <RouterLink v-for="link in links" :key="link.key" :to="link.key">
          {{ link.label }}
        </RouterLink>
      </nav>

      <div v-if="auth.session" class="account">
        <FriendMenuButton />
        <PlayerAvatar :code="auth.session.avatarCode" :size="30" />
        <span class="identity">
          <strong>{{ auth.session.nickname }}</strong>
          <small>{{ roleLabels[auth.session.role] }}</small>
        </span>
        <NButton
          quaternary
          class="header-button"
          :loading="submitting"
          aria-label="退出登录"
          @click="signOut"
        >
          <LogOut :size="18" aria-hidden="true" />
        </NButton>
        <NDropdown
          class="mobile-menu"
          trigger="click"
          :options="links"
          @select="router.push($event)"
        >
          <NButton quaternary class="header-button mobile-menu" aria-label="平台导航">
            <Menu :size="20" aria-hidden="true" />
          </NButton>
        </NDropdown>
      </div>
    </div>
  </header>
</template>

<style scoped>
.app-header {
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border-subtle);
}

.header-content {
  display: grid;
  width: 100%;
  min-height: 56px;
  grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr);
  align-items: center;
  gap: var(--space-3);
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
  justify-self: start;
  gap: var(--space-2);
  color: var(--color-primary);
  font-size: 17px;
  font-weight: 700;
}

nav,
.account {
  display: flex;
  align-items: center;
}

nav {
  justify-self: center;
  gap: var(--space-1);
}

.account {
  justify-self: end;
  min-width: 0;
  gap: var(--space-2);
}

.identity {
  display: grid;
  min-width: 0;
  line-height: 1.35;
}

.identity strong {
  overflow: hidden;
  max-width: 112px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.identity small {
  color: var(--text-secondary);
  font-size: 11px;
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

.header-button {
  width: 44px;
  height: 44px;
  padding: 0;
}

.mobile-menu {
  display: none;
}

@media (max-width: 900px) and (min-width: 768px) {
  nav a {
    padding-inline: 10px;
  }

  .identity strong {
    max-width: 84px;
  }
}

@media (max-width: 767.98px) {
  .header-content {
    display: flex;
    min-height: 44px;
    justify-content: space-between;
    gap: var(--space-2);
    padding-inline: var(--space-4);
  }

  nav {
    display: none;
  }

  .mobile-menu {
    display: inline-flex;
  }
}
</style>
