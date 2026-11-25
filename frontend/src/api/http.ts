import axios from 'axios'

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
