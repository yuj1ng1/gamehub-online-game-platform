import { defineStore } from 'pinia'
import { ref, shallowRef } from 'vue'

import type { Downstream, WsInputs } from '../ws/protocol'
import { WsClient } from '../ws/wsClient'
import type { ConnectionStatus, Termination } from '../ws/wsClient'

/** 管理应用级 WS 连接及服务端时钟偏移，房间与认证使用同一个 transport。 */
export const useWsStore = defineStore('ws', () => {
  const status = ref<ConnectionStatus>('IDLE')
  const attempt = ref(0)
  const interruptedAt = ref<number | null>(null)
  const clockOffsetMs = ref(0)
  const termination = shallowRef<{ token: string; detail: Termination } | null>(null)
  const listeners = new Set<(frame: Downstream) => void>()
  let probe: () => Promise<unknown> = () => Promise.resolve()

  const client = new WsClient({
    onStatus(next, count) {
      status.value = next
      attempt.value = count
      interruptedAt.value = next === 'RECONNECTING'
        ? interruptedAt.value ?? Date.now()
        : null
    },
    onEnvelope(frame) {
      if (
        frame.type === 'PONG'
        || frame.type === 'ROOM_SNAPSHOT'
        || frame.type === 'GAME_SNAPSHOT'
        || frame.type === 'SOCIAL_ROOM_INVITE'
      ) {
        clockOffsetMs.value = frame.serverTs - Date.now()
      }
      listeners.forEach((listener) => listener(frame))
    },
    onTermination(token, detail) {
      termination.value = { token, detail }
    },
    probeSession: () => probe(),
  })

  function start(token: string, verify: () => Promise<unknown>) {
    probe = verify
    termination.value = null
    client.start(token)
  }

  function subscribe(listener: (frame: Downstream) => void) {
    listeners.add(listener)
    return () => listeners.delete(listener)
  }

  function send<K extends keyof WsInputs>(type: K, data: WsInputs[K]) {
    return client.send(type, data)
  }

  return {
    status,
    attempt,
    interruptedAt,
    clockOffsetMs,
    termination,
    start,
    subscribe,
    send,
    stop: () => client.stop(),
    terminate: (token: string, detail: Termination) => client.terminate(token, detail),
  }
})
