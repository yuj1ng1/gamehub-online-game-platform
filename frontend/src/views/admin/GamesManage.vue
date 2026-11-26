<script setup lang="ts">
import { NButton, NSkeleton, NSwitch, useMessage } from 'naive-ui'
import { onMounted, ref } from 'vue'

import { listManagedGames, updateManagedGame } from '../../api/admin'
import type { ManagedGame } from '../../api/admin'
import { errorMessage } from '../../api/http'
import type { GameCode } from '../../api/room'
import { gameVisuals } from '../../theme/gameVisuals'

const toast = useMessage()
const games = ref<ManagedGame[]>([])
const loading = ref(true)
const error = ref('')
const saving = ref<GameCode | null>(null)

onMounted(load)

async function load() {
  loading.value = true
  error.value = ''
  try {
    games.value = await listManagedGames()
  } catch (failure) {
    error.value = errorMessage(failure)
  } finally {
    loading.value = false
  }
}

async function save(game: ManagedGame) {
  saving.value = game.gameCode
  try {
    Object.assign(game, await updateManagedGame(game))
    toast.success('目录已更新')
  } catch (failure) {
    toast.error(errorMessage(failure))
  } finally {
    saving.value = null
  }
}
</script>

<template>
  <header class="admin-heading"><h1>游戏目录</h1></header>
  <NSkeleton v-if="loading" height="240px" />
  <div v-else-if="error" class="panel" role="alert">
    <p>{{ error }}</p>
    <NButton secondary @click="load">重新加载</NButton>
  </div>
  <div v-else class="game-settings">
    <form v-for="game in games" :key="game.gameCode" class="panel form-stack" @submit.prevent="save(game)">
      <header class="admin-heading">
        <h2>
          <component :is="gameVisuals[game.gameCode].icon" :size="20" aria-hidden="true" />
          {{ game.gameName }}
        </h2>
        <NSwitch
          :value="game.status === 'OPEN'"
          :aria-label="`开放 ${game.gameName}`"
          @update:value="game.status = $event ? 'OPEN' : 'MAINTENANCE'"
        >
          <template #checked>开放</template><template #unchecked>维护中</template>
        </NSwitch>
      </header>
      <label class="field-block">排序权重
        <input
          v-model.number="game.sortWeight"
          type="number"
          class="form-control sort-weight"
          min="-2147483648"
          max="2147483647"
          required
        />
      </label>
      <label class="field-block">大厅公告
        <textarea v-model="game.announcement" class="form-control" rows="2" maxlength="255" />
      </label>
      <label class="field-block">维护提示
        <textarea
          v-model="game.maintenanceMsg"
          class="form-control"
          rows="2"
          maxlength="128"
          :required="game.status === 'MAINTENANCE'"
        />
      </label>
      <p v-if="game.status === 'MAINTENANCE'" class="admin-warning" role="status">
        维护期间将暂停建房和新开局，正在进行的对局可继续。
      </p>
      <div class="dialog-actions">
        <NButton
          attr-type="submit"
          type="primary"
          :disabled="saving !== null && saving !== game.gameCode"
          :loading="saving === game.gameCode"
        >
          保存目录
        </NButton>
      </div>
    </form>
  </div>
</template>

<style scoped>
.game-settings {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 340px), 1fr));
  gap: var(--space-3);
}

.game-settings h2 {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin: 0;
  font-size: 17px;
}

.sort-weight { max-width: 130px; }
textarea.form-control { resize: vertical; }
</style>
