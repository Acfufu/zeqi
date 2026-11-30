/**
 * 后端 API 根地址 —— 全站唯一读取入口。
 *
 * 取值优先级：
 *   1. NEXT_PUBLIC_API_BASE —— 显式覆盖（前后端分离部署或临时调试）
 *   2. 浏览器同源自动推导     —— 当页面由 Spring Boot 同源托管（桌面端动态高位端口、
 *      本地 bootRun、NAS 局域网 IP 或反代域名，端口非独立前端开发服 6866）时，
 *      直接使用 window.location.origin，确保动态端口与远程访问开箱即通。
 *   3. 开发服兜底            —— 仅在独立 Next.js 开发服务器（:6866）或构建期 SSG 时，
 *      回退到 next.config.ts 注入的 API_BASE_URL（默认 http://localhost:9527）。
 */
const DEV_FRONTEND_PORT = process.env.DEV_FRONTEND_PORT || '6866'

function resolveApiBase(): string {
  const explicit = process.env.NEXT_PUBLIC_API_BASE?.trim()
  if (explicit) {
    return explicit.replace(/\/+$/, '')
  }

  if (typeof window !== 'undefined') {
    const { protocol, port, origin } = window.location
    if ((protocol === 'http:' || protocol === 'https:') && port !== DEV_FRONTEND_PORT) {
      return origin.replace(/\/+$/, '')
    }
  }

  return (process.env.API_BASE_URL || 'http://localhost:9527').replace(/\/+$/, '')
}

export const API_BASE = resolveApiBase()

/** 运行时获取后端 API 根地址（与 API_BASE 等价） */
export function getApiBase(): string {
  return resolveApiBase()
}

/** 拼接后端接口地址，path 以 / 开头，例如 apiUrl('/api/boss/config') */
export function apiUrl(path: string): string {
  return `${API_BASE}${path}`
}
