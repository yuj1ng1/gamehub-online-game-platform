<script setup lang="ts">
import { MessageCircle, UsersRound } from '@lucide/vue'
import { NDrawer, NDrawerContent } from 'naive-ui'
import { computed, ref, watch } from 'vue'

import { useVisualViewport } from '../../composables/useVisualViewport'
import type { ChatMessage } from '../../ws/protocol'
import PageTabs from '../PageTabs.vue'

defineProps<{
  unread: number
  latest?: ChatMessage
  chatLabel: string
}>()

const emit = defineEmits<{ chatVisible: [value: boolean] }>()
const tabs = [
  { id: 'seats', name: '座位准备' },
  { id: 'chat', name: '聊天频道' },
] as const

const open = ref(false)
const tab = ref<string>('seats')
const inputFocused = ref(false)
const { height, keyboardHeight } = useVisualViewport(inputFocused)
const drawerHeight = computed(() => keyboardHeight.value
  ? Math.min(400, Math.max(160, height.value - 16))
  : Math.min(448, Math.max(240, height.value * 0.62)))

watch([open, tab], () => {
  const chatOpen = open.value && tab.value === 'chat'
  if (!chatOpen) {
    inputFocused.value = false
  }
  emit('chatVisible', chatOpen)
})

function show(which: string) {
  tab.value = which
  open.value = true
}
</script>

<template>
  <div class="mobile-tools" aria-label="房间快捷操作">
    <button type="button" class="seat-trigger" @click="show('seats')">
      <UsersRound :size="19" aria-hidden="true" />
      座位
    </button>
    <button
      type="button"
      class="chat-trigger"
      :aria-label="unread ? '展开聊天，' + unread + ' 条未读' : '展开聊天'"
      @click="show('chat')"
    >
      <MessageCircle :size="19" aria-hidden="true" />
      <span class="summary">{{ latest ? latest.nickname + ' · ' + latest.content : chatLabel }}</span>
      <span v-if="unread" class="unread tabular-numbers">{{ unread > 99 ? '99+' : unread }}</span>
    </button>
  </div>

  <NDrawer
    v-model:show="open"
    placement="bottom"
    :height="drawerHeight"
    :style="{ translate: '0 -' + keyboardHeight + 'px' }"
    class="mobile-drawer"
  >
    <NDrawerContent title="房间面板" closable>
      <PageTabs
        id="mobile-room"
        v-model="tab"
        label="房间面板"
        :tabs="tabs"
      >
        <template #default="{ tabId }">
          <slot v-if="tabId === 'seats'" name="seats" />
          <slot
            v-else
            name="chat"
            :focus-changed="(focused: boolean) => inputFocused = focused"
          />
        </template>
      </PageTabs>
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.mobile-tools {
  position: fixed;
  inset: auto 0 0;
  z-index: 8;
  display: flex;
  gap: var(--space-2);
  padding: 8px 16px calc(8px + env(safe-area-inset-bottom));
  background: var(--bg-surface);
  border-top: 1px solid var(--border-subtle);
}

.mobile-tools button {
  display: flex;
  min-height: 44px;
  align-items: center;
  gap: var(--space-2);
  padding: 0 12px;
  background: var(--bg-muted);
  border: 0;
  border-radius: var(--radius-control);
  color: var(--text-primary);
  font: inherit;
  cursor: pointer;
}

.mobile-tools svg {
  flex: none;
  color: var(--color-primary);
}

.seat-trigger,
.unread {
  flex: none;
}

.chat-trigger {
  min-width: 0;
  flex: 1;
}

.summary {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.unread {
  min-width: 18px;
  margin-left: auto;
  padding: 0 4px;
  color: white;
  background: var(--status-danger);
  border-radius: 9999px;
  font-size: 11px;
}
</style>

<style>
.mobile-drawer {
  transition: translate var(--motion-duration) var(--motion-ease);
}
</style>
