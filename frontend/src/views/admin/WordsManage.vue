<script setup lang="ts">
import { Pencil, Plus, Search, Trash2 } from '@lucide/vue'
import { NButton, NModal, NPagination, NSkeleton, NSwitch, useMessage } from 'naive-ui'
import { reactive, ref, shallowRef, watch } from 'vue'

import { deleteWord, listWords, saveWord } from '../../api/admin'
import type { ManagedWord, WordFilters, WordInput, WordKind } from '../../api/admin'
import { errorMessage } from '../../api/http'
import PageTabs from '../../components/PageTabs.vue'
import { useAdminPage } from './useAdminPage'

const tabs = [
  { id: 'draw-guess', name: '你画我猜词库' },
  { id: 'undercover', name: '谁是卧底词对' },
] as const

const toast = useMessage()
const tab = ref<string>('draw-guess')
const filters = reactive({ keyword: '', category: '', enabled: '' })
const applied = shallowRef<WordFilters>({})
const { page, loading, failure, items, total, size, refresh } = useAdminPage(
  (number, signal) => listWords(tab.value as WordKind, applied.value, number, signal),
)
const edit = shallowRef<{ kind: WordKind; id?: number } | null>(null)
const deleting = shallowRef<{ kind: WordKind; item: ManagedWord } | null>(null)
const form = reactive({ wordText: '', wordA: '', wordB: '', category: '', enabled: true })
const busy = ref(false)
const formError = ref('')

watch(tab, () => {
  filters.keyword = ''
  filters.category = ''
  filters.enabled = ''
  search()
})

function search() {
  applied.value = {
    keyword: filters.keyword.trim() || undefined,
    category: filters.category.trim() || undefined,
    enabled: filters.enabled ? filters.enabled === 'true' : undefined,
  }
  refresh(true)
}

function editWord(row?: ManagedWord) {
  const kind = tab.value as WordKind
  Object.assign(form, {
    wordText: row && 'wordText' in row ? row.wordText : '',
    wordA: row && 'wordA' in row ? row.wordA : '',
    wordB: row && 'wordB' in row ? row.wordB : '',
    category: row?.category ?? '',
    enabled: row?.enabled ?? true,
  })
  formError.value = ''
  edit.value = { kind, id: row?.id }
}

async function submit() {
  const target = edit.value
  if (!target || busy.value) {
    return
  }
  const fields = { category: form.category, enabled: form.enabled }
  const payload: WordInput = target.kind === 'draw-guess'
    ? { ...fields, wordText: form.wordText }
    : { ...fields, wordA: form.wordA, wordB: form.wordB }

  busy.value = true
  formError.value = ''
  try {
    await saveWord(target.kind, payload, target.id)
    edit.value = null
    refresh()
    toast.success('词库已更新')
  } catch (error) {
    formError.value = errorMessage(error)
  } finally {
    busy.value = false
  }
}

async function toggle(row: ManagedWord, enabled: boolean) {
  busy.value = true
  try {
    await saveWord(tab.value as WordKind, { ...row, enabled }, row.id)
    refresh()
  } catch (error) {
    toast.error(errorMessage(error))
  } finally {
    busy.value = false
  }
}

function chooseDelete(row: ManagedWord) {
  formError.value = ''
  deleting.value = { kind: tab.value as WordKind, item: row }
}

async function confirmDelete() {
  const target = deleting.value
  if (!target || busy.value) {
    return
  }
  busy.value = true
  formError.value = ''
  try {
    await deleteWord(target.kind, target.item.id)
    deleting.value = null
    refresh()
    toast.success('词条已删除')
  } catch (error) {
    formError.value = errorMessage(error)
  } finally {
    busy.value = false
  }
}

function title(row: ManagedWord) {
  return 'wordText' in row ? row.wordText : row.wordA + ' ↔ ' + row.wordB
}
</script>

<template>
  <header class="admin-heading">
    <h1>词库管理</h1>
    <NButton type="primary" :disabled="busy" @click="editWord()">
      <template #icon><Plus :size="17" aria-hidden="true" /></template>
      {{ tab === 'draw-guess' ? '新增词条' : '新增词对' }}
    </NButton>
  </header>

  <section class="panel">
    <PageTabs id="word-library" v-model="tab" label="选择词库" :tabs="tabs">
      <template #default="{ tabId }">
        <template v-if="tabId === tab">
          <form class="admin-toolbar" @submit.prevent="search">
            <input v-model="filters.keyword" class="form-control" aria-label="词语关键词" placeholder="搜索词语" />
            <input v-model="filters.category" class="form-control" aria-label="分类" placeholder="分类" maxlength="16" />
            <select v-model="filters.enabled" class="form-control" aria-label="启用状态">
              <option value="">全部状态</option><option value="true">已启用</option><option value="false">已停用</option>
            </select>
            <NButton attr-type="submit" secondary>
              <template #icon><Search :size="16" aria-hidden="true" /></template>
              筛选
            </NButton>
          </form>
          <p class="word-hint">词库修改在下一局生效。</p>
          <NSkeleton v-if="loading" height="145px" />
          <p v-else-if="failure" class="admin-empty" role="alert">{{ failure }}</p>
          <p v-else-if="!items.length" class="admin-empty">没有符合筛选条件的条目。</p>
          <div v-else class="admin-table-wrap" tabindex="0" aria-label="词库数据">
            <table class="admin-table">
              <thead><tr>
                <th scope="col">词语</th>
                <th scope="col">分类</th>
                <th v-if="tab === 'draw-guess'" scope="col">字数</th>
                <th scope="col">启用状态</th>
                <th scope="col">操作</th>
              </tr></thead>
              <tbody>
                <tr v-for="row in items" :key="row.id">
                  <td><strong>{{ title(row) }}</strong></td>
                  <td>{{ row.category }}</td>
                  <td v-if="tab === 'draw-guess'" class="tabular-numbers">{{ row.wordLength }}</td>
                  <td>
                    <NSwitch
                      :value="row.enabled"
                      :disabled="busy"
                      :aria-label="`启用 ${title(row)}`"
                      @update:value="toggle(row, $event)"
                    >
                      <template #checked>启用</template><template #unchecked>停用</template>
                    </NSwitch>
                  </td>
                  <td>
                    <div class="admin-actions">
                      <NButton size="small" secondary :disabled="busy" @click="editWord(row)">
                        <template #icon><Pencil :size="14" aria-hidden="true" /></template>修改
                      </NButton>
                      <NButton
                        size="small"
                        secondary
                        type="error"
                        :disabled="busy"
                        @click="chooseDelete(row)"
                      >
                        <template #icon><Trash2 :size="14" aria-hidden="true" /></template>删除
                      </NButton>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <footer class="admin-pager">
            <span>共 {{ total }} 条</span>
            <NPagination v-model:page="page" :item-count="total" :page-size="size" :page-slot="5" />
          </footer>
        </template>
      </template>
    </PageTabs>
  </section>

  <NModal
    :show="edit !== null"
    preset="card"
    class="dialog-card"
    :title="edit?.id ? '修改词库条目' : '新增词库条目'"
    :mask-closable="!busy"
    @update:show="edit = null"
  >
    <form class="form-stack" @submit.prevent="submit">
      <label v-if="edit?.kind === 'draw-guess'" class="field-block">
        词语（2 到 8 个汉字）
        <input v-model="form.wordText" class="form-control" maxlength="16" required />
      </label>
      <template v-else>
        <label class="field-block">
          词语 A
          <input v-model="form.wordA" class="form-control" maxlength="16" required />
        </label>
        <label class="field-block">
          词语 B
          <input v-model="form.wordB" class="form-control" maxlength="16" required />
        </label>
      </template>
      <label class="field-block">
        分类
        <input v-model="form.category" class="form-control" maxlength="16" required />
      </label>
      <label><input v-model="form.enabled" type="checkbox" /> 启用</label>
      <p v-if="formError" class="field-error" role="alert">{{ formError }}</p>
      <div class="dialog-actions">
        <NButton :disabled="busy" @click="edit = null">取消</NButton>
        <NButton type="primary" attr-type="submit" :loading="busy">保存</NButton>
      </div>
    </form>
  </NModal>

  <NModal
    :show="deleting !== null"
    preset="card"
    class="dialog-card"
    title="删除词库条目"
    :mask-closable="!busy"
    @update:show="deleting = null"
  >
    <p v-if="deleting">确认删除「{{ title(deleting.item) }}」？</p>
    <p v-if="formError" class="field-error" role="alert">{{ formError }}</p>
    <div class="dialog-actions">
      <NButton :disabled="busy" @click="deleting = null">取消</NButton>
      <NButton type="error" :loading="busy" @click="confirmDelete">确认删除</NButton>
    </div>
  </NModal>
</template>

<style scoped>
.word-hint {
  margin: var(--space-2) 0;
  color: var(--text-secondary);
  font-size: 13px;
}
</style>
