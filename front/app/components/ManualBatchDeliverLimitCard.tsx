"use client"

import { ShieldCheck, AlertTriangle } from "lucide-react"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { InfoTip } from "@/components/ui/tooltip"
import { COLLECTION_LIMIT_BOUNDS, clampInt, effectiveLimitMax } from "@/lib/collection-limits"
import { usePlatformLimitsMode } from "@/app/components/UnrestrictedPlatformLimitsCard"

interface ManualBatchDeliverLimitCardProps {
  actionLabel: string
  value: number | undefined
  dailyReferenceLimit?: number
  todayDeliveredCount?: number
  unrestricted?: boolean
  onChange: (next: number) => void
  inputId?: string
}

const QUICK_PRESETS = [
  { value: 10, label: "稳妥 10" },
  { value: 15, label: "均衡 15" },
  { value: 30, label: "推荐顶 30" },
] as const

export default function ManualBatchDeliverLimitCard({
  actionLabel,
  value,
  dailyReferenceLimit,
  todayDeliveredCount,
  unrestricted: unrestrictedProp,
  onChange,
  inputId = "manualBatchDeliverLimit",
}: ManualBatchDeliverLimitCardProps) {
  const { mode } = usePlatformLimitsMode()
  const unrestricted = unrestrictedProp ?? mode?.unrestricted
  const { min, max: safeMax, default: defVal, softWarn } = COLLECTION_LIMIT_BOUNDS.manualBatchDeliverLimit
  const effectiveMax = effectiveLimitMax(safeMax, unrestricted !== false)
  const effective = clampInt(value, defVal, min, effectiveMax)
  const isAboveSafeMax = effective > safeMax
  const isHigh = effective > softWarn

  return (
    <Card className={isAboveSafeMax ? "border-rose-500/50 dark:border-rose-500/40" : isHigh ? "border-amber-400/60 dark:border-amber-500/35" : undefined}>
      <CardHeader className="pb-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <CardTitle className="flex flex-wrap items-center gap-2 text-base">
            <ShieldCheck className={`h-4 w-4 shrink-0 ${isAboveSafeMax ? "text-rose-600 dark:text-rose-400" : isHigh ? "text-amber-600 dark:text-amber-400" : "text-teal-600 dark:text-teal-400"}`} />
            <span>手动批量{actionLabel}上限</span>
            <InfoTip
              maxWidth={340}
              content={`控制在「岗位列表」勾选多个心仪岗位后，点击「批量确认${actionLabel}」单次最多可串行发送的岗位数（默认保护 1–${safeMax}，解除安全上限后可自定义更高值）。纯采集模式下同样可用，发送前需逐条确认。`}
            />
            <span
              className={`inline-flex items-center rounded-full px-2.5 py-0.5 text-[11px] font-medium tabular-nums ${
                isAboveSafeMax
                  ? "bg-rose-500/15 text-rose-700 dark:text-rose-300 font-semibold"
                  : isHigh
                  ? "bg-amber-500/15 text-amber-800 dark:text-amber-300 font-semibold"
                  : "bg-teal-500/12 text-teal-700 dark:text-teal-300"
              }`}
            >
              单次最多 {effective} 岗{isAboveSafeMax ? " · 已超安全上限" : isHigh ? " · 注意节奏" : ""}
            </span>
          </CardTitle>
          <div className="flex items-center gap-1.5">
            {QUICK_PRESETS.map((preset) => {
              const active = effective === preset.value
              return (
                <button
                  key={preset.value}
                  type="button"
                  onClick={() => onChange(preset.value)}
                  className={`rounded-lg border px-2 py-1 text-[11px] font-medium transition-colors ${
                    active
                      ? "border-primary bg-primary/10 text-primary"
                      : "border-[#d7e0ec] dark:border-white/15 bg-white dark:bg-white/[0.03] text-muted-foreground hover:text-foreground"
                  }`}
                >
                  {preset.label}
                </button>
              )
            })}
          </div>
        </div>
      </CardHeader>
      <CardContent className="space-y-3">
        <div className="grid grid-cols-1 gap-3 md:grid-cols-2">
          <div className="space-y-1.5 rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-3.5">
            <div className="flex h-5 items-center justify-between gap-2">
              <div className="inline-flex items-center gap-1.5">
                <Label htmlFor={inputId}>
                  单次勾选{actionLabel}上限{unrestricted === undefined ? "" : unrestricted ? "（已解除上限）" : `（1–${safeMax}）`}
                </Label>
                <InfoTip content={`默认 ${defVal} 岗，常规建议 ≤ ${safeMax} 岗；实际执行时单账号严格串行，不可并发。`} />
              </div>
              {typeof todayDeliveredCount === "number" && (
                <span className="text-[11px] text-muted-foreground tabular-nums">
                  今日已发 <strong className="text-foreground">{todayDeliveredCount}</strong>
                  {typeof dailyReferenceLimit === "number" ? ` / ${dailyReferenceLimit}` : ""}
                </span>
              )}
            </div>
            <Input
              id={inputId}
              type="number"
              min={min}
              max={unrestricted === false ? safeMax : undefined}
              value={value ?? defVal}
              onChange={(e) => {
                const raw = Number(e.target.value)
                if (Number.isFinite(raw)) {
                  onChange(Math.max(0, Math.trunc(raw)))
                }
              }}
              onBlur={() => onChange(clampInt(value, defVal, min, effectiveMax))}
            />
          </div>

          <div className="rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-3.5 text-[11.5px] leading-5 text-muted-foreground space-y-1">
            <p className="font-medium text-foreground">后台异步串行与风控保护（自动生效）</p>
            <p>
              由后端单线程异步串行执行，可转入后台自由切页；每条自带真实浏览器操作并额外随机停顿 1–2 秒，遇滑块/验证码/额度上限立即自动熔断。
            </p>
          </div>
        </div>

        {isHigh && (
          <div
            className={`flex items-start gap-2 rounded-xl border px-3 py-2 text-[11.5px] leading-5 ${
              isAboveSafeMax
                ? "border-rose-500/45 bg-rose-500/10 text-rose-900 dark:text-rose-200"
                : "border-amber-500/40 bg-amber-500/10 text-amber-900 dark:text-amber-200"
            }`}
          >
            <AlertTriangle className={`h-4 w-4 shrink-0 mt-0.5 ${isAboveSafeMax ? "text-rose-600 dark:text-rose-400" : "text-amber-600 dark:text-amber-400"}`} />
            <span>
              {isAboveSafeMax
                ? `高风险提醒：当前单次批量上限（${effective} 岗）已突破默认安全上限（${safeMax} 岗），短时高频外发极易触发平台滑块验证、限流甚至封号，请自行控制节奏并承担账号风险。`
                : `当前单次上限超过 ${softWarn} 岗：新号或近期触发过验证的账号建议保持在 10–15 岗以内、分时段发送，避免短时高频外发触发平台验证。`}
            </span>
          </div>
        )}
      </CardContent>
    </Card>
  )
}
