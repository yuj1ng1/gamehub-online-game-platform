<script setup lang="ts">
import { Check } from '@lucide/vue'

import { avatarPresets } from './avatarPresets'
import PlayerAvatar from './PlayerAvatar.vue'

const model = defineModel<string>({ required: true })
</script>

<template>
  <fieldset class="avatar-field">
    <legend>选择头像</legend>
    <div class="avatar-options">
      <button
        v-for="(avatar, code) in avatarPresets"
        :key="code"
        type="button"
        class="avatar-option"
        :aria-pressed="model === code"
        :aria-label="avatar.label + '头像'"
        @click="model = code"
      >
        <PlayerAvatar :code="code" :size="33" />
        <span v-if="model === code" class="avatar-check" aria-hidden="true">
          <Check :size="10" />
        </span>
      </button>
    </div>
  </fieldset>
</template>

<style scoped>
.avatar-field {
  container-type: inline-size;
  margin: 0;
  padding: 0;
  border: 0;
}

.avatar-field legend {
  margin-bottom: var(--space-2);
  font-weight: 600;
}

.avatar-options {
  display: grid;
  grid-template-columns: repeat(8, minmax(44px, 1fr));
  justify-items: start;
  gap: 2px;
}

.avatar-option {
  position: relative;
  display: grid;
  width: 44px;
  height: 44px;
  place-items: center;
  padding: 2px;
  background: none;
  border: 2px solid transparent;
  border-radius: 50%;
  cursor: pointer;
}

.avatar-option[aria-pressed='true'] {
  border-color: var(--color-primary);
}

.avatar-check {
  position: absolute;
  right: -1px;
  bottom: -1px;
  display: grid;
  width: 15px;
  height: 15px;
  place-items: center;
  color: white;
  background: var(--color-primary);
  border: 1px solid white;
  border-radius: 50%;
}

@container (max-width: 365px) {
  .avatar-options {
    grid-template-columns: repeat(4, minmax(44px, 1fr));
    row-gap: var(--space-2);
  }
}
</style>
