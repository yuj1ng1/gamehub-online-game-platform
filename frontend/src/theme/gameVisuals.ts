import { Flag, Grid3X3, MessagesSquare, Paintbrush } from '@lucide/vue'

import type { GameCode, RoomState } from '../api/room'

export const gameVisuals = {
  GOMOKU: {
    name: '五子棋',
    icon: Grid3X3,
    color: 'var(--game-gomoku)',
    surface: '#FEF6E9',
  },
  DRAW_GUESS: {
    name: '你画我猜',
    icon: Paintbrush,
    color: 'var(--game-draw-guess)',
    surface: '#FFF3E9',
  },
  UNDERCOVER: {
    name: '谁是卧底',
    icon: MessagesSquare,
    color: 'var(--game-undercover)',
    surface: '#F5F0FF',
  },
  MINESWEEPER: {
    name: '同图扫雷',
    icon: Flag,
    color: 'var(--game-minesweeper)',
    surface: '#E9FAF7',
  },
} satisfies Record<GameCode, { name: string; icon: typeof Flag; color: string; surface: string }>

export const roomStateLabels: Record<RoomState, string> = {
  WAITING: '等待中',
  READY: '全员就绪',
  PLAYING: '对局中',
  SETTLING: '结算中',
  DESTROYED: '房间已关闭',
}
