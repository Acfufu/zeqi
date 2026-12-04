import { API_BASE } from '@/lib/api'

/**
 * 优先在择栖已登录的受控浏览器（抓取浏览器）中打开招聘平台原岗页，
 * 方便用户直接带登录态查看完整岗位详情或与 HR 沟通；
 * 若后端不可达、受控浏览器无法拉起或链接不属于四大招聘平台，自动平滑回退到常规浏览器打开。
 */
export async function openInControlledBrowser(url?: string | null, platform?: string): Promise<void> {
  const trimmed = (url || '').trim()
  if (!trimmed) return

  const openFallback = () => {
    if (typeof window !== 'undefined') {
      window.open(trimmed, '_blank', 'noopener,noreferrer')
    }
  }

  try {
    const res = await fetch(`${API_BASE}/api/playwright/open-url`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: trimmed, platform }),
      signal:
        typeof AbortSignal !== 'undefined' && typeof AbortSignal.timeout === 'function'
          ? AbortSignal.timeout(15_000)
          : undefined,
    })
    if (res.ok) {
      const data = await res.json().catch(() => null)
      if (data?.success) {
        return
      }
      if (data?.fallbackToSystemBrowser) {
        openFallback()
        return
      }
    }
    openFallback()
  } catch {
    openFallback()
  }
}

/**
 * 绑定到 `<a href={url} target="_blank">` 的点击事件：
 * 普通左键点击优先走择栖受控浏览器打开；按住 Ctrl / Cmd / Shift 或中键时保留原生打开方式。
 */
export function handleControlledJobLinkClick(
  event: {
    button?: number
    ctrlKey?: boolean
    metaKey?: boolean
    shiftKey?: boolean
    altKey?: boolean
    preventDefault: () => void
    stopPropagation: () => void
  },
  url?: string | null,
  platform?: string,
  stopPropagation = false
): void {
  if (!url) return
  if (stopPropagation) {
    event.stopPropagation()
  }
  if (
    event.ctrlKey ||
    event.metaKey ||
    event.shiftKey ||
    event.altKey ||
    (event.button != null && event.button !== 0)
  ) {
    return
  }
  event.preventDefault()
  void openInControlledBrowser(url, platform)
}
