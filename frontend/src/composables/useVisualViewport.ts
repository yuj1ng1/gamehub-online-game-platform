import { computed, onMounted, onUnmounted, ref, toValue } from 'vue'
import type { MaybeRefOrGetter } from 'vue'

/**
 * 接收输入框焦点状态，返回可视视口高度和键盘遮挡量。
 * 组件卸载时注销视口和窗口的监听。
 */
export function useVisualViewport(inputFocused: MaybeRefOrGetter<boolean>) {
  const viewport = window.visualViewport
  const height = ref(viewport?.height ?? window.innerHeight)
  const inset = ref(0)

  function update() {
    height.value = viewport?.height ?? window.innerHeight
    // 顶部滚入可视区的那段视口不是键盘高度，须先从布局视口差值中扣除。
    inset.value = Math.max(0, window.innerHeight - height.value - (viewport?.offsetTop ?? 0))
  }

  onMounted(() => {
    update()
    viewport?.addEventListener('resize', update)
    viewport?.addEventListener('scroll', update)
    window.addEventListener('resize', update)
  })
  onUnmounted(() => {
    viewport?.removeEventListener('resize', update)
    viewport?.removeEventListener('scroll', update)
    window.removeEventListener('resize', update)
  })

  const keyboardHeight = computed(() => toValue(inputFocused) && inset.value > 80 ? inset.value : 0)
  return { height, keyboardHeight }
}
