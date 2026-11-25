import { createPinia } from 'pinia'
import { createApp } from 'vue'

import App from './App.vue'
import { router } from './router'
import { colorTokens } from './theme/tokens'
import './theme/base.css'

for (const [name, value] of Object.entries(colorTokens)) {
  document.documentElement.style.setProperty(name, value)
}

const app = createApp(App)
app.use(createPinia())
app.use(router)
app.mount('#app')
