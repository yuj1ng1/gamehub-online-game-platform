import { defineStore } from 'pinia'
import { ref, watch } from 'vue'

import { errorMessage } from '../api/http'
import { listFriendRequests, listFriends } from '../api/social'
import type { Friend, FriendRequest, RoomInvite } from '../api/social'
import type { Downstream } from '../ws/protocol'
import { useAuthStore } from './auth'

/** 管理当前普通账号的好友列表、申请红点和全局邀约，切换凭证时清理旧数据。 */
export const useSocialStore = defineStore('social', () => {
  const auth = useAuthStore()
  const mode = ref<'friends' | 'invite' | null>(null)
  const friends = ref<Friend[]>([])
  const requests = ref<FriendRequest[]>([])
  const invites = ref<RoomInvite[]>([])
  const friendsLoading = ref(false)
  const friendsError = ref('')
  const requestsError = ref('')
  let friendQuery = 0
  let requestQuery = 0

  watch(() => auth.token, () => {
    friendQuery += 1
    requestQuery += 1
    mode.value = null
    friends.value = []
    requests.value = []
    invites.value = []
    friendsLoading.value = false
    friendsError.value = ''
    requestsError.value = ''
  }, { flush: 'sync' })

  async function refreshFriends() {
    if (auth.role !== 'USER') {
      return
    }

    const query = ++friendQuery
    friendsLoading.value = true
    friendsError.value = ''
    try {
      const data = await listFriends()
      if (query === friendQuery) {
        friends.value = data
      }
    } catch (error) {
      if (query === friendQuery) {
        friendsError.value = errorMessage(error)
      }
    } finally {
      if (query === friendQuery) {
        friendsLoading.value = false
      }
    }
  }

  async function refreshRequests() {
    if (auth.role !== 'USER') {
      return
    }

    const query = ++requestQuery
    requestsError.value = ''
    try {
      const data = await listFriendRequests()
      if (query === requestQuery) {
        requests.value = data
      }
    } catch (error) {
      if (query === requestQuery) {
        requestsError.value = errorMessage(error)
      }
    }
  }

  function apply(frame: Downstream) {
    if (auth.role !== 'USER') {
      return
    }
    if (frame.type === 'SOCIAL_FRIEND_REQUEST') {
      requests.value = [
        frame.data,
        ...requests.value.filter((request) => request.requestId !== frame.data.requestId),
      ]
      void refreshRequests()
    }
    if (frame.type === 'SOCIAL_ROOM_INVITE') {
      invites.value = [...invites.value, frame.data]
    }
  }

  function removeInvite(token: string) {
    invites.value = invites.value.filter((invite) => invite.inviteToken !== token)
  }

  return {
    mode,
    friends,
    requests,
    invites,
    friendsLoading,
    friendsError,
    requestsError,
    refreshFriends,
    refreshRequests,
    apply,
    removeInvite,
  }
})
