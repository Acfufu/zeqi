'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { Check, Tag, X } from 'lucide-react'
import { API_BASE } from '@/lib/api'
import { usePrivacy } from './PrivacyProvider'

export type FeedbackActionType = 'IGNORE' | 'BLACKLIST_COMPANY'

export type FeedbackReasonCode =
  | 'SALARY_LOW'
  | 'ROLE_MISMATCH'
  | 'LOCATION_BAD'
  | 'COMPANY_RISK'
  | 'THRESHOLD_MISMATCH'
  | 'OTHER'

export interface FeedbackPromptPayload {
  platform: string
  jobId?: number | null
  jobKey?: string | null
  trackId?: number | null
  actionType: FeedbackActionType
  jobName?: string | null
  companyName?: string | null
}

const FEEDBACK_EVENT_NAME = 'zeqi:job-feedback-prompt'

const REASON_PILLS: Array<{ code: FeedbackReasonCode; shortLabel: string }> = [
  { code: 'SALARY_LOW', shortLabel: '薪资偏低' },
  { code: 'ROLE_MISMATCH', shortLabel: '方向不符' },
  { code: 'LOCATION_BAD', shortLabel: '地点/通勤' },
  { code: 'COMPANY_RISK', shortLabel: '外包/避坑' },
  { code: 'THRESHOLD_MISMATCH', shortLabel: '学历/经验门槛' },
  { code: 'OTHER', shortLabel: '其他' },
]

export function emitJobFeedbackPrompt(payload: FeedbackPromptPayload) {
  if (typeof window === 'undefined') return
  window.dispatchEvent(new CustomEvent<FeedbackPromptPayload>(FEEDBACK_EVENT_NAME, { detail: payload }))
}

export default function FeedbackReasonToast() {
  const { privacyMode } = usePrivacy()
  const [active, setActive] = useState<FeedbackPromptPayload | null>(null)
  const [submittingCode, setSubmittingCode] = useState<FeedbackReasonCode | null>(null)
  const [savedLabel, setSavedLabel] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [hovered, setHovered] = useState(false)
  const promptIdRef = useRef(0)
  const timerRef = useRef<number | null>(null)

  const clearTimer = useCallback(() => {
    if (timerRef.current != null) {
      window.clearTimeout(timerRef.current)
      timerRef.current = null
    }
  }, [])

  useEffect(() => {
    const handler = (event: Event) => {
      const custom = event as CustomEvent<FeedbackPromptPayload>
      if (!custom.detail) return
      promptIdRef.current++
      clearTimer()
      setError(null)
      setSavedLabel(null)
      setSubmittingCode(null)
      setActive(custom.detail)
    }
    window.addEventListener(FEEDBACK_EVENT_NAME, handler)
    return () => {
      window.removeEventListener(FEEDBACK_EVENT_NAME, handler)
      clearTimer()
    }
  }, [clearTimer])

  useEffect(() => {
    clearTimer()
    if (!active || submittingCode) return
    if (hovered && !savedLabel) return
    const delay = savedLabel ? 1500 : 8500
    timerRef.current = window.setTimeout(() => {
      promptIdRef.current++
      setActive(null)
      setSavedLabel(null)
      setSubmittingCode(null)
    }, delay)
    return clearTimer
  }, [active, hovered, savedLabel, submittingCode, clearTimer])

  const handleSelectReason = async (pill: { code: FeedbackReasonCode; shortLabel: string }) => {
    if (!active || submittingCode) return
    const promptId = promptIdRef.current
    setError(null)
    setSubmittingCode(pill.code)
    try {
      const res = await fetch(`${API_BASE}/api/scoring/feedback`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          platform: active.platform || 'boss',
          jobId: active.jobId ?? null,
          jobKey: active.jobKey ?? null,
          trackId: active.trackId ?? null,
          actionType: active.actionType,
          reasonCode: pill.code,
          companyName: active.companyName ?? null,
          jobName: active.jobName ?? null,
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (promptId !== promptIdRef.current) return
      if (res.ok && data.success) {
        setSavedLabel(pill.shortLabel)
      } else {
        setError('原因未保存，请再试一次。')
      }
    } catch {
      if (promptId === promptIdRef.current) setError('原因未保存，请检查后端连接。')
    } finally {
      if (promptId === promptIdRef.current) setSubmittingCode(null)
    }
  }

  if (!active) return null

  const titleSubject =
    active.actionType === 'BLACKLIST_COMPANY'
      ? active.companyName || '该公司'
      : active.jobName || active.companyName || '该岗位'

  return (
    <div
      role="status"
      aria-live="polite"
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
      className="fixed bottom-5 right-5 z-50 w-[min(410px,calc(100vw-2rem))] rounded-2xl border border-border/80 bg-card/95 p-3.5 shadow-xl backdrop-blur-md transition-all"
    >
      <div className="flex items-start justify-between gap-2">
        <div className="flex items-center gap-2 min-w-0">
          <span className="flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-primary/12 text-primary">
            {savedLabel ? <Check className="h-3.5 w-3.5" /> : <Tag className="h-3.5 w-3.5" />}
          </span>
          <div className="min-w-0">
            <div className="text-xs font-semibold text-foreground truncate">
              {savedLabel ? (
                <>已记录原因「{savedLabel}」</>
              ) : (
                <>
                  {active.actionType === 'BLACKLIST_COMPANY' ? '顺手标记拉黑原因' : '顺手标记忽略原因'}
                  {!privacyMode && titleSubject ? (
                    <span className="ml-1 font-normal text-muted-foreground privacy-mask">
                      · {titleSubject}
                    </span>
                  ) : null}
                </>
              )}
            </div>
            <div className="text-[11px] text-muted-foreground mt-0.5">
              {savedLabel
                ? '将汇总到「求职意向 → 常拒特征洞察」辅助优化筛选条件'
                : '点选 1 个标签即可，不选也会自动关闭，不打断浏览'}
            </div>
          </div>
        </div>
        <button
          type="button"
          onClick={() => {
            promptIdRef.current++
            setActive(null)
            setSavedLabel(null)
            setSubmittingCode(null)
          }}
          className="rounded-lg p-1 text-muted-foreground hover:bg-muted hover:text-foreground transition-colors"
          aria-label="关闭原因提示"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>

      {error && <p className="mt-2 text-xs text-destructive">{error}</p>}
      {!savedLabel && (
        <div className="mt-2.5 flex flex-wrap gap-1.5">
          {REASON_PILLS.map((pill) => {
            const busy = submittingCode === pill.code
            return (
              <button
                key={pill.code}
                type="button"
                disabled={submittingCode !== null}
                onClick={() => void handleSelectReason(pill)}
                className="rounded-full border border-border/80 bg-background/80 px-2.5 py-1 text-[11px] font-medium text-foreground/85 hover:border-primary/50 hover:bg-primary/8 hover:text-primary transition-colors disabled:opacity-50"
              >
                {busy ? '保存中...' : pill.shortLabel}
              </button>
            )
          })}
        </div>
      )}
    </div>
  )
}
