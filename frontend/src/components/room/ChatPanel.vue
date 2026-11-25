<script setup lang="ts">
import { Send } from '@lucide/vue'
import { NButton, useMessage } from 'naive-ui'
import { computed, ref, watch, onUnmounted } from 'vue'

import { useAuthStore } from '../../stores/auth'
import { useRoomStore } from '../../stores/room'
import { useWsStore } from '../../stores/ws'
import PlayerAvatar from '../identity/PlayerAvatar.vue'

const props = withDefaults(defineProps<{ mobile?: boolean }>(), { mobile: false })
const emit = defineEmits<{ focusChange: [focused: boolean] }>()
const auth = useAuthStore()
const room = useRoomStore()
const ws = useWsStore()
const toast = useMessage()
const draft = ref('')
const input = ref<HTMLInputElement | null>(null)
const log = ref<HTMLElement | null>(null)
const pending = ref<string | null>(null)
let submittedText = ''
const timestamp = new Intl.DateTimeFormat('zh-CN', {
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23',
})

const spectatorOnly = computed(() => {
  const snapshot = room.snapshot
  if (!snapshot || snapshot.state !== 'PLAYING' || !['UNDERCOVER', 'DRAW_GUESS'].includes(snapshot.gameCode)) {
    return false
  }
  const me = snapshot.seats.find((seat) => seat.actorId === auth.session?.actorId)
  return !me || me.eliminated
})
const visibleMessages = computed(() => room.messages.filter((message) =>
  message.channel === (spectatorOnly.value ? 'SPECTATOR' : 'PUBLIC'),
))
const offline = computed(() => ws.status !== 'ONLINE' || room.syncing)
const count = computed(() => Array.from(draft.value.trim()).length)

watch(visibleMessages, () => {
  if (log.value) {
    log.value.scrollTop = log.value.scrollHeight
  }
}, { flush: 'post' })

watch(() => ws.status, (status) => {
  if (status !== 'ONLINE') {
    pending.value = null
  }
})

const unsubscribe = ws.subscribe((frame) => {
  if (!pending.value || frame.reqId !== pending.value) {
    return
  }
  if (frame.type === 'ERROR_ACK') {
    pending.value = null
    toast.warning(frame.msg)
  } else if (frame.type === 'CHAT_MESSAGE') {
    pending.value = null
    if (draft.value === submittedText) {
      draft.value = ''
    }
    if (props.mobile) {
      input.value?.blur()
    }
  }
})

onUnmounted(() => {
  unsubscribe()
  emit('focusChange', false)
})

function send() {
  if (offline.value || pending.value || count.value < 1 || count.value > 100) {
    return
  }

  submittedText = draft.value
  pending.value = ws.send('CHAT_SEND', { content: submittedText })
}
</script>

<template>
  <section class="chat-panel" :class="{ 'mobile-chat': mobile }" aria-label="房间聊天">
    <div class="chat-heading">
      <h2>{{ spectatorOnly ? '旁观聊天' : '公屏聊天' }}</h2>
      <span class="field-hint tabular-numbers">{{ count }}/100</span>
    </div>
    <p v-if="spectatorOnly" class="spectator-hint">
      发言仅其他观战者与出局玩家可见。
    </p>
    <div
      ref="log"
      class="chat-log"
      role="log"
      aria-label="聊天记录"
    >
      <p v-if="!visibleMessages.length" class="field-hint quiet">还没有聊天消息</p>
      <article v-for="message in visibleMessages" :key="message.msgId" class="chat-entry">
        <PlayerAvatar :code="message.avatarCode" :size="27" />
        <div class="bubble">
          <div class="message-meta">
            <strong>{{ message.nickname }}</strong>
            <time class="tabular-numbers" :datetime="new Date(message.ts).toISOString()">
              {{ timestamp.format(message.ts) }}
            </time>
          </div>
          <p>{{ message.content }}</p>
        </div>
      </article>
    </div>
    <form class="chat-composer" @submit.prevent="send">
      <input
        ref="input"
        v-model="draft"
        class="form-control"
        aria-label="聊天内容"
        :placeholder="spectatorOnly ? '在旁观频道讨论' : '给房内玩家留言'"
        :disabled="offline"
        :aria-invalid="count > 100"
        @focus="$emit('focusChange', true)"
        @blur="$emit('focusChange', false)"
      />
      <NButton
        type="primary"
        attr-type="submit"
        aria-label="发送聊天"
        :disabled="offline || !count || count > 100"
        :loading="pending !== null"
      >
        <Send :size="17" aria-hidden="true" />
      </NButton>
    </form>
  </section>
</template>

<style scoped>
.chat-panel {
  display: grid;
  gap: var(--space-2);
  min-width: 0;
}

.chat-heading,
.chat-entry,
.chat-composer,
.message-meta {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.chat-heading {
  justify-content: space-between;
}

.chat-log {
  display: flex;
  height: 222px;
  flex-direction: column;
  gap: var(--space-2);
  overflow: auto;
  overscroll-behavior: contain;
  padding: var(--space-2);
  background: var(--bg-muted);
  border-radius: var(--radius-control);
}

.mobile-chat .chat-log {
  height: clamp(88px, 23svh, 196px);
}

.quiet {
  margin: auto;
}

.chat-entry {
  align-items: flex-start;
}

.bubble {
  min-width: 0;
  padding: 4px 8px;
  background: var(--bg-surface);
  border-radius: var(--radius-control);
  overflow-wrap: anywhere;
}

.bubble p {
  white-space: pre-wrap;
}

.message-meta {
  align-items: baseline;
  color: var(--text-secondary);
  font-size: 11px;
}

.spectator-hint {
  padding: var(--space-2);
  color: #075985;
  background: var(--channel-spectator-soft);
  border-radius: var(--radius-control);
}

.chat-composer input {
  min-width: 0;
}

.chat-composer .n-button {
  width: 44px;
  min-height: 44px;
  flex: none;
  padding: 0;
}
</style>
