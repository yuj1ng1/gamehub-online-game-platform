<script setup lang="ts">
import { NConfigProvider, NGlobalStyle, zhCN, dateZhCN } from 'naive-ui'
import { RouterView, useRoute } from 'vue-router'

import AppHeader from './components/layout/AppHeader.vue'
import { themeOverrides } from './theme/tokens'

const route = useRoute()
</script>

<template>
  <NConfigProvider
    :theme-overrides="themeOverrides"
    :locale="zhCN"
    :date-locale="dateZhCN"
  >
    <NGlobalStyle />
    <AppHeader v-if="route.name !== 'admin'" />
    <RouterView />
  </NConfigProvider>
</template>
