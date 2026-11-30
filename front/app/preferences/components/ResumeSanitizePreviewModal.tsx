'use client'

import { useEffect, useState } from 'react'
import { createPortal } from 'react-dom'
import { Check, Copy, Loader2, ShieldCheck, X } from 'lucide-react'
import { API_BASE } from '@/lib/api'
import { SanitizeSummary } from './resume-types'

export type SanitizePreviewTarget =
  | { mode: 'resume'; resumeId: number; title?: string }
  | { mode: 'text'; text: string }

type Props = {
  open: boolean
  target: SanitizePreviewTarget | null
  onClose: () => void
}

export default function ResumeSanitizePreviewModal({ open, target, onClose }: Props) {
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [sanitizedText, setSanitizedText] = useState('')
  const [summary, setSummary] = useState<SanitizeSummary | null>(null)
  const [copied, setCopied] = useState(false)

  useEffect(() => {
    if (!open || !target) return
    let cancelled = false
    const run = async () => {
      setLoading(true)
      setError(null)
      try {
        let res: Response
        if (target.mode === 'resume') {
          res = await fetch(`${API_BASE}/api/resumes/${target.resumeId}`)
        } else {
          res = await fetch(`${API_BASE}/api/resumes/preview-sanitize`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ text: target.text }),
          })
        }
        const data = await res.json().catch(() => ({}))
        if (cancelled) return
        if (!res.ok || !data.success) {
          setError(data.message || '加载脱敏预览失败')
          return
        }
        setSanitizedText(data.sanitizedText || '')
        setSummary(data.sanitizeSummary || null)
      } catch {
        if (!cancelled) setError('无法连接到后端服务获取脱敏预览')
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    run()
    return () => {
      cancelled = true
    }
  }, [open, target])

  useEffect(() => {
    if (!open) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    const prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    window.addEventListener('keydown', onKeyDown)
    return () => {
      document.body.style.overflow = prevOverflow
      window.removeEventListener('keydown', onKeyDown)
    }
  }, [open, onClose])

  if (!open || !target || typeof document === 'undefined') return null

  const handleCopy = async () => {
    if (!sanitizedText) return
    try {
      await navigator.clipboard.writeText(sanitizedText)
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    } catch {
      // ignore clipboard errors
    }
  }

  const statChips = summary
    ? [
        { label: '手机号/电话', count: summary.phoneCount },
        { label: '邮箱', count: summary.emailCount },
        { label: '证件号', count: summary.idCardCount },
        { label: '微信/QQ', count: summary.messagingCount },
        { label: '详细住址', count: summary.addressCount },
        { label: '姓名/个人资料', count: summary.personalInfoCount },
      ].filter((item) => item.count > 0)
    : []

  return createPortal(
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center p-4 sm:p-6"
      role="dialog"
      aria-modal="true"
      aria-labelledby="zeqi-sanitize-preview-title"
    >
      <div
        className="absolute inset-0 bg-slate-950/45 dark:bg-black/65 backdrop-blur-[2px]"
        onClick={onClose}
      />

      <div className="celadon-corners relative z-10 flex max-h-[84vh] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-[#d7e0ec] dark:border-white/[0.12] bg-white dark:bg-[#141a26] shadow-2xl">
        <div className="flex items-start justify-between gap-3 border-b border-slate-200/80 dark:border-white/10 bg-[#fafbfd] dark:bg-[#0e131d] px-5 py-4">
          <div className="min-w-0 space-y-1">
            <div className="flex items-center gap-2">
              <ShieldCheck className="h-4 w-4 text-teal-600 dark:text-teal-400 shrink-0" />
              <h2
                id="zeqi-sanitize-preview-title"
                className="text-base font-bold text-slate-900 dark:text-white"
              >
                AI 实际可见内容（本地脱敏核查）
              </h2>
            </div>
            <p className="text-xs text-muted-foreground">
              {target.mode === 'resume' && target.title ? (
                <>
                  简历档案：<span className="font-medium text-foreground privacy-mask-strong">{target.title}</span> ·{' '}
                </>
              ) : (
                '当前表单简历正文 · '
              )}
              外发给外部大模型前，本机自动剥离姓名、手机号、邮箱、证件号、微信/QQ、住址与出生/籍贯信息
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="关闭脱敏预览"
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-slate-400 hover:bg-slate-200/70 dark:hover:bg-white/10 hover:text-slate-700 dark:hover:text-slate-200 transition-colors"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3">
          {loading ? (
            <div className="flex items-center justify-center gap-2 py-12 text-xs text-muted-foreground">
              <Loader2 className="h-4 w-4 animate-spin text-emerald-600" />
              正在生成本地脱敏预览...
            </div>
          ) : error ? (
            <div className="rounded-xl border border-red-500/35 bg-red-500/10 px-4 py-3 text-xs text-red-700 dark:text-red-300">
              {error}
            </div>
          ) : (
            <>
              <div className="flex flex-wrap items-center gap-1.5 rounded-xl border border-teal-500/25 bg-teal-500/[0.06] px-3.5 py-2.5 text-xs">
                <span className="font-semibold text-teal-800 dark:text-teal-200">
                  本次共自动脱敏 {summary?.totalMasked ?? 0} 处敏感信息
                </span>
                {statChips.length > 0 ? (
                  statChips.map((chip) => (
                    <span
                      key={chip.label}
                      className="rounded-full border border-teal-500/25 bg-white/80 dark:bg-white/10 px-2 py-0.5 text-[11px] text-teal-800 dark:text-teal-200"
                    >
                      {chip.label} × {chip.count}
                    </span>
                  ))
                ) : (
                  <span className="text-muted-foreground">（未检测到待脱敏的联系方式或证件号）</span>
                )}
              </div>

              {sanitizedText.trim() ? (
                <div className="rounded-xl border border-slate-200/90 dark:border-white/10 bg-slate-50/70 dark:bg-black/25 p-4 text-xs leading-relaxed text-slate-700 dark:text-slate-300 whitespace-pre-wrap font-mono privacy-mask-strong">
                  {sanitizedText}
                </div>
              ) : (
                <div className="rounded-xl border border-dashed border-slate-200 dark:border-white/15 py-10 text-center text-xs text-muted-foreground">
                  当前还没有简历正文内容，请先上传简历或填写个人经历
                </div>
              )}
            </>
          )}
        </div>

        <div className="flex items-center justify-between gap-2 border-t border-slate-200/80 dark:border-white/10 bg-[#fafbfd] dark:bg-[#0e131d] px-5 py-3 text-xs text-muted-foreground">
          <span className="tabular-nums">脱敏后字符数：{sanitizedText.length} 字</span>
          <div className="flex items-center gap-2">
            {sanitizedText.trim() && (
              <button
                type="button"
                onClick={handleCopy}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 px-2.5 py-1 text-xs font-medium text-foreground hover:bg-slate-100 dark:hover:bg-white/10 transition-colors"
              >
                {copied ? (
                  <>
                    <Check className="h-3.5 w-3.5 text-emerald-500" />
                    已复制脱敏文本
                  </>
                ) : (
                  <>
                    <Copy className="h-3.5 w-3.5" />
                    复制脱敏文本
                  </>
                )}
              </button>
            )}
            <button
              type="button"
              onClick={onClose}
              className="rounded-lg bg-slate-800 dark:bg-white/15 px-3 py-1 text-xs font-medium text-white hover:opacity-90 transition-opacity"
            >
              关闭
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body
  )
}
