<script setup lang="ts">
import { computed } from 'vue'

import type { BanDetails } from '../../api/auth'

const props = defineProps<{ ban?: BanDetails }>()
const endLabel = computed(() => {
  const until = props.ban?.banUntil
  if (!until) {
    return '未提供'
  }
  return until.startsWith('9999-') ? '永久封禁' : until.replace('T', ' ') + '（北京时间）'
})
</script>

<template>
  <dl class="ban-notice">
    <dt>封禁原因</dt>
    <dd>{{ ban?.banReason || '未提供' }}</dd>
    <dt>解封时间</dt>
    <dd>{{ endLabel }}</dd>
  </dl>
</template>

<style scoped>
.ban-notice {
  display: grid;
  grid-template-columns: max-content 1fr;
  gap: 8px 16px;
  margin: 16px 0 0;
  padding: 16px;
  background: var(--status-danger-soft);
  border-radius: var(--radius-control);
}

dd {
  margin: 0;
  color: #991b1b;
  overflow-wrap: anywhere;
}
</style>
