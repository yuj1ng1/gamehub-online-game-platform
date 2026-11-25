import type { BanDetails } from '../api/auth'
import { decodeEnvelope } from './protocol'
import type { ClientEnvelope, Downstream, WsInputs } from './protocol'

const RECONNECT_DELAYS = [1000, 2000, 3000, 5000] as const
const PING_INTERVAL = 15000
const RECEIVE_TIMEOUT = 35000

export type ConnectionStatus = 'IDLE' | 'CONNECTING' | 'ONLINE' | 'RECONNECTING' | 'ENDED'

export interface Termination {
  kind: 'kicked' | 'banned' | 'expired'
  message: string
  ban?: BanDetails
}

interface TransportEvents {
  onStatus: (status: ConnectionStatus, attempt: number) => void
  onEnvelope: (frame: Downstream) => void
  onTermination: (token: string, termination: Termination) => void
  probeSession: () => Promise<unknown>
}

/** 管理当前凭证的唯一浏览器连接，关闭回调只处理仍处于本代的 socket。 */
export class WsClient {
  private socket: WebSocket | null = null
  private token: string | null = null
  private heartbeat: number | undefined
  private retryTimer: number | undefined
  private attempts = 0
  private requestSequence = 0
  private lastReceived = 0
  private verifyingToken: string | null = null

  constructor(private readonly events: TransportEvents) {}

  start(token: string) {
    if (this.token === token) {
      return
    }
    this.stop()
    this.token = token
    this.connect(token)
  }

  stop() {
    this.dispose()
    this.events.onStatus('IDLE', 0)
  }

  send<K extends keyof WsInputs>(type: K, data: WsInputs[K]): string | null {
    if (this.socket?.readyState !== WebSocket.OPEN) {
      return null
    }

    const reqId = 'c_' + ++this.requestSequence
    const envelope: ClientEnvelope<K> = {
      v: 1,
      type,
      reqId,
      ts: Date.now(),
      data,
    }
    try {
      this.socket.send(JSON.stringify(envelope))
      return reqId
    } catch {
      return null
    }
  }

  terminate(token: string, termination: Termination, awaitCloseFrame = false) {
    if (this.token !== token) {
      return
    }
    this.dispose(awaitCloseFrame)
    this.events.onStatus('ENDED', 0)
    this.events.onTermination(token, termination)
  }

  private connect(token: string) {
    this.events.onStatus(this.attempts ? 'RECONNECTING' : 'CONNECTING', this.attempts)
    const scheme = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
    const url = scheme + '//' + window.location.host + '/ws?token=' + encodeURIComponent(token)
    const socket = new WebSocket(url)
    this.socket = socket

    socket.onopen = () => {
      if (this.socket !== socket) {
        return
      }
      this.attempts = 0
      this.lastReceived = performance.now()
      this.events.onStatus('ONLINE', 0)
      this.ping()
      this.heartbeat = window.setInterval(() => {
        if (performance.now() - this.lastReceived > RECEIVE_TIMEOUT) {
          socket.close(4000, 'HEARTBEAT_TIMEOUT')
          return
        }
        this.ping()
      }, PING_INTERVAL)
    }

    socket.onmessage = (event: MessageEvent) => {
      const frame = decodeEnvelope(event.data)
      if (this.socket !== socket || !frame) {
        return
      }
      this.lastReceived = performance.now()
      if (frame.type === 'SYS_SESSION_KICKED') {
        this.terminate(
          token,
          { kind: 'kicked', message: frame.data.reason },
          true,
        )
      } else if (frame.type === 'SYS_ACCOUNT_BANNED') {
        this.terminate(
          token,
          { kind: 'banned', message: '该账号当前处于封禁期', ban: frame.data },
          true,
        )
      } else if (frame.type === 'ERROR_ACK' && frame.code === 2001) {
        this.terminate(token, {
          kind: 'expired',
          message: frame.msg,
        })
      } else {
        this.events.onEnvelope(frame)
      }
    }

    socket.onclose = (event) => {
      if (this.socket !== socket) {
        return
      }
      this.socket = null
      window.clearInterval(this.heartbeat)
      if (event.code === 4001 || event.code === 4003) {
        this.terminate(token, event.code === 4001
          ? { kind: 'kicked', message: '账号已在其他设备登录' }
          : { kind: 'banned', message: '该账号当前处于封禁期' })
        return
      }
      this.reconnect(token)
    }
  }

  private ping() {
    this.send('PING', {})
  }

  private reconnect(token: string) {
    const delay = RECONNECT_DELAYS[Math.min(this.attempts, RECONNECT_DELAYS.length - 1)]
    this.attempts += 1
    this.events.onStatus('RECONNECTING', this.attempts)
    this.retryTimer = window.setTimeout(() => {
      if (this.token !== token) {
        return
      }
      this.verifySession(token)
      this.connect(token)
    }, delay)
  }

  private verifySession(token: string) {
    if (this.verifyingToken === token) {
      return
    }
    this.verifyingToken = token
    // 浏览器拿不到握手拒绝载荷。同源探测识别凭证问题，同时保持既定的重连间隔。
    void this.events.probeSession().catch(() => {
      // 会话类拒绝由 HTTP 拦截器处理，临时网络故障交给退避重试。
    }).finally(() => {
      if (this.verifyingToken === token) {
        this.verifyingToken = null
      }
    })
  }

  private dispose(awaitCloseFrame = false) {
    const socket = this.socket
    this.socket = null
    this.token = null
    this.attempts = 0
    window.clearInterval(this.heartbeat)
    window.clearTimeout(this.retryTimer)
    if (awaitCloseFrame && socket) {
      // 先停本地重连，由服务端送达 4001 或 4003 关闭帧。
      window.setTimeout(() => socket.close(), 2000)
    } else {
      socket?.close()
    }
  }
}
