<script setup lang="ts">
defineProps<{ mobile: boolean }>()
</script>

<template>
  <div class="room-layout" :class="{ mobile }">
    <main class="room-stage"><slot name="stage" /></main>
    <aside v-if="!mobile" class="room-sidebar" aria-label="座位与聊天">
      <slot name="sidebar" />
    </aside>
    <slot v-else name="drawer" />
  </div>
</template>

<style scoped>
.room-layout {
  display: grid;
  width: min(100%, var(--page-width));
  grid-template-columns: minmax(0, 1fr) 340px;
  align-items: start;
  gap: var(--space-4);
  margin-inline: auto;
  padding: var(--space-6);
}

.room-layout.mobile {
  grid-template-columns: minmax(0, 1fr);
  gap: var(--space-3);
  padding: var(--space-4) var(--space-4) calc(80px + env(safe-area-inset-bottom));
}

.room-stage,
.room-sidebar {
  min-width: 0;
}

.room-sidebar {
  display: grid;
  gap: var(--space-3);
}
</style>
