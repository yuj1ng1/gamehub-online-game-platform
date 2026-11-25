import axios from 'axios'
import type { AxiosRequestConfig } from 'axios'

/**
 * 第 01 册约定的 REST 响应信封，timestamp 为服务端 Unix 毫秒时间戳。
 */
export interface ApiResponse<T> {
  code: number
  message: string
  data: T | null
  timestamp: number
}

/**
 * 供各领域接口复用的同源客户端。调用方传入相对 /api 的路径。
 */
export const http = axios.create({
  baseURL: '/api',
  allowAbsoluteUrls: false,
  timeout: 10000,
  headers: {
    Accept: 'application/json',
  },
})

/** 统一将 REST 业务拒绝和传输故障转换为可展示的错误。 */
export class ApiError extends Error {
  constructor(
    message: string,
    readonly code: number | null,
    readonly status: number | null,
    readonly detail: unknown,
  ) {
    super(message)
  }
}

let readAccessToken = (): string | null => null
let sessionRejected = (_token: string, _error: ApiError): void => undefined
const publicEndpoints = new Set(['/auth/guest', '/auth/register', '/auth/login'])

export function bindHttpSession(
  token: () => string | null,
  rejected: (token: string, error: ApiError) => void,
) {
  readAccessToken = token
  sessionRejected = rejected
}

http.interceptors.request.use((config) => {
  const token = readAccessToken()
  if (token && !publicEndpoints.has(config.url ?? '')) {
    config.headers.set('Authorization', 'Bearer ' + token)
  }
  return config
})

http.interceptors.response.use(undefined, (failure: unknown) => {
  if (!axios.isAxiosError<ApiResponse<unknown>>(failure)) {
    throw failure
  }

  const response = failure.response
  const envelope = response?.data
  const error = new ApiError(
    typeof envelope?.message === 'string' ? envelope.message : '网络请求失败，请稍后重试',
    typeof envelope?.code === 'number' ? envelope.code : null,
    response?.status ?? null,
    envelope?.data,
  )
  const authorization = failure.config?.headers.get('Authorization')
  if (typeof authorization === 'string' && [2001, 2002, 2003].includes(error.code ?? 0)) {
    sessionRejected(authorization.slice('Bearer '.length), error)
  }
  throw error
})

export async function requestData<T>(config: AxiosRequestConfig): Promise<T> {
  const { data } = await http.request<ApiResponse<T>>(config)
  if (!data || data.code !== 0) {
    throw new ApiError(
      data?.message ?? '服务响应格式有误',
      data?.code ?? null,
      null,
      data?.data,
    )
  }
  return data.data as T
}

export function errorMessage(error: unknown) {
  return error instanceof ApiError ? error.message : '请求失败，请稍后重试'
}
