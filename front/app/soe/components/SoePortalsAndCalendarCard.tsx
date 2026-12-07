'use client'

import { useState } from 'react'
import { Calendar, ExternalLink, ShieldCheck } from 'lucide-react'
import { CollapsibleSection } from '@/components/ui/collapsible-section'
import type { CalendarMilestoneDef, OfficialPortalDef } from './soe-types'

interface Props {
  officialPortals: OfficialPortalDef[]
  calendarMilestones: CalendarMilestoneDef[]
}

export default function SoePortalsAndCalendarCard({ officialPortals, calendarMilestones }: Props) {
  const [portalsOpen, setPortalsOpen] = useState(false)
  const [calendarOpen, setCalendarOpen] = useState(false)
  const currentMonth = new Date().getMonth() + 1

  const isCurrentMilestone = (monthsText: string) => {
    const nums = (monthsText.match(/\d+/g) || []).map(Number)
    if (nums.length === 0) return false
    if (nums.length === 1) return nums[0] === currentMonth
    const [start, end] = [nums[0], nums[nums.length - 1]]
    if (start <= end) return currentMonth >= start && currentMonth <= end
    return currentMonth >= start || currentMonth <= end
  }

  const activeMilestone = calendarMilestones.find((m) => isCurrentMilestone(m.months))

  return (
    <div className="space-y-3.5">
      {/* 头部强防护官网防钓鱼直达卡（默认折叠，保留摘要） */}
      {officialPortals.length > 0 && (
        <CollapsibleSection
          variant="card"
          open={portalsOpen}
          onOpenChange={setPortalsOpen}
          icon={<ShieldCheck className="h-4 w-4 text-emerald-600 dark:text-emerald-400" />}
          title="头部央企 / 银行官方直达入口"
          badge={
            <span className="rounded-full border border-emerald-500/30 bg-emerald-500/10 px-2 py-0.5 text-[10.5px] font-medium text-emerald-700 dark:text-emerald-300">
              防钓鱼核验域名
            </span>
          }
          summary={`${officialPortals.length} 个强防护官网 · 含国家电网 / 南方电网 / 四大行 / 三桶油`}
          expandLabel="展开入口"
          collapseLabel="收起"
        >
          <div className="rounded-xl border border-amber-500/30 bg-amber-500/[0.07] px-3 py-2 text-[11.5px] text-amber-900 dark:text-amber-200">
            防诈提示：正规央国企招聘绝不以任何名义收取报名费、培训费、押金、内推费或强制购买教材。以下站点采用独立强防护，建议认准下方明文官方域名直达网申。
          </div>
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-2">
            {officialPortals.map((p) => (
              <a
                key={p.id}
                href={p.url}
                target="_blank"
                rel="noopener noreferrer"
                className="group rounded-xl border border-border/80 bg-background/70 px-3 py-2.5 hover:border-primary/45 hover:bg-primary/[0.03] transition-colors flex items-start justify-between gap-2"
              >
                <div className="min-w-0 space-y-0.5">
                  <div className="flex items-center gap-1.5 flex-wrap">
                    <span className="text-xs font-semibold text-foreground group-hover:text-primary transition-colors">
                      {p.name}
                    </span>
                    {p.industry && (
                      <span className="rounded bg-muted px-1.5 py-0.2 text-[10px] text-muted-foreground">
                        {p.industry}
                      </span>
                    )}
                  </div>
                  {p.officialDomain && (
                    <div className="font-mono text-[10.5px] text-emerald-700 dark:text-emerald-300 truncate">
                      {p.officialDomain}
                    </div>
                  )}
                  {p.note && (
                    <div className="text-[10.5px] text-muted-foreground line-clamp-1">{p.note}</div>
                  )}
                </div>
                <ExternalLink className="h-3.5 w-3.5 text-muted-foreground group-hover:text-primary shrink-0 mt-0.5" />
              </a>
            ))}
          </div>
        </CollapsibleSection>
      )}

      {/* 央国企全年招考月历卡片（默认折叠，标题行透出当月重点） */}
      {calendarMilestones.length > 0 && (
        <CollapsibleSection
          variant="card"
          open={calendarOpen}
          onOpenChange={setCalendarOpen}
          icon={<Calendar className="h-4 w-4 text-primary" />}
          title="央国企全年招考时间轴"
          badge={
            activeMilestone ? (
              <span className="rounded-full bg-emerald-500/12 px-2 py-0.5 text-[10.5px] font-medium text-emerald-700 dark:text-emerald-300">
                {activeMilestone.months} 当月重点
              </span>
            ) : undefined
          }
          summary={
            activeMilestone
              ? activeMilestone.title
              : `${calendarMilestones.length} 个全年关键招考节点（0-Key 备考节奏参考）`
          }
          expandLabel="查看全年节奏"
          collapseLabel="收起"
        >
          <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-2.5">
            {calendarMilestones.map((m, idx) => {
              const active = isCurrentMilestone(m.months)
              return (
                <div
                  key={`${m.months}-${idx}`}
                  className={`rounded-xl border p-3 space-y-1.5 ${
                    active
                      ? 'border-primary/50 bg-primary/[0.06]'
                      : 'border-border/75 bg-muted/15'
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="rounded-md bg-primary/12 px-2 py-0.5 text-[11px] font-semibold text-primary tabular-nums">
                      {m.months}
                    </span>
                    {active && (
                      <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[10px] font-semibold text-emerald-700 dark:text-emerald-300">
                        当月重点
                      </span>
                    )}
                  </div>
                  <div className="text-xs font-semibold text-foreground">{m.title}</div>
                  {m.targetAudience && (
                    <div className="text-[11px] text-muted-foreground">适用人群：{m.targetAudience}</div>
                  )}
                  {m.tip && (
                    <p className="text-[11px] text-foreground/80 leading-4">{m.tip}</p>
                  )}
                </div>
              )
            })}
          </div>
        </CollapsibleSection>
      )}
    </div>
  )
}
