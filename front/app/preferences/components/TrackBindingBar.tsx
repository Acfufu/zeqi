'use client'

import { useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import {
  ArrowUpRight,
  Copy,
  FileText,
  Loader2,
  MoreHorizontal,
  Pencil,
  Power,
  Sparkles,
  Star,
  Trash2,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Select } from '@/components/ui/select'
import { InfoTip } from '@/components/ui/tooltip'
import { ResumeSummary, formatParseModeLabel } from './resume-types'
import {
  JobTrack,
  TRACK_PLATFORM_OPTIONS,
} from './job-track-types'

export type TrackMetaDraft = {
  name: string
  colorTag: string
  resumeId: number | null
  platforms: string[]
  quotaWeight: number
  sayHiOverride: string
}

type Props = {
  track: JobTrack
  trackCount: number
  resumes: ResumeSummary[]
  platforms: string[]
  resumeId: number | null
  quotaWeight: number
  busyAction?: string | null
  loadingResumeDraft: boolean
  onChangePlatforms: (next: string[]) => void
  onChangeResumeId: (resumeId: number | null) => void
  onChangeQuotaWeight: (weight: number) => void
  onOpenRename: () => void
  onOpenResumeReview: (resumeId: number) => void
  onDuplicateTrack: (track: JobTrack) => void
  onSetDefaultTrack: (track: JobTrack) => void
  onToggleEnabled: (track: JobTrack) => void
  onDeleteTrack: (track: JobTrack) => void
}

/**
 * 顶部一体头卡的第二行：紧凑展示当前岗位的平台开关、简历母版绑定与更多菜单。
 */
export default function TrackBindingBar({
  track,
  trackCount,
  resumes,
  platforms,
  resumeId,
  quotaWeight,
  busyAction,
  loadingResumeDraft,
  onChangePlatforms,
  onChangeResumeId,
  onChangeQuotaWeight,
  onOpenRename,
  onOpenResumeReview,
  onDuplicateTrack,
  onSetDefaultTrack,
  onToggleEnabled,
  onDeleteTrack,
}: Props) {
  const masterResumes = resumes.filter((r) => (r.resumeKind || 'MASTER').toUpperCase() !== 'TAILORED')
  const [showActionsMenu, setShowActionsMenu] = useState(false)
  const menuRef = useRef<HTMLDivElement>(null)

  useEffect(() => {
    setShowActionsMenu(false)
  }, [track.id])

  useEffect(() => {
    if (!showActionsMenu) return
    const handleOutside = (e: MouseEvent) => {
      if (!menuRef.current?.contains(e.target as Node)) {
        setShowActionsMenu(false)
      }
    }
    document.addEventListener('mousedown', handleOutside)
    return () => document.removeEventListener('mousedown', handleOutside)
  }, [showActionsMenu])

  const selectedResume = masterResumes.find((r) => r.id === resumeId) ?? null

  const togglePlatform = (code: string) => {
    if (platforms.includes(code)) {
      onChangePlatforms(platforms.filter((p) => p !== code))
    } else {
      onChangePlatforms([...platforms, code])
    }
  }

  return (
    <div className="flex flex-wrap lg:flex-nowrap items-center justify-between gap-x-3 gap-y-2 border-t border-slate-100 dark:border-white/[0.08] bg-slate-50/55 dark:bg-white/[0.015] px-4 py-2 rounded-b-2xl min-h-[44px]">
      {/* 左侧：投放平台 (+ 多岗采集比重)，保持单行不折断 */}
      <div className="flex items-center gap-2 shrink-0 flex-nowrap">
        <span className="text-[11px] font-medium text-muted-foreground shrink-0 whitespace-nowrap">平台</span>
        <div className="flex items-center gap-1 flex-nowrap shrink-0">
          {TRACK_PLATFORM_OPTIONS.map((p) => {
            const active = platforms.includes(p.code)
            return (
              <button
                key={p.code}
                type="button"
                onClick={() => togglePlatform(p.code)}
                className={`rounded-full px-2 py-0.5 text-[11px] font-medium border transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                  active
                    ? 'border-teal-600 bg-teal-600 text-white'
                    : 'border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-muted-foreground hover:border-teal-400'
                }`}
              >
                {p.short}
              </button>
            )
          })}
        </div>

        {trackCount > 1 && (
          <>
            <div className="h-3.5 w-px bg-slate-200 dark:bg-white/15 shrink-0" />
            <div className="flex items-center gap-1 shrink-0 flex-nowrap">
              <span className="text-[11px] text-muted-foreground whitespace-nowrap shrink-0">比重</span>
              <div className="w-[84px] shrink-0">
                <Select
                  aria-label="采集配额比重"
                  value={String(quotaWeight)}
                  onChange={(e) => onChangeQuotaWeight(Number(e.target.value) || 1)}
                  className="h-7 rounded-lg border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 px-2 pr-6 text-[11px] font-medium text-foreground bg-[length:14px_14px] bg-[position:right_6px_center]"
                >
                  <option value="1">1x 均衡</option>
                  <option value="2">2x 重点</option>
                  <option value="3">3x 主攻</option>
                </Select>
              </div>
            </div>
          </>
        )}
      </div>

      {/* 右侧：简历母版 + 从简历填充 + 更多操作（弹性压缩简历名宽度，不挤换行） */}
      <div className="flex items-center justify-end gap-1.5 min-w-0 flex-1 flex-nowrap">
        <div className="flex items-center justify-end gap-1.5 min-w-0 flex-1">
          <FileText className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400 shrink-0" />
          {masterResumes.length > 0 ? (
            <div className="w-full min-w-[110px] max-w-[200px] xl:max-w-[260px]">
              <Select
                aria-label="绑定简历母版"
                value={resumeId != null ? String(resumeId) : ''}
                onChange={(e) => onChangeResumeId(e.target.value ? Number(e.target.value) : null)}
                className="h-7 rounded-lg border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 px-2.5 pr-7 text-xs font-medium text-foreground bg-[length:14px_14px] bg-[position:right_7px_center] privacy-mask-strong"
                menuClassName="privacy-mask-strong"
              >
                <option value="">跟随全局默认简历</option>
                {masterResumes.map((r) => (
                  <option key={r.id} value={String(r.id)}>
                    {r.title || r.fileName}（{r.fileExt.toUpperCase()} · {formatParseModeLabel(r.parseMode, r.extractionStatus)}）
                  </option>
                ))}
              </Select>
            </div>
          ) : (
            <Link
              href="/resumes"
              className="text-xs font-medium text-teal-700 dark:text-teal-300 hover:underline whitespace-nowrap shrink-0"
            >
              去上传简历
            </Link>
          )}
          <InfoTip content="打招呼与发图片简历时优先使用本岗位绑定的简历母版，保证不同求职方向不会发错版本。" />
        </div>

        {selectedResume && selectedResume.extractionStatus === 'OK' && (
          <Button
            type="button"
            size="sm"
            variant="outline"
            disabled={loadingResumeDraft}
            onClick={() => onOpenResumeReview(selectedResume.id)}
            title="从已绑定简历自动提取并填充岗位技能与背景"
            className="h-7 rounded-lg px-2 xl:px-2.5 text-[11px] border-emerald-500/40 text-emerald-700 dark:text-emerald-300 bg-white dark:bg-white/5 hover:bg-emerald-500/10 whitespace-nowrap shrink-0"
          >
            {loadingResumeDraft ? (
              <Loader2 className="mr-1 h-3 w-3 animate-spin" />
            ) : (
              <Sparkles className="mr-1 h-3 w-3" />
            )}
            <span className="hidden xl:inline">从简历自动填充</span>
            <span className="xl:hidden">简历填充</span>
          </Button>
        )}

        <div ref={menuRef} className="relative shrink-0">
          <button
            type="button"
            disabled={Boolean(busyAction)}
            onClick={() => setShowActionsMenu((v) => !v)}
            aria-label="更多岗位操作"
            className="inline-flex h-7 w-7 items-center justify-center rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-muted-foreground hover:text-foreground hover:border-slate-300 transition-colors"
          >
            <MoreHorizontal className="h-4 w-4" />
          </button>
          {showActionsMenu && (
            <div className="absolute right-0 top-8 z-40 w-44 rounded-xl border border-slate-200 dark:border-white/15 bg-white dark:bg-[#1a2130] shadow-xl p-1 space-y-0.5 text-xs">
              <button
                type="button"
                onClick={() => {
                  setShowActionsMenu(false)
                  onOpenRename()
                }}
                className="w-full flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-foreground hover:bg-slate-100 dark:hover:bg-white/10"
              >
                <Pencil className="h-3.5 w-3.5 text-muted-foreground" />
                <span>重命名 / 换色标</span>
              </button>
              <Link
                href="/resumes"
                onClick={() => setShowActionsMenu(false)}
                className="w-full flex items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-foreground hover:bg-slate-100 dark:hover:bg-white/10"
              >
                <span className="inline-flex items-center gap-2">
                  <FileText className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400" />
                  <span>前往简历中心</span>
                </span>
                <ArrowUpRight className="h-3 w-3 text-muted-foreground" />
              </Link>
              <div className="my-0.5 border-t border-slate-100 dark:border-white/10" />
              <button
                type="button"
                onClick={() => {
                  setShowActionsMenu(false)
                  onDuplicateTrack(track)
                }}
                className="w-full flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-foreground hover:bg-slate-100 dark:hover:bg-white/10"
              >
                <Copy className="h-3.5 w-3.5 text-muted-foreground" />
                <span>复制派生新岗位</span>
              </button>
              {!track.isDefault && (
                <button
                  type="button"
                  onClick={() => {
                    setShowActionsMenu(false)
                    onSetDefaultTrack(track)
                  }}
                  className="w-full flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-foreground hover:bg-slate-100 dark:hover:bg-white/10"
                >
                  <Star className="h-3.5 w-3.5 text-amber-500" />
                  <span>设为默认主岗</span>
                </button>
              )}
              <button
                type="button"
                onClick={() => {
                  setShowActionsMenu(false)
                  onToggleEnabled(track)
                }}
                className="w-full flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-foreground hover:bg-slate-100 dark:hover:bg-white/10"
              >
                <Power className={`h-3.5 w-3.5 ${track.enabled ? 'text-amber-600' : 'text-emerald-600'}`} />
                <span>{track.enabled ? '暂停自动轮转' : '恢复自动轮转'}</span>
              </button>
              {trackCount > 1 && (
                <div className="pt-0.5 mt-0.5 border-t border-slate-100 dark:border-white/10">
                  <button
                    type="button"
                    onClick={() => {
                      setShowActionsMenu(false)
                      onDeleteTrack(track)
                    }}
                    className="w-full flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-rose-600 dark:text-rose-400 hover:bg-rose-50 dark:hover:bg-rose-950/30"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                    <span>删除此求职岗位</span>
                  </button>
                </div>
              )}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
