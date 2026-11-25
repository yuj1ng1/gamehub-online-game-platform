<script setup lang="ts">
import { computed } from 'vue'

import type { GameSummary, RoomRules, RuleConfig } from '../../api/room'

const props = withDefaults(defineProps<{
  game: GameSummary
  idPrefix: string
  occupied?: number
}>(), { occupied: 0 })
const model = defineModel<RoomRules>({ required: true })
const heldSeats = computed(() => Math.max(props.game.minPlayers, props.occupied))
const playerOptions = computed(() => Array.from(
  { length: Math.max(0, props.game.maxPlayers - heldSeats.value + 1) },
  (_, index) => heldSeats.value + index,
))

const blankEnabled = computed({
  get: () => model.value.ruleConfig.enableBlankRole ?? false,
  set: (enabled: boolean) => changeRule({
    enableBlankRole: enabled,
    undercoverCount: enabled ? 1 : model.value.ruleConfig.undercoverCount,
  }),
})

function changeRule(rule: Partial<RuleConfig>) {
  model.value.ruleConfig = { ...model.value.ruleConfig, ...rule }
}

const playerLimit = computed({
  get: () => model.value.maxPlayers,
  set: (next: number) => {
    const previous = model.value.maxPlayers
    model.value.maxPlayers = next
    if (props.game.gameCode === 'DRAW_GUESS') {
      const previousRecommendation = previous <= 3 ? 2 : 1
      if (model.value.ruleConfig.maxRounds === previousRecommendation) {
        changeRule({ maxRounds: next <= 3 ? 2 : 1 })
      }
    }
    if (props.game.gameCode === 'UNDERCOVER') {
      changeRule({
        enableBlankRole: next >= 4 && blankEnabled.value,
        undercoverCount: next < 6 ? 1 : model.value.ruleConfig.undercoverCount,
      })
    }
  },
})
</script>

<template>
  <div class="field-block">
    <label :for="idPrefix + '-room-name'">房间名称</label>
    <input
      :id="idPrefix + '-room-name'"
      v-model="model.roomName"
      class="form-control"
      placeholder="输入 1~16 字房间名称"
      required
    />
  </div>

  <slot name="privacy" />

  <label class="rule-toggle">
    <input v-model="model.allowSpectate" type="checkbox" />
    <span>允许观战</span>
  </label>
  <div class="field-block">
    <label :for="idPrefix + '-players'">最大在座人数</label>
    <select :id="idPrefix + '-players'" v-model="playerLimit" class="form-control">
      <option v-for="option in playerOptions" :key="option" :value="option">{{ option }} 人</option>
    </select>
  </div>

  <div v-if="game.gameCode === 'GOMOKU'" class="field-block">
    <label :for="idPrefix + '-step'">每步时限</label>
    <select :id="idPrefix + '-step'" v-model="model.ruleConfig.stepLimitSec" class="form-control">
      <option :value="30">30 秒</option>
      <option :value="45">45 秒</option>
      <option :value="60">60 秒</option>
    </select>
  </div>

  <div v-else-if="game.gameCode === 'DRAW_GUESS'" class="field-block">
    <label :for="idPrefix + '-rounds'">作画大轮数</label>
    <select :id="idPrefix + '-rounds'" v-model="model.ruleConfig.maxRounds" class="form-control">
      <option :value="1">1 轮</option>
      <option :value="2">2 轮</option>
      <option :value="3">3 轮</option>
    </select>
  </div>

  <template v-else-if="game.gameCode === 'UNDERCOVER'">
    <div class="field-block">
      <label :for="idPrefix + '-undercover'">卧底人数</label>
      <select :id="idPrefix + '-undercover'" v-model="model.ruleConfig.undercoverCount" class="form-control">
        <option :value="1">1 名卧底</option>
        <option v-if="model.maxPlayers === 6 && !blankEnabled" :value="2">2 名卧底</option>
      </select>
    </div>
    <label class="rule-toggle">
      <input v-model="blankEnabled" type="checkbox" :disabled="model.maxPlayers < 4" />
      <span>启用白板角色</span>
    </label>
    <small v-if="model.maxPlayers < 4" class="field-hint">开启白板角色至少需要 4 名玩家。</small>
  </template>

  <div v-else class="field-block">
    <label :for="idPrefix + '-difficulty'">扫雷难度</label>
    <select :id="idPrefix + '-difficulty'" v-model="model.ruleConfig.difficulty" class="form-control">
      <option value="BEGINNER">初级 · 9 × 9 · 10 雷 · 180 秒</option>
      <option value="INTERMEDIATE">中级 · 16 × 16 · 40 雷 · 360 秒</option>
    </select>
  </div>
</template>

<style scoped>
.rule-toggle {
  display: flex;
  min-height: 44px;
  align-items: center;
  gap: var(--space-2);
  cursor: pointer;
}

.rule-toggle input {
  width: 18px;
  height: 18px;
  margin: 0;
  accent-color: var(--color-primary);
}
</style>
