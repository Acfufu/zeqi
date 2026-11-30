'use client'

import Link from 'next/link'
import { Briefcase, Radar, Settings2 } from 'lucide-react'
import {
  JobTrack,
  getTrackColorStyle,
} from '@/app/preferences/components/job-track-types'

type Props = {
  tracks: JobTrack[]
  selectedTrackId: number | null
  onSelect: (trackId: number | null) => void
  activeScanningTrackId?: number | null
  /** 当前平台已启用参与采集的岗位 ID 集合（用于胶囊内区分“参与本平台采集”与“仅查看历史”） */
  boundTrackIds?: number[]
  /** 平台工作台内点击右侧「采集岗位设置」时直达本平台「平台配置 → 参与采集」 */
  onOpenCollectionConfig?: () => void
  compact?: boolean
  showManageLink?: boolean
  className?: string
}

/**
 * 全站多方向「求职岗位」视角切换胶囊条：
 * - 仅有 0~1 个求职岗位时自动静默隐藏（零占位，避免「全部岗位」与唯一岗位重复出现）；
 * - 维护 >= 2 个求职岗位时自动浮现，数字统一展示各轨「有效在招」数量，与下方大盘 KPI 口径一致。
 */
export default function TrackFilterBar({
  tracks,
  selectedTrackId,
  onSelect,
  activeScanningTrackId,
  boundTrackIds,
  onOpenCollectionConfig,
  compact = false,
  showManageLink = true,
  className = '',
}: Props) {
  if (!tracks || tracks.length <= 1) return null

  const totalCount = tracks.reduce((sum, t) => sum + (t.matchedJobCount || 0), 0)
  const boundIdSet = boundTrackIds ? new Set(boundTrackIds) : null

  return (
    <div
      className={`flex flex-wrap items-center gap-1.5 ${
        compact ? '' : 'rounded-xl border border-slate-200/80 dark:border-white/10 bg-white/80 dark:bg-blacksection/80 px-3 py-2'
      } ${className}`}
    >
      {showManageLink ? (
        <Link
          href="/preferences"
          title={`前往「求职岗位」管理全部求职方向（各轨累计有效在招 ${totalCount} 岗）`}
          className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 -ml-1 text-[11px] font-semibold text-muted-foreground hover:text-teal-700 dark:hover:text-teal-300 hover:bg-teal-500/10 transition-colors mr-0.5 shrink-0"
        >
          <Briefcase className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400" />
          <span>求职岗位</span>
        </Link>
      ) : (
        <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-muted-foreground mr-1 shrink-0">
          <Briefcase className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400" />
          <span>求职岗位</span>
        </span>
      )}

      <button
        type="button"
        onClick={() => onSelect(null)}
        className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium border transition-all ${
          selectedTrackId === null
            ? 'border-slate-800 dark:border-white bg-slate-800 dark:bg-white text-white dark:text-slate-900 shadow-xs'
            : 'border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-foreground/80 hover:border-teal-400'
        }`}
      >
        <span>全部岗位</span>
        <span
          className={`rounded-full px-1.5 py-0 text-[10px] tabular-nums ${
            selectedTrackId === null
              ? 'bg-white/20 text-white dark:bg-slate-900/15 dark:text-slate-900'
              : 'bg-slate-100 dark:bg-white/10 text-muted-foreground'
          }`}
        >
          {tracks.length} 轨
        </span>
      </button>

      {tracks.map((track) => {
        const active = selectedTrackId === track.id
        const color = getTrackColorStyle(track.colorTag)
        const scanning = activeScanningTrackId != null && activeScanningTrackId === track.id
        const isBound = boundIdSet ? boundIdSet.has(track.id) && track.enabled : null
        const titleHint = scanning
          ? `${track.name} · 正在扫描此岗位（当前有效在招 ${track.matchedJobCount} 岗）`
          : isBound === true
          ? `${track.name} · 已启用本平台采集（当前有效在招 ${track.matchedJobCount} 岗）`
          : isBound === false
          ? `${track.name} · 未启用本平台采集，可在「平台配置」勾选（当前有效在招 ${track.matchedJobCount} 岗）`
          : `${track.name} · 当前有效在招 ${track.matchedJobCount} 岗`
        return (
          <button
            key={track.id}
            type="button"
            onClick={() => onSelect(track.id)}
            title={titleHint}
            className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium border transition-all ${
              active
                ? color.activePill
                : scanning
                ? 'border-teal-500/80 bg-teal-500/[0.08] text-teal-900 dark:text-teal-100 hover:border-teal-500'
                : 'border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-foreground/85 hover:border-teal-400'
            } ${scanning ? 'ring-2 ring-teal-500/45 shadow-xs' : ''} ${
              !active && !scanning && (!track.enabled || isBound === false) ? 'opacity-70' : ''
            }`}
          >
            {scanning ? (
              <Radar
                className={`h-3 w-3 shrink-0 animate-spin ${
                  active ? 'text-white' : 'text-teal-600 dark:text-teal-400'
                }`}
              />
            ) : isBound === true ? (
              <Radar
                className={`h-3 w-3 shrink-0 ${
                  active ? 'text-white' : 'text-teal-600 dark:text-teal-400'
                }`}
              />
            ) : (
              <span
                className={`h-2 w-2 rounded-full shrink-0 ${
                  active ? 'bg-white' : color.dot
                }`}
              />
            )}
            <span className="max-w-[130px] truncate">{track.name}</span>
            {scanning && (
              <span
                className={`rounded-full px-1.5 py-0 text-[10px] font-semibold shrink-0 ${
                  active
                    ? 'bg-white/25 text-white'
                    : 'bg-teal-500/15 text-teal-700 dark:text-teal-300'
                }`}
              >
                扫描中
              </span>
            )}
            <span
              className={`rounded-full px-1.5 py-0 text-[10px] tabular-nums ${
                active
                  ? 'bg-white/20 text-white'
                  : 'bg-slate-100 dark:bg-white/10 text-muted-foreground'
              }`}
            >
              {track.matchedJobCount}
            </span>
          </button>
        )
      })}

      {onOpenCollectionConfig ? (
        <button
          type="button"
          onClick={onOpenCollectionConfig}
          className="ml-auto inline-flex items-center gap-1 rounded-full px-2 py-1 text-[11px] font-medium text-teal-700 dark:text-teal-300 hover:bg-teal-500/10 transition-colors shrink-0 cursor-pointer"
          title={
            boundTrackIds
              ? `前往「平台配置 → 参与采集」设置本平台采集岗位（当前已启 ${boundTrackIds.length}/${tracks.length} 轨）`
              : '前往「平台配置 → 参与采集」设置本平台采集岗位'
          }
        >
          <Settings2 className="h-3 w-3" />
          <span>采集岗位设置</span>
        </button>
      ) : showManageLink ? (
        <Link
          href="/preferences"
          className="ml-auto inline-flex items-center gap-1 rounded-full px-2 py-1 text-[11px] font-medium text-teal-700 dark:text-teal-300 hover:bg-teal-500/10 transition-colors shrink-0"
          title={`管理多方向求职岗位（各轨累计有效在招 ${totalCount} 岗）`}
        >
          <Settings2 className="h-3 w-3" />
          <span>管理岗位</span>
        </Link>
      ) : null}
    </div>
  )
}
