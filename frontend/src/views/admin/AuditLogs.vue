<script setup lang="ts">
import { RefreshCw } from '@lucide/vue'
import { NButton, NPagination, NSkeleton, useMessage } from 'naive-ui'
import { ref } from 'vue'

import { listAuditLogs, refreshLeaderboards } from '../../api/admin'
import type { AuditAction } from '../../api/admin'
import { errorMessage } from '../../api/http'
import { formatBusinessTime } from '../../theme/resultLabels'
import { useAdminPage } from './useAdminPage'

const toast = useMessage()
const refreshing = ref(false)
const { page, loading, failure, items, total, size, refresh } = useAdminPage(listAuditLogs)
const actions: Record<AuditAction, string> = {
  WORD_CHANGE: '变更词库',
  GAME_TOGGLE: '更新游戏目录',
  ROOM_FORCE_DISMISS: '强制解散房间',
  USER_MUTE: '更改禁言状态',
  USER_BAN: '封禁用户',
  USER_UNBAN: '解封用户',
  LEADERBOARD_REFRESH: '刷新排行榜',
}
const targets: Record<string, string> = {
  WORD: '词库条目',
  GAME: '游戏',
  ROOM: '房间',
  USER: '账号',
  LEADERBOARD: '榜单',
}

async function refreshBoards() {
  refreshing.value = true
  try {
    await refreshLeaderboards()
    refresh(true)
    toast.success('五张榜单缓存已刷新')
  } catch (error) {
    toast.error(errorMessage(error))
  } finally {
    refreshing.value = false
  }
}
</script>

<template>
  <header class="admin-heading">
    <h1>审计日志</h1>
    <NButton type="primary" secondary :loading="refreshing" @click="refreshBoards">
      <template #icon><RefreshCw :size="16" aria-hidden="true" /></template>
      刷新榜单缓存
    </NButton>
  </header>
  <section class="panel">
    <NSkeleton v-if="loading" height="145px" />
    <p v-else-if="failure" class="admin-empty" role="alert">{{ failure }}</p>
    <p v-else-if="!items.length" class="admin-empty">暂无治理操作记录。</p>
    <div v-else class="admin-table-wrap" tabindex="0" aria-label="审计数据">
      <table class="admin-table">
        <thead><tr>
          <th scope="col">时间（北京时间）</th><th scope="col">管理员</th><th scope="col">动作</th>
          <th scope="col">目标</th><th scope="col">原因</th>
        </tr></thead>
        <tbody>
          <tr v-for="item in items" :key="item.id">
            <td class="tabular-numbers">{{ formatBusinessTime(item.createdAt) }}</td>
            <td>{{ item.adminUsername }}<small>ID {{ item.adminUserId }}</small></td>
            <td>{{ actions[item.actionType] }}</td>
            <td>{{ targets[item.targetType] ?? item.targetType }} <strong>{{ item.targetId }}</strong></td>
            <td>{{ item.reason || '—' }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <footer class="admin-pager">
      <span>共 {{ total }} 条</span>
      <NPagination v-model:page="page" :item-count="total" :page-size="size" :page-slot="5" />
    </footer>
  </section>
</template>
