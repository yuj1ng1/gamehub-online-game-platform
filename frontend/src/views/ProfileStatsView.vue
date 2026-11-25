<script setup lang="ts">
import { NButton, NSkeleton, useMessage } from 'naive-ui'
import { onMounted, reactive, ref, shallowRef } from 'vue'

import { changePassword, getProfile, updateProfile } from '../api/auth'
import type { Profile } from '../api/auth'
import { errorMessage } from '../api/http'
import AvatarPicker from '../components/identity/AvatarPicker.vue'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const toast = useMessage()
const profile = shallowRef<Profile | null>(null)
const form = reactive({ nickname: '', avatarCode: 'avatar_01' })
const passwords = reactive({ old: '', next: '', confirm: '' })
const loading = ref(true)
const saving = ref(false)
const changing = ref(false)
const loadError = ref('')
const passwordError = ref('')

onMounted(() => void load())

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    profile.value = await getProfile()
    form.nickname = profile.value.nickname
    form.avatarCode = profile.value.avatarCode
    auth.applyProfile(profile.value)
  } catch (error) {
    loadError.value = errorMessage(error)
  } finally {
    loading.value = false
  }
}

async function save() {
  saving.value = true
  try {
    profile.value = await updateProfile({ ...form })
    auth.applyProfile(profile.value)
    toast.success('资料已更新')
  } catch (error) {
    toast.error(errorMessage(error))
  } finally {
    saving.value = false
  }
}

async function updatePassword() {
  passwordError.value = ''
  if (passwords.next !== passwords.confirm) {
    passwordError.value = '两次输入的新密码不一致'
    return
  }

  changing.value = true
  try {
    await changePassword(passwords.old, passwords.next)
    passwords.old = ''
    passwords.next = ''
    passwords.confirm = ''
    toast.success('密码已更新')
  } catch (error) {
    passwordError.value = errorMessage(error)
  } finally {
    changing.value = false
  }
}
</script>

<template>
  <main class="page">
    <h1>个人中心</h1>
    <NSkeleton v-if="loading" height="240px" />
    <section v-else-if="loadError" class="panel" role="alert">
      <p>{{ loadError }}</p>
      <NButton secondary @click="load">重新加载</NButton>
    </section>
    <div v-else-if="profile" class="profile-grid">
      <section class="panel form-stack">
        <h2>个人资料</h2>
        <p>账号 {{ profile.username }}</p>
        <form class="form-stack" @submit.prevent="save">
          <div class="field-block">
            <label for="profile-nickname">昵称</label>
            <input
              id="profile-nickname"
              v-model="form.nickname"
              class="form-control"
              required
            />
          </div>
          <AvatarPicker v-model="form.avatarCode" />
          <NButton type="primary" attr-type="submit" :loading="saving">保存资料</NButton>
        </form>
      </section>
      <section class="panel form-stack">
        <h2>修改密码</h2>
        <form class="form-stack" @submit.prevent="updatePassword">
          <div class="field-block">
            <label for="old-password">原密码</label>
            <input
              id="old-password"
              v-model="passwords.old"
              type="password"
              class="form-control"
              autocomplete="current-password"
              required
            />
          </div>
          <div class="field-block">
            <label for="new-password">新密码</label>
            <input
              id="new-password"
              v-model="passwords.next"
              type="password"
              class="form-control"
              autocomplete="new-password"
              placeholder="6~20 字符"
              required
            />
          </div>
          <div class="field-block">
            <label for="profile-confirm-password">确认新密码</label>
            <input
              id="profile-confirm-password"
              v-model="passwords.confirm"
              type="password"
              class="form-control"
              autocomplete="new-password"
              required
            />
          </div>
          <p v-if="passwordError" class="field-error" role="alert">{{ passwordError }}</p>
          <NButton type="primary" attr-type="submit" :loading="changing">更新密码</NButton>
        </form>
      </section>
    </div>
  </main>
</template>

<style scoped>
.profile-grid {
  display: grid;
  align-items: start;
  gap: var(--space-4);
}

@media (min-width: 768px) {
  .profile-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
