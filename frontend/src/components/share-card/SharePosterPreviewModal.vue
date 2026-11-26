<script setup lang="ts">
import { Clipboard, Download } from '@lucide/vue'
import { NButton, NModal, NSpin, useMessage } from 'naive-ui'
import { watch } from 'vue'

import { useBreakpoint } from '../../composables/useBreakpoint'
import { useShareCardPoster } from '../../composables/useShareCardPoster'
import type { SharePoster } from '../../composables/useShareCardPoster'

const poster = defineModel<SharePoster | null>({ required: true })
const mobile = useBreakpoint()
const mobileExport = /MicroMessenger|MQQBrowser|QQ\//i.test(navigator.userAgent)
const toast = useMessage()
const { png, error, pending, generate } = useShareCardPoster()

watch(poster, (input) => {
  if (input) {
    void generate(input)
  }
}, { immediate: true })

async function copyImage() {
  if (!navigator.clipboard?.write || typeof ClipboardItem === 'undefined') {
    toast.warning('当前浏览器无法复制图片，可下载 PNG。')
    return
  }

  try {
    // 剪贴板调用留在点击事件内，Safari 需要用户手势。
    const item = new ClipboardItem({ 'image/png': fetch(png.value).then((response) => response.blob()) })
    await navigator.clipboard.write([item])
    toast.success('海报已复制')
  } catch {
    toast.error('无法写入剪贴板，可下载 PNG。')
  }
}
</script>

<template>
  <NModal
    :show="Boolean(poster)"
    preset="card"
    class="dialog-card"
    title="分享战绩海报"
    @update:show="poster = null"
  >
    <div v-if="pending" class="poster-status" role="status"><NSpin size="small" /> 正在绘制海报…</div>
    <div v-else-if="error && poster" class="poster-status" role="alert">
      {{ error }} <NButton secondary @click="generate(poster)">重试</NButton>
    </div>
    <template v-else-if="png">
      <img :src="png" class="poster-image" alt="聚玩战绩分享海报，1080 × 1440 像素" />
      <p v-if="mobile || mobileExport" class="save-hint">长按上方卡片图片即可保存或转发给微信/QQ 好友。</p>
      <div v-else class="dialog-actions">
        <NButton secondary @click="copyImage">
          <template #icon><Clipboard :size="16" aria-hidden="true" /></template>
          复制图片到剪贴板
        </NButton>
        <NButton tag="a" :href="png" download="juwan-stats.png" type="primary">
          <template #icon><Download :size="16" aria-hidden="true" /></template>
          下载 PNG
        </NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.poster-image {
  display: block;
  width: auto;
  max-width: 100%;
  height: auto;
  max-height: 65dvh;
  margin-inline: auto;
  border-radius: var(--radius-control);
}

.save-hint,
.poster-status {
  padding-block: var(--space-2);
  color: var(--text-secondary);
  text-align: center;
}

.poster-status {
  display: flex;
  justify-content: center;
  align-items: center;
  gap: var(--space-2);
}

.save-hint {
  margin-top: var(--space-2);
  background: var(--color-primary-soft);
  border-radius: var(--radius-control);
}
</style>
