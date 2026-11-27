<script setup lang="ts">
import { Search, ShieldAlert, VolumeX } from '@lucide/vue'
import { NButton, NModal, NPagination, NSkeleton, useMessage } from 'naive-ui'
import { computed, reactive, ref, shallowRef } from 'vue'

import { listUsers, moderateUser } from '../../api/admin'
import type { AdminUser, DurationType, Moderation, UserFilters } from '../../api/admin'
import { errorMessage } from '../../api/http'
import { presenceLabels } from '../../api/social'
import PlayerAvatar from '../../components/identity/PlayerAvatar.vue'
import { formatBusinessTime } from '../../theme/resultLabels'
import { useAdminPage } from './useAdminPage'

const labels: Record<Moderation, string> = { mute: '禁言', ban: '封禁', unban: '解封' }
const durations: readonly { value: DurationType; label: string }[] = [
  { value: '1H', label: '1 小时' },
  { value: '24H', label: '24 小时' },
  { value: '7D', label: '7 天' },
  { value: 'PERMANENT', label: '永久' },
  { value: 'NONE', label: '解除禁言' },
]

const toast = useMessage()
const filters = reactive({ keyword: '', status: '', role: '' })
const applied = shallowRef<UserFilters>({})
const { page, loading, failure, items, total, size, refresh } = useAdminPage(
  (number, signal) => listUsers(applied.value, number, signal),
)
const target = shallowRef<{ account: AdminUser; action: Moderation } | null>(null)
const reason = ref('')
const duration = ref<DurationType>('1H')
const busy = ref(false)
const formError = ref('')
const options = computed(() => target.value?.action === 'mute'
  ? durations
  : durations.filter(({ value }) => value !== '1H' && value !== 'NONE'))

function search() {
  applied.value = {
    keyword: filters.keyword.trim() || undefined,
    status: filters.status ? filters.status as AdminUser['status'] : undefined,
    role: filters.role ? filters.role as AdminUser['role'] : undefined,
  }
  refresh(true)
}

function choose(account: AdminUser, action: Moderation) {
  target.value = { account, action }
  reason.value = ''
  duration.value = action === 'mute' ? '1H' : '24H'
  formError.value = ''
}

function activeMute(until: string | null) {
  return until && new Date(until + '+08:00').getTime() > Date.now()
}

async function submit() {
  const current = target.value
  if (!current || !reason.value.trim() || busy.value) {
    return
  }
  busy.value = true
  formError.value = ''
  try {
    await moderateUser(
      current.account.userId,
      current.action,
      reason.value.trim(),
      current.action === 'unban' ? undefined : duration.value,
    )
    target.value = null
    refresh()
    toast.success('用户处置已生效')
  } catch (error) {
    formError.value = errorMessage(error)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <header class="admin-heading"><h1>用户治理</h1></header>
  <section class="panel">
    <form class="admin-toolbar" @submit.prevent="search">
      <input v-model="filters.keyword" class="form-control" aria-label="用户名或昵称" placeholder="用户名或昵称" />
      <select v-model="filters.status" class="form-control" aria-label="账号状态">
        <option value="">全部状态</option><option value="NORMAL">正常</option><option value="BANNED">已封禁</option>
      </select>
      <select v-model="filters.role" class="form-control" aria-label="账号角色">
        <option value="">全部角色</option><option value="USER">正式玩家</option><option value="ADMIN">管理员</option>
      </select>
      <NButton attr-type="submit" secondary>
        <template #icon><Search :size="16" aria-hidden="true" /></template>
        筛选
      </NButton>
    </form>
    <NSkeleton v-if="loading" height="145px" class="user-list" />
    <p v-else-if="failure" class="admin-empty" role="alert">{{ failure }}</p>
    <p v-else-if="!items.length" class="admin-empty">没有符合筛选条件的账号。</p>
    <div v-else class="admin-table-wrap user-list" tabindex="0" aria-label="账号数据">
      <table class="admin-table users-table">
        <thead><tr>
          <th scope="col">账号</th><th scope="col">角色</th><th scope="col">账号状态</th>
          <th scope="col">在线状态</th><th scope="col">累计场次</th><th scope="col">操作</th>
        </tr></thead>
        <tbody>
          <tr v-for="account in items" :key="account.userId">
            <td>
              <div class="account-name">
                <PlayerAvatar :code="account.avatarCode" :size="32" />
                <div>
                  <strong>{{ account.nickname }}</strong>
                  <small>{{ account.username }} · {{ account.userId }}</small>
                </div>
              </div>
            </td>
            <td>{{ account.role === 'USER' ? '正式玩家' : '管理员' }}</td>
            <td>
              <strong :class="account.status === 'BANNED' ? 'admin-danger' : 'admin-success'">
                {{ account.status === 'BANNED' ? '已封禁' : '正常' }}
              </strong>
              <small v-if="account.status === 'BANNED'">截止 {{ formatBusinessTime(account.banUntil) }}</small>
              <small v-if="activeMute(account.muteUntil)" class="admin-warning">
                禁言 · {{ formatBusinessTime(account.muteUntil) }}
              </small>
            </td>
            <td>
              {{ presenceLabels[account.onlineState] }}
              <small v-if="account.gameName">{{ account.gameName }}</small>
            </td>
            <td class="tabular-numbers">{{ account.totalMatches }}</td>
            <td>
              <span v-if="account.role === 'ADMIN'">受保护</span>
              <div v-else class="admin-actions">
                <NButton secondary size="small" @click="choose(account, 'mute')">
                  <template #icon><VolumeX :size="14" aria-hidden="true" /></template>禁言
                </NButton>
                <NButton v-if="account.status === 'BANNED'" size="small" secondary @click="choose(account, 'unban')">
                  解封
                </NButton>
                <NButton v-else size="small" secondary type="error" @click="choose(account, 'ban')">
                  <template #icon><ShieldAlert :size="14" aria-hidden="true" /></template>封禁
                </NButton>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <footer class="admin-pager">
      <span>共 {{ total }} 个账号</span>
      <NPagination v-model:page="page" :item-count="total" :page-size="size" :page-slot="5" />
    </footer>
  </section>

  <NModal
    :show="target !== null"
    preset="card"
    class="dialog-card"
    :title="target ? labels[target.action] + '账号' : '账号处置'"
    :mask-closable="!busy"
    @update:show="target = null"
  >
    <form v-if="target" class="form-stack" @submit.prevent="submit">
      <p>{{ target.account.nickname }}（{{ target.account.username }}）</p>
      <label v-if="target.action !== 'unban'" class="field-block">处置期限
        <select v-model="duration" class="form-control">
          <option v-for="option in options" :key="option.value" :value="option.value">{{ option.label }}</option>
        </select>
      </label>
      <p
        v-if="target.action === 'mute' && target.account.playingUndercover && duration !== 'NONE'"
        class="warning"
        role="alert"
      >
        确认禁言将立即把该玩家从当前卧底局判离移出。
      </p>
      <p v-if="target.action === 'ban'" class="warning" role="status">封禁将立即踢下线并撤销原登录凭证。</p>
      <label class="field-block">处置原因
        <textarea
          v-model="reason"
          class="form-control"
          rows="3"
          :maxlength="target.action === 'ban' ? 128 : 255"
          required
        />
      </label>
      <p v-if="formError" class="field-error" role="alert">{{ formError }}</p>
      <div class="dialog-actions">
        <NButton :disabled="busy" @click="target = null">取消</NButton>
        <NButton
          :type="target.action === 'unban' || duration === 'NONE' ? 'primary' : 'error'"
          attr-type="submit"
          :loading="busy"
          :disabled="!reason.trim()"
        >
          确认{{ labels[target.action] }}
        </NButton>
      </div>
    </form>
  </NModal>
</template>

<style scoped>
.user-list { margin-top: var(--space-3); }
.users-table { min-width: 700px; }

.account-name {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.warning {
  color: #92400e;
  background: #fffbeb;
  border-radius: var(--radius-control);
  padding: var(--space-2);
}
</style>
