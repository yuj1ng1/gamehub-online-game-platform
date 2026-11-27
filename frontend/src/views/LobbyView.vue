<script setup lang="ts">
import { ArrowRight, LockKeyhole, Plus, RefreshCw, UsersRound } from '@lucide/vue'
import { NButton, NModal, NSkeleton, useMessage } from 'naive-ui'
import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { ApiError, errorMessage } from '../api/http'
import { createRoom, enterRoom, getCurrentRoom, listGames, listRooms } from '../api/room'
import type { CurrentRoom, GameCode, GameSummary, RoomFilter, RoomRules, RoomSummary } from '../api/room'
import GameCatalogGrid from '../components/GameCatalogGrid.vue'
import RoomRulesFields from '../components/room/RoomRulesFields.vue'
import { defaultRoomRules } from '../components/room/roomRuleDefaults'
import { useRoomStore } from '../stores/room'
import { gameVisuals, roomStateLabels } from '../theme/gameVisuals'

interface Entry {
  code: string
  mode: 'join' | 'spectate'
  password?: string
}

const route = useRoute()
const router = useRouter()
const toast = useMessage()
const roomStore = useRoomStore()
const games = shallowRef<GameSummary[]>([])
const rooms = shallowRef<RoomSummary[]>([])
const current = shallowRef<CurrentRoom | null>(null)
const catalogLoading = ref(true)
const loading = ref(true)
const listError = ref('')
const catalogError = ref('')
const selected = ref<GameCode | null>(null)
const stateFilter = ref<RoomFilter | ''>('')
const roomCode = ref(typeof route.query.roomCode === 'string' ? route.query.roomCode : '')

const createOpen = ref(false)
const createCode = ref<GameCode | null>(null)
const createGame = computed(() => games.value.find((game) => game.gameCode === createCode.value))
const selectedGame = computed(() => games.value.find((game) => game.gameCode === selected.value))
const availableGames = computed(() => games.value.filter((game) => game.status === 'OPEN'))
const config = ref<RoomRules | null>(null)
const privacy = ref(false)
const createPassword = ref('')
const createError = ref('')
const creating = ref(false)

const entry = shallowRef<Entry | null>(null)
const password = ref('')
const entryError = ref('')
const spectateHint = ref('')
const prompt = ref<'password' | 'spectate' | null>(null)
const entering = ref(false)
const passwordOpen = computed(() => prompt.value === 'password')
const spectateOpen = computed(() => prompt.value === 'spectate')
let pendingList: AbortController | null = null
let refreshTimer: number | undefined
let catalogRefreshing = false

watch([selected, stateFilter], () => void refreshRooms(true), { immediate: true })
watch(createCode, () => {
  const game = createGame.value
  if (game) {
    const name = config.value?.roomName ?? ''
    config.value = { ...defaultRoomRules(game), roomName: name }
  }
})

onMounted(() => {
  void refreshCatalog()
  void getCurrentRoom().then((room) => {
    current.value = room
  }).catch(() => {
    // 列表独立加载，回到本人房间的快捷入口可在下次刷新恢复。
  })
  refreshTimer = window.setInterval(() => {
    if (!document.hidden) {
      void refreshRooms(false)
      void refreshCatalog(false)
    }
  }, 8000)
})

onUnmounted(() => {
  pendingList?.abort()
  window.clearInterval(refreshTimer)
})

async function refreshCatalog(showLoading = true) {
  if (catalogRefreshing) {
    return
  }
  catalogRefreshing = true
  if (showLoading) {
    catalogLoading.value = true
    catalogError.value = ''
  }
  try {
    games.value = await listGames()
    catalogError.value = ''
  } catch (error) {
    if (showLoading || !games.value.length) {
      catalogError.value = errorMessage(error)
    }
  } finally {
    catalogLoading.value = false
    catalogRefreshing = false
  }
}

async function refreshRooms(showLoading: boolean) {
  if (!showLoading && pendingList) {
    return
  }

  pendingList?.abort()
  const controller = new AbortController()
  pendingList = controller
  if (showLoading) {
    loading.value = true
  }
  listError.value = ''
  try {
    rooms.value = await listRooms(selected.value ?? undefined, stateFilter.value || undefined, controller.signal)
  } catch (error) {
    if (!controller.signal.aborted) {
      listError.value = errorMessage(error)
    }
  } finally {
    if (pendingList === controller) {
      loading.value = false
      pendingList = null
    }
  }
}

function updateCode(event: Event) {
  const target = event.target as HTMLInputElement
  target.value = target.value.replace(/[^0-9]/g, '').slice(0, 6)
  roomCode.value = target.value
}

function openCreate() {
  const game = selectedGame.value?.status === 'OPEN' ? selectedGame.value : availableGames.value[0]
  if (!game) {
    return
  }
  createCode.value = game.gameCode
  config.value = defaultRoomRules(game)
  privacy.value = false
  createPassword.value = ''
  createError.value = ''
  createOpen.value = true
}

async function submitCreation() {
  if (!createGame.value || !config.value || creating.value) {
    return
  }
  if (createGame.value.status === 'MAINTENANCE') {
    createError.value = createGame.value.maintenanceMsg
    return
  }
  createError.value = ''
  if (Array.from(config.value.roomName.trim()).length > 16) {
    createError.value = '房间名称须为 1~16 字'
    return
  }

  creating.value = true
  try {
    const result = await createRoom({
      ...config.value,
      gameCode: createGame.value.gameCode,
      isPrivate: privacy.value,
      roomPassword: privacy.value ? createPassword.value : undefined,
    })
    // 路由懒加载完成前预先绑定目标房间码，确保服务端 admit 下发的首批快照不被丢弃。
    roomStore.reset(result.roomCode)
    createOpen.value = false
    await router.push({ name: 'room', params: { roomCode: result.roomCode } })
  } catch (error) {
    createError.value = errorMessage(error)
  } finally {
    creating.value = false
  }
}

function startEntry(code: string, mode: Entry['mode']) {
  if (!/^[1-9][0-9]{5}$/.test(code)) {
    toast.warning('请输入六位房间码，首位须为 1–9')
    return
  }
  entry.value = { code, mode }
  password.value = ''
  prompt.value = null
  void attemptEntry()
}

function canSpectate(detail: unknown) {
  return Boolean(detail && typeof detail === 'object' && 'canSpectate' in detail && detail.canSpectate)
}

async function attemptEntry() {
  if (!entry.value || entering.value) {
    return
  }
  const attempt = entry.value
  entering.value = true
  entryError.value = ''
  try {
    const result = await enterRoom(attempt.code, attempt.mode, attempt.password)
    // 路由懒加载完成前预先绑定目标房间码，接住观战或入座瞬间下发的 ROOM_SNAPSHOT 与 GAME_SNAPSHOT。
    roomStore.reset(result.roomCode)
    prompt.value = null
    entry.value = null
    await router.push({ name: 'room', params: { roomCode: result.roomCode } })
  } catch (error) {
    if (error instanceof ApiError && error.code === 4002) {
      entryError.value = attempt.password ? error.message : ''
      prompt.value = 'password'
    } else if (
      error instanceof ApiError && attempt.mode === 'join' &&
      (error.code === 4003 || error.code === 4006 || error.code === 2005) && canSpectate(error.detail)
    ) {
      spectateHint.value = error.code === 4003 ? '席位刚刚已满，是否转为观战？' : error.message + '。是否进入观战？'
      prompt.value = 'spectate'
    } else if (prompt.value === 'password') {
      entryError.value = errorMessage(error)
    } else {
      prompt.value = null
      toast.error(errorMessage(error))
      if (error instanceof ApiError && error.code === 4005) {
        current.value = await getCurrentRoom().catch(() => null)
      }
      void refreshRooms(false)
    }
  } finally {
    entering.value = false
  }
}

function submitPassword() {
  if (entry.value) {
    entry.value = { ...entry.value, password: password.value }
    void attemptEntry()
  }
}

function acceptSpectating() {
  if (entry.value) {
    entry.value = { ...entry.value, mode: 'spectate' }
    prompt.value = null
    void attemptEntry()
  }
}

function roomAction(row: RoomSummary) {
  return row.state === 'PLAYING' || row.seatedCount >= row.maxPlayers ? 'spectate' : 'join'
}
</script>

<template>
  <main class="page lobby-page">
    <header class="lobby-heading">
      <div>
        <h1>游戏大厅</h1>
        <p>选一款游戏筛选房间，或用房间码和好友会合。</p>
      </div>
      <NButton
        v-if="current"
        strong
        secondary
        @click="router.push({ name: 'room', params: { roomCode: current.roomCode } })"
      >
        返回我的房间
      </NButton>
    </header>

    <div v-if="catalogLoading" class="catalog-loading" aria-label="正在加载游戏目录">
      <NSkeleton v-for="index in 4" :key="index" height="132px" />
    </div>
    <GameCatalogGrid
      v-else
      :games="games"
      :selected="selected"
      @select="selected = selected === $event ? null : $event"
    />
    <p v-if="catalogError" class="field-error" role="alert">
      {{ catalogError }} <NButton text @click="refreshCatalog()">重试目录</NButton>
    </p>
    <p v-if="selectedGame?.status === 'MAINTENANCE'" class="maintenance-note">
      {{ selectedGame.maintenanceMsg }}
    </p>

    <section class="room-section" aria-labelledby="room-list-heading">
      <div class="room-toolbar">
        <div class="filters">
          <NButton secondary :type="selected === null ? 'primary' : 'default'" @click="selected = null">
            全部游戏
          </NButton>
          <select v-model="stateFilter" class="form-control" aria-label="按房间状态筛选">
            <option value="">全部状态</option>
            <option value="WAITING">等待中</option>
            <option value="PLAYING">进行中可观战</option>
          </select>
        </div>
        <form class="entry-form" @submit.prevent="startEntry(roomCode, 'join')">
          <input
            :value="roomCode"
            class="form-control tabular-numbers room-code-input"
            aria-label="六位房间码"
            placeholder="六位房间码"
            autocomplete="off"
            inputmode="numeric"
            @input="updateCode"
          />
          <NButton attr-type="submit" secondary :loading="entering">
            进房
            <template #icon><ArrowRight :size="17" aria-hidden="true" /></template>
          </NButton>
          <NButton
            type="primary"
            :disabled="!availableGames.length || selectedGame?.status === 'MAINTENANCE'"
            @click="openCreate"
          >
            创建房间
            <template #icon><Plus :size="18" aria-hidden="true" /></template>
          </NButton>
        </form>
      </div>

      <div class="list-heading">
        <h2 id="room-list-heading">公开房间</h2>
        <NButton quaternary aria-label="刷新房间列表" @click="refreshRooms(true)">
          <RefreshCw :size="16" aria-hidden="true" />
        </NButton>
      </div>

      <div v-if="loading" class="room-grid" aria-label="正在加载公开房间">
        <NSkeleton v-for="index in 3" :key="index" height="142px" />
      </div>
      <div v-else-if="listError" class="panel empty-state" role="alert">
        <p>{{ listError }}</p>
        <NButton secondary @click="refreshRooms(true)">重新加载</NButton>
      </div>
      <div v-else-if="rooms.length === 0" class="panel empty-state">
        <UsersRound :size="28" aria-hidden="true" />
        <p>当前没有符合条件的公开房间。</p>
        <NButton
          v-if="availableGames.length && selectedGame?.status !== 'MAINTENANCE'"
          type="primary"
          secondary
          @click="openCreate"
        >
          创建一个房间
        </NButton>
      </div>
      <ul v-else class="room-grid">
        <li
          v-for="row in rooms"
          :key="row.roomCode"
          class="room-card"
          :style="{ '--game-accent': gameVisuals[row.gameCode].color }"
        >
          <div class="room-meta">
            <span><component :is="gameVisuals[row.gameCode].icon" :size="16" aria-hidden="true" />
              {{ gameVisuals[row.gameCode].name }}
            </span>
            <span class="state-badge" :data-state="row.state">{{ roomStateLabels[row.state] }}</span>
          </div>
          <h3 :title="row.roomName">{{ row.roomName }}</h3>
          <p class="room-detail">
            <span class="tabular-numbers">#{{ row.roomCode }}</span> · {{ row.hostNickname ?? '房主待定' }}
          </p>
          <div class="room-footer">
            <div class="occupancy">
              <progress :value="row.seatedCount" :max="row.maxPlayers" aria-label="在座人数" />
              <small class="tabular-numbers">
                {{ row.seatedCount }}/{{ row.maxPlayers }} 人 · 观战 {{ row.spectatorCount }}/6
              </small>
            </div>
            <NButton
              :type="roomAction(row) === 'join' ? 'primary' : 'default'"
              :secondary="roomAction(row) === 'spectate'"
              :disabled="entering || (roomAction(row) === 'spectate' && !row.canSpectate)"
              @click="startEntry(row.roomCode, roomAction(row))"
            >
              {{ roomAction(row) === 'join' ? '加入入座' : '进入观战' }}
            </NButton>
          </div>
        </li>
      </ul>
    </section>
  </main>

  <NModal
    v-model:show="createOpen"
    preset="card"
    title="创建房间"
    class="dialog-card"
    :mask-closable="!creating"
  >
    <form v-if="createGame && config" class="form-stack" @submit.prevent="submitCreation">
      <div class="field-block">
        <label for="create-game">游戏类型</label>
        <select id="create-game" v-model="createCode" class="form-control">
          <option
            v-for="game in games"
            :key="game.gameCode"
            :value="game.gameCode"
            :disabled="game.status !== 'OPEN'"
          >
            {{ gameVisuals[game.gameCode].name }}{{ game.status === 'MAINTENANCE' ? ' · 维护中' : '' }}
          </option>
        </select>
      </div>
      <RoomRulesFields v-model="config" :game="createGame" id-prefix="create">
        <template #privacy>
          <fieldset class="privacy">
            <legend class="field-label">房间权限</legend>
            <label><input v-model="privacy" name="privacy" type="radio" :value="false" /> 公开房</label>
            <label><input v-model="privacy" name="privacy" type="radio" :value="true" /> 私有房</label>
          </fieldset>
          <div v-if="privacy" class="field-block">
            <label for="create-password">房间密码</label>
            <input
              id="create-password"
              v-model="createPassword"
              class="form-control tabular-numbers"
              type="password"
              pattern="[0-9]{4,6}"
              inputmode="numeric"
              autocomplete="off"
              placeholder="4~6 位数字"
              required
            />
          </div>
        </template>
      </RoomRulesFields>
      <p v-if="createError" class="field-error" role="alert">{{ createError }}</p>
      <div class="dialog-actions">
        <NButton :disabled="creating" @click="createOpen = false">取消</NButton>
        <NButton type="primary" attr-type="submit" :loading="creating">创建并进房</NButton>
      </div>
    </form>
  </NModal>

  <NModal
    :show="passwordOpen"
    preset="card"
    class="dialog-card"
    title="输入私有房密码"
    @update:show="!$event && (prompt = null)"
  >
    <form class="form-stack" @submit.prevent="submitPassword">
      <div class="field-block">
        <label for="join-password"><LockKeyhole :size="15" aria-hidden="true" /> 房间 {{ entry?.code }}</label>
        <input
          id="join-password"
          v-model="password"
          class="form-control tabular-numbers"
          type="password"
          pattern="[0-9]{4,6}"
          inputmode="numeric"
          autocomplete="off"
          placeholder="4~6 位数字"
          required
        />
      </div>
      <p v-if="entryError" class="field-error" role="alert">{{ entryError }}</p>
      <div class="dialog-actions">
        <NButton @click="prompt = null">取消</NButton>
        <NButton type="primary" attr-type="submit" :loading="entering">确认进入</NButton>
      </div>
    </form>
  </NModal>

  <NModal
    :show="spectateOpen"
    preset="card"
    class="dialog-card"
    title="转为观战"
    @update:show="!$event && (prompt = null)"
  >
    <p>{{ spectateHint }}</p>
    <div class="dialog-actions">
      <NButton @click="prompt = null">取消</NButton>
      <NButton type="primary" @click="acceptSpectating">进入观战</NButton>
    </div>
  </NModal>
</template>

<style scoped>
.lobby-heading,
.room-toolbar,
.list-heading,
.room-meta,
.room-footer {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
}

.lobby-heading h1 {
  font-size: 24px;
}

.lobby-heading p,
.room-detail {
  color: var(--text-secondary);
}

.catalog-loading,
.room-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
  margin: 0;
  padding: 0;
  list-style: none;
}

.room-grid {
  grid-template-columns: minmax(0, 1fr);
}

.room-section {
  display: grid;
  gap: var(--space-3);
}

.room-toolbar {
  padding: var(--space-3);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-card);
}

.filters,
.entry-form,
.room-meta > span:first-child {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.room-toolbar select {
  width: auto;
}

.room-code-input {
  width: 118px;
  letter-spacing: .06em;
}

.room-toolbar .n-button,
.room-footer .n-button,
.list-heading .n-button {
  min-height: 44px;
}

.room-card {
  min-width: 0;
  padding: var(--space-4);
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-left: 3px solid var(--game-accent);
  border-radius: var(--radius-card);
}

.room-card h3 {
  overflow: hidden;
  margin: var(--space-2) 0 0;
  font-size: 17px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.room-detail {
  overflow: hidden;
  margin-bottom: var(--space-2);
  font-size: 12px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.room-meta svg {
  color: var(--game-accent);
}

.state-badge {
  padding: 2px 8px;
  color: #166534;
  background: var(--status-success-soft);
  border-radius: 9999px;
  font-size: 12px;
}

.state-badge[data-state='READY'] {
  color: var(--color-primary-active);
  background: var(--color-primary-soft);
}

.state-badge[data-state='PLAYING'],
.maintenance-note {
  color: #854d0e;
  background: var(--status-warning-soft);
}

.maintenance-note {
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-control);
}

.occupancy {
  display: grid;
  flex: 1;
  min-width: 100px;
  gap: 4px;
  color: var(--text-secondary);
}

.occupancy progress {
  width: 100%;
  height: 6px;
  accent-color: var(--color-primary);
}

.empty-state {
  display: grid;
  justify-items: center;
  gap: var(--space-2);
  padding-block: 32px;
  color: var(--text-secondary);
  text-align: center;
}

.privacy {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-4);
  margin: 0;
  padding: 0;
  border: 0;
}

.privacy label {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  gap: var(--space-1);
}

.privacy input {
  accent-color: var(--color-primary);
}

@media (min-width: 768px) {
  .catalog-loading {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }

  .room-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (min-width: 1080px) {
  .room-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 480px) {
  .entry-form {
    width: 100%;
  }

  .room-code-input {
    width: 0;
    min-width: 100px;
    flex: 1;
  }
}
</style>
