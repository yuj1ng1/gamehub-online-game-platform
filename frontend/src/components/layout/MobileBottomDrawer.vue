<script setup lang="ts">
import { MessageCircle, UsersRound, X } from '@lucide/vue'
import { NButton, NDrawer, NDrawerContent } from 'naive-ui'
import { computed, ref, watch } from 'vue'

import { useVisualViewport } from '../../composables/useVisualViewport'
import type { ChatMessage } from '../../ws/protocol'

defineProps<{
  unread: number
  latest?: ChatMessage
  chatLabel: string
  seatCount?: string
}>()

const emit = defineEmits<{ chatVisible: [value: boolean] }>()
const tabs = [
  { id: 'seats', name: '座位准备' },
  { id: 'chat', name: '聊天频道' },
] as const

const open = ref(false)
const tab = ref<'seats' | 'chat'>('seats')
const inputFocused = ref(false)
const { height, keyboardHeight } = useVisualViewport(inputFocused)

/**
 * 短视口或聚焦输入时优先利用全部安全可视高度，抽屉内部通过 flex 压缩列表区，
 * 确保聊天输入框与发送按钮始终完整落在可视视口底边内而不被裁切。
 */
const drawerHeight = computed(() => {
  const maxSafe = Math.max(176, Math.floor(height.value - 8))
  if (inputFocused.value || tab.value === 'chat') {
    return Math.min(448, maxSafe)
  }
  return Math.min(448, Math.min(maxSafe, Math.max(280, Math.round(height.value * 0.65))))
})

const drawerBodyStyle = {
  display: 'flex',
  flexDirection: 'column' as const,
  height: '100%',
  minHeight: '0',
  padding: '8px 12px calc(8px + env(safe-area-inset-bottom))',
  overflow: 'hidden',
}

watch([open, tab], () => {
  const chatOpen = open.value && tab.value === 'chat'
  if (!chatOpen) {
    inputFocused.value = false
  }
  emit('chatVisible', chatOpen)
})

function show(which: 'seats' | 'chat') {
  tab.value = which
  open.value = true
}

function handleTabKey(event: KeyboardEvent) {
  const index = tabs.findIndex((item) => item.id === tab.value)
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault()
    const next = event.key === 'ArrowLeft'
      ? (index - 1 + tabs.length) % tabs.length
      : (index + 1) % tabs.length
    tab.value = tabs[next].id
  }
}
</script>

<template>
  <div class="mobile-tools" aria-label="房间快捷操作">
    <button type="button" class="seat-trigger" @click="show('seats')">
      <UsersRound :size="18" aria-hidden="true" />
      <span>座位</span>
      <small v-if="seatCount" class="seat-count tabular-numbers">{{ seatCount }}</small>
    </button>
    <button
      type="button"
      class="chat-trigger"
      :aria-label="unread ? '展开聊天，' + unread + ' 条未读' : '展开聊天'"
      @click="show('chat')"
    >
      <MessageCircle :size="18" aria-hidden="true" />
      <span class="summary">{{ latest ? latest.nickname + ' · ' + latest.content : chatLabel }}</span>
      <span v-if="unread" class="unread tabular-numbers">{{ unread > 99 ? '99+' : unread }}</span>
    </button>
    <slot name="quick-action" />
  </div>

  <NDrawer
    v-model:show="open"
    placement="bottom"
    :height="drawerHeight"
    :style="{ translate: '0 -' + keyboardHeight + 'px' }"
    class="mobile-drawer"
  >
    <NDrawerContent :body-content-style="drawerBodyStyle">
      <div class="drawer-topbar">
        <div
          class="drawer-tabs"
          role="tablist"
          aria-label="房间面板"
          @keydown="handleTabKey"
        >
          <NButton
            v-for="item in tabs"
            :id="`mobile-room-tab-${item.id}`"
            :key="item.id"
            role="tab"
            quaternary
            class="drawer-tab"
            :type="tab === item.id ? 'primary' : 'default'"
            :aria-selected="tab === item.id"
            :aria-controls="`mobile-room-panel-${item.id}`"
            :tabindex="tab === item.id ? 0 : -1"
            @click="tab = item.id"
          >
            {{ item.name }}
          </NButton>
        </div>
        <NButton
          quaternary
          class="drawer-close"
          aria-label="关闭房间面板"
          @click="open = false"
        >
          <X :size="20" aria-hidden="true" />
        </NButton>
      </div>

      <div
        v-show="tab === 'seats'"
        id="mobile-room-panel-seats"
        role="tabpanel"
        aria-labelledby="mobile-room-tab-seats"
        class="drawer-panel seats-panel"
      >
        <slot name="seats" />
      </div>
      <div
        v-show="tab === 'chat'"
        id="mobile-room-panel-chat"
        role="tabpanel"
        aria-labelledby="mobile-room-tab-chat"
        class="drawer-panel chat-panel-host"
      >
        <slot
          name="chat"
          :focus-changed="(focused: boolean) => inputFocused = focused"
        />
      </div>
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.mobile-tools {
  position: fixed;
  inset: auto 0 0;
  z-index: 8;
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: 8px 12px calc(8px + env(safe-area-inset-bottom));
  background: var(--bg-surface);
  border-top: 1px solid var(--border-subtle);
}

.seat-trigger,
.chat-trigger {
  display: flex;
  min-height: 44px;
  align-items: center;
  gap: 6px;
  padding: 0 10px;
  background: var(--bg-muted);
  border: 0;
  border-radius: var(--radius-control);
  color: var(--text-primary);
  font: inherit;
  white-space: nowrap;
  cursor: pointer;
}

.seat-trigger svg,
.chat-trigger svg {
  flex: none;
  color: var(--color-primary);
}

.seat-trigger,
.unread {
  flex: none;
}

.seat-count {
  color: var(--text-secondary);
  font-size: 12px;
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

.drawer-topbar {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  margin-bottom: 6px;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--border-subtle);
}

.drawer-tabs {
  display: flex;
  min-width: 0;
  gap: var(--space-1);
}

.drawer-tab {
  min-height: 44px;
  color: var(--text-secondary);
}

.drawer-tab[aria-selected='true'] {
  background: var(--color-primary-soft);
  color: var(--color-primary-active);
  font-weight: 600;
}

.drawer-close {
  width: 44px;
  min-height: 44px;
  flex: none;
  padding: 0;
}

.drawer-panel {
  flex: 1;
  min-height: 0;
}

.seats-panel {
  overflow-y: auto;
  overscroll-behavior: contain;
}

.chat-panel-host {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
</style>

<style>
.mobile-drawer {
  transition: translate var(--motion-duration) var(--motion-ease);
}

.mobile-drawer .n-drawer-body,
.mobile-drawer .n-drawer-body-content-wrapper {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}
</style>
