'use client'

import { useEffect, useMemo, useState } from 'react'
import { createPortal } from 'react-dom'
import {
  AlertTriangle,
  Check,
  ChevronDown,
  ChevronUp,
  Loader2,
  Save,
  ShieldCheck,
  Sparkles,
  X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  RESUME_LEVEL_LABELS,
  ResumeReviewPayload,
  diffNewItemsCaseInsensitive,
  formatParseModeLabel,
  mergeUniqueCaseInsensitive,
} from './resume-types'
import {
  JobTrack,
  getTrackColorStyle,
} from './job-track-types'

export type CurrentProfileSnapshot = {
  userDegree: string
  targetLevels: string[]
  targetRoles: string[]
  coreSkills: string[]
  bonusSkills: string[]
  homeCity: string
  resumeText: string
  greetingIntroduce: string
}

export type AppliedResumeChanges = {
  activeResumeId: number
  userDegree?: string
  targetLevels?: string[]
  targetRoles?: string[]
  coreSkills?: string[]
  bonusSkills?: string[]
  homeCity?: string
  resumeText?: string
  greetingIntroduce?: string
}

type MergeStrategy = 'merge' | 'replace'

type Props = {
  open: boolean
  payload: ResumeReviewPayload | null
  currentProfile: CurrentProfileSnapshot
  saving?: boolean
  /** 从「简历中心」打开时注入全部求职方向，支持选择回填目标方向 */
  tracks?: JobTrack[]
  selectedTrackId?: number | null
  loadingTargetTrack?: boolean
  targetLoadError?: string | null
  onSelectTrack?: (trackId: number) => void
  onRetryLoadTarget?: () => void
  /** 隐藏「仅填入表单」按钮（简历中心无本地表单上下文时仅保留立即回填保存） */
  hideFillOnly?: boolean
  onClose: () => void
  onApply: (changes: AppliedResumeChanges, saveImmediately: boolean) => Promise<void> | void
}

function computeInitialSelected(
  draft: ResumeReviewPayload['draft'],
  currentProfile: CurrentProfileSnapshot
): Record<string, boolean> {
  const nextSelected: Record<string, boolean> = {}
  if (draft.userDegree) {
    nextSelected.userDegree = draft.userDegree !== (currentProfile.userDegree || '')
  }
  if (draft.suggestedTargetLevels?.length > 0) {
    const added = diffNewItemsCaseInsensitive(currentProfile.targetLevels || [], draft.suggestedTargetLevels)
    nextSelected.targetLevels = added.length > 0 || (currentProfile.targetLevels || []).length === 0
  }
  if (draft.suggestedTargetRoles?.length > 0) {
    const added = diffNewItemsCaseInsensitive(currentProfile.targetRoles || [], draft.suggestedTargetRoles)
    nextSelected.targetRoles = added.length > 0 || (currentProfile.targetRoles || []).length === 0
  }
  if (draft.coreSkills?.length > 0) {
    const added = diffNewItemsCaseInsensitive(currentProfile.coreSkills || [], draft.coreSkills)
    nextSelected.coreSkills = added.length > 0 || (currentProfile.coreSkills || []).length === 0
  }
  if (draft.bonusSkills?.length > 0) {
    const added = diffNewItemsCaseInsensitive(currentProfile.bonusSkills || [], draft.bonusSkills)
    nextSelected.bonusSkills = added.length > 0 || (currentProfile.bonusSkills || []).length === 0
  }
  if (draft.homeCity) {
    nextSelected.homeCity = draft.homeCity !== (currentProfile.homeCity || '').trim()
  }
  if (draft.structuredMarkdown?.trim()) {
    nextSelected.resumeText = true
  }
  if (draft.summaryText?.trim()) {
    nextSelected.greetingIntroduce =
      draft.summaryText.trim() !== (currentProfile.greetingIntroduce || '').trim()
  }
  return nextSelected
}

export default function ResumeParseReviewModal({ open, payload, ...props }: Props) {
  if (!open || !payload?.draft || !payload.resume || typeof document === 'undefined') return null
  return <ResumeParseReviewForm key={`${payload.resume.id}:${payload.resume.updatedAt ?? ''}`} payload={payload} {...props} />
}

function ResumeParseReviewForm({
  payload,
  currentProfile,
  saving = false,
  tracks,
  selectedTrackId = null,
  loadingTargetTrack = false,
  targetLoadError = null,
  onSelectTrack,
  onRetryLoadTarget,
  hideFillOnly = false,
  onClose,
  onApply,
}: Omit<Props, 'open' | 'payload'> & { payload: ResumeReviewPayload }) {
  const { draft, resume, sanitizeSummary } = payload

  const [selected, setSelected] = useState<Record<string, boolean>>(() =>
    computeInitialSelected(draft, currentProfile)
  )
  const [strategies, setStrategies] = useState<Record<string, MergeStrategy>>({})
  const [expandMarkdown, setExpandMarkdown] = useState(false)

  // 切换目标求职方向或重新加载完成后，按新方向的当前配置重算默认勾选项与 Diff
  const targetTrackSyncKey = `${selectedTrackId ?? 'default'}:${loadingTargetTrack ? 'loading' : 'ready'}:${targetLoadError ?? ''}:${currentProfile.userDegree}:${currentProfile.homeCity}:${(currentProfile.targetRoles || []).join(',')}:${(currentProfile.coreSkills || []).length}`
  useEffect(() => {
    if (loadingTargetTrack || targetLoadError) return
    setSelected(computeInitialSelected(draft, currentProfile))
    setStrategies({})
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [targetTrackSyncKey])

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !saving) onClose()
    }
    const prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    window.addEventListener('keydown', onKeyDown)
    return () => {
      document.body.style.overflow = prevOverflow
      window.removeEventListener('keydown', onKeyDown)
    }
  }, [onClose, saving])

  const selectedCount = useMemo(
    () => Object.values(selected).filter(Boolean).length,
    [selected]
  )

  const toggleField = (key: string) => {
    setSelected((prev) => ({ ...prev, [key]: !prev[key] }))
  }

  const setStrategy = (key: string, mode: MergeStrategy) => {
    setStrategies((prev) => ({ ...prev, [key]: mode }))
  }

  const buildChanges = (): AppliedResumeChanges => {
    const changes: AppliedResumeChanges = {
      activeResumeId: resume.id,
    }
    if (selected.userDegree && draft.userDegree) {
      changes.userDegree = draft.userDegree
    }
    if (selected.targetLevels && draft.suggestedTargetLevels.length > 0) {
      changes.targetLevels =
        strategies.targetLevels === 'replace'
          ? [...draft.suggestedTargetLevels]
          : mergeUniqueCaseInsensitive(currentProfile.targetLevels || [], draft.suggestedTargetLevels)
    }
    if (selected.targetRoles && draft.suggestedTargetRoles.length > 0) {
      changes.targetRoles =
        strategies.targetRoles === 'replace'
          ? [...draft.suggestedTargetRoles]
          : mergeUniqueCaseInsensitive(currentProfile.targetRoles || [], draft.suggestedTargetRoles)
    }
    if (selected.coreSkills && draft.coreSkills.length > 0) {
      changes.coreSkills =
        strategies.coreSkills === 'replace'
          ? [...draft.coreSkills]
          : mergeUniqueCaseInsensitive(currentProfile.coreSkills || [], draft.coreSkills)
    }
    if (selected.bonusSkills && draft.bonusSkills.length > 0) {
      changes.bonusSkills =
        strategies.bonusSkills === 'replace'
          ? [...draft.bonusSkills]
          : mergeUniqueCaseInsensitive(currentProfile.bonusSkills || [], draft.bonusSkills)
    }
    if (selected.homeCity && draft.homeCity) {
      changes.homeCity = draft.homeCity
    }
    if (selected.resumeText && draft.structuredMarkdown?.trim()) {
      changes.resumeText = draft.structuredMarkdown.trim()
    }
    if (selected.greetingIntroduce && draft.summaryText?.trim()) {
      changes.greetingIntroduce = draft.summaryText.trim()
    }
    return changes
  }

  const renderArrayDiffRow = (opts: {
    fieldKey: string
    title: string
    existing: string[]
    incoming: string[]
    labelMapper?: (val: string) => string
  }) => {
    if (!opts.incoming || opts.incoming.length === 0) return null
    const checked = Boolean(selected[opts.fieldKey])
    const mode = strategies[opts.fieldKey] || 'merge'
    const newItems = diffNewItemsCaseInsensitive(opts.existing || [], opts.incoming)
    const fmt = opts.labelMapper || ((v: string) => v)

    return (
      <div
        className={`rounded-xl border p-3.5 transition-colors ${
          checked
            ? 'border-emerald-500/40 bg-emerald-500/[0.03]'
            : 'border-slate-200/80 dark:border-white/10 bg-slate-50/40 dark:bg-white/[0.02] opacity-75'
        }`}
      >
        <div className="flex flex-wrap items-center justify-between gap-2">
          <label className="flex items-center gap-2 cursor-pointer select-none">
            <input
              type="checkbox"
              checked={checked}
              onChange={() => toggleField(opts.fieldKey)}
              className="h-4 w-4 rounded accent-emerald-600"
            />
            <span className="text-xs font-semibold text-foreground">{opts.title}</span>
            {newItems.length > 0 ? (
              <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[10.5px] font-medium text-emerald-700 dark:text-emerald-300">
                +{newItems.length} 项新增
              </span>
            ) : (
              <span className="rounded-full bg-slate-500/12 px-2 py-0.5 text-[10.5px] text-muted-foreground">
                与当前已含项一致
              </span>
            )}
          </label>

          {checked && (
            <div className="inline-flex rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 p-0.5 text-[11px]">
              <button
                type="button"
                onClick={() => setStrategy(opts.fieldKey, 'merge')}
                className={`rounded-md px-2 py-0.5 font-medium transition-colors ${
                  mode === 'merge'
                    ? 'bg-emerald-600 text-white'
                    : 'text-muted-foreground hover:text-foreground'
                }`}
              >
                合并追加
              </button>
              <button
                type="button"
                onClick={() => setStrategy(opts.fieldKey, 'replace')}
                className={`rounded-md px-2 py-0.5 font-medium transition-colors ${
                  mode === 'replace'
                    ? 'bg-amber-600 text-white'
                    : 'text-muted-foreground hover:text-foreground'
                }`}
              >
                覆盖替换
              </button>
            </div>
          )}
        </div>

        <div className="mt-2.5 flex flex-wrap gap-1.5 privacy-mask-strong">
          {mode === 'merge' &&
            (opts.existing || []).map((item) => (
              <span
                key={`cur-${item}`}
                className="inline-flex items-center rounded-full border border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 px-2.5 py-0.5 text-[11px] text-muted-foreground"
              >
                {fmt(item)}
              </span>
            ))}
          {(mode === 'merge' ? newItems : opts.incoming).map((item) => (
            <span
              key={`new-${item}`}
              className="inline-flex items-center gap-0.5 rounded-full border border-emerald-500/35 bg-emerald-500/12 px-2.5 py-0.5 text-[11px] font-medium text-emerald-800 dark:text-emerald-200"
            >
              {mode === 'merge' && <span className="text-emerald-600 dark:text-emerald-400">+</span>}
              {fmt(item)}
            </span>
          ))}
        </div>
      </div>
    )
  }

  return createPortal(
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center p-4 sm:p-6"
      role="dialog"
      aria-modal="true"
      aria-labelledby="zeqi-resume-review-title"
    >
      <div
        className="absolute inset-0 bg-slate-950/45 dark:bg-black/65 backdrop-blur-[2px]"
        onClick={() => !saving && onClose()}
      />

      <div className="celadon-corners relative z-10 flex max-h-[88vh] w-full max-w-3xl flex-col overflow-hidden rounded-2xl border border-[#d7e0ec] dark:border-white/[0.12] bg-white dark:bg-[#141a26] shadow-2xl">
        {/* 弹窗头部 */}
        <div className="flex items-start justify-between gap-3 border-b border-slate-200/80 dark:border-white/10 bg-[#fafbfd] dark:bg-[#0e131d] px-5 py-4">
          <div className="min-w-0 space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              <Sparkles className="h-4 w-4 text-emerald-600 dark:text-emerald-400 shrink-0" />
              <h2
                id="zeqi-resume-review-title"
                className="text-base font-bold text-slate-900 dark:text-white"
              >
                核对简历识别结果并选择回填
              </h2>
              <span className="rounded-full bg-emerald-500/12 px-2 py-0.5 text-[11px] font-medium text-emerald-700 dark:text-emerald-300">
                {formatParseModeLabel(resume.parseMode, resume.extractionStatus)}
              </span>
              {sanitizeSummary && (
                <span className="inline-flex items-center gap-1 rounded-full bg-teal-500/12 px-2 py-0.5 text-[11px] font-medium text-teal-700 dark:text-teal-300">
                  <ShieldCheck className="h-3 w-3" />
                  已本地脱敏 {sanitizeSummary.totalMasked} 处隐私
                </span>
              )}
            </div>
            <p className="text-xs text-muted-foreground">
              来源文件：<span className="font-medium text-foreground privacy-mask-strong">{resume.fileName}</span>
              {draft.yearsOfExperience != null ? ` · 识别经验约 ${draft.yearsOfExperience} 年` : ''}
              {' · '}未勾选字段将完全保持你当前的填写不变
            </p>
          </div>
          <button
            type="button"
            disabled={saving}
            onClick={onClose}
            aria-label="关闭弹窗"
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-slate-400 hover:bg-slate-200/70 dark:hover:bg-white/10 hover:text-slate-700 dark:hover:text-slate-200 transition-colors"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* 目标求职方向切换栏（从「简历中心」打开且存在求职方向时展示） */}
        {tracks && tracks.length > 0 && onSelectTrack && (() => {
          const activeTarget = tracks.find((t) => t.id === selectedTrackId) ?? tracks[0] ?? null
          const willAutoBind = Boolean(activeTarget && activeTarget.resumeId !== resume.id)
          return (
            <div className="border-b border-slate-200/75 dark:border-white/10 bg-slate-50/75 dark:bg-white/[0.02] px-5 py-2.5 space-y-1.5">
              <div className="flex flex-wrap items-center gap-1.5">
                <span className="text-[11.5px] font-semibold text-foreground/85 shrink-0 mr-0.5">
                  回填到求职方向：
                </span>
                {tracks.map((track) => {
                  const active = track.id === activeTarget?.id
                  const boundHere = track.resumeId === resume.id
                  const color = getTrackColorStyle(track.colorTag)
                  return (
                    <button
                      key={track.id}
                      type="button"
                      disabled={saving || loadingTargetTrack}
                      onClick={() => onSelectTrack(track.id)}
                      className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium transition-all cursor-pointer disabled:opacity-60 ${
                        active
                          ? 'border-primary bg-primary text-primary-foreground shadow-xs'
                          : 'border-slate-200/90 dark:border-white/15 bg-white dark:bg-white/5 text-foreground/85 hover:border-teal-400'
                      }`}
                    >
                      <span
                        className={`h-1.5 w-1.5 rounded-full shrink-0 ${
                          active ? 'bg-white' : color.dot
                        }`}
                      />
                      <span className="max-w-[130px] truncate">{track.name}</span>
                      {boundHere && (
                        <span
                          className={`rounded-full px-1.5 py-0 text-[10px] ${
                            active
                              ? 'bg-white/20 text-white'
                              : 'bg-[#00BEBD]/15 text-[#007a79] dark:text-[#2dd4bf]'
                          }`}
                        >
                          已关联
                        </span>
                      )}
                    </button>
                  )
                })}
                {loadingTargetTrack && (
                  <span className="inline-flex items-center gap-1 text-[11px] text-muted-foreground ml-1">
                    <Loader2 className="h-3 w-3 animate-spin text-primary" />
                    加载该方向对比…
                  </span>
                )}
              </div>
              {willAutoBind && activeTarget && !targetLoadError && (
                <div className="text-[11px] text-muted-foreground">
                  确认回填后，将同步把本母版关联至「<span className="font-medium text-foreground">{activeTarget.name}</span>」并立即重算该方向岗位评分。
                </div>
              )}
              {targetLoadError && (
                <div
                  role="alert"
                  className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-red-500/35 bg-red-500/10 px-3 py-2 text-xs text-red-700 dark:text-red-300"
                >
                  <span className="flex items-center gap-1.5 min-w-0">
                    <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                    <span>{targetLoadError}</span>
                  </span>
                  {onRetryLoadTarget && (
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={saving || loadingTargetTrack}
                      onClick={onRetryLoadTarget}
                      className="h-6 rounded-full border-red-500/40 bg-white/90 dark:bg-white/10 px-2.5 text-[11px] text-red-700 dark:text-red-200 hover:bg-red-500/15 shrink-0"
                    >
                      重试加载
                    </Button>
                  )}
                </div>
              )}
            </div>
          )
        })()}

        {/* 滚动对比体 */}
        <div
          aria-busy={loadingTargetTrack}
          className={`flex-1 overflow-y-auto px-5 py-4 space-y-3 transition-opacity ${
            loadingTargetTrack || targetLoadError ? 'opacity-45 pointer-events-none select-none' : ''
          }`}
        >
          {payload.warnings && payload.warnings.length > 0 && (
            <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-3.5 py-2.5 text-xs text-amber-800 dark:text-amber-200 space-y-1">
              {payload.warnings.map((w, idx) => (
                <div key={idx} className="flex items-start gap-2">
                  <AlertTriangle className="h-3.5 w-3.5 shrink-0 mt-0.5" />
                  <span>{w}</span>
                </div>
              ))}
            </div>
          )}

          {/* 1. 学历 */}
          {draft.userDegree && (
            <div
              className={`rounded-xl border p-3.5 transition-colors ${
                selected.userDegree
                  ? 'border-emerald-500/40 bg-emerald-500/[0.03]'
                  : 'border-slate-200/80 dark:border-white/10 bg-slate-50/40 dark:bg-white/[0.02] opacity-75'
              }`}
            >
              <label className="flex flex-wrap items-center justify-between gap-2 cursor-pointer select-none">
                <span className="flex items-center gap-2">
                  <input
                    type="checkbox"
                    checked={Boolean(selected.userDegree)}
                    onChange={() => toggleField('userDegree')}
                    className="h-4 w-4 rounded accent-emerald-600"
                  />
                  <span className="text-xs font-semibold">本人实际学历</span>
                </span>
                <span className="text-xs privacy-mask-strong">
                  <span className="text-muted-foreground">当前：{currentProfile.userDegree || '未填写'}</span>
                  <span className="mx-1.5 text-muted-foreground">→</span>
                  <span className="font-semibold text-emerald-700 dark:text-emerald-300">
                    识别：{draft.userDegree}
                  </span>
                  {draft.userDegree === currentProfile.userDegree && (
                    <span className="ml-2 rounded-full bg-slate-500/12 px-1.5 py-0.5 text-[10px] text-muted-foreground">
                      无变化
                    </span>
                  )}
                </span>
              </label>
            </div>
          )}

          {/* 2. 期望职级 */}
          {renderArrayDiffRow({
            fieldKey: 'targetLevels',
            title: '期望职级',
            existing: currentProfile.targetLevels,
            incoming: draft.suggestedTargetLevels,
            labelMapper: (v) => RESUME_LEVEL_LABELS[v] || v,
          })}

          {/* 3. 目标岗位方向 */}
          {renderArrayDiffRow({
            fieldKey: 'targetRoles',
            title: '目标岗位方向',
            existing: currentProfile.targetRoles,
            incoming: draft.suggestedTargetRoles,
          })}

          {/* 4. 核心技能栈 */}
          {renderArrayDiffRow({
            fieldKey: 'coreSkills',
            title: '核心技能栈',
            existing: currentProfile.coreSkills,
            incoming: draft.coreSkills,
          })}

          {/* 5. 加分技能 */}
          {renderArrayDiffRow({
            fieldKey: 'bonusSkills',
            title: '加分技能',
            existing: currentProfile.bonusSkills,
            incoming: draft.bonusSkills,
          })}

          {/* 6. 常住 / 目标城市 */}
          {draft.homeCity && (
            <div
              className={`rounded-xl border p-3.5 transition-colors ${
                selected.homeCity
                  ? 'border-emerald-500/40 bg-emerald-500/[0.03]'
                  : 'border-slate-200/80 dark:border-white/10 bg-slate-50/40 dark:bg-white/[0.02] opacity-75'
              }`}
            >
              <label className="flex flex-wrap items-center justify-between gap-2 cursor-pointer select-none">
                <span className="flex items-center gap-2">
                  <input
                    type="checkbox"
                    checked={Boolean(selected.homeCity)}
                    onChange={() => toggleField('homeCity')}
                    className="h-4 w-4 rounded accent-emerald-600"
                  />
                  <span className="text-xs font-semibold">常住 / 目标城市</span>
                  <span className="rounded-full bg-teal-500/12 px-2 py-0.5 text-[10px] font-medium text-teal-700 dark:text-teal-300">
                    将同步更新到第 2 步
                  </span>
                </span>
                <span className="text-xs privacy-mask-strong">
                  <span className="text-muted-foreground">当前：{currentProfile.homeCity || '未填写'}</span>
                  <span className="mx-1.5 text-muted-foreground">→</span>
                  <span className="font-semibold text-emerald-700 dark:text-emerald-300">
                    识别：{draft.homeCity}
                  </span>
                </span>
              </label>
            </div>
          )}

          {/* 7. 个人经历与简历背景（脱敏规整 Markdown） */}
          {draft.structuredMarkdown?.trim() && (
            <div
              className={`rounded-xl border p-3.5 transition-colors ${
                selected.resumeText
                  ? 'border-emerald-500/40 bg-emerald-500/[0.03]'
                  : 'border-slate-200/80 dark:border-white/10 bg-slate-50/40 dark:bg-white/[0.02] opacity-75'
              }`}
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <label className="flex items-center gap-2 cursor-pointer select-none">
                  <input
                    type="checkbox"
                    checked={Boolean(selected.resumeText)}
                    onChange={() => toggleField('resumeText')}
                    className="h-4 w-4 rounded accent-emerald-600"
                  />
                  <span className="text-xs font-semibold">个人经历与简历背景（已脱敏完整履历）</span>
                  <span className="text-[11px] text-muted-foreground tabular-nums">
                    {draft.structuredMarkdown.trim().length} / 5500 字
                  </span>
                </label>

                <button
                  type="button"
                  onClick={() => setExpandMarkdown((v) => !v)}
                  className="inline-flex items-center gap-1 text-[11px] font-medium text-emerald-700 dark:text-emerald-300 hover:underline"
                >
                  {expandMarkdown ? (
                    <>
                      收起正文预览
                      <ChevronUp className="h-3.5 w-3.5" />
                    </>
                  ) : (
                    <>
                      展开正文预览
                      <ChevronDown className="h-3.5 w-3.5" />
                    </>
                  )}
                </button>
              </div>

              <div
                className={`mt-2.5 rounded-lg border border-slate-200/80 dark:border-white/10 bg-white dark:bg-black/25 p-3 text-xs leading-relaxed text-slate-700 dark:text-slate-300 whitespace-pre-wrap font-mono privacy-mask-strong ${
                  expandMarkdown ? 'max-h-72 overflow-y-auto' : 'max-h-24 overflow-hidden'
                }`}
              >
                {draft.structuredMarkdown.trim()}
              </div>
            </div>
          )}

          {/* 8. R2 Boss 自动打招呼精炼简介（独立于完整履历） */}
          {draft.summaryText?.trim() && (
            <div
              className={`rounded-xl border p-3.5 transition-colors ${
                selected.greetingIntroduce
                  ? 'border-emerald-500/40 bg-emerald-500/[0.03]'
                  : 'border-slate-200/80 dark:border-white/10 bg-slate-50/40 dark:bg-white/[0.02] opacity-75'
              }`}
            >
              <label className="flex flex-wrap items-center justify-between gap-2 cursor-pointer select-none">
                <span className="flex items-center gap-2">
                  <input
                    type="checkbox"
                    checked={Boolean(selected.greetingIntroduce)}
                    onChange={() => toggleField('greetingIntroduce')}
                    className="h-4 w-4 rounded accent-emerald-600"
                  />
                  <span className="text-xs font-semibold">Boss 自动打招呼精炼简介</span>
                  <span className="rounded-full bg-teal-500/12 px-2 py-0.5 text-[10px] font-medium text-teal-700 dark:text-teal-300">
                    独立同步打招呼 · 不覆盖完整履历
                  </span>
                </span>
                <span className="text-[11px] text-muted-foreground tabular-nums">
                  {draft.summaryText.trim().length} 字
                </span>
              </label>
              <div className="mt-2 rounded-lg border border-slate-200/80 dark:border-white/10 bg-white dark:bg-black/25 p-2.5 text-xs leading-relaxed text-slate-700 dark:text-slate-300 whitespace-pre-wrap privacy-mask-strong">
                {draft.summaryText.trim()}
              </div>
            </div>
          )}
        </div>

        {/* 底部操作栏 */}
        <div className="flex flex-wrap items-center justify-between gap-3 border-t border-slate-200/80 dark:border-white/10 bg-[#fafbfd] dark:bg-[#0e131d] px-5 py-3.5">
          <div className="text-xs text-muted-foreground">
            已勾选 <span className="font-semibold text-foreground">{selectedCount}</span> 项准备回填
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {hideFillOnly ? (
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={saving}
                onClick={onClose}
                className="rounded-full px-3.5 text-xs"
              >
                取消
              </Button>
            ) : (
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={saving || loadingTargetTrack || Boolean(targetLoadError)}
                onClick={() => onApply(buildChanges(), false)}
                className="rounded-full px-3.5 text-xs"
              >
                <Check className="h-3.5 w-3.5 mr-1" />
                仅填入表单（稍后手动保存）
              </Button>
            )}
            <Button
              type="button"
              size="sm"
              disabled={saving || loadingTargetTrack || Boolean(targetLoadError) || selectedCount === 0}
              onClick={() => onApply(buildChanges(), true)}
              className="rounded-full bg-primary hover:bg-primary/90 text-primary-foreground px-4 text-xs font-medium shadow-sm"
            >
              <Save className="h-3.5 w-3.5 mr-1.5" />
              {saving
                ? '保存并重算中...'
                : tracks && tracks.length > 0 && selectedTrackId != null
                ? `确认回填至「${tracks.find((t) => t.id === selectedTrackId)?.name || '当前方向'}」并保存`
                : '确认回填并立即保存'}
            </Button>
          </div>
        </div>
      </div>
    </div>,
    document.body
  )
}
