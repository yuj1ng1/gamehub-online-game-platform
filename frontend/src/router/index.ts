import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'

type Role = 'GUEST' | 'USER' | 'ADMIN'

declare module 'vue-router' {
  interface RouteMeta {
    title: string
    roles?: readonly Role[]
  }
}

const authenticatedRoles = ['GUEST', 'USER', 'ADMIN'] as const

/**
 * 第 06 册的六个页面入口及其角色要求，供认证接入后的守卫消费。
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
    path: '/admin/:section(.*)*',
    name: 'admin',
    component: () => import('../views/admin/AdminLayout.vue'),
    meta: {
      title: '管理后台',
      roles: ['ADMIN'],
    },
  },
]

export const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 聚玩` : '聚玩'
})
