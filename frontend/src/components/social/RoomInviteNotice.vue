<script setup lang="ts">
import { ArrowRight, Gamepad2 } from '@lucide/vue'
import { NButton, useMessage } from 'naive-ui'
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'

import { ApiError, errorMessage } from '../../api/http'
import { acceptRoomInvite } from '../../api/social'
import { useServerCountdown } from '../../composables/useServerCountdown'
import { useRoomStore } from '../../stores/room'
import { useSocialStore } from '../../stores/social'
import PlayerAvatar from '../identity/PlayerAvatar.vue'

const router = useRouter()
const toast = useMessage()
const room = useRoomStore()
const social = useSocialStore()
const { serverNow } = useServerCountdown()
const invite = computed(() => social.invites.find((item) => item.expiresAt > serverNow.value))
const seconds = computed(() => {
  const now = serverNow.value
  const remainingMs = (invite.value?.expiresAt ?? now) - now
  return Math.min(30, Math.ceil(remainingMs / 1000))
})
const accepting = ref(false)

watch(serverNow, (now) => {
  for (const item of social.invites) {
    if (item.expiresAt <= now) {
      social.removeInvite(item.inviteToken)
    }
  }
})

async function accept() {
  const current = invite.value
  if (!current || accepting.value) {
    return
  }

  accepting.value = true
  try {
    const admission = await acceptRoomInvite(current.inviteToken)
    room.reset(admission.roomCode)
    social.invites = []
    social.mode = null
    await router.push({ name: 'room', params: { roomCode: admission.roomCode } })
  } catch (error) {
    if (error instanceof ApiError && [4005, 4006, 5002].includes(error.code ?? 0)) {
      social.removeInvite(current.inviteToken)
    }
    toast.error(errorMessage(error))
  } finally {
    accepting.value = false
  }
}
</script>

<template>
  <Transition name="invite">
    <aside v-if="invite" :key="invite.inviteToken" class="invite-card" aria-label="好友房间邀约">
      <div class="invite-heading">
        <PlayerAvatar :code="invite.fromAvatarCode" :size="40" />
        <div>
          <strong>{{ invite.fromNickname }} 邀请你加入</strong>
          <p>
            <Gamepad2 :size="15" aria-hidden="true" />
            {{ invite.gameName }} · #{{ invite.roomCode }}
          </p>
        </div>
        <span class="tabular-numbers">{{ seconds }}s</span>
      </div>
      <progress :value="seconds" max="30" aria-label="邀约剩余时间" />
      <div class="invite-actions">
        <NButton quaternary :disabled="accepting" @click="social.removeInvite(invite.inviteToken)">忽略</NButton>
        <NButton type="primary" :loading="accepting" @click="accept">
          <template #icon><ArrowRight :size="16" aria-hidden="true" /></template>
          立即免密加入
        </NButton>
      </div>
    </aside>
  </Transition>
</template>

<style scoped>
.invite-card {
  position: fixed;
  top: calc(64px + env(safe-area-inset-top));
  right: max(12px, env(safe-area-inset-right));
  z-index: 36;
  display: grid;
  width: min(360px, calc(100vw - 24px));
  gap: var(--space-2);
  padding: var(--space-3);
  color: var(--text-primary);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-panel);
  box-shadow: 0 12px 32px #1e3a5f26;
}

.invite-heading,
.invite-heading p,
.invite-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.invite-heading p {
  margin: 2px 0 0;
  color: var(--text-secondary);
  font-size: 13px;
}

.invite-heading .tabular-numbers {
  margin-left: auto;
  color: var(--color-primary-active);
  font-weight: 700;
}

.invite-card progress {
  width: 100%;
  height: 6px;
  accent-color: var(--color-primary);
}

.invite-actions {
  justify-content: flex-end;
}

.invite-enter-active,
.invite-leave-active {
  transition: opacity var(--motion-duration), transform var(--motion-duration);
}

.invite-enter-from,
.invite-leave-to {
  opacity: 0;
  transform: translateY(-8px);
}
</style>
