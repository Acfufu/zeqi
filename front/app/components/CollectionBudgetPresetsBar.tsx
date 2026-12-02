'use client'

import { ShieldCheck } from 'lucide-react'
import {
  COLLECTION_LIMIT_PRESETS,
  type CollectionLimitValues,
  type CollectionPresetSpec,
  matchCollectionPreset,
} from '@/lib/collection-limits'

interface Props {
  values: Partial<CollectionLimitValues>
  onApplyPreset: (preset: CollectionPresetSpec['values']) => void
  inRiskCooldown?: boolean
}

/**
 * 四平台统一的采集风控 3 档一键预设栏（面向非技术求职者，开箱即用，减少调参焦虑）。
 */
export default function CollectionBudgetPresetsBar({
  values,
  onApplyPreset,
  inRiskCooldown = false,
}: Props) {
  const activeKey = matchCollectionPreset(values)

  return (
    <div className="rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-3 space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="inline-flex items-center gap-1.5 text-xs font-medium text-foreground">
          <ShieldCheck className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400 shrink-0" />
          <span>推荐采集档位（一键填入）</span>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          {inRiskCooldown && (
            <span className="inline-flex items-center rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 px-2 py-0.5 text-[10.5px] font-semibold">
              风控冷却降速中（24h 内单轮减半）
            </span>
          )}
          <span className="inline-flex items-center rounded-full bg-slate-200/70 dark:bg-white/10 px-2 py-0.5 text-[10.5px] font-medium text-muted-foreground">
            {activeKey === 'CUSTOM'
              ? '当前：自定义参数'
              : `当前：${COLLECTION_LIMIT_PRESETS.find((p) => p.key === activeKey)?.label ?? ''}`}
          </span>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-2 sm:grid-cols-3" role="group" aria-label="推荐采集档位">
        {COLLECTION_LIMIT_PRESETS.map((preset) => {
          const active = activeKey === preset.key
          return (
            <button
              key={preset.key}
              type="button"
              aria-pressed={active}
              onClick={() => onApplyPreset(preset.values)}
              className={`text-left rounded-lg border px-2.5 py-2 transition-all cursor-pointer ${
                active
                  ? 'border-primary bg-primary/10 shadow-xs'
                  : 'border-slate-200/90 dark:border-white/12 bg-white dark:bg-[#171d29] hover:border-primary/45 hover:bg-primary/[0.04]'
              }`}
            >
              <div className="flex items-center justify-between gap-1.5">
                <span className={`text-xs font-semibold ${active ? 'text-primary' : 'text-foreground'}`}>
                  {preset.label}
                </span>
                <span
                  className={`rounded-full px-1.5 py-0 text-[10px] font-medium shrink-0 ${
                    active
                      ? 'bg-primary text-primary-foreground'
                      : 'bg-slate-100 dark:bg-white/10 text-muted-foreground'
                  }`}
                >
                  {active ? '已套用' : preset.badge}
                </span>
              </div>
              <p className="mt-1 text-[11px] text-muted-foreground tabular-nums leading-snug">
                {preset.description}
              </p>
            </button>
          )
        })}
      </div>
    </div>
  )
}
