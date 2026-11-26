import { computed, ref, shallowRef, watch } from 'vue'

import type { PageResult } from '../../api/admin'
import { errorMessage } from '../../api/http'

/** 分页列表取消旧请求，删掉末页最后一条时回到仍存在的页面。 */
export function useAdminPage<T>(fetchPage: (page: number, signal: AbortSignal) => Promise<PageResult<T>>) {
  const page = ref(1)
  const revision = ref(0)
  const loading = ref(true)
  const failure = ref('')
  const result = shallowRef<PageResult<T> | null>(null)
  const items = computed(() => result.value?.items ?? [])
  const total = computed(() => result.value?.total ?? 0)
  const size = computed(() => result.value?.size ?? 20)

  watch([page, revision], async ([number], _, cleanup) => {
    const controller = new AbortController()
    cleanup(() => controller.abort())
    loading.value = true
    failure.value = ''
    try {
      const next = await fetchPage(number, controller.signal)
      if (controller.signal.aborted) {
        return
      }
      const lastPage = Math.max(1, Math.ceil(next.total / next.size))
      if (lastPage < number) {
        page.value = lastPage
      } else {
        result.value = next
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        failure.value = errorMessage(error)
      }
    } finally {
      if (!controller.signal.aborted) {
        loading.value = false
      }
    }
  }, { immediate: true })

  function refresh(reset = false) {
    if (reset && page.value !== 1) {
      page.value = 1
    } else {
      revision.value += 1
    }
  }

  return { page, loading, failure, items, total, size, refresh }
}
