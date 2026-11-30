"use client"

import { createContext, useCallback, useContext, useEffect, useState } from "react"

const PRIVACY_STORAGE_KEY = "zeqi-privacy-mode-v1"

type PrivacyContextValue = {
  privacyMode: boolean
  setPrivacyMode: (next: boolean) => void
  togglePrivacyMode: () => void
}

const PrivacyContext = createContext<PrivacyContextValue>({
  privacyMode: false,
  setPrivacyMode: () => {},
  togglePrivacyMode: () => {},
})

/**
 * 全局隐私演示模式（小眼睛开关）：
 * 用于面试共享屏幕、录屏或向朋友展示时一键遮蔽个人简历、期望薪资底线、谈薪复盘笔记与 API 密钥。
 */
export function PrivacyProvider({ children }: { children: React.ReactNode }) {
  const [privacyMode, setPrivacyModeState] = useState(false)

  useEffect(() => {
    try {
      const saved = window.localStorage.getItem(PRIVACY_STORAGE_KEY)
      if (saved === "1") {
        setPrivacyModeState(true)
      }
    } catch {}
  }, [])

  useEffect(() => {
    if (typeof document === "undefined") return
    document.documentElement.classList.toggle("privacy-mode", privacyMode)
  }, [privacyMode])

  const setPrivacyMode = useCallback((next: boolean) => {
    setPrivacyModeState(next)
    try {
      window.localStorage.setItem(PRIVACY_STORAGE_KEY, next ? "1" : "0")
    } catch {}
  }, [])

  const togglePrivacyMode = useCallback(() => {
    setPrivacyModeState((prev) => {
      const next = !prev
      try {
        window.localStorage.setItem(PRIVACY_STORAGE_KEY, next ? "1" : "0")
      } catch {}
      return next
    })
  }, [])

  // 全局快捷键 Alt+P 一键切换隐私模式（输入文本时不抢焦点）
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (!event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return
      if (event.key.toLowerCase() !== "p") return
      const target = event.target as HTMLElement | null
      const tag = target?.tagName?.toLowerCase()
      if (tag === "input" || tag === "textarea" || target?.isContentEditable) {
        return
      }
      event.preventDefault()
      togglePrivacyMode()
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [togglePrivacyMode])

  return (
    <PrivacyContext.Provider value={{ privacyMode, setPrivacyMode, togglePrivacyMode }}>
      {children}
    </PrivacyContext.Provider>
  )
}

export function usePrivacy() {
  return useContext(PrivacyContext)
}
