<script setup lang="ts">
import { Medal } from '@lucide/vue'
import { NButton, NSkeleton } from 'naive-ui'
import { computed, ref, shallowRef, watch } from 'vue'

import { errorMessage } from '../api/http'
import { getLeaderboard } from '../api/stats'
import type { BoardType, Leaderboard } from '../api/stats'
import PlayerAvatar from '../components/identity/PlayerAvatar.vue'
import PageTabs from '../components/PageTabs.vue'
import { useAuthStore } from '../stores/auth'
import { formatRaceTime } from '../theme/resultLabels'

const boards = [
  { id: 'GOMOKU', name: '五子棋风云榜', threshold: '有效对局 ≥ 10 场，按胜率与胜场排序', metric: '胜率' },
  { id: 'DRAW_GUESS', name: '你画我猜积分榜', threshold: '累计积分 > 0，按总分与有效对局数排序', metric: '累计积分' },
  { id: 'UNDERCOVER', name: '谁是卧底推理榜', threshold: '获胜 ≥ 3 场，按胜场与胜率排序', metric: '胜场' },
  { id: 'MINESWEEPER_BEGINNER', name: '扫雷初级竞速榜', threshold: '完成初级对局，按最快核算时间与达成时刻排序', metric: '最佳用时' },
  { id: 'MINESWEEPER_INTERMEDIATE', name: '扫雷中级竞速榜', threshold: '完成中级对局，按最快核算时间与达成时刻排序', metric: '最佳用时' },
] as const

const auth = useAuthStore()
const selected = ref<string | undefined>('GOMOKU')
const selectedBoard = computed(() => boards.find((board) => board.id === selected.value) ?? boards[0])
const result = shallowRef<Leaderboard | null>(null)
const loading = ref(true)
const failure = ref('')
const revision = ref(0)

watch([selectedBoard, revision], async ([board], _, cleanup) => {
  const controller = new AbortController()
  cleanup(() => controller.abort())
  loading.value = true
  result.value = null
  failure.value = ''
  try {
    const loaded = await getLeaderboard(board.id, controller.signal)
    if (!controller.signal.aborted) {
      result.value = loaded
    }
  } catch (error) {
    if (!controller.signal.aborted) {
      failure.value = errorMessage(error)
    }
  } finally {
    if (!controller.signal.aborted) {
      loading.value = false
    }
  }
}, { immediate: true })

function formatMetric(value: number | null | undefined, board: BoardType) {
  if (value == null) {
    return '—'
  }
  switch (board) {
    case 'GOMOKU':
      return value.toFixed(1) + '%'
    case 'DRAW_GUESS':
      return value.toLocaleString('zh-CN') + ' 分'
    case 'UNDERCOVER':
      return value + ' 场'
    default:
      return formatRaceTime(value)
  }
}

const unranked = computed(() => {
  const remaining = result.value?.remaining ?? 0
  switch (selectedBoard.value.id) {
    case 'GOMOKU':
      return `还差 ${remaining} 场有效五子棋对局`
    case 'UNDERCOVER':
      return `还差 ${remaining} 场卧底胜局`
    case 'DRAW_GUESS':
      return `还差 ${remaining} 分`
    case 'MINESWEEPER_BEGINNER':
      return '完成 1 场初级竞速即可入榜'
    case 'MINESWEEPER_INTERMEDIATE':
      return '完成 1 场中级竞速即可入榜'
  }
})
</script>

<template>
  <main class="page board-page">
    <h1>排行榜</h1>
    <p v-if="auth.role !== 'USER'" class="role-note">普通注册用户可参与排名。</p>
    <section class="panel" aria-label="游戏排行榜">
      <PageTabs id="leaderboards" v-model="selected" label="选择排行榜" :tabs="boards">
        <template #default="{ tabId }">
          <template v-if="tabId === selected">
            <p class="threshold">{{ selectedBoard.threshold }}</p>
            <NSkeleton v-if="loading" height="160px" />
            <div v-else-if="failure" role="alert" class="board-empty">
              <p>{{ failure }}</p>
              <NButton secondary @click="revision += 1">重新加载</NButton>
            </div>
            <p v-else-if="!result?.entries.length" class="board-empty">暂时没有玩家达到入榜门槛。</p>
            <table v-else class="board-table">
              <thead>
                <tr>
                  <th scope="col">排名</th>
                  <th scope="col">玩家</th>
                  <th scope="col">有效场次</th>
                  <th scope="col">{{ selectedBoard.metric }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="entry in result.entries" :key="entry.userId">
                  <td class="rank tabular-numbers">
                    <Medal v-if="entry.rank <= 3" :size="17" :data-rank="entry.rank" aria-hidden="true" />
                    <span>{{ entry.rank }}</span>
                  </td>
                  <td>
                    <div class="leader">
                      <PlayerAvatar :code="entry.avatarCode" :size="32" />
                      <strong>{{ entry.nickname }}</strong>
                    </div>
                  </td>
                  <td class="tabular-numbers counter">{{ entry.validMatches }}</td>
                  <td class="tabular-numbers metric">{{ formatMetric(entry.metric, selectedBoard.id) }}</td>
                </tr>
              </tbody>
            </table>
          </template>
        </template>
      </PageTabs>
    </section>

    <aside v-if="auth.role === 'USER' && result" class="personal-rank" aria-label="本人排名">
      <PlayerAvatar :code="auth.session?.avatarCode ?? 'avatar_01'" :size="34" />
      <div class="rank-identity">
        <strong>{{ auth.session?.nickname }}</strong>
        <small>{{ result.myRank == null ? unranked : selectedBoard.name }}</small>
      </div>
      <strong v-if="result.myRank != null" class="tabular-numbers">
        第 {{ result.myRank }} 名 · {{ formatMetric(result.myMetric, selectedBoard.id) }}
      </strong>
      <strong v-else>暂未入榜</strong>
    </aside>
  </main>
</template>

<style scoped>
.board-page { padding-bottom: 107px; }

.role-note,
.board-empty {
  color: var(--text-secondary);
}

.threshold {
  margin: 0 0 var(--space-3);
  padding: 9px 12px;
  background: var(--color-primary-soft);
  color: var(--color-primary-active);
  border-radius: var(--radius-control);
}

.board-empty {
  padding: 22px 0;
  text-align: center;
}

.board-table {
  width: 100%;
  border-collapse: collapse;
}

.board-table :is(th, td) {
  padding: 9px 6px;
  border-bottom: 1px solid var(--border-subtle);
  text-align: left;
}

.board-table th {
  color: var(--text-secondary);
  font-size: 12px;
  white-space: nowrap;
}

.board-table :is(th, td):last-child { text-align: right; }

.leader,
.personal-rank {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.leader strong { overflow-wrap: anywhere; }
.rank { width: 60px; }
.rank svg { margin-right: 3px; vertical-align: middle; }
.rank svg[data-rank='1'] { color: #a16207; }
.rank svg[data-rank='2'] { color: #475569; }
.rank svg[data-rank='3'] { color: #9a3412; }
.counter { color: var(--text-secondary); }
.metric { color: var(--color-primary-active); font-weight: 700; white-space: nowrap; }

.personal-rank {
  position: fixed;
  z-index: 7;
  right: 12px;
  bottom: calc(12px + env(safe-area-inset-bottom));
  left: 12px;
  width: min(calc(100% - 24px), calc(var(--page-width) - 48px));
  margin-inline: auto;
  padding: 10px 14px;
  color: var(--color-primary-active);
  background: var(--color-primary-soft);
  border: 1px solid #bfdbfe;
  border-radius: var(--radius-panel);
  box-shadow: 0 6px 20px #1e3a5f14;
}

.rank-identity {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}

.rank-identity small { display: block; }
</style>
