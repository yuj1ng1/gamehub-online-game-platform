<script setup lang="ts">
import { RefreshCw, XOctagon } from '@lucide/vue'
import { NButton, NModal, NSkeleton, useMessage } from 'naive-ui'
import { onMounted, ref, shallowRef } from 'vue'

import { dismissRoom, monitorRooms } from '../../api/admin'
import type { AdminRoom } from '../../api/admin'
import { errorMessage } from '../../api/http'
import { roomStateLabels } from '../../theme/gameVisuals'

const toast = useMessage()
const monitor = shallowRef<Awaited<ReturnType<typeof monitorRooms>> | null>(null)
const loading = ref(true)
const failure = ref('')
const target = shallowRef<AdminRoom | null>(null)
const busy = ref(false)
const reason = ref('')
const formError = ref('')

onMounted(load)

async function load() {
  loading.value = true
  failure.value = ''
  try {
    monitor.value = await monitorRooms()
  } catch (error) {
    failure.value = errorMessage(error)
  } finally {
    loading.value = false
  }
}

function choose(room: AdminRoom) {
  target.value = room
  reason.value = ''
  formError.value = ''
}

async function dismiss() {
  if (!target.value || !reason.value.trim() || busy.value) {
    return
  }
  busy.value = true
  formError.value = ''
  try {
    await dismissRoom(target.value, reason.value.trim())
    target.value = null
    await load()
    toast.success('房间已解散')
  } catch (error) {
    formError.value = errorMessage(error)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <header class="admin-heading">
    <h1>活跃房间</h1>
    <NButton secondary :loading="loading" @click="load">
      <template #icon><RefreshCw :size="16" aria-hidden="true" /></template>
      刷新
    </NButton>
  </header>
  <div v-if="monitor" class="room-totals">
    <article class="panel">活跃房间 <strong class="tabular-numbers">{{ monitor.roomCount }} / 50</strong></article>
    <article class="panel">在线人数 <strong class="tabular-numbers">{{ monitor.onlineSessions }} / 200</strong></article>
  </div>
  <section class="panel">
    <NSkeleton v-if="loading" height="145px" />
    <p v-else-if="failure" class="admin-empty" role="alert">{{ failure }}</p>
    <p v-else-if="!monitor?.rooms.length" class="admin-empty">当前没有活跃房间。</p>
    <div v-else class="admin-table-wrap" tabindex="0" aria-label="活跃房间数据">
      <table class="admin-table rooms-table">
        <thead><tr>
          <th scope="col">房间</th><th scope="col">游戏</th><th scope="col">房态</th>
          <th scope="col">在座玩家</th><th scope="col">观战人数</th><th scope="col">存活时间</th><th scope="col">操作</th>
        </tr></thead>
        <tbody>
          <tr v-for="room in monitor.rooms" :key="room.roomInstanceId">
            <td><strong>{{ room.roomName }}</strong><small class="tabular-numbers">#{{ room.roomCode }}</small></td>
            <td>{{ room.gameName }}</td>
            <td>{{ roomStateLabels[room.state] }}</td>
            <td>{{ room.seatedNicknames.join('、') || '—' }}</td>
            <td class="tabular-numbers">{{ room.spectatorCount }}</td>
            <td class="tabular-numbers">{{ room.aliveSeconds }} 秒</td>
            <td>
              <NButton type="error" size="small" secondary @click="choose(room)">
                <template #icon><XOctagon :size="14" aria-hidden="true" /></template>强制解散
              </NButton>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>

  <NModal
    :show="target !== null"
    preset="card"
    class="dialog-card"
    title="确认强制解散房间"
    :mask-closable="!busy"
    @update:show="target = null"
  >
    <form class="form-stack" @submit.prevent="dismiss">
      <p v-if="target">
        {{ target.roomName }}（#{{ target.roomCode }}）的在座玩家和观战者将返回大厅，进行中的对局不计战绩。
      </p>
      <label class="field-block">解散原因
        <textarea v-model="reason" class="form-control" rows="3" maxlength="255" required />
      </label>
      <p v-if="formError" class="field-error" role="alert">{{ formError }}</p>
      <div class="dialog-actions">
        <NButton :disabled="busy" @click="target = null">取消</NButton>
        <NButton type="error" attr-type="submit" :loading="busy" :disabled="!reason.trim()">确认解散</NButton>
      </div>
    </form>
  </NModal>
</template>

<style scoped>
.room-totals {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}

.room-totals strong {
  display: block;
  color: var(--text-primary);
  font-size: 24px;
}

.rooms-table { min-width: 720px; }
</style>
