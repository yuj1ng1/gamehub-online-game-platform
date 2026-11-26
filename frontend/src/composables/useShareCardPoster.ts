import { create } from 'qrcode'
import { createVNode, ref, render } from 'vue'

import type { GameCode } from '../api/room'
import type { StatsCard } from '../api/stats'
import { avatarPresets } from '../components/identity/avatarPresets'
import { gameVisuals } from '../theme/gameVisuals'
import { formatRaceTime, outcomeLabels } from '../theme/resultLabels'
import type { MatchOutcome } from '../ws/gameProtocol'

interface PosterProfile {
  nickname: string
  avatarCode: string
}

interface PosterPlayer {
  nickname: string
  guest: boolean
  rankNo: number
  outcome: MatchOutcome
}

export interface CareerPoster extends PosterProfile {
  type: 'career'
  cards: StatsCard[]
}

export interface MatchPoster extends PosterProfile {
  type: 'match'
  gameCode: GameCode
  roomCode: string
  matchNo: string
  outcome: MatchOutcome
  score: number
  durationMs?: number | null
  actualMs?: number | null
  mineHits?: number | null
  players: PosterPlayer[]
}

export type SharePoster = CareerPoster | MatchPoster

const WIDTH = 1080
const HEIGHT = 1440
const INK = '#0F172A'
const MUTED = '#475569'
const BLUE = '#1D4ED8'
const FONT = 'system-ui, "Microsoft YaHei", "PingFang SC", sans-serif'

/** 在与页面分离的 Canvas 绘制并导出 PNG，头像、二维码均在浏览器内生成。 */
export function useShareCardPoster() {
  const pending = ref(false)
  const png = ref('')
  const error = ref('')
  let generation = 0

  async function generate(poster: SharePoster) {
    const version = ++generation
    pending.value = true
    png.value = ''
    error.value = ''
    try {
      await document.fonts.ready
      const image = await renderPoster(poster)
      if (version === generation) {
        png.value = image
      }
    } catch {
      if (version === generation) {
        error.value = '海报生成失败，请重试。'
      }
    } finally {
      if (version === generation) {
        pending.value = false
      }
    }
  }

  return { pending, png, error, generate }
}

async function renderPoster(poster: SharePoster) {
  const canvas = document.createElement('canvas')
  canvas.width = WIDTH
  canvas.height = HEIGHT
  const ctx = canvas.getContext('2d')
  if (!ctx) {
    throw new Error('Canvas 不可用')
  }

  const gradient = ctx.createLinearGradient(0, 0, WIDTH, 450)
  gradient.addColorStop(0, '#0F172A')
  gradient.addColorStop(1, '#1E3A5F')
  ctx.fillStyle = '#EDF3FA'
  ctx.fillRect(0, 0, WIDTH, HEIGHT)
  ctx.fillStyle = gradient
  ctx.fillRect(0, 0, WIDTH, 438)
  ctx.strokeStyle = '#93C5FD38'
  ctx.lineWidth = 2
  for (const inset of [92, 146, 200]) {
    ctx.beginPath()
    ctx.arc(986, 0, inset, 0, Math.PI * 2)
    ctx.stroke()
  }

  block(ctx, 64, 62, 192, 56, '#FFFFFF20', 28)
  label(ctx, '聚玩 · 联机平台', 86, 91, 24, '#DBEAFE', 650, 150)
  const title = poster.type === 'career' ? '个人竞技生涯卡' : '单局荣耀战报'
  label(ctx, title, 64, 193, 68, '#F8FAFC', 750)

  block(ctx, 64, 265, 952, 347, '#FFFFFF', 36)
  await avatar(ctx, poster.avatarCode)
  label(ctx, poster.nickname, 232, 340, 44, INK, 750, 700)
  const context = poster.type === 'match' ? `${gameVisuals[poster.gameCode].name}  ·  #${poster.roomCode}` : '我的竞技记录'
  label(ctx, context, 234, 394, 27, MUTED)

  ctx.fillStyle = '#E2E8F0'
  ctx.fillRect(112, 447, 856, 2)
  const total = poster.type === 'career' ? poster.cards.reduce((sum, card) => sum + card.validMatches, 0) : 0
  const headline = poster.type === 'career' ? `${total.toLocaleString('zh-CN')} 场有效对局` : matchHeadline(poster)
  label(ctx, headline, 112, 527, 60, BLUE, 750, 850)

  if (poster.type === 'career') {
    drawCareer(ctx, poster.cards)
  } else {
    drawMatch(ctx, poster)
  }
  drawPlatformLink(ctx)
  return canvas.toDataURL('image/png')
}

function matchHeadline(match: MatchPoster) {
  const outcome = outcomeLabels[match.outcome]
  if (match.gameCode === 'DRAW_GUESS') {
    return `${outcome} · ${match.score} 分`
  }
  if (match.gameCode === 'MINESWEEPER' && match.durationMs != null) {
    return `核算用时 ${formatRaceTime(match.durationMs)}`
  }
  return outcome
}

async function avatar(ctx: CanvasRenderingContext2D, code: string) {
  const preset = avatarPresets[code as keyof typeof avatarPresets] ?? avatarPresets.avatar_01
  block(ctx, 112, 314, 96, 96, preset.background, 28)
  const stage = document.createElement('div')
  render(createVNode(preset.icon, { color: preset.color, size: 60, strokeWidth: 1.6 }), stage)
  const svg = stage.querySelector('svg')
  if (svg) {
    const image = new Image()
    const source = new XMLSerializer().serializeToString(svg)
    await new Promise<void>((resolve, reject) => {
      image.onload = () => resolve()
      image.onerror = () => reject(new Error('头像无法绘制'))
      image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(source)
    })
    ctx.drawImage(image, 130, 332, 60, 60)
  }
  render(null, stage)
}

function drawCareer(ctx: CanvasRenderingContext2D, cards: StatsCard[]) {
  label(ctx, '分游戏统计', 64, 667, 37, INK, 750)
  cards.forEach((card, index) => {
    const x = 64 + (index % 2) * 488
    const y = 720 + Math.floor(index / 2) * 222
    block(ctx, x, y, 464, 198, '#FFFFFF', 27)
    label(ctx, gameVisuals[card.gameCode].name, x + 28, y + 42, 27, INK, 650)
    if (card.gameCode === 'MINESWEEPER') {
      label(ctx, '初级  ' + formatRaceTime(card.bestBeginnerMs), x + 28, y + 100, 30, BLUE, 700)
      label(ctx, '中级  ' + formatRaceTime(card.bestIntermediateMs), x + 28, y + 152, 30, MUTED)
      return
    }
    label(ctx, card.gameCode === 'DRAW_GUESS' ? `${card.totalScore} 分` : `${card.winRate.toFixed(1)}% 胜率`,
      x + 28, y + 104, 44, BLUE, 750, 400)
    label(ctx, `有效 ${card.validMatches} 场 · 获胜 ${card.winMatches} 场`, x + 28, y + 158, 25, MUTED, 450, 400)
  })
}

function drawMatch(ctx: CanvasRenderingContext2D, match: MatchPoster) {
  block(ctx, 64, 652, 952, 487, '#FFFFFF', 32)
  const race = match.gameCode === 'MINESWEEPER' && match.actualMs != null
  let row = 746
  if (race) {
    drawRaceBreakdown(ctx, match.actualMs!, (match.mineHits ?? 0) * 15000)
    row = 853
  } else {
    label(ctx, '同场成绩', 112, 706, 34, INK, 750)
  }

  const rowHeight = Math.min(68, Math.floor((1100 - row) / Math.max(1, match.players.length)))
  for (const player of match.players) {
    ctx.fillStyle = '#E2E8F0'
    ctx.fillRect(112, row, 856, 2)
    label(ctx, String(player.rankNo), 120, row + 25, 24, MUTED, 650)
    label(ctx, player.nickname + (player.guest ? '（游客）' : ''), 180, row + 25, 29, INK, 550, 680)
    label(ctx, outcomeLabels[player.outcome], 862, row + 25, 25, BLUE, 650, 100)
    row += rowHeight
  }
  label(ctx, match.matchNo, 112, 1116, 19, MUTED, 500, 840)
}

function drawRaceBreakdown(ctx: CanvasRenderingContext2D, actual: number, penalty: number) {
  label(ctx, '扫雷用时拆解', 112, 699, 32, INK, 750)
  const actualWidth = Math.round(856 * actual / Math.max(1, actual + penalty))
  block(ctx, 112, 736, 856, 15, '#E2E8F0', 7)
  if (actualWidth > 0) {
    block(ctx, 112, 736, actualWidth, 15, BLUE, 7)
  }
  if (penalty > 0) {
    block(ctx, 112 + actualWidth, 736, 856 - actualWidth, 15, '#DC2626', 7)
  }
  label(ctx, '实际 ' + formatRaceTime(actual), 112, 781, 25, BLUE, 650)
  label(ctx, '罚时 +' + formatRaceTime(penalty), 565, 781, 25, '#B91C1C', 650)
  label(ctx, '同场成绩', 112, 825, 26, INK, 750)
}

function drawPlatformLink(ctx: CanvasRenderingContext2D) {
  const url = new URL(import.meta.env.BASE_URL, location.origin)
  const { modules } = create(url.href, { errorCorrectionLevel: 'M' })
  const moduleSize = Math.floor(160 / (modules.size + 8))
  const quietZone = 4 * moduleSize
  const width = (modules.size + 8) * moduleSize

  block(ctx, 64, 1197, 952, 188, '#FFFFFF', 30)
  label(ctx, '扫码来聚玩开黑', 112, 1262, 38, INK, 750)
  label(ctx, url.host, 112, 1322, 28, MUTED, 550, 660)
  const left = 950 - width + quietZone
  const top = 1291 - Math.floor(width / 2) + quietZone
  ctx.fillStyle = INK
  for (let row = 0; row < modules.size; row += 1) {
    for (let column = 0; column < modules.size; column += 1) {
      if (modules.get(row, column)) {
        ctx.fillRect(left + column * moduleSize, top + row * moduleSize, moduleSize, moduleSize)
      }
    }
  }
}

function block(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  width: number,
  height: number,
  color: string,
  radius: number,
) {
  const right = x + width
  const bottom = y + height
  const corner = Math.min(radius, width / 2, height / 2)
  ctx.beginPath()
  ctx.moveTo(x + corner, y)
  ctx.arcTo(right, y, right, bottom, corner)
  ctx.arcTo(right, bottom, x, bottom, corner)
  ctx.arcTo(x, bottom, x, y, corner)
  ctx.arcTo(x, y, right, y, corner)
  ctx.closePath()
  ctx.fillStyle = color
  ctx.fill()
}

function label(
  ctx: CanvasRenderingContext2D,
  value: string,
  x: number,
  y: number,
  size: number,
  color: string,
  weight = 500,
  width = WIDTH - x - 64,
) {
  ctx.font = `${weight} ${size}px ${FONT}`
  ctx.textBaseline = 'middle'
  ctx.fillStyle = color
  ctx.fillText(value, x, y, width)
}
