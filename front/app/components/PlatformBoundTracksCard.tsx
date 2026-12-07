'use client'

import { type ReactNode, useState } from 'react'
import Link from 'next/link'
import { AlertTriangle, Briefcase, Check, Loader2, Play, Settings2 } from 'lucide-react'
import { InfoTip, Tooltip } from '@/components/ui/tooltip'
import { API_BASE } from '@/lib/api'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import {
  JobTrack,
  getTrackColorStyle,
  summarizeTrackSource,
} from '@/app/preferences/components/job-track-types'

type Props = {
  platform: string
  platformLabel: string
  allTracks: JobTrack[]
  boundTracks: JobTrack[]
  /** 是否正默认继承全站已启用方向（例如央国企首次进入未单独定制前） */
  inheritedDefault?: boolean
  /** 允许 0 选（如央国企支持全城浏览，取消全选时显示柔和说明而非告警） */
  allowEmptySelection?: boolean
  isRunning?: boolean
  sticky?: boolean
  rightSlot?: ReactNode
  onBindingsUpdated?: (tracks: JobTrack[], boundTracks: JobTrack[]) => void
  onScanSingleTrack?: (trackId: number) => void
}

/**
 * 与前序 Tab「求职岗位」胶囊条视觉完全统一的「参与采集选择条」：
 * - 复用月白玉瓷底条、岗位主题色实心激活态与「管理岗位」右侧入口，切 Tab 零跳变；
 * - 支持自由多选、单选、点击「全部岗位」一键全选/清空（0 选），与「求职岗位」页实时双向同步；
 * - 悬浮查看绑定简历与搜索关键词，已启用的方向可从右侧直接单扫。
 */
export default function PlatformBoundTracksCard({
  platform,
  platformLabel,
  allTracks,
  boundTracks,
  inheritedDefault = false,
  allowEmptySelection = false,
  isRunning = false,
  sticky = false,
  rightSlot,
  onBindingsUpdated,
  onScanSingleTrack,
}: Props) {
  const { privacyMode } = usePrivacy()
  const [saving, setSaving] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  const tracks = allTracks.length > 0 ? allTracks : boundTracks
  const boundIdSet = new Set(boundTracks.map((t) => t.id))
  const selectedCount = tracks.filter((t) => boundIdSet.has(t.id)).length
  const enabledSelectedCount = tracks.filter((t) => boundIdSet.has(t.id) && t.enabled).length
  const allSelected = tracks.length > 0 && selectedCount === tracks.length
  const hasNoneActive = tracks.length > 0 && enabledSelectedCount === 0
  const showAmberWarning = hasNoneActive && !(allowEmptySelection && selectedCount === 0)

  const persistBindings = async (nextIds: number[]) => {
    setSaving(true)
    setErrorMsg(null)
    try {
      const res = await fetch(`${API_BASE}/api/tracks/platform/${platform}/bindings`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ trackIds: nextIds }),
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data.success) {
        onBindingsUpdated?.(
          Array.isArray(data.tracks) ? data.tracks : tracks,
          Array.isArray(data.boundTracks) ? data.boundTracks : []
        )
      } else {
        setErrorMsg(data.message || '更新岗位挂载失败，请稍后重试')
      }
    } catch {
      setErrorMsg('更新岗位挂载失败，请检查后端连接')
    } finally {
      setSaving(false)
    }
  }

  const handleToggleTrack = (trackId: number) => {
    if (saving || isRunning) return
    const next = new Set(boundIdSet)
    if (next.has(trackId)) {
      next.delete(trackId)
    } else {
      next.add(trackId)
    }
    void persistBindings(Array.from(next))
  }

  const handleToggleAll = () => {
    if (saving || isRunning || tracks.length === 0) return
    if (allSelected) {
      void persistBindings([])
    } else {
      void persistBindings(tracks.map((t) => t.id))
    }
  }

  const handleClearAll = () => {
    if (saving || isRunning) return
    void persistBindings([])
  }

  return (
    <div
      className={`rounded-xl border px-3 py-2 transition-colors ${
        sticky
          ? 'sticky top-3 z-20 bg-white/95 dark:bg-[#171d29]/95 backdrop-blur-md shadow-[0_1px_2px_rgba(15,23,42,0.06),0_4px_12px_rgba(15,23,42,0.03)] dark:shadow-[0_2px_8px_rgba(0,0,0,0.35)]'
          : 'bg-white/80 dark:bg-blacksection/80'
      } ${
        showAmberWarning
          ? 'border-amber-400/60 dark:border-amber-500/40'
          : 'border-slate-200/80 dark:border-white/10'
      }`}
    >
      <div className="flex flex-wrap items-center gap-1.5">
        <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-muted-foreground mr-1 shrink-0">
          <Briefcase className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400" />
          <span>参与采集</span>
          <InfoTip
            maxWidth={340}
            content={
              allowEmptySelection
                ? `默认继承你在其他平台已启用的求职方向（保持一致操作惯性），拉取时会按方向逐轨打分并继承定位城市；点击胶囊可单独勾选或清空为全城浏览。`
                : `点亮的岗位会在 ${platformLabel} 定时监控与一键快扫时串行轮转，各用各的关键词与绑定简历；点击胶囊可自由多选、单选或取消，点击胶囊右侧 ▷ 可立即单扫该岗位。`
            }
          />
          {inheritedDefault && (
            <span className="rounded-full bg-teal-500/10 px-1.5 py-0.5 text-[10px] font-normal text-teal-700 dark:text-teal-300">
              默认继承
            </span>
          )}
        </span>

        {tracks.length > 1 && (
          <button
            type="button"
            disabled={saving || isRunning}
            onClick={handleToggleAll}
            title={
              isRunning
                ? '采集运行中，暂不可调整参与岗位'
                : allSelected
                ? '点击取消全部勾选'
                : '点击一键全选全部岗位'
            }
            className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium border transition-all disabled:cursor-not-allowed disabled:opacity-60 ${
              allSelected
                ? 'border-slate-800 dark:border-white bg-slate-800 dark:bg-white text-white dark:text-slate-900 shadow-xs'
                : 'border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-foreground/80 hover:border-teal-400'
            }`}
          >
            <span>全部岗位</span>
            <span
              className={`rounded-full px-1.5 py-0 text-[10px] tabular-nums ${
                allSelected
                  ? 'bg-white/20 text-white dark:bg-slate-900/15 dark:text-slate-900'
                  : 'bg-slate-100 dark:bg-white/10 text-muted-foreground'
              }`}
            >
              {selectedCount}/{tracks.length}
            </span>
          </button>
        )}

        {tracks.map((t) => {
          const selected = boundIdSet.has(t.id)
          const canScan = Boolean(onScanSingleTrack && selected && t.enabled)
          const color = getTrackColorStyle(t.colorTag)
          const source = summarizeTrackSource(t)
          const kws = (t.searchKeywords || []).slice(0, 5)
          const resumeLabel = t.resumeTitle
            ? (privacyMode ? '已隐藏简历名称' : t.resumeTitle)
            : '跟随全局默认简历'
          const sourceText =
            source.kind === 'platform_synced'
              ? `来源：${source.badgeLabel}（在 ${platformLabel} 按关键词搜索）`
              : `来源：${source.badgeLabel}`
          const tooltipText = [
            sourceText,
            `简历：${resumeLabel}`,
            `关键词：${kws.length > 0 ? kws.join('、') : '未设置'}`,
            t.quotaWeight > 1 ? `采集比重：${t.quotaWeight}x` : null,
            !t.enabled ? '状态：已暂停（可在「求职意向」恢复）' : null,
            isRunning
              ? '采集运行中，暂不可切换'
              : selected
              ? `点击取消在 ${platformLabel} 参与采集`
              : `点击勾选在 ${platformLabel} 参与采集`,
          ]
            .filter(Boolean)
            .join(' · ')

          return (
            <div
              key={t.id}
              className={`inline-flex h-[26px] items-center rounded-full border text-xs font-medium transition-all ${
                selected
                  ? color.activePill
                  : 'border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-foreground/85 hover:border-teal-400'
              } ${!t.enabled && !selected ? 'opacity-60' : ''}`}
            >
              <Tooltip content={tooltipText} className="h-full">
                <button
                  type="button"
                  disabled={saving || isRunning}
                  onClick={() => handleToggleTrack(t.id)}
                  className={`inline-flex h-full items-center gap-1.5 pl-2.5 ${
                    canScan ? 'pr-2 rounded-l-full' : 'pr-2.5 rounded-full'
                  } focus:outline-none cursor-pointer disabled:cursor-not-allowed`}
                >
                  {selected ? (
                    <Check className="h-3 w-3 stroke-[2.8] shrink-0" />
                  ) : (
                    <span className={`h-2 w-2 rounded-full shrink-0 ${color.dot}`} />
                  )}
                  <span className="max-w-[130px] truncate">{t.name}</span>
                  {t.quotaWeight > 1 && (
                    <span
                      className={`rounded-full px-1.5 py-0 text-[10px] tabular-nums ${
                        selected
                          ? 'bg-white/20 text-white'
                          : 'bg-slate-100 dark:bg-white/10 text-muted-foreground'
                      }`}
                    >
                      {t.quotaWeight}x
                    </span>
                  )}
                  {!t.enabled && (
                    <span
                      className={`rounded-full px-1.5 py-0 text-[10px] ${
                        selected
                          ? 'bg-white/20 text-white'
                          : 'bg-amber-500/15 text-amber-700 dark:text-amber-300'
                      }`}
                    >
                      暂停
                    </span>
                  )}
                </button>
              </Tooltip>

              {onScanSingleTrack && canScan && (
                <button
                  type="button"
                  disabled={saving || isRunning}
                  onClick={() => onScanSingleTrack(t.id)}
                  title={`立即仅扫「${t.name}」`}
                  aria-label={`立即仅扫 ${t.name}`}
                  className={`inline-flex h-full items-center justify-center border-l px-2 rounded-r-full transition-colors cursor-pointer disabled:opacity-40 disabled:cursor-not-allowed ${
                    selected
                      ? 'border-white/25 text-white/90 hover:bg-white/15'
                      : 'border-slate-200/80 dark:border-white/10 text-muted-foreground hover:text-teal-700 dark:hover:text-teal-300 hover:bg-teal-500/10'
                  }`}
                >
                  <Play className="h-2.5 w-2.5 fill-current" />
                </button>
              )}
            </div>
          )
        })}

        <div className="ml-auto flex items-center gap-1.5 shrink-0">
          {saving && <Loader2 className="h-3.5 w-3.5 animate-spin text-teal-600 mr-0.5" />}
          {selectedCount > 0 && (
            <button
              type="button"
              disabled={saving || isRunning}
              onClick={handleClearAll}
              className="rounded-full px-2 py-1 text-[11px] font-medium text-muted-foreground hover:text-rose-600 dark:hover:text-rose-400 hover:bg-rose-500/10 transition-colors cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed"
            >
              清空
            </button>
          )}
          {rightSlot ?? (
            <Link
              href="/preferences"
              className="inline-flex items-center gap-1 rounded-full px-2 py-1 text-[11px] font-medium text-teal-700 dark:text-teal-300 hover:bg-teal-500/10 transition-colors shrink-0"
            >
              <Settings2 className="h-3 w-3" />
              <span>管理岗位</span>
            </Link>
          )}
        </div>
      </div>

      {hasNoneActive && (
        allowEmptySelection && selectedCount === 0 ? (
          <div className="mt-2 flex flex-wrap items-center gap-1.5 border-t border-slate-100 dark:border-white/10 pt-1.5 text-[11.5px] text-muted-foreground">
            <span>
              当前未限定求职方向，将按已选城市全量采集{platformLabel}公开岗位，并以默认简历打分。
            </span>
          </div>
        ) : (
          <div className="mt-2 flex flex-wrap items-center gap-1.5 border-t border-amber-500/20 pt-1.5 text-[11.5px] text-amber-800 dark:text-amber-200">
            <AlertTriangle className="h-3.5 w-3.5 text-amber-600 dark:text-amber-400 shrink-0" />
            <span>
              {selectedCount === 0
                ? `请勾选要在${platformLabel}采集的方向。`
                : `当前勾选的岗位均处于暂停状态，请勾选其他启用岗位或前往「求职意向」恢复。`}
            </span>
          </div>
        )
      )}

      {errorMsg && (
        <div className="mt-1.5 text-[11px] text-rose-600 dark:text-rose-400">
          {errorMsg}
        </div>
      )}
    </div>
  )
}
