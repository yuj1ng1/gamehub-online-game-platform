<script setup lang="ts">
import { Eye, EyeOff, Users } from '@lucide/vue'
import { computed, onMounted, onUnmounted, ref } from 'vue'

defineProps<{
  myWord: string
  hasWord?: boolean
  statusHint?: string
}>()

const held = ref(false)
const pinned = ref(false)
const revealed = computed(() => held.value || pinned.value)
let pressedAt: number | null = null
let holdGesture = false

function press(event: PointerEvent) {
  if (event.button !== 0) {
    return
  }
  holdGesture = false
  pressedAt = performance.now()
  held.value = true
  const card = event.currentTarget as HTMLButtonElement
  card.setPointerCapture(event.pointerId)
}

function release() {
  holdGesture = pressedAt !== null && performance.now() - pressedAt >= 180
  pressedAt = null
  held.value = false
  if (holdGesture) {
    pinned.value = false
  }
}

function flip(event: MouseEvent) {
  if (event.detail === 0 || !holdGesture) {
    pinned.value = !pinned.value
  }
  holdGesture = false
}

function hide() {
  pressedAt = null
  holdGesture = false
  held.value = false
  pinned.value = false
}

onMounted(() => {
  window.addEventListener('blur', hide)
  document.addEventListener('visibilitychange', hide)
})
onUnmounted(() => {
  window.removeEventListener('blur', hide)
  document.removeEventListener('visibilitychange', hide)
})
</script>

<template>
  <div v-if="hasWord === undefined" class="watch-card">
    <Users :size="19" aria-hidden="true" />
    {{ statusHint || '底词与阵营见结算' }}
  </div>
  <button
    v-else
    type="button"
    class="role-card"
    :class="{ 'blank-card': revealed && !hasWord }"
    :aria-pressed="revealed"
    @pointerdown="press"
    @pointerup="release"
    @pointercancel="hide"
    @contextmenu.prevent
    @blur="hide"
    @keydown.esc.stop="hide"
    @click="flip"
  >
    <template v-if="!revealed">
      <EyeOff :size="21" aria-hidden="true" />
      <span>按住或点击查看我的词卡</span>
    </template>
    <template v-else-if="hasWord">
      <Eye :size="18" aria-hidden="true" />
      <strong>{{ myWord }}</strong>
    </template>
    <template v-else>
      <strong>白板</strong>
      <span>本局无底词，请根据其他玩家的描述推理。</span>
    </template>
  </button>
</template>

<style scoped>
.role-card,
.watch-card {
  display: flex;
  min-height: 88px;
  align-items: center;
  justify-content: center;
  gap: var(--space-2);
  padding: var(--space-3);
  border-radius: var(--radius-card);
  text-align: center;
}

.role-card {
  width: 100%;
  color: #faf5ff;
  background: #2e1848;
  border: 1px solid #5b3282;
  font: inherit;
  user-select: none;
  -webkit-touch-callout: none;
  cursor: pointer;
}

.role-card strong {
  font-size: clamp(22px, 5vw, 32px);
  overflow-wrap: anywhere;
}

.role-card.blank-card {
  flex-direction: column;
  color: #4c1d65;
  background: #fbf7ff;
  border: 1px dashed #9369ad;
}

.watch-card {
  color: #4c1d65;
  background: var(--game-surface);
}
</style>
