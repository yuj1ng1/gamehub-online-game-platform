<script setup lang="ts">
import { NButton, NConfigProvider, NGlobalStyle, NMessageProvider, NModal, dateZhCN, zhCN } from 'naive-ui'
import { onUnmounted, shallowRef, watch } from 'vue'
import { RouterView, useRoute, useRouter } from 'vue-router'

import { getProfile } from './api/auth'
import { getCurrentRoom } from './api/room'
import BanNotice from './components/identity/BanNotice.vue'
import AppHeader from './components/layout/AppHeader.vue'
import FriendsDrawer from './components/social/FriendsDrawer.vue'
import RoomInviteNotice from './components/social/RoomInviteNotice.vue'
import { useAuthStore } from './stores/auth'
import { useRoomStore } from './stores/room'
import { useSocialStore } from './stores/social'
import { useWsStore } from './stores/ws'
import { themeOverrides } from './theme/tokens'
import type { Termination } from './ws/wsClient'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const ws = useWsStore()
const room = useRoomStore()
const social = useSocialStore()
const notice = shallowRef<Termination | null>(null)
const dismissal = shallowRef<string | null>(null)
const unsubscribe = ws.subscribe((frame) => {
  room.apply(frame)
  social.apply(frame)
})

watch(() => auth.token, (token) => {
  if (token) {
    ws.start(token, auth.role === 'GUEST' ? getCurrentRoom : getProfile)
    return
  }

  ws.stop()
  room.reset()
  dismissal.value = null
}, { immediate: true })

watch(() => ws.termination, (termination) => {
  if (termination && termination.token === auth.token) {
    notice.value = termination.detail
    auth.setSession(null)
  }
})

watch(() => ws.status, (status) => {
  if (status === 'ONLINE') {
    void social.refreshRequests()
    if (social.mode) {
      void social.refreshFriends()
    }
  }
})

watch(() => room.exit, (exit) => {
  if (exit?.dismissed) {
    social.mode = null
    dismissal.value = exit.reason
    void router.replace({ name: 'lobby' })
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
      <AppHeader
        v-if="auth.session && route.name && route.name !== 'auth' && route.name !== 'room'
          && !route.matched.some((record) => record.name === 'admin')"
      />
      <RouterView />
      <template v-if="auth.role === 'USER'">
        <FriendsDrawer />
        <RoomInviteNotice />
      </template>
      <NModal
        :show="dismissal !== null"
        preset="card"
        class="dialog-card"
        title="房间已被管理员解散"
        @update:show="dismissal = null"
      >
        <p>{{ dismissal }}</p>
        <div class="dialog-actions">
          <NButton type="primary" @click="dismissal = null">知道了</NButton>
        </div>
      </NModal>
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
