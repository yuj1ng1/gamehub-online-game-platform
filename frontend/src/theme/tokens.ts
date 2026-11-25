import type { GlobalThemeOverrides } from 'naive-ui'

/** 供页面样式和 Naive UI 共用的色彩定义。 */
export const colorTokens = {
  '--color-primary': '#4F46E5',
  '--color-primary-hover': '#4338CA',
  '--color-primary-active': '#3730A3',
  '--color-primary-soft': '#EEF2FF',
  '--bg-canvas': '#F6F7FB',
  '--bg-surface': '#FFFFFF',
  '--bg-muted': '#F1F5F9',
  '--border-subtle': '#E5E7EB',
  '--border-strong': '#CBD5E1',
  '--text-primary': '#0F172A',
  '--text-secondary': '#475569',
  '--text-muted': '#94A3B8',
  '--status-success': '#16A34A',
  '--status-success-soft': '#DCFCE7',
  '--status-warning': '#D97706',
  '--status-warning-soft': '#FEF3C7',
  '--status-danger': '#DC2626',
  '--status-danger-soft': '#FEE2E2',
  '--channel-spectator': '#0284C7',
  '--channel-spectator-soft': '#E0F2FE',
  '--game-gomoku': '#B45309',
  '--game-draw-guess': '#EA580C',
  '--game-undercover': '#7C3AED',
  '--game-minesweeper': '#0D9488',
  '--admin-navigation': '#0F172A',
  '--admin-canvas': '#F8FAFC',
} as const

const fontFamily = [
  '-apple-system',
  'BlinkMacSystemFont',
  '"PingFang SC"',
  '"Microsoft YaHei"',
  '"Segoe UI"',
  'sans-serif',
].join(', ')

/** 组件主题直接复用页面色值，避免局部控件出现第二套品牌色。 */
export const themeOverrides: GlobalThemeOverrides = {
  common: {
    fontFamily,
    primaryColor: colorTokens['--color-primary'],
    primaryColorHover: colorTokens['--color-primary-hover'],
    primaryColorPressed: colorTokens['--color-primary-active'],
    primaryColorSuppl: colorTokens['--color-primary-hover'],
    bodyColor: colorTokens['--bg-canvas'],
    cardColor: colorTokens['--bg-surface'],
    borderColor: colorTokens['--border-subtle'],
    textColor1: colorTokens['--text-primary'],
    textColor2: colorTokens['--text-secondary'],
    textColor3: colorTokens['--text-secondary'],
    placeholderColor: colorTokens['--text-secondary'],
    successColor: colorTokens['--status-success'],
    warningColor: colorTokens['--status-warning'],
    errorColor: colorTokens['--status-danger'],
    infoColor: colorTokens['--channel-spectator'],
    borderRadius: '8px',
  },
}
