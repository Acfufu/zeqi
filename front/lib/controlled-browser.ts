import { API_BASE } from '@/lib/api'

const FALLBACK_NOTICE_ID = 'controlled-browser-fallback'

function showBrowserLink(url: string) {
  document.getElementById(FALLBACK_NOTICE_ID)?.remove()
  const notice = document.createElement('aside')
  notice.id = FALLBACK_NOTICE_ID
  notice.setAttribute('aria-label', '打开原页')
  notice.className = 'fixed inset-x-4 bottom-4 z-[100000] flex flex-wrap items-center gap-x-3 gap-y-1 rounded-xl border border-border bg-popover px-4 py-2 text-sm text-popover-foreground shadow-lg sm:left-auto'

  const message = document.createElement('p')
  message.setAttribute('role', 'alert')
  message.textContent = '原页未能自动打开'

  const link = document.createElement('a')
  link.href = url
  link.target = '_blank'
  link.rel = 'noopener noreferrer'
  link.className = 'inline-flex min-h-11 items-center rounded px-1 font-semibold underline underline-offset-4 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2'
  link.textContent = '用浏览器打开'
  link.addEventListener('click', () => notice.remove())

  const close = document.createElement('button')
  close.type = 'button'
  close.className = 'min-h-11 rounded px-2 hover:bg-accent focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2'
  close.textContent = '关闭'
  close.addEventListener('click', () => notice.remove())

  notice.append(message, link, close)
  document.body.append(notice)
}

function openInSystemBrowser(url: URL) {
  if (typeof window === 'undefined') return
  // 桌面壳会接管外部 HTTP(S) 导航并交给系统浏览器。
  if ((window as Window & { isTauri?: boolean }).isTauri &&
      !['localhost', '127.0.0.1', 'tauri.localhost'].includes(url.hostname)) {
    window.location.assign(url.href)
    return
  }

  // 先取得空白页句柄。直接带 noopener 打开时，成功也会返回 null。
  const tab = window.open('about:blank', '_blank')
  if (!tab) {
    showBrowserLink(url.href)
    return
  }
  tab.opener = null
  const link = tab.document.createElement('a')
  link.href = url.href
  link.referrerPolicy = 'no-referrer'
  link.click()
}

/**
 * 优先在择栖已登录的受控浏览器（抓取浏览器）中打开招聘平台原岗页，
 * 方便用户直接带登录态查看完整岗位详情或与 HR 沟通；
 * 若后端不可达、受控浏览器无法拉起或链接不属于四大招聘平台，自动平滑回退到常规浏览器打开。
 */
export async function openInControlledBrowser(url?: string | null, platform?: string): Promise<void> {
  let target: URL
  try {
    target = new URL((url || '').trim())
  } catch {
    return
  }
  if (target.protocol !== 'https:' && target.protocol !== 'http:') return

  // 免登录公开招聘源（央国企招聘）直接交由常规系统浏览器打开官网原页，绝不启动 Playwright 受控浏览器
  if (platform === 'soe') {
    openInSystemBrowser(target)
    return
  }

  const controller = new AbortController()
  const timeout = setTimeout(() => controller.abort(), 8_000)
  try {
    const res = await fetch(`${API_BASE}/api/playwright/open-url`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ url: target.href, platform }),
      signal: controller.signal,
    })
    if (res.ok && (await res.json())?.success) return
  } catch {
    // 连接失败时使用系统浏览器。
  } finally {
    clearTimeout(timeout)
  }
  openInSystemBrowser(target)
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
