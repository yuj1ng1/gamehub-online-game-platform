<script setup lang="ts">
import { computed } from 'vue'

import { avatarPresets } from './avatarPresets'

const props = withDefaults(defineProps<{
  code: string
  size?: number
}>(), { size: 32 })

const preset = computed(() => avatarPresets[props.code as keyof typeof avatarPresets] ?? avatarPresets.avatar_01)
</script>

<template>
  <span
    class="player-avatar"
    aria-hidden="true"
    :style="{
      width: size + 'px',
      height: size + 'px',
      background: preset.background,
      color: preset.color,
    }"
  >
    <component :is="preset.icon" :size="Math.round(size * 0.58)" />
  </span>
</template>

<style scoped>
.player-avatar {
  display: inline-grid;
  flex: none;
  place-items: center;
  border: 1px solid rgb(15 23 42 / 6%);
  border-radius: 50%;
}
</style>
