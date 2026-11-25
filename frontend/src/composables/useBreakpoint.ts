import { onMounted, onUnmounted, ref } from 'vue'

const MOBILE_MEDIA = '(max-width: 767.98px)'

/** 返回 768px 断点的移动端状态，在组件卸载时注销媒体查询监听。 */
export function useBreakpoint() {
  const media = window.matchMedia(MOBILE_MEDIA)
  const isMobile = ref(media.matches)

  function update(event: MediaQueryListEvent) {
    isMobile.value = event.matches
  }

  onMounted(() => media.addEventListener('change', update))
  onUnmounted(() => media.removeEventListener('change', update))
  return isMobile
}
