<script setup lang="ts">
import { ArrowRight, Eye, EyeOff, Gamepad2 } from '@lucide/vue'
import { NButton, NModal, useMessage } from 'naive-ui'
import { computed, reactive, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'

import { enterAsGuest, login, register } from '../api/auth'
import type { BanDetails } from '../api/auth'
import { ApiError, errorMessage } from '../api/http'
import PageTabs from '../components/PageTabs.vue'
import AvatarPicker from '../components/identity/AvatarPicker.vue'
import BanNotice from '../components/identity/BanNotice.vue'
import { useAuthStore } from '../stores/auth'
import { gameVisuals } from '../theme/gameVisuals'

const tabs = [
  { id: 'guest', name: '游客进入' },
  { id: 'login', name: '账号登录' },
  { id: 'register', name: '新用户注册' },
] as const

const auth = useAuthStore()
const router = useRouter()
const message = useMessage()
const tab = ref<string>('guest')
const guest = reactive({ nickname: '', avatarCode: 'avatar_01' })
const account = reactive({ username: '', password: '' })
const signup = reactive({
  username: '',
  password: '',
  nickname: '',
  avatarCode: 'avatar_01',
  confirmPassword: '',
})
const errors = ref<Record<string, string>>({})
const errorTab = ref('')
const formError = ref('')
const submitting = ref(false)
const showPassword = ref(false)
const ban = shallowRef<BanDetails | null>(null)
const banOpen = ref(false)
const nicknameCount = computed(() => Array.from(guest.nickname.trim()).length)

function fieldError(field: string, mode: string) {
  return errorTab.value === mode ? errors.value[field] : undefined
}

function validate(mode: string) {
  if (mode === 'guest' || mode === 'register') {
    const data = mode === 'guest' ? guest : signup
    const length = Array.from(data.nickname.trim()).length
    if (length < 2 || length > 12) {
      errors.value.nickname = '昵称须为 2~12 字'
    }
  }

  if (mode === 'register') {
    if (!/^[a-zA-Z0-9_]{4,16}$/.test(signup.username)) {
      errors.value.username = '用户名须为 4~16 位字母、数字或下划线'
    }
    const size = Array.from(signup.password).length
    if (size < 6 || size > 20 || new TextEncoder().encode(signup.password).length > 72) {
      errors.value.password = '密码须为 6~20 字符且不超过 72 字节'
    }
    if (signup.password !== signup.confirmPassword) {
      errors.value.confirmPassword = '两次输入的密码不一致'
    }
  }
  return Object.keys(errors.value).length === 0
}

async function submit(mode: string) {
  if (submitting.value) {
    return
  }
  errorTab.value = mode
  errors.value = {}
  formError.value = ''
  if (!validate(mode)) {
    return
  }

  submitting.value = true
  try {
    if (mode === 'register') {
      const { username, nickname, avatarCode, password } = signup
      await register({ username, nickname, avatarCode, password })
      account.username = username
      signup.password = ''
      signup.confirmPassword = ''
      tab.value = 'login'
      message.success('注册成功，请登录')
      return
    }

    const session = mode === 'guest'
      ? await enterAsGuest({ ...guest })
      : await login({ ...account })
    auth.setSession(session)
    await router.replace(session.activeRoomCode
      ? { name: 'room', params: { roomCode: session.activeRoomCode } }
      : { name: 'lobby' })
  } catch (error) {
    if (error instanceof ApiError && error.code === 2003) {
      ban.value = error.detail as BanDetails | null
      banOpen.value = true
    } else if (
      error instanceof ApiError &&
      error.detail &&
      typeof error.detail === 'object' &&
      'field' in error.detail &&
      typeof error.detail.field === 'string'
    ) {
      errors.value[error.detail.field] = error.message
    } else {
      formError.value = errorMessage(error)
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <main class="page auth-page">
    <section class="intro" aria-labelledby="platform-heading">
      <div class="brand-mark">
        <Gamepad2 :size="31" aria-hidden="true" />
        <span>聚玩</span>
      </div>
      <h1 id="platform-heading">和朋友一起联机</h1>
      <p>开个房间，把六位房间码发给好友。手机和电脑都能加入。</p>
      <ul class="game-list" aria-label="平台游戏">
        <li v-for="game in gameVisuals" :key="game.name" :style="{ '--game-accent': game.color }">
          <component :is="game.icon" :size="19" aria-hidden="true" />
          {{ game.name }}
        </li>
      </ul>
    </section>

    <section class="panel auth-panel" aria-labelledby="auth-heading">
      <h2 id="auth-heading">进入聚玩</h2>
      <PageTabs
        id="auth"
        v-model="tab"
        label="选择进入方式"
        :tabs="tabs"
      >
        <template #default="{ tabId }">
          <form class="form-stack" @submit.prevent="submit(tabId)">
            <template v-if="tabId === 'guest'">
              <div class="field-block">
                <label for="guest-nickname">临时昵称</label>
                <input
                  id="guest-nickname"
                  v-model="guest.nickname"
                  class="form-control"
                  placeholder="输入 2~12 字昵称"
                  aria-describedby="guest-nickname-hint"
                  :aria-invalid="Boolean(fieldError('nickname', tabId))"
                  autocomplete="nickname"
                  required
                />
                <p id="guest-nickname-hint" class="field-hint">
                  <span v-if="fieldError('nickname', tabId)" class="field-error">
                    {{ fieldError('nickname', tabId) }}
                  </span>
                  <span v-else>昵称会显示在房间内</span>
                  <span class="tabular-numbers">{{ nicknameCount }}/12</span>
                </p>
              </div>
              <AvatarPicker v-model="guest.avatarCode" />
            </template>

            <template v-else-if="tabId === 'login'">
              <div class="field-block">
                <label for="login-username">用户名</label>
                <input
                  id="login-username"
                  v-model="account.username"
                  class="form-control"
                  autocomplete="username"
                  required
                />
              </div>
              <div class="field-block">
                <label for="login-password">密码</label>
                <div class="password-field">
                  <input
                    id="login-password"
                    v-model="account.password"
                    class="form-control"
                    :type="showPassword ? 'text' : 'password'"
                    autocomplete="current-password"
                    required
                  />
                  <button
                    class="reveal-password"
                    type="button"
                    :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                    @click="showPassword = !showPassword"
                  >
                    <EyeOff v-if="showPassword" :size="18" aria-hidden="true" />
                    <Eye v-else :size="18" aria-hidden="true" />
                  </button>
                </div>
              </div>
            </template>

            <template v-else>
              <div class="field-block">
                <label for="register-username">用户名</label>
                <input
                  id="register-username"
                  v-model="signup.username"
                  class="form-control"
                  placeholder="4~16 位字母、数字或下划线"
                  :aria-invalid="Boolean(fieldError('username', tabId))"
                  autocomplete="username"
                  required
                />
                <small v-if="fieldError('username', tabId)" class="field-error" role="alert">
                  {{ fieldError('username', tabId) }}
                </small>
              </div>
              <div class="field-block">
                <label for="register-nickname">昵称</label>
                <input
                  id="register-nickname"
                  v-model="signup.nickname"
                  class="form-control"
                  :aria-invalid="Boolean(fieldError('nickname', tabId))"
                  placeholder="输入 2~12 字昵称"
                  autocomplete="nickname"
                  required
                />
                <small v-if="fieldError('nickname', tabId)" class="field-error" role="alert">
                  {{ fieldError('nickname', tabId) }}
                </small>
              </div>
              <div class="field-block">
                <label for="register-password">密码</label>
                <input
                  id="register-password"
                  v-model="signup.password"
                  class="form-control"
                  type="password"
                  placeholder="6~20 字符"
                  :aria-invalid="Boolean(fieldError('password', tabId))"
                  autocomplete="new-password"
                  required
                />
                <small v-if="fieldError('password', tabId)" class="field-error" role="alert">
                  {{ fieldError('password', tabId) }}
                </small>
              </div>
              <div class="field-block">
                <label for="confirm-password">确认密码</label>
                <input
                  id="confirm-password"
                  v-model="signup.confirmPassword"
                  class="form-control"
                  type="password"
                  :aria-invalid="Boolean(fieldError('confirmPassword', tabId))"
                  autocomplete="new-password"
                  required
                />
                <small v-if="fieldError('confirmPassword', tabId)" class="field-error" role="alert">
                  {{ fieldError('confirmPassword', tabId) }}
                </small>
              </div>
              <AvatarPicker v-model="signup.avatarCode" />
            </template>

            <p v-if="formError && errorTab === tabId" class="field-error" role="alert">{{ formError }}</p>
            <NButton
              type="primary"
              attr-type="submit"
              class="submit-auth"
              :loading="submitting"
            >
              {{ tabId === 'guest' ? '立即进入大厅' : tabId === 'login' ? '登录' : '注册账号' }}
              <template #icon><ArrowRight :size="17" aria-hidden="true" /></template>
            </NButton>
            <small v-if="tabId === 'guest'" class="field-hint">游客无需注册即可联机，战绩不计入排行榜。</small>
          </form>
        </template>
      </PageTabs>
    </section>
  </main>

  <NModal
    v-model:show="banOpen"
    preset="card"
    title="账号封禁"
    class="dialog-card"
  >
    <BanNotice :ban="ban ?? undefined" />
    <div class="dialog-actions">
      <NButton type="primary" @click="banOpen = false">确定</NButton>
    </div>
  </NModal>
</template>

<style scoped>
.auth-page {
  align-items: center;
  gap: clamp(20px, 5vw, 72px);
  padding-block: clamp(24px, 7vh, 80px);
}

.intro {
  display: grid;
  justify-items: start;
  gap: var(--space-4);
  padding: clamp(20px, 3.8vw, 42px);
  background: var(--color-primary-soft);
  border: 1px solid #dde2fc;
  border-radius: var(--radius-modal);
}

.brand-mark {
  display: flex;
  align-items: center;
  gap: 9px;
  color: var(--color-primary-active);
  font-size: 18px;
  font-weight: 700;
}

.intro h1 {
  font-size: clamp(24px, 3.25vw, 42px);
  font-weight: 750;
  line-height: 1.2;
}

.intro p {
  max-width: 30em;
  color: var(--text-secondary);
}

.game-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
  width: 100%;
  margin: var(--space-1) 0 0;
  padding: 0;
  list-style: none;
}

.game-list li {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2);
  background: var(--bg-surface);
  border-radius: var(--radius-control);
  white-space: nowrap;
}

.game-list svg {
  flex: none;
  color: var(--game-accent);
}

.auth-panel {
  width: 100%;
  max-width: 440px;
  justify-self: center;
  box-shadow: 0 14px 38px rgb(20 26 68 / 6%);
}

.auth-panel h2 {
  font-size: 20px;
}

#guest-nickname-hint {
  display: flex;
  justify-content: space-between;
}

.password-field {
  position: relative;
}

.password-field input {
  padding-right: 50px;
}

.reveal-password {
  position: absolute;
  inset: 0 0 0 auto;
  display: grid;
  width: 44px;
  place-items: center;
  color: var(--text-secondary);
  background: transparent;
  border: 0;
  cursor: pointer;
}

.submit-auth {
  min-height: 44px;
}

@media (min-width: 768px) {
  .auth-page {
    grid-template-columns: minmax(0, 45fr) minmax(0, 55fr);
    min-height: min(720px, 95vh);
  }
}

@media (max-width: 767.98px) {
  .intro {
    gap: var(--space-2);
  }
}
</style>
