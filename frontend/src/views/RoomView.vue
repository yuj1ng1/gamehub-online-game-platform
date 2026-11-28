<script setup lang="ts">
import {
  ArrowLeft,
  ArrowRight,
  Check,
  CircleUserRound,
  Copy,
  Crown,
  Eye,
  Gamepad2,
  LoaderCircle,
  LogOut,
  Play,
  Plus,
  RotateCcw,
  SlidersHorizontal,
  Wifi,
  WifiOff,
} from '@lucide/vue'
import { NButton, NModal, NSkeleton, useMessage } from 'naive-ui'
import { computed, onUnmounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { ApiError, errorMessage } from '../api/http'
import { enterRoom, getCurrentRoom, listGames } from '../api/room'
import type { GameSummary, RoomRules } from '../api/room'
import PlayerAvatar from '../components/identity/PlayerAvatar.vue'
import MobileBottomDrawer from '../components/layout/MobileBottomDrawer.vue'
import ResponsiveRoomLayout from '../components/layout/ResponsiveRoomLayout.vue'
import ChatPanel from '../components/room/ChatPanel.vue'
import MatchSettlementModal from '../components/room/MatchSettlementModal.vue'
import RoomRulesFields from '../components/room/RoomRulesFields.vue'
import SeatList from '../components/room/SeatList.vue'
import FriendMenuButton from '../components/social/FriendMenuButton.vue'
import { useBreakpoint } from '../composables/useBreakpoint'
import { useSeatGraceCountdown } from '../composables/useSeatGraceCountdown'
import { useServerCountdown } from '../composables/useServerCountdown'
import DrawGuessStage from '../games/draw-guess/DrawGuessStage.vue'
import GomokuBoardCanvas from '../games/gomoku/GomokuBoardCanvas.vue'
import GomokuControls from '../games/gomoku/GomokuControls.vue'
import MinesweeperGrid from '../games/minesweeper/MinesweeperGrid.vue'
import UndercoverStage from '../games/undercover/UndercoverStage.vue'
import { phaseSeconds } from '../games/undercover/undercoverLabels'
import { useAuthStore } from '../stores/auth'
import { useRoomStore } from '../stores/room'
import { useSocialStore } from '../stores/social'
import { useWsStore } from '../stores/ws'
import { gameVisuals, roomStateLabels } from '../theme/gameVisuals'
import type { DrawPhase, GameCommand, Point } from '../ws/gameProtocol'
import type { WsInputs } from '../ws/protocol'

const DRAW_PHASE_LIMIT_SECONDS: Partial<Record<DrawPhase, number>> = {
  PICKING_WORD: 10,
  DRAWING: 60,
  SUB_SETTLING: 5,
  WAITING_FOR_PLAYERS: 45,
}

const route = useRoute()
const router = useRouter()
const toast = useMessage()
const auth = useAuthStore()
const room = useRoomStore()
const social = useSocialStore()
const ws = useWsStore()
const mobile = useBreakpoint()
const code = computed(() => String(route.params.roomCode ?? ''))
const snapshot = computed(() => room.snapshot)
const graceSeconds = useSeatGraceCountdown(
  () => snapshot.value?.seats,
  () => room.graceLimitSeconds,
)
const gameSnapshot = computed(() => room.gameSnapshot)
const gomoku = computed(() => gameSnapshot.value?.gameCode === 'GOMOKU' ? gameSnapshot.value : null)
const drawGuess = computed(() => gameSnapshot.value?.gameCode === 'DRAW_GUESS' ? gameSnapshot.value : null)
const undercover = computed(() => gameSnapshot.value?.gameCode === 'UNDERCOVER' ? gameSnapshot.value : null)
const minesweeper = computed(() => gameSnapshot.value?.gameCode === 'MINESWEEPER' ? gameSnapshot.value : null)
const game = computed(() => snapshot.value ? gameVisuals[snapshot.value.gameCode] : null)
const actorId = computed(() => auth.session?.actorId ?? '')
const mySeat = computed(() => snapshot.value?.seats.find((seat) => seat.actorId === actorId.value))
const isHost = computed(() => Boolean(snapshot.value && snapshot.value.hostActorId === actorId.value))
const isWaitingRoom = computed(() => snapshot.value?.state === 'WAITING' || snapshot.value?.state === 'READY')
const waitingSeats = computed(() => {
  const current = snapshot.value
  if (!current) {
    return []
  }
  return Array.from(
    { length: current.maxPlayers },
    (_, index) => current.seats.find((seat) => seat.seatNo === index),
  )
})
const canInvite = computed(() => auth.role === 'USER' && !!mySeat.value
  && (snapshot.value?.state === 'WAITING' || snapshot.value?.state === 'READY'))
const canJoinSeat = computed(() => Boolean(
  snapshot.value
  && !mySeat.value
  && isWaitingRoom.value
  && snapshot.value.seats.length < snapshot.value.maxPlayers,
))
const canOfferSpectate = computed(() => Boolean(
  snapshot.value
  && mySeat.value
  && snapshot.value.state !== 'PLAYING'
  && snapshot.value.allowSpectate
  && snapshot.value.spectators.length < 6,
))
const phaseDeadline = computed(() => gomoku.value?.turnDeadlineTs
  ?? drawGuess.value?.deadlineTs
  ?? undercover.value?.stage.deadlineTs
  ?? minesweeper.value?.deadlineTs
  ?? snapshot.value?.phaseDeadlineTs)
const { serverNow, remainingMs } = useServerCountdown(phaseDeadline)
const countdown = computed(() => {
  const seconds = Math.ceil(remainingMs.value / 1000)
  const gomokuState = gomoku.value
  if (gomokuState?.turnDeadlineTs != null) {
    return Math.min(seconds, gomokuState.stepLimitSec)
  }

  const drawState = drawGuess.value
  if (drawState?.deadlineTs != null) {
    return Math.min(seconds, DRAW_PHASE_LIMIT_SECONDS[drawState.phase] ?? seconds)
  }

  if (undercover.value?.stage.deadlineTs != null) {
    return Math.min(seconds, phaseSeconds[undercover.value.stage.phase])
  }
  if (minesweeper.value?.deadlineTs != null) {
    const timeLimit = minesweeper.value.difficulty === 'BEGINNER' ? 180 : 360
    return Math.min(seconds, minesweeper.value.sprint ? 60 : timeLimit)
  }
  return seconds
})

const loadError = ref('')
const editOpen = ref(false)
const editingGame = shallowRef<GameSummary | null>(null)
const editConfig = ref<RoomRules | null>(null)
const leaveOpen = ref(false)
const settlementOpen = ref(false)
const switchingRole = ref(false)
const pending = ref<string | null>(null)
let pendingTimeout: number | undefined
let syncRetryTimer: number | undefined
let syncRequest: string | null = null
let syncVersion = 0
let settlementTimer: number | undefined
let protectionMessage: ReturnType<typeof toast.info> | undefined

const interacting = computed(() => Boolean(snapshot.value && auth.token && ws.status === 'ONLINE' && !room.syncing))
const disabled = computed(() => !interacting.value || pending.value !== null || switchingRole.value)
const leaveDisabled = computed(() => ws.status !== 'ONLINE' || pending.value !== null || switchingRole.value)
const reconnecting = computed(() => ws.status === 'RECONNECTING')
const canPlay = computed(() => !disabled.value && snapshot.value?.state === 'PLAYING'
  && !!mySeat.value && !mySeat.value.eliminated)
const canPlace = computed(() => {
  const state = gomoku.value
  if (!state || !canPlay.value || !state.currentTurnColor || remainingMs.value <= 0) {
    return false
  }
  return actorId.value === (state.currentTurnColor === 'BLACK' ? state.blackActorId : state.whiteActorId)
})
const chatLabel = computed(() => {
  if (room.chatChannel === 'SPECTATOR') {
    return '打开旁观聊天'
  }
  return drawGuess.value?.phase === 'DRAWING' ? '打开猜词与聊天' : '打开公屏聊天'
})
const showMask = computed(() => {
  if (!reconnecting.value || ws.interruptedAt === null) {
    return false
  }
  return serverNow.value - ws.clockOffsetMs - ws.interruptedAt >= 5000
})
const closedMessage = computed(() => {
  if (room.exit?.reason === 'IDLE_TIMEOUT') {
    return '房间闲置 15 分钟，已自动关闭。'
  }
  if (room.exit?.reason === 'EMPTY_SEATS') {
    return '房间没有在座玩家，已自动关闭。'
  }
  return room.exit?.reason ?? '房间已关闭。'
})

watch(mobile, (small) => room.showChat(!small), { immediate: true })
watch([code, () => ws.status], ([roomCode, status]) => {
  if (room.roomCode !== roomCode) {
    room.reset(roomCode)
    loadError.value = ''
  }
  if (status === 'ONLINE') {
    void synchronize()
  } else {
    syncVersion += 1
    syncRequest = null
    window.clearTimeout(syncRetryTimer)
    room.syncing = true
    clearPending()
  }
}, { immediate: true })

watch(() => room.exit, (exit) => {
  if (exit && !exit.closed && auth.token) {
    void router.replace({ name: 'lobby' })
  }
})

watch(() => room.settlement?.matchNo, (matchNo) => {
  window.clearTimeout(settlementTimer)
  if (!matchNo) {
    settlementOpen.value = false
  } else if (room.settlement?.winningLine.length) {
    // 获胜连线每 400ms 呼吸一次，展示四个周期后再自动打开结算面板。
    settlementTimer = window.setTimeout(() => {
      settlementOpen.value = true
    }, 1600)
  } else {
    settlementOpen.value = true
  }
})

const unsubscribe = ws.subscribe((frame) => {
  if (frame.type === 'GAME_EVENT' && frame.roomCode === code.value
      && frame.data.eventType === 'MINESWEEPER_CELLS_CHANGED') {
    if (frame.data.protectionTriggered) {
      protectionMessage = toast.info('触发首击保护，已自动插旗免罚')
    } else if (frame.data.progress.mineHits > 0 && protectionMessage) {
      protectionMessage.destroy()
      protectionMessage = undefined
    }
  }
  if (frame.reqId && frame.reqId === syncRequest) {
    syncRequest = null
    if (frame.type === 'ERROR_ACK') {
      if (frame.code === 4001) {
        void returnToLobby(true)
      } else {
        loadError.value = frame.msg
      }
    }
  }
  if (!pending.value || frame.reqId !== pending.value) {
    return
  }

  clearPending()
  if (frame.type === 'ERROR_ACK') {
    toast.warning(frame.msg)
  } else if (frame.type === 'ROOM_UPDATED') {
    editOpen.value = false
  }
})

onUnmounted(() => {
  unsubscribe()
  protectionMessage?.destroy()
  syncVersion += 1
  clearPending()
  window.clearTimeout(syncRetryTimer)
  window.clearTimeout(settlementTimer)
  room.showChat(false)
  room.reset()
})

async function synchronize() {
  if (!auth.token || room.exit) {
    return
  }
  const version = ++syncVersion
  const expected = code.value
  window.clearTimeout(syncRetryTimer)
  loadError.value = ''
  try {
    const current = await getCurrentRoom()
    if (version !== syncVersion || !auth.token || room.exit) {
      return
    }

    if (current?.roomCode !== expected) {
      toast.info('当前会话未加入该房间')
      await returnToLobby(true)
      return
    }
    syncRequest = ws.send('ROOM_SYNC', { roomCode: expected })
    // 若极端网络下对局快照未能及时送达，自动补发一次 ROOM_SYNC 自愈。
    syncRetryTimer = window.setTimeout(() => {
      if (version === syncVersion && room.syncing && ws.status === 'ONLINE' && !room.exit) {
        syncRequest = ws.send('ROOM_SYNC', { roomCode: expected })
      }
    }, 2500)
  } catch (error) {
    if (version === syncVersion && auth.token && !(error instanceof ApiError && error.code === 2001)) {
      loadError.value = errorMessage(error)
    }
  }
}

function clearPending() {
  pending.value = null
  window.clearTimeout(pendingTimeout)
}

function sendAction<K extends keyof WsInputs>(type: K, data: WsInputs[K]) {
  if (disabled.value) {
    return null
  }

  pending.value = ws.send(type, data)
  if (pending.value) {
    pendingTimeout = window.setTimeout(() => {
      clearPending()
      if (auth.token) {
        toast.warning('等待房间确认超时')
        void synchronize()
      }
    }, 6000)
  }
  return pending.value
}

function sendGameCommand(command: GameCommand) {
  const state = gameSnapshot.value
  if (!state || !canPlay.value) {
    return null
  }
  const payload: GameCommand = { ...command, matchNo: state.matchNo }
  if (state.gameCode === 'DRAW_GUESS') {
    payload.roundNo = state.roundNo
    payload.subRoundNo = state.subRoundNo
  } else if (state.gameCode === 'UNDERCOVER') {
    payload.phaseEpoch = state.stage.phaseEpoch
  }

  // 连续笔迹由画板跟踪每一批回执，普通操作仍复用房间的单请求防重。
  return command.cmd === 'DRAW_STROKE_APPEND'
    ? ws.send('GAME_CMD', payload)
    : sendAction('GAME_CMD', payload)
}

function place([x, y]: Point) {
  sendGameCommand({ cmd: 'PLACE_STONE', x, y })
}

async function openRules() {
  const current = snapshot.value
  if (!current || disabled.value) {
    return
  }
  try {
    const listing = await listGames()
    if (!snapshot.value || snapshot.value.roomInstanceId !== current.roomInstanceId || !interacting.value) {
      return
    }

    editingGame.value = listing.find((entry) => entry.gameCode === current.gameCode) ?? null
    if (!editingGame.value) {
      toast.warning('未找到当前游戏目录')
      return
    }

    editConfig.value = {
      roomName: current.roomName,
      allowSpectate: current.allowSpectate,
      maxPlayers: current.maxPlayers,
      ruleConfig: { ...current.ruleConfig },
    }
    editOpen.value = true
  } catch (error) {
    toast.error(errorMessage(error))
  }
}

function saveRules() {
  if (editConfig.value) {
    sendAction('ROOM_UPDATE_RULES', editConfig.value)
  }
}

async function switchRole(mode: 'join' | 'spectate') {
  if (disabled.value) {
    return
  }
  switchingRole.value = true
  try {
    await enterRoom(code.value, mode)
  } catch (error) {
    toast.warning(errorMessage(error))
  } finally {
    switchingRole.value = false
  }
}

async function copyRoomCode() {
  try {
    if (navigator.clipboard) {
      await navigator.clipboard.writeText(code.value)
    } else {
      const field = document.createElement('textarea')
      field.value = code.value
      field.style.position = 'fixed'
      field.style.opacity = '0'
      document.body.append(field)
      field.select()
      const copied = document.execCommand('copy')
      field.remove()
      if (!copied) {
        throw new Error('复制失败')
      }
    }
    toast.success('房间码 ' + code.value + ' 已复制')
  } catch {
    toast.info('房间码 ' + code.value)
  }
}

function requestLeave() {
  // 投票出局者仍保留座号，离房时无需按局中判离确认。
  if (snapshot.value?.state === 'PLAYING' && mySeat.value && !mySeat.value.eliminated) {
    leaveOpen.value = true
    return
  }
  confirmLeave()
}

function confirmLeave() {
  leaveOpen.value = false
  sendAction('ROOM_LEAVE', {})
}

function returnToLobby(prefill = false) {
  return router.replace(prefill
    ? { name: 'lobby', query: { roomCode: code.value } }
    : { name: 'lobby' })
}
</script>

<template>
  <header class="room-header" :class="{ 'mobile-header': mobile }">
    <div class="room-header-content">
      <button
        type="button"
        class="icon-button back"
        :aria-label="mySeat ? '离开房间' : '退出观战'"
        :disabled="Boolean(snapshot) && leaveDisabled"
        @click="snapshot ? requestLeave() : returnToLobby()"
      >
        <ArrowLeft v-if="mobile" :size="21" aria-hidden="true" />
        <Gamepad2 v-else :size="22" aria-hidden="true" />
        <span v-if="!mobile">聚玩</span>
      </button>
      <button
        type="button"
        class="room-code-chip tabular-numbers"
        aria-label="复制房间码"
        @click="copyRoomCode"
      >
        #{{ code }} <Copy :size="14" aria-hidden="true" />
      </button>
      <span v-if="snapshot" class="state-pill" :data-state="snapshot.state">
        {{ roomStateLabels[snapshot.state] }}
      </span>
      <span
        v-if="phaseDeadline"
        class="countdown tabular-numbers"
        :class="{ urgent: countdown <= 10 }"
      >
        {{ countdown }}s
      </span>
      <div v-if="mobile && snapshot" class="mini-seats" aria-label="在座玩家">
        <span
          v-for="seat in snapshot.seats"
          :key="seat.actorId"
          class="mini-seat"
          role="img"
          :title="seat.nickname"
          :aria-label="seat.connectionStatus === 'OFFLINE_GRACE'
            ? `${seat.nickname}，重连剩余 ${graceSeconds(seat.actorId)} 秒`
            : `${seat.nickname}，在线`"
        >
          <PlayerAvatar :code="seat.avatarCode" :size="25" class="mini-avatar" />
          <template v-if="seat.connectionStatus === 'OFFLINE_GRACE'">
            <WifiOff :size="12" class="mini-offline" aria-hidden="true" />
            <span class="mini-grace-seconds tabular-numbers">{{ graceSeconds(seat.actorId) }}s</span>
          </template>
        </span>
      </div>
      <FriendMenuButton v-if="mobile" />
      <div v-else class="desktop-actions">
        <FriendMenuButton />
        <span v-if="interacting" class="network online"><Wifi :size="16" aria-hidden="true" /> 实时连接</span>
        <span v-else class="network"><WifiOff :size="16" aria-hidden="true" /> 等待同步</span>
        <NButton quaternary :disabled="leaveDisabled" @click="requestLeave">
          {{ mySeat ? '离开房间' : '退出观战' }}
          <template #icon><LogOut :size="16" aria-hidden="true" /></template>
        </NButton>
      </div>
    </div>
  </header>

  <p v-if="reconnecting" class="connection-banner" role="status">
    <WifiOff :size="17" aria-hidden="true" />
    连接已断开，正在尝试第 {{ ws.attempt }} 次重连…
  </p>
  <div v-else-if="snapshot && loadError" class="connection-banner" role="alert">
    {{ loadError }}
    <NButton secondary @click="synchronize">重新同步</NButton>
  </div>

  <ResponsiveRoomLayout :mobile="mobile">
    <template #stage>
      <section
        class="panel game-stage"
        :class="{ 'gomoku-stage': Boolean(gomoku) }"
        :data-game-code="snapshot?.gameCode"
        :style="game ? { '--game-accent': game.color, '--game-surface': game.surface } : undefined"
        aria-label="游戏舞台"
      >
        <div v-if="snapshot && game" class="stage-heading">
          <div class="stage-title">
            <p>{{ game.name }}</p>
            <h1>{{ snapshot.roomName }}</h1>
          </div>
          <NButton v-if="room.settlement" secondary size="small" @click="settlementOpen = true">查看结算</NButton>
        </div>
        <GomokuControls
          v-if="gomoku && snapshot"
          :key="gomoku.matchNo"
          :snapshot="gomoku"
          :actor-id="actorId"
          :seats="snapshot.seats"
          :disabled="!canPlay"
          @command="sendGameCommand"
        >
          <GomokuBoardCanvas :snapshot="gomoku" :mobile="mobile" :can-place="canPlace" @place="place" />
        </GomokuControls>
        <DrawGuessStage
          v-else-if="drawGuess"
          :key="drawGuess.matchNo"
          :snapshot="drawGuess"
          :remaining-seconds="countdown"
          :sync-version="room.gameSyncVersion"
          :actor-id="actorId"
          :disabled="!canPlay"
          :send="sendGameCommand"
        />
        <UndercoverStage
          v-else-if="undercover"
          :key="undercover.matchNo"
          :snapshot="undercover"
          :actor-id="actorId"
          :remaining-ms="remainingMs"
          :sync-version="room.gameSyncVersion"
          :disabled="!canPlay"
          :send="sendGameCommand"
        />
        <MinesweeperGrid
          v-else-if="minesweeper"
          :key="minesweeper.matchNo"
          :snapshot="minesweeper"
          :actor-id="actorId"
          :server-now="serverNow"
          :remaining-seconds="countdown"
          :disabled="!canPlay"
          :send="sendGameCommand"
        />
        <div v-else-if="mobile && snapshot && game && isWaitingRoom" class="mobile-waiting-stage">
          <div class="waiting-hero">
            <div class="stage-icon compact-icon">
              <component :is="game.icon" :size="30" aria-hidden="true" />
            </div>
            <div class="waiting-copy">
              <h2>{{ snapshot.state === 'READY' ? '全员就绪' : game.name }}</h2>
              <p v-if="snapshot.state === 'READY'">
                {{ isHost ? '全员已准备就绪，可立即开始游戏。' : '等待房主发起开局…' }}
              </p>
              <p v-else-if="mySeat && !isHost">
                {{ mySeat.ready ? '你已准备，等待其他玩家就绪…' : '点击下方按钮即可准备开局。' }}
              </p>
              <p v-else-if="isHost">等待在线人数与非房主玩家准备满足开局条件。</p>
              <p v-else>你正在观战席，等待房主发起开局。</p>
            </div>
          </div>

          <ol class="mobile-seat-list" aria-label="在座准备状态">
            <li v-for="(seat, index) in waitingSeats" :key="index" class="mobile-seat-row">
              <span class="mobile-seat-no tabular-numbers">{{ index + 1 }}</span>
              <template v-if="seat">
                <PlayerAvatar :code="seat.avatarCode" :size="30" />
                <span class="mobile-seat-name" :title="seat.nickname">
                  {{ seat.nickname }}<small v-if="seat.actorId === actorId">（你）</small>
                </span>
                <span
                  v-if="seat.actorId === snapshot.hostActorId"
                  class="mobile-host-crown"
                  aria-label="房主"
                  title="房主"
                >
                  <Crown :size="16" aria-hidden="true" />
                </span>
                <span v-if="seat.connectionStatus === 'OFFLINE_GRACE'" class="seat-pill warning tabular-numbers">
                  重连中 {{ graceSeconds(seat.actorId) }}s
                </span>
                <span v-else-if="seat.actorId === snapshot.hostActorId" class="seat-pill host-pill">房主</span>
                <span v-else class="seat-pill" :class="{ ready: seat.ready }">
                  {{ seat.ready ? '已准备' : '未准备' }}
                </span>
              </template>
              <template v-else>
                <CircleUserRound :size="30" stroke-width="1.3" class="mobile-empty-avatar" aria-hidden="true" />
                <NButton
                  v-if="canInvite"
                  size="small"
                  quaternary
                  type="primary"
                  :disabled="disabled"
                  @click="social.mode = 'invite'"
                >
                  <template #icon><Plus :size="15" aria-hidden="true" /></template>
                  邀请好友
                </NButton>
                <NButton
                  v-else-if="canJoinSeat"
                  size="small"
                  quaternary
                  type="primary"
                  :disabled="disabled"
                  @click="switchRole('join')"
                >
                  <template #icon><ArrowRight :size="15" aria-hidden="true" /></template>
                  入座
                </NButton>
                <span v-else class="mobile-empty-text">空座位</span>
              </template>
            </li>
          </ol>

          <div v-if="isHost" class="mobile-stage-actions">
            <NButton secondary class="stage-action-btn" :disabled="disabled" @click="openRules">
              <template #icon><SlidersHorizontal :size="17" aria-hidden="true" /></template>
              修改规则
            </NButton>
            <NButton
              type="primary"
              class="stage-action-btn"
              :disabled="disabled || snapshot.state !== 'READY'"
              @click="sendAction('ROOM_START_GAME', {})"
            >
              <template #icon><Play :size="17" aria-hidden="true" /></template>
              开始游戏
            </NButton>
          </div>
          <NButton
            v-else-if="mySeat"
            type="primary"
            block
            class="stage-action-btn"
            :secondary="mySeat.ready"
            :disabled="disabled"
            @click="sendAction('ROOM_READY_SET', { ready: !mySeat.ready })"
          >
            <template v-if="mySeat.ready" #icon><Check :size="18" aria-hidden="true" /></template>
            {{ mySeat.ready ? '已准备 · 点击取消' : '立即准备' }}
          </NButton>
          <div v-else class="mobile-spectating-group">
            <p class="mobile-spectating-tip tabular-numbers">
              当前处于观战席（{{ snapshot.spectators.length }}/6）
            </p>
            <NButton
              v-if="canJoinSeat"
              type="primary"
              block
              class="stage-action-btn"
              :disabled="disabled"
              @click="switchRole('join')"
            >
              <template #icon><ArrowRight :size="18" aria-hidden="true" /></template>
              加入对战席
            </NButton>
          </div>

          <span
            v-if="canOfferSpectate"
            class="mobile-switch-wrap"
            :title="snapshot.seats.length <= 1 ? '房内至少需保留 1 名在座玩家' : undefined"
          >
            <NButton
              secondary
              block
              class="mobile-switch-btn"
              :disabled="disabled || snapshot.seats.length <= 1"
              @click="switchRole('spectate')"
            >
              <template #icon><Eye :size="16" aria-hidden="true" /></template>
              转为观战
            </NButton>
          </span>
        </div>
        <div v-else-if="snapshot && game" class="stage-content">
          <div class="stage-icon"><component :is="game.icon" :size="44" aria-hidden="true" /></div>
          <h2>{{ snapshot.state === 'READY' ? '全员就绪' : game.name }}</h2>
          <p v-if="snapshot.state === 'WAITING'">在座玩家准备后，房主可发起开局。</p>
          <p v-else-if="snapshot.state === 'READY'">等待房主发起开局。</p>
          <p v-else role="status">正在同步当前对局实况…</p>
        </div>
        <div v-else-if="loadError" class="stage-content" role="alert">
          <p>{{ loadError }}</p>
          <NButton secondary @click="synchronize">重新同步</NButton>
        </div>
        <div v-else class="stage-content" role="status">
          <LoaderCircle :size="28" aria-hidden="true" />
          <p>正在同步房间</p>
        </div>
        <div v-if="showMask" class="stage-mask" role="status">正在恢复房间连接</div>
      </section>
    </template>

    <template #sidebar>
      <section v-if="snapshot" class="panel sidebar-panel">
        <SeatList
          :snapshot="snapshot"
          :actor-id="actorId"
          :disabled="disabled"
          :can-invite="canInvite"
          :grace-seconds="graceSeconds"
          @ready="sendAction('ROOM_READY_SET', { ready: $event })"
          @start="sendAction('ROOM_START_GAME', {})"
          @edit="openRules"
          @return-waiting="sendAction('ROOM_RETURN_WAITING', {})"
          @invite="social.mode = 'invite'"
          @switch-role="switchRole"
        />
      </section>
      <NSkeleton v-else height="224px" />
      <section v-if="snapshot" class="panel sidebar-panel">
        <ChatPanel />
      </section>
    </template>

    <template #drawer>
      <MobileBottomDrawer
        v-if="snapshot"
        :unread="room.unread"
        :latest="room.visibleMessages.at(-1)"
        :chat-label="chatLabel"
        :seat-count="`${snapshot.seats.length}/${snapshot.maxPlayers}`"
        @chat-visible="room.showChat($event)"
      >
        <template #quick-action>
          <NButton
            v-if="isWaitingRoom && isHost"
            type="primary"
            class="quick-room-btn"
            :disabled="disabled || snapshot.state !== 'READY'"
            @click="sendAction('ROOM_START_GAME', {})"
          >
            开始游戏
          </NButton>
          <NButton
            v-else-if="isWaitingRoom && mySeat"
            type="primary"
            class="quick-room-btn"
            :secondary="mySeat.ready"
            :disabled="disabled"
            @click="sendAction('ROOM_READY_SET', { ready: !mySeat.ready })"
          >
            {{ mySeat.ready ? '取消准备' : '准备' }}
          </NButton>
          <NButton
            v-else-if="canJoinSeat"
            type="primary"
            class="quick-room-btn"
            :disabled="disabled"
            @click="switchRole('join')"
          >
            加入对战
          </NButton>
          <NButton
            v-else-if="snapshot.state === 'SETTLING' && isHost"
            type="primary"
            secondary
            class="quick-room-btn"
            :disabled="disabled"
            @click="sendAction('ROOM_RETURN_WAITING', {})"
          >
            <template #icon><RotateCcw :size="16" aria-hidden="true" /></template>
            返回等待
          </NButton>
        </template>
        <template #seats>
          <SeatList
            :snapshot="snapshot"
            :actor-id="actorId"
            :disabled="disabled"
            :can-invite="canInvite"
            :grace-seconds="graceSeconds"
            @ready="sendAction('ROOM_READY_SET', { ready: $event })"
            @start="sendAction('ROOM_START_GAME', {})"
            @edit="openRules"
            @return-waiting="sendAction('ROOM_RETURN_WAITING', {})"
            @invite="social.mode = 'invite'"
            @switch-role="switchRole"
          />
        </template>
        <template #chat="{ focusChanged }">
          <ChatPanel mobile @focus-change="focusChanged" />
        </template>
      </MobileBottomDrawer>
    </template>
  </ResponsiveRoomLayout>

  <MatchSettlementModal
    v-if="room.settlement"
    :key="room.settlement.matchNo"
    v-model:show="settlementOpen"
    :settled="room.settlement"
    :actor-id="actorId"
    :room-code="code"
    :host="snapshot?.hostActorId === actorId"
    :disabled="disabled"
    @play-again="sendAction('ROOM_RETURN_WAITING', {})"
    @leave="confirmLeave"
  />

  <NModal
    v-model:show="editOpen"
    preset="card"
    class="dialog-card"
    title="修改房间规则"
  >
    <form v-if="editingGame && editConfig" class="form-stack" @submit.prevent="saveRules">
      <RoomRulesFields
        v-model="editConfig"
        :game="editingGame"
        :occupied="snapshot?.seats.length"
        id-prefix="edit"
      />
      <p class="rule-reminder" role="status">修改规则后，所有非房主玩家需重新准备。</p>
      <div class="dialog-actions">
        <NButton @click="editOpen = false">取消</NButton>
        <NButton type="primary" attr-type="submit" :disabled="disabled">保存规则</NButton>
      </div>
    </form>
  </NModal>

  <NModal
    v-model:show="leaveOpen"
    preset="card"
    class="dialog-card"
    title="离开房间"
  >
    <p>对局进行中离开将按本玩法判离，确定退出？</p>
    <div class="dialog-actions">
      <NButton @click="leaveOpen = false">继续对局</NButton>
      <NButton type="error" :disabled="disabled" @click="confirmLeave">确认离开</NButton>
    </div>
  </NModal>

  <NModal
    :show="Boolean(room.exit?.closed && !room.exit.dismissed && auth.token)"
    preset="card"
    class="dialog-card"
    title="房间已关闭"
    :closable="false"
    :mask-closable="false"
    :close-on-esc="false"
  >
    <p>{{ closedMessage }}</p>
    <div class="dialog-actions">
      <NButton type="primary" @click="returnToLobby()">返回大厅</NButton>
    </div>
  </NModal>
</template>

<style scoped>
.room-header {
  background: var(--bg-surface);
  border-bottom: 1px solid var(--border-subtle);
}

.room-header-content {
  display: flex;
  width: 100%;
  min-height: 56px;
  align-items: center;
  gap: var(--space-3);
  padding: 0 var(--space-6);
}

.mobile-header .room-header-content {
  min-height: 44px;
  gap: var(--space-1);
  padding-inline: 8px;
}

.icon-button,
.room-code-chip {
  display: inline-flex;
  min-height: 44px;
  align-items: center;
  justify-content: center;
  gap: var(--space-2);
  padding-inline: 10px;
  color: var(--color-primary-active);
  background: transparent;
  border: 0;
  border-radius: var(--radius-control);
  font: inherit;
  font-weight: 650;
  white-space: nowrap;
  cursor: pointer;
}

.icon-button:disabled {
  cursor: wait;
  opacity: .55;
}

.mobile-header .icon-button {
  width: 44px;
  flex: none;
  padding: 0;
}

.room-code-chip {
  background: var(--color-primary-soft);
  letter-spacing: .045em;
}

.mobile-header .room-code-chip {
  width: auto;
  gap: var(--space-1);
  padding-inline: var(--space-1);
  background: transparent;
}

.desktop-actions,
.network,
.connection-banner,
.mini-seats {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.mini-seat {
  display: inline-grid;
  grid-template-rows: 25px 12px;
  flex: none;
  justify-items: center;
}

.mini-avatar,
.mini-offline {
  grid-area: 1 / 1;
}

.mini-offline {
  align-self: end;
  justify-self: end;
  color: #854d0e;
  background: var(--status-warning-soft);
  border-radius: 50%;
}

.mini-grace-seconds {
  color: #854d0e;
  font-size: 11px;
  font-weight: 650;
  line-height: 12px;
  white-space: nowrap;
}

.desktop-actions,
.mini-seats {
  margin-left: auto;
}

.network {
  color: #854d0e;
  font-size: 12px;
  white-space: nowrap;
}

.network.online {
  color: #166534;
}

.connection-banner {
  justify-content: center;
  padding: 7px var(--space-4);
  color: #854d0e;
  background: var(--status-warning-soft);
  font-variant-numeric: tabular-nums;
}

.mini-seats {
  min-width: 0;
  gap: var(--space-1);
  overflow-x: auto;
  scrollbar-width: none;
}

.state-pill {
  flex: none;
  padding: 3px 8px;
  color: var(--text-secondary);
  background: var(--bg-muted);
  border-radius: 9999px;
  font-size: 12px;
  white-space: nowrap;
}

.state-pill[data-state='READY'] {
  color: var(--color-primary-active);
  background: var(--color-primary-soft);
}

.state-pill[data-state='PLAYING'] {
  color: #166534;
  background: var(--status-success-soft);
}

.countdown {
  font-size: 22px;
  font-weight: 700;
  white-space: nowrap;
}

.countdown.urgent {
  color: var(--status-danger);
}

.game-stage {
  position: relative;
  display: grid;
  min-height: 456px;
  grid-template-rows: auto 1fr;
  gap: var(--space-4);
  overflow: hidden;
}

.stage-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.stage-title {
  min-width: 0;
}

.stage-title p {
  color: var(--game-accent);
}

.stage-title h1 {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stage-content {
  display: grid;
  min-height: 236px;
  place-content: center;
  justify-items: center;
  gap: var(--space-2);
  padding: var(--space-4);
  color: var(--text-secondary);
  background: var(--game-surface, var(--bg-muted));
  border-radius: var(--radius-card);
  text-align: center;
}

.stage-content h2 {
  color: var(--text-primary);
}

.stage-icon {
  display: grid;
  width: 68px;
  height: 68px;
  place-items: center;
  margin-bottom: var(--space-2);
  color: var(--game-accent);
  background: var(--bg-surface);
  border-radius: var(--radius-modal);
}

.mobile-waiting-stage {
  display: grid;
  align-content: start;
  gap: var(--space-3);
  padding: var(--space-3);
  background: var(--game-surface, var(--bg-muted));
  border-radius: var(--radius-card);
}

.waiting-hero {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}

.compact-icon {
  width: 48px;
  height: 48px;
  flex: none;
  margin-bottom: 0;
  border-radius: var(--radius-card);
}

.waiting-copy {
  display: grid;
  min-width: 0;
  gap: 2px;
}

.waiting-copy p {
  color: var(--text-secondary);
  font-size: 13px;
}

.mobile-seat-list {
  display: grid;
  gap: var(--space-2);
  margin: 0;
  padding: 0;
  list-style: none;
}

.mobile-seat-row {
  display: flex;
  min-height: 44px;
  align-items: center;
  gap: var(--space-2);
  padding: 4px 10px;
  background: var(--bg-surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-control);
}

.mobile-seat-no {
  width: 14px;
  flex: none;
  color: var(--text-secondary);
  font-size: 12px;
  text-align: center;
}

.mobile-seat-name {
  min-width: 0;
  overflow: hidden;
  margin-right: auto;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.mobile-seat-name small,
.mobile-empty-text {
  color: var(--text-secondary);
  font-weight: 400;
}

.mobile-host-crown {
  display: inline-flex;
  flex: none;
  color: #a16207;
}

.mobile-empty-avatar {
  flex: none;
  color: #64748b;
}

.seat-pill {
  flex: none;
  padding: 2px 8px;
  color: var(--text-secondary);
  background: var(--bg-muted);
  border-radius: 9999px;
  font-size: 11px;
  font-weight: 600;
}

.seat-pill.ready {
  color: #166534;
  background: var(--status-success-soft);
}

.seat-pill.host-pill {
  color: var(--color-primary-active);
  background: var(--color-primary-soft);
}

.seat-pill.warning {
  color: #854d0e;
  background: var(--status-warning-soft);
}

.mobile-stage-actions {
  display: flex;
  gap: var(--space-2);
}

.mobile-stage-actions .stage-action-btn {
  flex: 1;
}

.stage-action-btn {
  min-height: 48px;
  font-weight: 650;
}

.mobile-spectating-group {
  display: grid;
  gap: var(--space-2);
}

.mobile-spectating-tip {
  padding: 8px 12px;
  color: #075985;
  background: var(--channel-spectator-soft);
  border-radius: var(--radius-control);
  font-size: 13px;
  text-align: center;
}

.mobile-switch-wrap {
  display: block;
}

.mobile-switch-btn,
.quick-room-btn {
  min-height: 44px;
  font-weight: 650;
}

.quick-room-btn {
  flex: none;
}

.stage-mask {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  background: rgb(246 247 251 / 82%);
  color: var(--text-primary);
  font-weight: 650;
}

.sidebar-panel {
  padding: var(--space-4);
}

.rule-reminder {
  padding: var(--space-2) var(--space-3);
  color: #854d0e;
  background: var(--status-warning-soft);
  border-radius: var(--radius-control);
}

.game-stage.gomoku-stage {
  gap: 10px;
  padding: 12px 18px;
}

.gomoku-stage .stage-title {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
}

.gomoku-stage .stage-title p {
  flex: none;
  font-size: 13px;
  font-weight: 650;
}

.gomoku-stage .stage-title h1 {
  font-size: 16px;
}

@media (max-width: 767.98px) {
  .game-stage {
    min-height: clamp(320px, 62svh, 480px);
  }

  .game-stage.gomoku-stage {
    gap: 8px;
    padding: 10px;
  }

  .mobile-header .state-pill {
    padding: 2px 6px;
    font-size: 11px;
  }

  .mobile-header .countdown {
    font-size: 15px;
  }
}
</style>
