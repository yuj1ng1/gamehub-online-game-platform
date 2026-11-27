<script setup lang="ts">
import { ImageDown, KeyRound, UserRound } from '@lucide/vue'
import { NButton, NModal, NSkeleton, useMessage } from 'naive-ui'
import { computed, onBeforeUnmount, onMounted, reactive, ref, shallowRef, watch } from 'vue'

import { changePassword, getProfile, updateProfile } from '../api/auth'
import type { Profile } from '../api/auth'
import { errorMessage } from '../api/http'
import { getStats } from '../api/stats'
import type { PersonalStats, RecentMatch } from '../api/stats'
import AvatarPicker from '../components/identity/AvatarPicker.vue'
import PlayerAvatar from '../components/identity/PlayerAvatar.vue'
import SharePosterPreviewModal from '../components/share-card/SharePosterPreviewModal.vue'
import type { SharePoster } from '../composables/useShareCardPoster'
import { useAuthStore } from '../stores/auth'
import { gameVisuals } from '../theme/gameVisuals'
import { formatBusinessTime, formatRaceTime, outcomeLabels } from '../theme/resultLabels'

const auth = useAuthStore()
const toast = useMessage()
const isPlayer = computed(() => auth.role === 'USER')
const profile = shallowRef<Profile | null>(null)
const stats = shallowRef<PersonalStats | null>(null)
const poster = shallowRef<SharePoster | null>(null)
const form = reactive({ nickname: '', avatarCode: 'avatar_01' })
const passwords = reactive({ old: '', next: '', confirm: '' })
const profileLoading = ref(true)
const statsLoading = ref(true)
const saving = ref(false)
const changing = ref(false)
const avatarOpen = ref(false)
const passwordOpen = ref(false)
const profileError = ref('')
const statsError = ref('')
const passwordError = ref('')
let statsRequest: AbortController | null = null
const muted = computed(() => {
  const until = profile.value?.muteUntil
  return until && new Date(until + '+08:00').getTime() > Date.now()
    ? formatBusinessTime(until)
    : null
})

onMounted(() => {
  void loadProfile()
  if (isPlayer.value) {
    void loadStats()
  }
})

watch(
  () => isPlayer.value ? auth.token : null,
  (token) => {
    // 会话切换时同步取消旧请求，避免请求带上新身份的凭证。
    statsRequest?.abort()
    stats.value = null
    poster.value = null
    if (token) {
      void loadStats()
    }
  },
  { flush: 'sync' },
)

onBeforeUnmount(() => {
  statsRequest?.abort()
})

watch(passwordOpen, (open) => {
  if (!open) {
    Object.assign(passwords, { old: '', next: '', confirm: '' })
    passwordError.value = ''
  }
})

async function loadProfile() {
  profileLoading.value = true
  profileError.value = ''
  try {
    profile.value = await getProfile()
    form.nickname = profile.value.nickname
    form.avatarCode = profile.value.avatarCode
    auth.applyProfile(profile.value)
  } catch (error) {
    profileError.value = errorMessage(error)
  } finally {
    profileLoading.value = false
  }
}

async function loadStats() {
  if (!isPlayer.value) {
    return
  }

  statsRequest?.abort()
  const request = new AbortController()
  statsRequest = request
  statsLoading.value = true
  statsError.value = ''
  try {
    const result = await getStats(request.signal)
    if (!request.signal.aborted) {
      stats.value = result
    }
  } catch (error) {
    if (!request.signal.aborted) {
      statsError.value = errorMessage(error)
    }
  } finally {
    if (statsRequest === request) {
      statsRequest = null
      statsLoading.value = false
    }
  }
}

async function save() {
  saving.value = true
  try {
    profile.value = await updateProfile({ ...form })
    form.nickname = profile.value.nickname
    auth.applyProfile(profile.value)
    avatarOpen.value = false
    toast.success('资料已更新')
  } catch (error) {
    toast.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function updatePassword() {
  passwordError.value = ''
  if (passwords.next !== passwords.confirm) {
    passwordError.value = '两次输入的新密码不一致'
    return
  }

  changing.value = true
  try {
    await changePassword(passwords.old, passwords.next)
    passwordOpen.value = false
    toast.success('密码已更新')
  } catch (error) {
    passwordError.value = errorMessage(error)
  } finally {
    changing.value = false
  }
}

function careerPoster() {
  if (stats.value && profile.value) {
    poster.value = {
      type: 'career',
      nickname: profile.value.nickname,
      avatarCode: profile.value.avatarCode,
      cards: stats.value.cards,
    }
  }
}

function matchPoster(match: RecentMatch) {
  if (profile.value) {
    poster.value = {
      type: 'match',
      nickname: profile.value.nickname,
      avatarCode: profile.value.avatarCode,
      gameCode: match.gameCode,
      roomCode: match.roomCode,
      matchNo: match.matchNo,
      outcome: match.myOutcome,
      score: match.myScoreValue,
      durationMs: match.myDurationScoreMs,
      actualMs: match.myActualFinishMs,
      mineHits: match.myMineHits,
      players: match.participants.map((player) => ({
        nickname: player.displayNickname,
        guest: player.actorType === 'GUEST',
        rankNo: player.rankNo,
        outcome: player.outcome,
      })),
    }
  }
}

function matchMetric(match: RecentMatch) {
  if (match.gameCode === 'MINESWEEPER') {
    return match.myDurationScoreMs == null ? '未完赛' : formatRaceTime(match.myDurationScoreMs)
  }
  if (match.gameCode === 'DRAW_GUESS') {
    return `${match.myScoreValue} 分`
  }
  return `第 ${match.myRank} 名`
}
</script>

<template>
  <main class="page profile-page">
    <h1>个人中心</h1>
    <NSkeleton v-if="profileLoading" height="170px" />
    <section v-else-if="profileError" class="panel" role="alert">
      <p>{{ profileError }}</p>
      <NButton secondary @click="loadProfile">重新加载</NButton>
    </section>
    <section v-else-if="profile" class="panel profile-panel">
      <div class="profile-heading">
        <PlayerAvatar :code="form.avatarCode" :size="60" />
        <div>
          <h2>{{ profile.nickname }}</h2>
          <p>{{ profile.username }} · ID {{ profile.userId }}</p>
          <p v-if="muted" class="mute-state">{{ muted === '永久' ? '永久禁言' : `禁言至 ${muted}` }}</p>
          <p v-else class="normal-state">账号正常</p>
        </div>
        <NButton secondary @click="passwordOpen = true">
          <template #icon><KeyRound :size="16" aria-hidden="true" /></template>
          修改密码
        </NButton>
      </div>
      <form class="profile-edit" @submit.prevent="save">
        <div class="field-block">
          <label for="profile-nickname">昵称</label>
          <input id="profile-nickname" v-model="form.nickname" class="form-control" maxlength="24" required />
        </div>
        <NButton secondary :aria-expanded="avatarOpen" @click="avatarOpen = !avatarOpen">
          <template #icon><UserRound :size="16" aria-hidden="true" /></template>
          {{ avatarOpen ? '收起头像' : '更换头像' }}
        </NButton>
        <NButton type="primary" attr-type="submit" :loading="saving">保存资料</NButton>
        <AvatarPicker v-if="avatarOpen" v-model="form.avatarCode" class="avatar-edit" />
      </form>
    </section>

    <section v-if="isPlayer" aria-labelledby="career-heading">
      <div class="section-heading">
        <h2 id="career-heading">生涯统计</h2>
        <NButton v-if="stats && profile" secondary type="primary" @click="careerPoster">
          <template #icon><ImageDown :size="16" aria-hidden="true" /></template>
          生成生涯海报
        </NButton>
      </div>
      <NSkeleton v-if="statsLoading" height="155px" />
      <div v-else-if="statsError" class="panel" role="alert">
        <p>{{ statsError }}</p>
        <NButton secondary @click="loadStats">重新加载战绩</NButton>
      </div>
      <div v-else-if="stats" class="career-grid">
        <article
          v-for="card in stats.cards"
          :key="card.gameCode"
          class="panel career-card"
          :style="{ '--stat-color': gameVisuals[card.gameCode].color }"
        >
          <h3>
            <component :is="gameVisuals[card.gameCode].icon" :size="17" aria-hidden="true" />
            {{ gameVisuals[card.gameCode].name }}
          </h3>
          <strong class="stat-value tabular-numbers">{{ card.winRate.toFixed(1) }}%</strong>
          <small>胜率 · {{ card.validMatches }} 场有效对局</small>
          <p v-if="card.gameCode === 'DRAW_GUESS'">累计 <strong>{{ card.totalScore }} 分</strong></p>
          <p v-if="card.gameCode === 'MINESWEEPER'" class="tabular-numbers">
            初级 {{ formatRaceTime(card.bestBeginnerMs) }}<br />
            中级 {{ formatRaceTime(card.bestIntermediateMs) }}
          </p>
        </article>
      </div>
    </section>

    <section v-if="isPlayer && stats" class="panel history" aria-labelledby="history-heading">
      <div class="section-heading">
        <h2 id="history-heading">最近 50 场对局</h2>
        <NButton quaternary size="small" :loading="statsLoading" @click="loadStats">刷新</NButton>
      </div>
      <p v-if="!stats.recentMatches.length" class="history-empty">完成有效对局后，战绩将显示在这里。</p>
      <table v-else class="history-table">
        <thead>
          <tr>
            <th scope="col">时间（北京时间）</th>
            <th scope="col">游戏与房间</th>
            <th scope="col">成绩</th>
            <th scope="col">同场玩家</th>
            <th scope="col">分享</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="match in stats.recentMatches" :key="match.matchNo">
            <td class="match-date tabular-numbers"><time :datetime="match.endTime + '+08:00'">
              {{ formatBusinessTime(match.endTime) }}
            </time></td>
            <td class="match-game">
              <strong>{{ match.gameName }}</strong>
              <small class="tabular-numbers">#{{ match.roomCode }}</small>
            </td>
            <td class="match-result tabular-numbers">
              <strong :class="{ won: match.myOutcome === 'WIN' }">{{ outcomeLabels[match.myOutcome] }}</strong>
              <small>{{ matchMetric(match) }}</small>
            </td>
            <td class="match-players">
              <span v-for="(player, index) in match.participants" :key="index" class="player-chip">
                {{ player.displayNickname }}<small v-if="player.actorType === 'GUEST'"> · 游客</small>
              </span>
            </td>
            <td class="match-share">
              <NButton v-if="profile" secondary size="small" @click="matchPoster(match)">
                <template #icon><ImageDown :size="15" aria-hidden="true" /></template>
                战报海报
              </NButton>
            </td>
          </tr>
        </tbody>
      </table>
    </section>
  </main>

  <NModal v-model:show="passwordOpen" preset="card" class="dialog-card" title="修改密码">
    <form class="form-stack" @submit.prevent="updatePassword">
      <div class="field-block">
        <label for="old-password">原密码</label>
        <input
          id="old-password"
          v-model="passwords.old"
          type="password"
          class="form-control"
          autocomplete="current-password"
          required
        />
      </div>
      <div class="field-block">
        <label for="new-password">新密码</label>
        <input
          id="new-password"
          v-model="passwords.next"
          type="password"
          class="form-control"
          autocomplete="new-password"
          minlength="6"
          maxlength="20"
          required
        />
      </div>
      <div class="field-block">
        <label for="confirm-password">确认新密码</label>
        <input
          id="confirm-password"
          v-model="passwords.confirm"
          type="password"
          class="form-control"
          autocomplete="new-password"
          required
        />
      </div>
      <p v-if="passwordError" class="field-error" role="alert">{{ passwordError }}</p>
      <div class="dialog-actions">
        <NButton @click="passwordOpen = false">取消</NButton>
        <NButton type="primary" attr-type="submit" :loading="changing">更新密码</NButton>
      </div>
    </form>
  </NModal>
  <SharePosterPreviewModal v-if="isPlayer && poster" v-model="poster" />
</template>

<style scoped>
.profile-page {
  display: grid;
  gap: var(--space-4);
}

.profile-heading,
.section-heading,
.profile-edit {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.section-heading {
  justify-content: space-between;
  margin-bottom: var(--space-3);
}

.profile-heading h2,
.section-heading h2,
.career-card h3 {
  margin: 0;
}

.profile-heading p,
.career-card p {
  margin: 2px 0 0;
  color: var(--text-secondary);
}

.profile-heading .n-button {
  margin-left: auto;
}

.profile-heading .mute-state { color: #a16207; }
.profile-heading .normal-state { color: #166534; }

.profile-edit {
  flex-wrap: wrap;
  align-items: end;
  margin-top: var(--space-4);
}

.profile-edit .field-block {
  flex: 1 1 220px;
  max-width: 420px;
}

.avatar-edit {
  flex-basis: 100%;
}

.career-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}

.career-card {
  border-top: 3px solid var(--stat-color);
}

.career-card h3 {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 15px;
}

.career-card h3 svg {
  flex: none;
  color: var(--stat-color);
}

.career-card small,
.history-empty,
.history-table small {
  color: var(--text-secondary);
}

.stat-value {
  display: block;
  margin-top: 5px;
  font-size: clamp(23px, 4vw, 32px);
}

.history-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.history-table :is(th, td) {
  padding: 10px 7px;
  border-top: 1px solid var(--border-subtle);
  text-align: left;
  vertical-align: middle;
}

.history-table small {
  display: block;
}

.history-table th,
.match-date,
.match-game,
.match-result,
.match-share {
  white-space: nowrap;
}

.player-chip {
  display: inline-flex;
  align-items: center;
  margin: 2px 5px 2px 0;
  padding: 2px 7px;
  background: var(--bg-muted);
  border-radius: 999px;
  overflow-wrap: anywhere;
}

.player-chip small { display: inline; }
.won { color: #166534; }

@media (min-width: 768px) {
  .career-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    gap: var(--space-3);
  }
}

@media (max-width: 767.98px) {
  .history-table,
  .history-table tbody {
    display: block;
  }

  .history-table thead { display: none; }

  .history-table tr {
    display: grid;
    grid-template-columns: 1fr auto;
    gap: 4px 8px;
    padding: 10px 0;
    border-top: 1px solid var(--border-subtle);
  }

  .history-table td {
    padding: 0;
    border: 0;
  }

  .match-date {
    grid-column: 1 / -1;
    color: var(--text-secondary);
  }

  .match-players { min-width: 0; }
  .match-result, .match-share { justify-self: end; }
}
</style>
