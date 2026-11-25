<script setup lang="ts">
import { NButton } from 'naive-ui'
import { computed, ref } from 'vue'

interface PageTab {
  id: string
  name: string
}

const props = defineProps<{
  id: string
  label: string
  tabs: readonly [PageTab, ...PageTab[]]
}>()

const model = defineModel<string>()
const fallback = ref(props.tabs[0].id)
const selected = computed({
  get: () => model.value ?? fallback.value,
  set: (value: string) => {
    fallback.value = value
    model.value = value
  },
})

/**
 * 键盘按标准页签行为移动焦点，同步选择对应面板。
 */
function handleTabKey(event: KeyboardEvent) {
  const list = event.currentTarget as HTMLElement
  const buttons = Array.from(list.querySelectorAll<HTMLButtonElement>('[role="tab"]'))
  const index = buttons.findIndex((button) => button === event.target)

  if (index < 0) {
    return
  }

  let next: number
  switch (event.key) {
    case 'ArrowLeft':
      next = (index - 1 + buttons.length) % buttons.length
      break
    case 'ArrowRight':
      next = (index + 1) % buttons.length
      break
    case 'Home':
      next = 0
      break
    case 'End':
      next = buttons.length - 1
      break
    default:
      return
  }

  event.preventDefault()
  selected.value = props.tabs[next].id
  buttons[next].focus()
}
</script>

<template>
  <div
    class="tab-list"
    role="tablist"
    :aria-label="label"
    @keydown="handleTabKey"
  >
    <NButton
      v-for="tab in tabs"
      :id="`${id}-tab-${tab.id}`"
      :key="tab.id"
      role="tab"
      :aria-selected="selected === tab.id"
      :aria-controls="`${id}-panel-${tab.id}`"
      :tabindex="selected === tab.id ? 0 : -1"
      :type="selected === tab.id ? 'primary' : 'default'"
      class="tab"
      quaternary
      @click="selected = tab.id"
    >
      {{ tab.name }}
    </NButton>
  </div>

  <div
    v-for="tab in tabs"
    v-show="selected === tab.id"
    :id="`${id}-panel-${tab.id}`"
    :key="tab.id"
    role="tabpanel"
    :aria-labelledby="`${id}-tab-${tab.id}`"
    tabindex="0"
  >
    <slot :tab-id="tab.id" />
  </div>
</template>

<style scoped>
.tab-list {
  display: flex;
  gap: var(--space-1);
  overflow-x: auto;
  margin-block: var(--space-3);
  padding: var(--space-1);
  border-bottom: 1px solid var(--border-subtle);
}

.tab {
  flex: none;
  min-height: 44px;
  color: var(--text-secondary);
}

.tab[aria-selected='true'] {
  background: var(--color-primary-soft);
  color: var(--color-primary-active);
}

.tab:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 2px;
}
</style>
