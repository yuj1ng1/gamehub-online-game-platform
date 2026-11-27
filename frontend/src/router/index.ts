import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'

import type { Role } from '../api/auth'
import { useAuthStore } from '../stores/auth'

declare module 'vue-router' {
  interface RouteMeta {
    title: string
    roles?: readonly Role[]
  }
}

const authenticatedRoles = ['GUEST', 'USER', 'ADMIN'] as const

/**
 * 第 06 册的页面入口及角色要求，HTTP 权限仍由服务端独立校验。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/auth',
    name: 'auth',
    component: () => import('../views/AuthLandingView.vue'),
    meta: { title: '身份入口' },
  },
  {
    path: '/',
    name: 'lobby',
    component: () => import('../views/LobbyView.vue'),
    meta: {
      title: '游戏大厅',
      roles: authenticatedRoles,
    },
  },
  {
    path: '/room/:roomCode',
    name: 'room',
    component: () => import('../views/RoomView.vue'),
    meta: {
      title: '联机房间',
      roles: authenticatedRoles,
    },
  },
  {
    path: '/profile',
    name: 'profile',
    component: () => import('../views/ProfileStatsView.vue'),
    meta: {
      title: '个人中心',
      roles: ['USER', 'ADMIN'],
    },
  },
  {
    path: '/leaderboards',
    name: 'leaderboards',
    component: () => import('../views/LeaderboardView.vue'),
    meta: {
      title: '排行榜',
      roles: authenticatedRoles,
    },
  },
  {
    path: '/admin',
    name: 'admin',
    component: () => import('../views/admin/AdminLayout.vue'),
    redirect: { name: 'admin-words' },
    meta: {
      title: '管理后台',
      roles: ['ADMIN'],
    },
    children: [
      {
        path: 'words',
        name: 'admin-words',
        component: () => import('../views/admin/WordsManage.vue'),
        meta: { title: '词库管理' },
      },
      {
        path: 'games',
        name: 'admin-games',
        component: () => import('../views/admin/GamesManage.vue'),
        meta: { title: '游戏目录' },
      },
      {
        path: 'rooms',
        name: 'admin-rooms',
        component: () => import('../views/admin/RoomsMonitor.vue'),
        meta: { title: '活跃房间' },
      },
      {
        path: 'users',
        name: 'admin-users',
        component: () => import('../views/admin/UsersManage.vue'),
        meta: { title: '用户治理' },
      },
      {
        path: 'audit-logs',
        name: 'admin-audit-logs',
        component: () => import('../views/admin/AuditLogs.vue'),
        meta: { title: '审计日志' },
      },
    ],
  },
]

export const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
})

router.beforeEach((to) => {
  const auth = useAuthStore()
  const allowedRoles = to.meta.roles
  if (allowedRoles && !auth.role) {
    return { name: 'auth' }
  }
  if (allowedRoles && auth.role && !allowedRoles.includes(auth.role)) {
    return { name: 'lobby' }
  }
  if (to.name === 'auth' && auth.role) {
    return { name: 'lobby' }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 聚玩` : '聚玩'
})
