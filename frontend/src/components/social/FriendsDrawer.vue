<script setup lang="ts">
import { Search, Send, UserPlus } from '@lucide/vue'
import { NButton, NDrawer, NDrawerContent, NModal, NPopconfirm, useMessage } from 'naive-ui'
import { computed, onUnmounted, ref, watch } from 'vue'

import { errorMessage } from '../../api/http'
import {
  deleteFriend,
  handleFriendRequest,
  presenceLabels,
  requestFriend,
  searchFriend,
  sendRoomInvite,
} from '../../api/social'
import type { FriendSearchResult } from '../../api/social'
import { useBreakpoint } from '../../composables/useBreakpoint'
import { useVisualViewport } from '../../composables/useVisualViewport'
import { useAuthStore } from '../../stores/auth'
import { useSocialStore } from '../../stores/social'
import PlayerAvatar from '../identity/PlayerAvatar.vue'
import PageTabs from '../PageTabs.vue'

const auth = useAuthStore()
const social = useSocialStore()
const toast = useMessage()
const mobile = useBreakpoint()
const tab = ref('friends')
const keyword = ref('')
const result = ref<FriendSearchResult | null | undefined>()
const focused = ref(false)
const searching = ref(false)
const busy = ref(false)
const { height, keyboardHeight } = useVisualViewport(focused)

const drawerHeight = computed(() => Math.floor(height.value * (keyboardHeight.value ? 0.9 : 0.74)))
const drawerOpen = computed({
  get: () => social.mode === 'friends',
  set: (open: boolean) => { if (!open) social.mode = null },
})
const inviteOpen = computed({
  get: () => social.mode === 'invite',
  set: (open: boolean) => { if (!open) social.mode = null },
})
const tabs = computed(() => [
  { id: 'friends', name: '好友列表' },
  { id: 'requests', name: '好友申请' + (social.requests.length ? `（${social.requests.length}）` : '') },
] as const)
const available = computed(() => social.friends.filter((friend) => friend.onlineState === 'LOBBY_IDLE'))
const selfId = computed(() => Number(auth.session?.actorId.slice(2)))
let refreshTimer: number | undefined

watch(() => social.mode, (mode) => {
  window.clearInterval(refreshTimer)
  focused.value = false
  if (!mode) {
    return
  }
  void social.refreshFriends()
  if (mode === 'friends') {
    void social.refreshRequests()
  }
  refreshTimer = window.setInterval(() => { void social.refreshFriends() }, 10_000)
})
watch(() => auth.token, () => {
  keyword.value = ''
  result.value = undefined
  tab.value = 'friends'
})
onUnmounted(() => window.clearInterval(refreshTimer))

async function search() {
  const value = keyword.value.trim()
  if (!value || searching.value) {
    return
  }
  searching.value = true
  result.value = undefined
  const token = auth.token
  try {
    const candidate = await searchFriend(value)
    if (token === auth.token) {
      result.value = candidate
    }
  } catch (error) {
    toast.error(errorMessage(error))
  } finally {
    searching.value = false
  }
}

async function run(action: () => Promise<void>) {
  if (busy.value) {
    return
  }
  busy.value = true
  try {
    await action()
  } catch (error) {
    toast.error(errorMessage(error))
  } finally {
    busy.value = false
  }
}

function apply() {
  const candidate = result.value
  if (!candidate) {
    return
  }
  void run(async () => {
    await requestFriend(candidate.userId)
    if (result.value === candidate) {
      result.value = { ...candidate, relation: 'PENDING' }
    }
    toast.success('好友申请已发送')
  })
}

function decide(id: number, action: 'ACCEPT' | 'REJECT') {
  void run(async () => {
    await handleFriendRequest(id, action)
    await Promise.all([social.refreshRequests(), social.refreshFriends()])
  })
}

function remove(id: number) {
  void run(async () => {
    await deleteFriend(id)
    if (result.value?.userId === id) {
      result.value = { ...result.value, relation: 'NONE' }
    }
    await social.refreshFriends()
  })
}

function invite(id: number) {
  void run(async () => {
    await sendRoomInvite(id)
    inviteOpen.value = false
    toast.success('邀约已发送，30 秒内有效')
  })
}
</script>

<template>
  <NDrawer
    v-model:show="drawerOpen"
    :placement="mobile ? 'bottom' : 'right'"
    :height="drawerHeight"
    :width="382"
    :style="mobile ? { translate: `0 -${keyboardHeight}px` } : undefined"
  >
    <NDrawerContent title="好友" closable>
      <form class="friend-search" @submit.prevent="search">
        <input
          v-model="keyword"
          class="form-control"
          aria-label="完整用户名或用户 ID"
          placeholder="完整用户名或用户 ID"
          maxlength="19"
          @focus="focused = true"
          @blur="focused = false"
        />
        <NButton secondary attr-type="submit" :loading="searching" aria-label="搜索好友">
          <Search :size="18" aria-hidden="true" />
        </NButton>
      </form>
      <p v-if="result === null" class="empty-state" role="status">没有匹配的普通账号</p>
      <div v-else-if="result" class="friend-row search-result">
        <PlayerAvatar :code="result.avatarCode" :size="36" />
        <div class="friend-copy">
          <strong>{{ result.nickname }}</strong>
          <small>{{ result.username }} · ID {{ result.userId }}</small>
        </div>
        <NButton
          v-if="result.relation === 'NONE' && result.userId !== selfId"
          secondary
          type="primary"
          :loading="busy"
          @click="apply"
        >
          <template #icon><UserPlus :size="16" aria-hidden="true" /></template>
          添加
        </NButton>
        <small v-else>{{ result.userId === selfId ? '本人' : result.relation === 'PENDING' ? '待处理' : '已是好友' }}</small>
      </div>
      <PageTabs id="friends" v-model="tab" label="好友面板" :tabs="tabs">
        <template #default="{ tabId }">
          <div v-if="tab === tabId && tabId === 'friends'" class="friend-list">
            <p v-if="social.friendsError" class="field-error" role="alert">{{ social.friendsError }}</p>
            <p v-else-if="!social.friends.length" class="empty-state" role="status">
              {{ social.friendsLoading ? '正在读取好友…' : '暂无好友' }}
            </p>
            <div v-for="friend in social.friends" :key="friend.userId" class="friend-row">
              <PlayerAvatar :code="friend.avatarCode" :size="36" />
              <div class="friend-copy">
                <strong>{{ friend.nickname }}</strong>
                <small class="presence" :data-presence="friend.onlineState">
                  {{ presenceLabels[friend.onlineState] }}{{ friend.gameName ? ' · ' + friend.gameName : '' }}
                </small>
              </div>
              <NPopconfirm positive-text="删除" negative-text="取消" @positive-click="remove(friend.userId)">
                <template #trigger><NButton size="small" quaternary :disabled="busy">删除</NButton></template>
                解除与 {{ friend.nickname }} 的好友关系？
              </NPopconfirm>
            </div>
          </div>
          <div v-else-if="tab === tabId" class="friend-list">
            <p v-if="social.requestsError" class="field-error" role="alert">{{ social.requestsError }}</p>
            <p v-else-if="!social.requests.length" class="empty-state">暂无待处理申请</p>
            <div v-for="request in social.requests" :key="request.requestId" class="friend-row">
              <PlayerAvatar :code="request.fromAvatarCode" :size="36" />
              <strong class="friend-copy">{{ request.fromNickname }}</strong>
              <NButton
                size="small"
                quaternary
                :disabled="busy"
                @click="decide(request.requestId, 'REJECT')"
              >
                拒绝
              </NButton>
              <NButton
                size="small"
                secondary
                type="primary"
                :disabled="busy"
                @click="decide(request.requestId, 'ACCEPT')"
              >
                同意
              </NButton>
            </div>
          </div>
        </template>
      </PageTabs>
    </NDrawerContent>
  </NDrawer>

  <NModal v-model:show="inviteOpen" preset="card" class="dialog-card" title="邀请好友">
    <p v-if="social.friendsError" class="field-error" role="alert">{{ social.friendsError }}</p>
    <p v-else-if="!available.length" class="empty-state" role="status">
      {{ social.friendsLoading ? '正在读取好友…' : '暂无在大厅空闲的好友' }}
    </p>
    <div v-for="friend in available" :key="friend.userId" class="friend-row">
      <PlayerAvatar :code="friend.avatarCode" :size="36" />
      <strong class="friend-copy">{{ friend.nickname }}</strong>
      <NButton secondary type="primary" :loading="busy" @click="invite(friend.userId)">
        <template #icon><Send :size="15" aria-hidden="true" /></template>
        发送邀约
      </NButton>
    </div>
  </NModal>
</template>

<style scoped>
.friend-search,
.friend-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.friend-search :deep(.form-control),
.friend-copy {
  flex: 1;
  min-width: 0;
}

.friend-copy strong,
.friend-copy small {
  display: block;
  overflow-wrap: anywhere;
}

.friend-row {
  padding: 10px 0;
  border-bottom: 1px solid var(--border-subtle);
}

.friend-row small,
.empty-state {
  color: var(--text-secondary);
}

.search-result {
  margin-top: var(--space-2);
  padding-inline: var(--space-2);
  background: var(--bg-muted);
  border-radius: var(--radius-control);
}

.presence::before {
  display: inline-block;
  width: 7px;
  height: 7px;
  margin-right: 5px;
  background: #64748b;
  border-radius: 50%;
  content: '';
}

.presence[data-presence='LOBBY_IDLE']::before { background: #15803d; }
.presence[data-presence='ROOM_WAITING']::before { background: #2563eb; }
.presence[data-presence='IN_GAME']::before { background: #b45309; }

.empty-state {
  padding-block: var(--space-3);
}
</style>
