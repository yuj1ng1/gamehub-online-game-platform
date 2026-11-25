<script setup lang="ts">
import { Eraser, Pencil, Pipette, Trash2, Undo2 } from '@lucide/vue'
import { NButton } from 'naive-ui'

import { brushLevels, brushWidths } from '../../ws/gameProtocol'
import type { Brush } from '../../ws/gameProtocol'

defineProps<{
  points: number
  canUndo: boolean
  disabled: boolean
}>()
defineEmits<{ undo: []; clear: [] }>()
const brush = defineModel<Brush>({ required: true })

const palette = [
  { name: '黑', color: '#000000' },
  { name: '深灰', color: '#475569' },
  { name: '红', color: '#DC2626' },
  { name: '橙', color: '#EA580C' },
  { name: '黄', color: '#FACC15' },
  { name: '绿', color: '#16A34A' },
  { name: '青', color: '#0891B2' },
  { name: '蓝', color: '#2563EB' },
  { name: '紫', color: '#7C3AED' },
  { name: '粉', color: '#EC4899' },
  { name: '棕', color: '#92400E' },
  { name: '白', color: '#FFFFFF' },
]
const numberFormat = new Intl.NumberFormat('zh-CN')

function selectColor(color: string) {
  brush.value = { ...brush.value, tool: 'PEN', color: color.toUpperCase() }
}

function customColor(event: Event) {
  if (event.target instanceof HTMLInputElement) {
    selectColor(event.target.value)
  }
}
</script>

<template>
  <div class="brush-palette" aria-label="画板工具">
    <div class="tool-row">
      <div class="tool-buttons">
        <NButton
          secondary
          :type="brush.tool === 'PEN' ? 'primary' : 'default'"
          :aria-pressed="brush.tool === 'PEN'"
          :disabled="disabled"
          size="small"
          @click="brush = { ...brush, tool: 'PEN' }"
        >
          <template #icon><Pencil :size="17" aria-hidden="true" /></template>
          画笔
        </NButton>
        <NButton
          secondary
          :type="brush.tool === 'ERASER' ? 'primary' : 'default'"
          :aria-pressed="brush.tool === 'ERASER'"
          :disabled="disabled"
          size="small"
          @click="brush = { ...brush, tool: 'ERASER' }"
        >
          <template #icon><Eraser :size="17" aria-hidden="true" /></template>
          橡皮
        </NButton>
        <NButton
          secondary
          size="small"
          aria-label="撤销一笔"
          title="撤销一笔"
          :disabled="disabled || !canUndo"
          @click="$emit('undo')"
        >
          <Undo2 :size="17" aria-hidden="true" />
        </NButton>
        <NButton
          secondary
          size="small"
          aria-label="清空画板"
          title="清空画板"
          :disabled="disabled || !canUndo"
          @click="$emit('clear')"
        >
          <Trash2 :size="17" aria-hidden="true" />
        </NButton>
      </div>
      <div class="capacity tabular-numbers" :class="{ warning: points >= 6800 }">
        <span>{{ numberFormat.format(points) }} / 8,000 点</span>
        <progress :value="points" max="8000" aria-label="本轮已使用笔迹点数" />
      </div>
    </div>
    <p v-if="points >= 6800" class="capacity-note" role="status">
      {{ points >= 8000 ? '已达本轮上限，无法继续新增笔迹。' : '接近本轮上限，撤销或清空也会保留累计点数。' }}
    </p>
    <div class="width-row" role="group" aria-label="线宽">
      <button
        v-for="level in brushLevels"
        :key="level"
        type="button"
        :aria-pressed="brush.widthLevel === level"
        :disabled="disabled"
        @click="brush = { ...brush, widthLevel: level }"
      >
        <span class="width-dot" :style="{ width: (4 + brushWidths[level] * 410) + 'px' }" />
        {{ level }}
      </button>
    </div>
    <div class="color-row" role="group" aria-label="预设颜色和自定义调色盘">
      <button
        v-for="{ name, color } in palette"
        :key="color"
        type="button"
        :aria-label="name + '色'"
        :title="name + '色'"
        :aria-pressed="brush.tool === 'PEN' && brush.color === color"
        :disabled="disabled"
        @click="selectColor(color)"
      >
        <span class="color-dot" :style="{ backgroundColor: color }" />
      </button>
      <label class="custom-color" title="自定义颜色">
        <Pipette :size="18" aria-hidden="true" />
        <input type="color" aria-label="自定义颜色" :value="brush.color" :disabled="disabled" @input="customColor" />
      </label>
    </div>
  </div>
</template>

<style scoped>
.brush-palette {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-2);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-control);
  background: var(--bg-muted);
}

.tool-row,
.tool-buttons,
.width-row,
.color-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}

.tool-row {
  justify-content: space-between;
  gap: var(--space-2);
}

.tool-buttons .n-button {
  min-height: 38px;
  min-width: 40px;
}

.capacity {
  display: grid;
  min-width: 104px;
  gap: 2px;
  color: var(--text-secondary);
  font-size: 12px;
}

.capacity progress {
  width: 100%;
  height: 6px;
  accent-color: var(--color-primary);
}

.capacity.warning,
.capacity-note {
  color: #92400E;
}

.capacity.warning progress {
  accent-color: var(--status-warning);
}

.capacity-note {
  font-size: 12px;
}

.width-row button,
.color-row button,
.custom-color {
  position: relative;
  display: inline-flex;
  min-width: 38px;
  min-height: 38px;
  flex: none;
  align-items: center;
  justify-content: center;
  gap: 4px;
  padding: 2px 4px;
  color: var(--text-primary);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-control);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.width-row button {
  min-width: 46px;
}

.width-dot,
.color-dot {
  display: inline-block;
  aspect-ratio: 1;
  border-radius: 50%;
}

.width-dot {
  background: currentColor;
}

.color-dot {
  width: 20px;
  border: 1px solid rgb(15 23 42 / 20%);
  transition: transform 160ms ease;
}

.color-row [aria-pressed='true'] .color-dot {
  transform: scale(1.15);
  box-shadow: 0 0 0 1px #FFFFFF, 0 0 0 2px var(--color-primary);
}

.width-row [aria-pressed='true'] {
  color: var(--color-primary-active);
  background: var(--color-primary-soft);
  border-color: var(--color-primary);
}

.custom-color input {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  opacity: 0;
  cursor: pointer;
}

.custom-color:focus-within {
  outline: 2px solid var(--color-primary);
}
</style>
