'use client'

import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { Loader2, Trash2 } from 'lucide-react'
import { cn } from '@/lib/utils'

export interface InlineConfirmProps {
  onConfirm: () => void | Promise<void>
  disabled?: boolean
  loading?: boolean
  triggerLabel?: string
  triggerIcon?: ReactNode
  triggerAriaLabel?: string
  triggerTitle?: string
  confirmLabel?: string
  cancelLabel?: string
  compact?: boolean
  stopPropagation?: boolean
  triggerClassName?: string
  className?: string
}

/**
 * 原地轻确认组件：用于高频列表子项（如单条情报、单条 AI 优化稿）删除，
 * 点击后原地展开「确认 / 取消」小药丸，支持点击外部或按 Esc 自动收起。
 */
export function InlineConfirm({
  onConfirm,
  disabled = false,
  loading = false,
  triggerLabel,
  triggerIcon,
  triggerAriaLabel = '删除',
  triggerTitle,
  confirmLabel = '确认删除',
  cancelLabel = '取消',
  compact = false,
  stopPropagation = true,
  triggerClassName,
  className,
}: InlineConfirmProps) {
  const [armed, setArmed] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const rootRef = useRef<HTMLDivElement | null>(null)
  const triggerRef = useRef<HTMLButtonElement | null>(null)
  const cancelRef = useRef<HTMLButtonElement | null>(null)
  const restoreTriggerFocus = useRef(false)
  const busy = loading || submitting

  useLayoutEffect(() => {
    if (armed) {
      const next = cancelRef.current?.disabled ? rootRef.current : cancelRef.current
      next?.focus()
    } else if (restoreTriggerFocus.current) {
      restoreTriggerFocus.current = false
      triggerRef.current?.focus({ preventScroll: true })
    }
  }, [armed])

  useEffect(() => {
    if (!armed) return
    const handlePointerDown = (event: MouseEvent) => {
      if (busy) return
      if (rootRef.current && !rootRef.current.contains(event.target as Node)) {
        setArmed(false)
      }
    }
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || !rootRef.current?.contains(document.activeElement)) return
      event.preventDefault()
      event.stopImmediatePropagation()
      if (!busy) {
        restoreTriggerFocus.current = true
        setArmed(false)
      }
    }
    document.addEventListener('mousedown', handlePointerDown)
    window.addEventListener('keydown', handleKeyDown, true)
    return () => {
      document.removeEventListener('mousedown', handlePointerDown)
      window.removeEventListener('keydown', handleKeyDown, true)
    }
  }, [armed, busy])

  const handleConfirm = async () => {
    if (busy || disabled) return
    const focusWasInside = rootRef.current?.contains(document.activeElement)
    try {
      setSubmitting(true)
      await onConfirm()
      restoreTriggerFocus.current = Boolean(focusWasInside && (
        document.activeElement === document.body || rootRef.current?.contains(document.activeElement)
      ))
      setArmed(false)
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div
      ref={rootRef}
      tabIndex={-1}
      className={cn('inline-flex items-center', className)}
      onClick={(e) => {
        if (stopPropagation) e.stopPropagation()
      }}
    >
      {armed ? (
        <div
          role="group"
          aria-label={triggerAriaLabel}
          className={cn(
            'inline-flex items-center gap-1 rounded-lg border border-destructive/25 bg-destructive/[0.06] dark:border-rose-500/30 dark:bg-rose-500/12 p-0.5 animate-in fade-in zoom-in-95 duration-150',
            compact ? 'text-[10.5px]' : 'text-[11px]'
          )}
        >
          <button
            type="button"
            disabled={busy || disabled}
            onClick={() => void handleConfirm()}
            className={cn(
              'inline-flex items-center gap-1 rounded-md bg-destructive hover:bg-destructive/90 dark:bg-rose-600 dark:hover:bg-rose-500 text-destructive-foreground dark:text-white font-medium transition-colors disabled:opacity-50',
              compact ? 'px-1.5 py-0.5' : 'px-2 py-0.5'
            )}
          >
            {busy && <Loader2 className="h-2.5 w-2.5 animate-spin" />}
            <span>{busy ? '删除中' : confirmLabel}</span>
          </button>
          <button
            ref={cancelRef}
            type="button"
            disabled={busy}
            onClick={() => {
              restoreTriggerFocus.current = true
              setArmed(false)
            }}
            className={cn(
              'rounded-md text-muted-foreground hover:text-foreground hover:bg-black/5 dark:hover:bg-white/10 transition-colors disabled:opacity-40',
              compact ? 'px-1 py-0.5' : 'px-1.5 py-0.5'
            )}
          >
            {cancelLabel}
          </button>
        </div>
      ) : (
        <button
          ref={triggerRef}
          type="button"
          disabled={busy || disabled}
          aria-label={triggerAriaLabel}
          title={triggerTitle}
          onClick={() => setArmed(true)}
          className={cn(
            'inline-flex items-center gap-0.5 rounded-md text-muted-foreground hover:text-destructive dark:hover:text-rose-400 transition-colors disabled:opacity-40',
            triggerLabel ? 'px-1 py-0.5' : 'p-1 hover:bg-destructive/10 dark:hover:bg-rose-500/10',
            triggerClassName
          )}
        >
          {triggerIcon ?? <Trash2 className={compact ? 'h-2.5 w-2.5' : 'h-3.5 w-3.5'} />}
          {triggerLabel && <span>{triggerLabel}</span>}
        </button>
      )}
    </div>
  )
}

export default InlineConfirm
