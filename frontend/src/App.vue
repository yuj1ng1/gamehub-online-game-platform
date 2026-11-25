<script setup lang="ts">
import { NButton, NConfigProvider, NGlobalStyle, NMessageProvider, NModal, dateZhCN, zhCN } from 'naive-ui'
import { onUnmounted, shallowRef, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'

import { getProfile } from './api/auth'
import { getCurrentRoom } from './api/room'
import BanNotice from './components/identity/BanNotice.vue'
import AppHeader from './components/layout/AppHeader.vue'
import { useAuthStore } from './stores/auth'
import { useRoomStore } from './stores/room'
import { useWsStore } from './stores/ws'
import { themeOverrides } from './theme/tokens'
import type { Termination } from './ws/wsClient'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const ws = useWsStore()
const room = useRoomStore()
const notice = shallowRef<Termination | null>(null)
const unsubscribe = ws.subscribe(room.apply)

watch(() => auth.token, (token) => {
  if (token) {
    ws.start(token, auth.role === 'GUEST' ? getCurrentRoom : getProfile)
    return
  }

  ws.stop()
  room.reset()
}, { immediate: true })

watch(() => ws.termination, (termination) => {
  if (termination && termination.token === auth.token) {
    notice.value = termination.detail
    auth.setSession(null)
  }
})

onUnmounted(() => {
  unsubscribe()
  ws.stop()
})

async function confirmExit() {
  await router.replace({ name: 'auth' })
  notice.value = null
}
</script>

<template>
  <NConfigProvider
    :theme-overrides="themeOverrides"
    :locale="zhCN"
    :date-locale="dateZhCN"
  >
    <NGlobalStyle />
    <NMessageProvider :duration="2500" placement="top">
      <AppHeader v-if="auth.session && route.name && !['admin', 'auth', 'room'].includes(String(route.name))" />
      <RouterView />
    </NMessageProvider>
    <NModal
      :show="notice !== null"
      preset="card"
      class="dialog-card"
      :title="notice?.kind === 'banned' ? '账号封禁' : '会话已结束'"
      :mask-closable="false"
      :close-on-esc="false"
      :closable="false"
    >
      <p>{{ notice?.message }}</p>
      <BanNotice v-if="notice?.kind === 'banned'" :ban="notice.ban" />
      <div class="dialog-actions">
        <NButton type="primary" @click="confirmExit">返回身份入口</NButton>
      </div>
    </NModal>
  </NConfigProvider>
</template>
