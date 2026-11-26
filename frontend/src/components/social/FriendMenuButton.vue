<script setup lang="ts">
import { UsersRound } from '@lucide/vue'
import { NButton, useMessage } from 'naive-ui'
import { computed } from 'vue'

import { useAuthStore } from '../../stores/auth'
import { useSocialStore } from '../../stores/social'

const auth = useAuthStore()
const social = useSocialStore()
const toast = useMessage()
const label = computed(() => social.requests.length ? `好友，${social.requests.length} 条待处理申请` : '好友')

function open() {
  if (auth.role === 'GUEST') {
    toast.info('注册普通账号后即可添加好友和接收邀约')
    return
  }
  social.mode = 'friends'
}
</script>

<template>
  <NButton
    v-if="auth.role && auth.role !== 'ADMIN'"
    class="friend-menu-button"
    quaternary
    :aria-label="label"
    :title="label"
    @click="open"
  >
    <UsersRound :size="20" aria-hidden="true" />
    <span v-if="social.requests.length" class="request-indicator" aria-hidden="true" />
  </NButton>
</template>

<style scoped>
.friend-menu-button {
  position: relative;
  flex: none;
  width: 36px;
  min-height: 36px;
}

.request-indicator {
  position: absolute;
  top: 6px;
  right: 6px;
  width: 8px;
  height: 8px;
  border: 1px solid white;
  border-radius: 50%;
  background: var(--status-danger);
}
</style>
