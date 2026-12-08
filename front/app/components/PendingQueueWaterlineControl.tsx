'use client'

import { useState } from 'react'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Switch } from '@/components/ui/switch'
import { InfoTip } from '@/components/ui/tooltip'
import { COLLECTION_LIMIT_BOUNDS, normalizeWaterlineLimits } from '@/lib/collection-limits'

interface PendingQueueWaterlineControlProps {
  idPrefix: string
  pendingQueueLimit?: number
  pendingQueueResumeLimit?: number
  pendingQueueCount?: number
  pausedByWaterline?: boolean
  onChange: (next: { pendingQueueLimit: number; pendingQueueResumeLimit: number }) => void
}

export default function PendingQueueWaterlineControl({
  idPrefix,
  pendingQueueLimit,
  pendingQueueResumeLimit,
  pendingQueueCount,
  pausedByWaterline,
  onChange,
}: PendingQueueWaterlineControlProps) {
  const normalized = normalizeWaterlineLimits(pendingQueueLimit, pendingQueueResumeLimit)
  const enabled = normalized.pendingQueueLimit > 0
  const [limitDraft, setLimitDraft] = useState<string | null>(null)
  const [resumeDraft, setResumeDraft] = useState<string | null>(null)

  const handleToggle = (checked: boolean) => {
    setLimitDraft(null)
    setResumeDraft(null)
    if (!checked) {
      onChange({ pendingQueueLimit: 0, pendingQueueResumeLimit: 0 })
    } else {
      onChange({
        pendingQueueLimit: COLLECTION_LIMIT_BOUNDS.pendingQueueLimit.default,
        pendingQueueResumeLimit: COLLECTION_LIMIT_BOUNDS.pendingQueueResumeLimit.default,
      })
    }
  }

  return (
    <div className="rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] px-3.5 py-3 space-y-2.5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-1.5 min-w-0">
          <Label htmlFor={`${idPrefix}WaterlineSwitch`} className="text-xs font-semibold text-foreground">
            岗位池水位闸（防积压）
          </Label>
          <InfoTip
            maxWidth={340}
            content="待处理未投递岗位达到暂停上限时，自动暂缓定时发现扫描，等清理至恢复水位或更少再自动恢复；不拦截手动快扫与沟通进展同步。"
          />
          {typeof pendingQueueCount === 'number' && (
            <span
              className={`inline-flex items-center rounded-full px-2 py-0.5 text-[10.5px] font-medium tabular-nums ${
                pausedByWaterline
                  ? 'bg-sky-500/15 text-sky-800 dark:text-sky-300'
                  : 'bg-slate-200/70 dark:bg-white/10 text-muted-foreground'
              }`}
            >
              当前待处理 {pendingQueueCount} 岗
              {pausedByWaterline ? ' · 已达水位暂缓定时' : enabled ? ` / 上限 ${normalized.pendingQueueLimit}` : ''}
            </span>
          )}
        </div>
        <Switch
          id={`${idPrefix}WaterlineSwitch`}
          size="sm"
          checked={enabled}
          onCheckedChange={handleToggle}
          aria-label="开启岗位池水位闸"
        />
      </div>

      {enabled ? (
        <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
          <div className="flex items-center justify-between gap-2 rounded-lg border border-slate-200/70 dark:border-white/10 bg-white/80 dark:bg-white/[0.03] px-3 py-2">
            <Label htmlFor={`${idPrefix}PendingLimit`} className="text-xs text-muted-foreground whitespace-nowrap">
              暂停定时上限（岗）
            </Label>
            <Input
              id={`${idPrefix}PendingLimit`}
              type="number"
              min={COLLECTION_LIMIT_BOUNDS.pendingQueueLimit.min}
              max={COLLECTION_LIMIT_BOUNDS.pendingQueueLimit.max}
              value={limitDraft ?? normalized.pendingQueueLimit}
              onChange={(e) => {
                setLimitDraft(e.target.value)
                const value = e.target.valueAsNumber
                if (Number.isFinite(value) && value > 0) {
                  onChange(normalizeWaterlineLimits(value, pendingQueueResumeLimit))
                }
              }}
              onBlur={() => setLimitDraft(null)}
              className="w-20 h-7 text-right tabular-nums text-xs"
            />
          </div>
          <div className="flex items-center justify-between gap-2 rounded-lg border border-slate-200/70 dark:border-white/10 bg-white/80 dark:bg-white/[0.03] px-3 py-2">
            <Label htmlFor={`${idPrefix}PendingResume`} className="text-xs text-muted-foreground whitespace-nowrap">
              自动恢复水位（岗）
            </Label>
            <Input
              id={`${idPrefix}PendingResume`}
              type="number"
              min={COLLECTION_LIMIT_BOUNDS.pendingQueueResumeLimit.min}
              max={Math.max(10, normalized.pendingQueueLimit - 1)}
              value={resumeDraft ?? normalized.pendingQueueResumeLimit}
              onChange={(e) => {
                setResumeDraft(e.target.value)
                const value = e.target.valueAsNumber
                if (Number.isFinite(value)) {
                  onChange(normalizeWaterlineLimits(pendingQueueLimit, value))
                }
              }}
              onBlur={() => setResumeDraft(null)}
              className="w-20 h-7 text-right tabular-nums text-xs"
            />
          </div>
        </div>
      ) : (
        <div className="text-[11px] text-muted-foreground">
          已关闭水位闸，定时监控将持续按周期发现新岗位。
        </div>
      )}
    </div>
  )
}
