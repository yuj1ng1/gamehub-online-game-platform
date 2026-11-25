import type { GameSummary, RoomRules } from '../../api/room'

/** 将目录默认值转换为建房表单使用的规则字段。 */
export function defaultRoomRules(game: GameSummary): RoomRules {
  const config = game.defaultConfig
  const maxPlayers = config.maxPlayers ?? game.maxPlayers
  let ruleConfig: RoomRules['ruleConfig']
  switch (game.gameCode) {
    case 'GOMOKU':
      ruleConfig = { stepLimitSec: config.stepLimitSec ?? 45 }
      break
    case 'DRAW_GUESS':
      ruleConfig = { maxRounds: config.maxRounds ?? (maxPlayers <= 3 ? 2 : 1) }
      break
    case 'UNDERCOVER':
      ruleConfig = {
        undercoverCount: config.undercoverCount ?? 1,
        enableBlankRole: config.enableBlankRole ?? false,
      }
      break
    case 'MINESWEEPER':
      ruleConfig = { difficulty: config.difficulty ?? 'BEGINNER' }
      break
  }

  return {
    roomName: '',
    allowSpectate: true,
    maxPlayers,
    ruleConfig,
  }
}
