'use client'

import { useCallback, useEffect, useState } from 'react'
import { createPortal } from 'react-dom'
import Link from 'next/link'
import { Loader2, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  type DesktopCloseAction,
  getDesktopCloseBehavior,
  isDesktopClosePreferenceSaveError,
  isTauriDesktop,
  performDesktopWindowClose,
} from '@/lib/desktop-bridge'

declare global {
  interface Window {
    __zeqiRequestClosePrompt?: () => void
    __zeqiPendingClosePrompt?: boolean
  }
}

/**
 * Tauri 桌面端主窗口关闭询问弹窗：
 * 当关闭行为设为「每次询问」且用户点击窗口右上角关闭按钮时，由 Rust 宿主拦截并唤起本弹窗，
 * 让用户选择「最小化到托盘（后台运行）」或「直接退出」，支持勾选「记住我的选择」。
 */
export default function DesktopCloseGuard() {
  const [open, setOpen] = useState(false)
  const [remember, setRemember] = useState(false)
  const [submitting, setSubmitting] = useState<DesktopCloseAction | null>(null)
  const [closeError, setCloseError] = useState<'save' | 'request' | null>(null)

  useEffect(() => {
    if (!isTauriDesktop()) return

    const openPrompt = () => {
      setRemember(false)
      setSubmitting(null)
      setCloseError(null)
      setOpen(true)
    }

    window.__zeqiRequestClosePrompt = openPrompt
    if (window.__zeqiPendingClosePrompt) {
      window.__zeqiPendingClosePrompt = false
      openPrompt()
    }
    void getDesktopCloseBehavior(true).catch(() => {})

    return () => {
      if (window.__zeqiRequestClosePrompt === openPrompt) {
        delete window.__zeqiRequestClosePrompt
      }
    }
  }, [])

  const submitAction = useCallback(
    async (action: DesktopCloseAction) => {
      if (submitting) return
      if (action === 'cancel' && closeError === 'request') {
        setOpen(false)
        return
      }
      setSubmitting(action)
      setCloseError(null)
      try {
        await performDesktopWindowClose(action, action !== 'cancel' && remember)
        setOpen(false)
      } catch (error) {
        if (isDesktopClosePreferenceSaveError(error)) {
          setRemember(false)
          setCloseError('save')
        } else {
          setCloseError('request')
        }
      } finally {
        setSubmitting(null)
      }
    },
    [closeError, remember, submitting]
  )

  useEffect(() => {
    if (!open) return
    const prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !submitting) {
        e.preventDefault()
        void submitAction('cancel')
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => {
      document.body.style.overflow = prevOverflow
      window.removeEventListener('keydown', onKeyDown)
    }
  }, [open, submitting, submitAction])

  if (!open || typeof document === 'undefined') return null

  return createPortal(
    <div
      className="fixed inset-0 z-[10200] flex items-center justify-center bg-slate-950/45 dark:bg-black/65 backdrop-blur-[2px] p-4 animate-in fade-in duration-150"
      role="dialog"
      aria-modal="true"
      aria-labelledby="zeqi-close-dialog-title"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget && !submitting) {
          void submitAction('cancel')
        }
      }}
    >
      <div
        className="w-full max-w-[340px] rounded-xl border border-slate-200/90 dark:border-white/15 bg-white dark:bg-[#171d29] p-5 shadow-xl space-y-4 animate-in zoom-in-95 duration-150"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-center justify-between gap-2">
          <h2 id="zeqi-close-dialog-title" className="text-[15px] font-semibold text-foreground">
            关闭提示
          </h2>
          <button
            type="button"
            disabled={Boolean(submitting)}
            onClick={() => void submitAction('cancel')}
            aria-label="取消关闭"
            className="inline-flex h-6 w-6 items-center justify-center rounded-md text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground transition-colors cursor-pointer shrink-0 disabled:opacity-50"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>

        <p className="text-xs text-muted-foreground leading-5">
          收起到系统托盘可在后台继续运行。
        </p>

        {closeError && (
          <p id="zeqi-close-error" role="alert" className="text-xs leading-5 text-rose-700 dark:text-rose-300">
            {closeError === 'save'
              ? '保存设置失败，已取消勾选，可重新点击。'
              : '操作已失效，请重新点击窗口关闭按钮。'}
          </p>
        )}

        <div className="flex items-center justify-between gap-2 text-xs">
          <label className="inline-flex items-center gap-1.5 text-muted-foreground hover:text-foreground cursor-pointer select-none">
            <input
              type="checkbox"
              checked={remember}
              disabled={Boolean(submitting)}
              aria-describedby={closeError === 'save' ? 'zeqi-close-error' : undefined}
              onChange={(e) => setRemember(e.target.checked)}
              className="h-3.5 w-3.5 rounded border-slate-300 accent-primary cursor-pointer"
            />
            <span>不再提醒</span>
          </label>
          <Link
            href="/env-config?tab=appearance"
            title="在「设置 → 外观与隐私」修改关闭行为"
            onClick={() => void submitAction('cancel')}
            className="text-[11px] text-muted-foreground/75 hover:text-primary transition-colors"
          >
            设置
          </Link>
        </div>

        <div className="flex items-center justify-end gap-2 pt-0.5">
          <Button
            type="button"
            size="sm"
            variant="outline"
            disabled={Boolean(submitting)}
            onClick={() => void submitAction('exit')}
            className="h-8 rounded-lg px-3 text-xs"
          >
            {submitting === 'exit' && <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />}
            {submitting === 'exit' ? '退出中…' : '直接退出'}
          </Button>
          <Button
            type="button"
            size="sm"
            autoFocus
            disabled={Boolean(submitting)}
            onClick={() => void submitAction('tray')}
            className="h-8 rounded-lg px-3.5 text-xs"
          >
            {submitting === 'tray' && <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />}
            {submitting === 'tray' ? '收起中…' : '最小化到托盘'}
          </Button>
        </div>
      </div>
    </div>,
    document.body
  )
}
