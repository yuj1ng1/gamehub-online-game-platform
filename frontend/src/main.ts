import { createPinia } from 'pinia'
import { createApp } from 'vue'

import App from './App.vue'
import type { BanDetails } from './api/auth'
import { bindHttpSession } from './api/http'
import { router } from './router'
import { useAuthStore } from './stores/auth'
import { useWsStore } from './stores/ws'
import { colorTokens } from './theme/tokens'
import './theme/base.css'

for (const [name, value] of Object.entries(colorTokens)) {
  document.documentElement.style.setProperty(name, value)
}

const app = createApp(App)
const pinia = createPinia()
app.use(pinia)
const auth = useAuthStore(pinia)
const ws = useWsStore(pinia)
bindHttpSession(() => auth.token, (token, error) => {
  const kind = error.code === 2002 ? 'kicked' : error.code === 2003 ? 'banned' : 'expired'
  ws.terminate(token, {
    kind,
    message: error.message,
    ban: kind === 'banned' ? error.detail as BanDetails : undefined,
  })
})
app.use(router)
app.mount('#app')
