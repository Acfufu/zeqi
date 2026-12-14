'use client'

import { useId, useLayoutEffect, useRef, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import {
  AlertTriangle,
  CheckCircle2,
  Info,
  Loader2,
  Trash2,
  X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { cn } from '@/lib/utils'

export type ConfirmDialogTone = 'danger' | 'warning' | 'success' | 'info' | 'default'

export interface ConfirmDialogProps {
  open: boolean
  onClose: () => void
  onConfirm?: () => void | Promise<void>
  tone?: ConfirmDialogTone
  icon?: ReactNode
  title: string
  subtitle?: string
  description?: ReactNode
  note?: ReactNode
  children?: ReactNode
  confirmLabel?: string
  cancelLabel?: string
  loading?: boolean
  loadingLabel?: string
  confirmDisabled?: boolean
  hideCancel?: boolean
  defaultFocus?: 'confirm' | 'cancel'
  privacyMaskTitle?: boolean
  privacyMaskSubtitle?: boolean
  maxWidthClassName?: string
}

const TONE_STYLES: Record<
  ConfirmDialogTone,
  {
    badge: string
    button: string
  }
> = {
  danger: {
    badge:
      'border-destructive/20 bg-destructive/10 text-destructive dark:border-rose-500/25 dark:bg-rose-500/15 dark:text-rose-400',
    button:
      'bg-destructive hover:bg-destructive/90 text-destructive-foreground dark:bg-rose-600 dark:hover:bg-rose-500 dark:text-white',
  },
  warning: {
    badge:
      'border-amber-500/25 bg-amber-500/12 text-amber-700 dark:border-amber-500/25 dark:bg-amber-500/15 dark:text-amber-300',
    button:
      'bg-amber-600 hover:bg-amber-700 text-white dark:bg-amber-600 dark:hover:bg-amber-500',
  },
  success: {
    badge:
      'border-emerald-500/25 bg-emerald-500/12 text-emerald-700 dark:border-emerald-500/25 dark:bg-emerald-500/15 dark:text-emerald-300',
    button:
      'bg-primary hover:bg-primary/90 text-primary-foreground',
  },
  info: {
    badge:
      'border-primary/20 bg-primary/10 text-primary dark:border-primary/25 dark:bg-primary/15',
    button:
      'bg-primary hover:bg-primary/90 text-primary-foreground',
  },
  default: {
    badge:
      'border-slate-200 bg-slate-100 text-slate-700 dark:border-white/15 dark:bg-white/10 dark:text-slate-200',
    button:
      'bg-primary hover:bg-primary/90 text-primary-foreground',
  },
}

function renderDefaultIcon(tone: ConfirmDialogTone) {
  switch (tone) {
    case 'danger':
      return <Trash2 className="h-[18px] w-[18px]" />
    case 'warning':
      return <AlertTriangle className="h-[18px] w-[18px]" />
    case 'success':
      return <CheckCircle2 className="h-[18px] w-[18px]" />
    default:
      return <Info className="h-[18px] w-[18px]" />
  }
}

const openDialogs: HTMLDivElement[] = []
const tabStopSelector = 'a[href], button, input, select, textarea, [tabindex], [contenteditable="true"]'

function getTabStops(dialog: HTMLDivElement) {
  return [...dialog.querySelectorAll<HTMLElement>(tabStopSelector)].filter((element) =>
    element.tabIndex >= 0 && !element.matches(':disabled') && element.getClientRects().length > 0
  )
}

export function ConfirmDialog({
  open,
  onClose,
  onConfirm,
  tone = 'default',
  icon,
  title,
  subtitle,
  description,
  note,
  children,
  confirmLabel,
  cancelLabel = '取消',
  loading = false,
  loadingLabel = '处理中...',
  confirmDisabled = false,
  hideCancel,
  defaultFocus,
  privacyMaskTitle = false,
  privacyMaskSubtitle = false,
  maxWidthClassName = 'max-w-[380px]',
}: ConfirmDialogProps) {
  const dialogId = useId()
  const titleId = useId()
  const descId = useId()
  const dialogRef = useRef<HTMLDivElement | null>(null)
  const cancelBtnRef = useRef<HTMLButtonElement | null>(null)
  const confirmBtnRef = useRef<HTMLButtonElement | null>(null)

  const isNoticeOnly = hideCancel ?? !onConfirm
  const resolvedConfirmLabel = confirmLabel ?? (isNoticeOnly ? '知道了' : '确认')
  const toneStyle = TONE_STYLES[tone]
  const dialogOptions = useRef({ defaultFocus, isNoticeOnly, loading, onClose, tone })

  useLayoutEffect(() => {
    dialogOptions.current = { defaultFocus, isNoticeOnly, loading, onClose, tone }
  }, [defaultFocus, isNoticeOnly, loading, onClose, tone])

  useLayoutEffect(() => {
    const dialog = dialogRef.current
    if (!open || !dialog) return

    const previousFocus = document.activeElement
    openDialogs.push(dialog)
    window.dispatchEvent(new CustomEvent('zeqi:confirm-dialog-opened', { detail: { dialogId } }))
    const isTopmost = () => openDialogs.at(-1) === dialog
    const focusDefault = () => {
      const { defaultFocus, isNoticeOnly, tone } = dialogOptions.current
      const preferCancel = !isNoticeOnly && (defaultFocus ? defaultFocus === 'cancel' : tone === 'danger' || tone === 'warning')
      const preferred = preferCancel ? cancelBtnRef.current : confirmBtnRef.current
      const tabStops = getTabStops(dialog)
      const next = preferred && tabStops.includes(preferred) ? preferred : tabStops[0] ?? dialog
      next.focus()
    }

    const isOwnSelectPortal = (node: Node | null) =>
      node instanceof Element &&
      node.closest('[data-select-portal]')?.getAttribute('data-select-portal-owner') === dialogId

    const hasOwnOpenSelect = () =>
      Array.from(document.querySelectorAll('[data-select-portal]')).some(
        (el) => el.getAttribute('data-select-portal-owner') === dialogId
      )

    const handleKeyDown = (event: KeyboardEvent) => {
      if (!isTopmost()) return
      if (event.repeat && (event.key === 'Enter' || event.key === ' ')
          && event.target instanceof HTMLElement && event.target.closest('button')) {
        event.preventDefault()
        event.stopImmediatePropagation()
        return
      }
      if (event.key === 'Escape') {
        if (hasOwnOpenSelect()) return
        event.preventDefault()
        event.stopImmediatePropagation()
        if (!dialogOptions.current.loading) dialogOptions.current.onClose()
      } else if (event.key === 'Tab' && !event.altKey && !event.ctrlKey && !event.metaKey) {
        if (isOwnSelectPortal(document.activeElement)) return
        event.preventDefault()
        event.stopImmediatePropagation()
        const tabStops = getTabStops(dialog)
        const index = tabStops.findIndex((element) => element === document.activeElement)
        let nextIndex = index + (event.shiftKey ? -1 : 1)
        if (nextIndex < 0) nextIndex = tabStops.length - 1
        if (nextIndex >= tabStops.length) nextIndex = 0
        const next = tabStops[nextIndex] ?? dialog
        next.focus()
      } else if (event.key.startsWith('Arrow')) {
        const activeElement = document.activeElement
        if (
          activeElement instanceof HTMLElement &&
          (isOwnSelectPortal(activeElement) ||
            (dialog.contains(activeElement) && activeElement.matches('[role="combobox"], [role="option"]')))
        ) {
          return
        }
        event.stopImmediatePropagation()
        const isEditing = activeElement instanceof HTMLElement && dialog.contains(activeElement)
          && (activeElement.matches('input, textarea, select') || activeElement.isContentEditable)
        if (!isEditing) event.preventDefault()
      }
    }

    const handleFocusIn = (event: FocusEvent) => {
      if (
        isTopmost() &&
        event.target instanceof Node &&
        !dialog.contains(event.target) &&
        !isOwnSelectPortal(event.target)
      ) {
        focusDefault()
      }
    }

    window.addEventListener('keydown', handleKeyDown, true)
    document.addEventListener('focusin', handleFocusIn)
    focusDefault()

    return () => {
      window.removeEventListener('keydown', handleKeyDown, true)
      document.removeEventListener('focusin', handleFocusIn)
      const wasTopmost = isTopmost()
      openDialogs.splice(openDialogs.lastIndexOf(dialog), 1)
      if (!wasTopmost) return

      const remainingDialog = openDialogs.at(-1)
      if (previousFocus instanceof HTMLElement && previousFocus.isConnected
          && !previousFocus.matches(':disabled') && (!remainingDialog || remainingDialog.contains(previousFocus))) {
        previousFocus.focus({ preventScroll: true })
      } else {
        remainingDialog?.focus({ preventScroll: true })
      }
    }
  }, [open])

  if (!open || typeof document === 'undefined') return null

  const handlePrimaryClick = () => {
    if (loading || confirmDisabled) return
    if (onConfirm) {
      void onConfirm()
    } else {
      onClose()
    }
  }

  return createPortal(
    <div
      ref={dialogRef}
      data-confirm-dialog=""
      data-confirm-dialog-id={dialogId}
      tabIndex={-1}
      className="fixed inset-0 z-[10000] flex items-center justify-center bg-slate-950/45 dark:bg-black/65 backdrop-blur-[2px] p-4 animate-in fade-in duration-150"
      role="dialog"
      aria-modal="true"
      aria-labelledby={titleId}
      aria-describedby={description ? descId : undefined}
      onMouseDown={(e) => {
        if (e.target === e.currentTarget && !loading) {
          onClose()
        }
      }}
    >
      <div
        className={cn(
          'celadon-corners relative w-full overflow-hidden rounded-2xl border border-[#d7e0ec] dark:border-white/[0.12] bg-white dark:bg-[#171d29] shadow-2xl animate-in zoom-in-95 duration-150',
          maxWidthClassName
        )}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="px-5 pt-4 pb-4">
          <div className="flex items-start gap-3">
            <div
              className={cn(
                'mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-xl border',
                toneStyle.badge
              )}
              aria-hidden="true"
            >
              {icon ?? renderDefaultIcon(tone)}
            </div>

            <div className="min-w-0 flex-1">
              <h3
                id={titleId}
                className={cn(
                  'celadon-serif text-[14.5px] font-semibold leading-snug text-foreground break-words',
                  privacyMaskTitle && 'privacy-mask'
                )}
              >
                {title}
              </h3>
              {subtitle && (
                <p
                  className={cn(
                    'mt-0.5 text-[11.5px] text-muted-foreground/90 truncate',
                    (privacyMaskSubtitle || privacyMaskTitle) && 'privacy-mask'
                  )}
                >
                  {subtitle}
                </p>
              )}
              {description && (
                <div
                  id={descId}
                  className="mt-1.5 text-xs leading-5 text-muted-foreground break-words"
                >
                  {description}
                </div>
              )}
              {note && (
                <p className="mt-1.5 text-[11px] leading-4 text-muted-foreground/80 break-words">
                  {note}
                </p>
              )}
            </div>

            <button
              type="button"
              disabled={loading}
              onClick={onClose}
              aria-label="关闭弹窗"
              className="-mr-1 -mt-0.5 inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground transition-colors disabled:opacity-40"
            >
              <X className="h-4 w-4" />
            </button>
          </div>

          {children && <div className="mt-3 pl-11">{children}</div>}
        </div>

        <div className="flex items-center justify-end gap-2 border-t border-slate-100 dark:border-white/[0.08] bg-slate-50/75 dark:bg-white/[0.02] px-5 py-2.5">
          {!isNoticeOnly && (
            <Button
              ref={cancelBtnRef}
              type="button"
              size="sm"
              variant="outline"
              disabled={loading}
              onClick={onClose}
              className="h-8 rounded-lg px-3.5 text-xs"
            >
              {cancelLabel}
            </Button>
          )}
          <Button
            ref={confirmBtnRef}
            type="button"
            size="sm"
            disabled={loading || confirmDisabled}
            onClick={handlePrimaryClick}
            className={cn('h-8 rounded-lg px-4 text-xs font-medium shadow-xs', toneStyle.button)}
          >
            {loading ? (
              <>
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
                <span>{loadingLabel}</span>
              </>
            ) : (
              resolvedConfirmLabel
            )}
          </Button>
        </div>
      </div>
    </div>,
    document.body
  )
}

export default ConfirmDialog
