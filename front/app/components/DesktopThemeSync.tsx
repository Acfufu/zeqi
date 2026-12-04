'use client'

import { useEffect } from 'react'
import { useTheme } from 'next-themes'

type TauriGlobal = {
  core?: {
    invoke?: (cmd: string, args?: Record<string, unknown>) => Promise<unknown>
  }
}

type AppThemeId = 'celadon' | 'whale' | 'light' | 'dark'

const THEME_TITLEBAR_COLORS: Record<AppThemeId, string> = {
  celadon: '#EBF0EC',
  whale: '#EBF2FA',
  light: '#E9EEF5',
  dark: '#080B11',
}

/**
 * 窗口标题栏皮肤同步器（双端通用）：
 * 1. 更新 <meta name="theme-color">，让 Chrome/Edge --app= 独立应用窗与 PWA 标题栏实时随皮肤变色；
 * 2. 若运行在 Tauri 桌面壳内，同步通知宿主更新 Windows 11 DWM 原生标题栏配色。
 */
export default function DesktopThemeSync() {
  const { theme } = useTheme()

  useEffect(() => {
    if (typeof window === 'undefined' || typeof document === 'undefined') return

    const resolved: AppThemeId =
      theme === 'dark' || theme === 'light' || theme === 'celadon' || theme === 'whale'
        ? theme
        : document.documentElement.classList.contains('dark')
        ? 'dark'
        : document.documentElement.classList.contains('whale')
        ? 'whale'
        : document.documentElement.classList.contains('light')
        ? 'light'
        : 'celadon'

    const color = THEME_TITLEBAR_COLORS[resolved]
    let meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')
    if (!meta) {
      meta = document.createElement('meta')
      meta.name = 'theme-color'
      document.head.appendChild(meta)
    }
    meta.setAttribute('content', color)

    const invoke = (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__?.core?.invoke
    if (typeof invoke === 'function') {
      void invoke('set_window_theme', { theme: resolved }).catch(() => {})
    }
  }, [theme])

  return null
}
