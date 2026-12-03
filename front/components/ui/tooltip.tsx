"use client"

import {
  useCallback,
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type ReactNode,
} from "react"
import { createPortal } from "react-dom"
import { HelpCircle } from "lucide-react"

export type TooltipSide = "top" | "bottom" | "left" | "right"

interface TooltipProps {
  content?: ReactNode
  children: ReactNode
  side?: TooltipSide
  delayMs?: number
  maxWidth?: number
  className?: string
  asBlock?: boolean
  openOnClick?: boolean
  disabled?: boolean
}

/**
 * 统一轻量级 Portal Tooltip（Linear / Vercel 深色磨砂风格）：
 * - 渲染到 document.body，彻底规避表格/卡片 overflow 裁切；
 * - 自动避让视窗边界（近顶自动翻下、近左右自动夹紧）；
 * - 默认 120ms 轻延迟，既不误闪又远快于原生 title。
 */
export function Tooltip({
  content,
  children,
  side = "top",
  delayMs = 120,
  maxWidth = 300,
  className = "",
  asBlock = false,
  openOnClick = false,
  disabled = false,
}: TooltipProps) {
  const triggerRef = useRef<HTMLElement | null>(null)
  const tipRef = useRef<HTMLDivElement | null>(null)
  const timerRef = useRef<number | null>(null)

  const [open, setOpen] = useState(false)
  const [coords, setCoords] = useState<{ top: number; left: number; ready: boolean }>({
    top: -9999,
    left: -9999,
    ready: false,
  })

  const clearTimer = useCallback(() => {
    if (timerRef.current != null) {
      window.clearTimeout(timerRef.current)
      timerRef.current = null
    }
  }, [])

  const show = useCallback(() => {
    if (!content || disabled) return
    clearTimer()
    if (delayMs <= 0) {
      setOpen(true)
    } else {
      timerRef.current = window.setTimeout(() => {
        setOpen(true)
      }, delayMs)
    }
  }, [content, delayMs, disabled, clearTimer])

  const hide = useCallback(() => {
    clearTimer()
    setOpen(false)
    setCoords((prev) => (prev.ready ? { ...prev, ready: false } : prev))
  }, [clearTimer])

  const showImmediately = useCallback(() => {
    clearTimer()
    setOpen(true)
  }, [clearTimer])

  const updatePosition = useCallback(() => {
    const triggerEl = triggerRef.current
    const tipEl = tipRef.current
    if (!triggerEl || !tipEl) return

    const tRect = triggerEl.getBoundingClientRect()
    const tipRect = tipEl.getBoundingClientRect()
    const gap = 8
    const pad = 12
    const vw = window.innerWidth
    const vh = window.innerHeight

    let resolvedSide = side
    if (side === "top" && tRect.top - tipRect.height - gap < pad && vh - tRect.bottom > tRect.top) {
      resolvedSide = "bottom"
    } else if (side === "bottom" && tRect.bottom + tipRect.height + gap > vh - pad && tRect.top > vh - tRect.bottom) {
      resolvedSide = "top"
    } else if (side === "left" && tRect.left - tipRect.width - gap < pad) {
      resolvedSide = "right"
    } else if (side === "right" && tRect.right + tipRect.width + gap > vw - pad) {
      resolvedSide = "left"
    }

    let top = 0
    let left = 0
    if (resolvedSide === "top") {
      top = tRect.top - tipRect.height - gap
      left = tRect.left + tRect.width / 2 - tipRect.width / 2
    } else if (resolvedSide === "bottom") {
      top = tRect.bottom + gap
      left = tRect.left + tRect.width / 2 - tipRect.width / 2
    } else if (resolvedSide === "left") {
      top = tRect.top + tRect.height / 2 - tipRect.height / 2
      left = tRect.left - tipRect.width - gap
    } else {
      top = tRect.top + tRect.height / 2 - tipRect.height / 2
      left = tRect.right + gap
    }

    left = Math.max(pad, Math.min(vw - tipRect.width - pad, left))
    top = Math.max(pad, Math.min(vh - tipRect.height - pad, top))
    setCoords({ top, left, ready: true })
  }, [side])

  useLayoutEffect(() => {
    if (!open) return
    updatePosition()
  }, [open, content, updatePosition])

  useEffect(() => {
    if (!open) return
    const handleScrollOrResize = () => hide()
    const handleKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") hide()
    }
    const handleOutsideClick = (e: PointerEvent) => {
      if (e.target instanceof Node && !triggerRef.current?.contains(e.target)) hide()
    }
    window.addEventListener("scroll", handleScrollOrResize, true)
    window.addEventListener("resize", handleScrollOrResize)
    if (openOnClick) document.addEventListener("pointerdown", handleOutsideClick)
    document.addEventListener("keydown", handleKey)
    return () => {
      window.removeEventListener("scroll", handleScrollOrResize, true)
      window.removeEventListener("resize", handleScrollOrResize)
      if (openOnClick) document.removeEventListener("pointerdown", handleOutsideClick)
      document.removeEventListener("keydown", handleKey)
    }
  }, [open, hide, openOnClick])

  useEffect(() => () => clearTimer(), [clearTimer])
  useEffect(() => {
    if (disabled) hide()
  }, [disabled, hide])

  if (!content) {
    return <>{children}</>
  }

  const Tag = asBlock ? "div" : "span"

  return (
    <>
      <Tag
        ref={(node: HTMLElement | null) => {
          triggerRef.current = node
        }}
        onMouseEnter={show}
        onMouseLeave={hide}
        onFocus={show}
        onBlur={hide}
        onClick={openOnClick && !disabled ? (event) => {
          event.stopPropagation()
          showImmediately()
        } : undefined}
        className={asBlock ? className : `inline-flex min-w-0 items-center ${className}`}
      >
        {children}
      </Tag>
      {open && !disabled &&
        typeof document !== "undefined" &&
        createPortal(
          <div
            ref={tipRef}
            role="tooltip"
            aria-hidden={openOnClick || undefined}
            style={{
              top: `${coords.top}px`,
              left: `${coords.left}px`,
              maxWidth: `${maxWidth}px`,
              opacity: coords.ready ? 1 : 0,
            }}
            className="pointer-events-none fixed z-[99999] rounded-lg border border-slate-700/80 dark:border-white/15 bg-slate-900/95 dark:bg-slate-800/98 px-2.5 py-2 text-left text-[11.5px] font-normal leading-5 text-slate-50 shadow-xl backdrop-blur-sm transition-opacity duration-100 whitespace-normal break-words"
          >
            {content}
          </div>,
          document.body
        )}
    </>
  )
}

/**
 * 轻量问号说明图标（放在表单 Label / 卡片标题旁，平时低干扰、悬停或点击展示完整说明）。
 */
export function InfoTip({
  content,
  label = "查看说明",
  side = "top",
  maxWidth = 300,
  className = "",
}: {
  content?: ReactNode
  label?: string
  side?: TooltipSide
  maxWidth?: number
  className?: string
}) {
  const descriptionId = useId()
  if (!content) return null
  return (
    <Tooltip content={content} side={side} maxWidth={maxWidth} delayMs={90} openOnClick>
      <button
        type="button"
        aria-label={label}
        aria-describedby={descriptionId}
        className={`inline-flex h-4 w-4 shrink-0 items-center justify-center rounded-full text-slate-400 hover:text-slate-600 dark:text-slate-500 dark:hover:text-slate-200 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary/40 transition-colors cursor-help ${className}`}
      >
        <HelpCircle aria-hidden="true" className="h-3.5 w-3.5" />
      </button>
      <span id={descriptionId} hidden>{content}</span>
    </Tooltip>
  )
}
