'use client'

import {
  BarChart3,
  Layers,
  Tag,
  TrendingUp,
} from 'lucide-react'
import PlatformBrandLogo from '@/app/components/PlatformBrandLogo'
import type { ExploreSearchAnalyticsDto } from '@/lib/explore-search'

/**
 * 精简版 0-Key 综合数据图表内容（受父级洞察条按需展开，不默认撑满首屏，且自动隐藏 0 岗空薪资段）。
 */
export default function ExploreAnalyticsPanel({
  analytics,
}: {
  analytics: ExploreSearchAnalyticsDto | null
}) {
  if (!analytics || analytics.totalCount <= 0) {
    return null
  }

  const nonZeroSalaryBuckets = analytics.salaryBuckets.filter((b) => b.count > 0)
  const maxSalaryBucket = Math.max(1, ...nonZeroSalaryBuckets.map((b) => b.count))
  const maxPlatformMedian = Math.max(
    1,
    ...analytics.platformComparisons.map((p) => p.salaryMedianK ?? 0)
  )
  const maxExpCount = Math.max(1, ...analytics.experienceBuckets.map((b) => b.count))
  const maxDegCount = Math.max(1, ...analytics.degreeBuckets.map((b) => b.count))

  return (
    <div className="grid grid-cols-1 lg:grid-cols-3 gap-3.5 pt-3 border-t border-slate-100 dark:border-white/10">
      {/* 1. 薪资分布与跨平台对照 */}
      <div className="space-y-2.5 rounded-xl bg-slate-50/70 dark:bg-white/[0.03] p-3">
        <div className="flex items-center justify-between">
          <h3 className="text-xs font-semibold text-foreground flex items-center gap-1.5">
            <TrendingUp className="h-3.5 w-3.5 text-orange-500" />
            薪资区间与平台对照
          </h3>
          <span className="text-[11px] text-muted-foreground tabular-nums">
            有效标价 {analytics.salaryValidCount} 岗
          </span>
        </div>

        {nonZeroSalaryBuckets.length > 0 ? (
          <div className="space-y-1.5">
            {nonZeroSalaryBuckets.map((b) => (
              <div key={b.label} className="flex items-center gap-2 text-[11px]">
                <span className="w-14 shrink-0 text-muted-foreground tabular-nums">{b.label}</span>
                <div className="flex-1 h-2 rounded-full bg-slate-200/70 dark:bg-white/10 overflow-hidden">
                  <div
                    className="h-full rounded-full bg-primary/75 transition-all duration-300"
                    style={{ width: `${Math.max(10, (b.count / maxSalaryBucket) * 100)}%` }}
                  />
                </div>
                <span className="w-10 text-right text-foreground/85 tabular-nums">{b.count} 岗</span>
              </div>
            ))}
          </div>
        ) : (
          <div className="py-3 text-center text-xs text-muted-foreground">暂无可解析月薪区间</div>
        )}

        {analytics.platformComparisons.length > 0 && (
          <div className="pt-2 border-t border-slate-200/60 dark:border-white/10 space-y-1.5">
            {analytics.platformComparisons.map((pc) => {
              const widthPct =
                pc.salaryMedianK != null ? Math.max(12, (pc.salaryMedianK / maxPlatformMedian) * 100) : 0
              return (
                <div key={pc.platform} className="flex items-center gap-2 text-[11px]">
                  <span className="inline-flex w-16 shrink-0 items-center gap-1.5 text-foreground/85 font-medium">
                    <PlatformBrandLogo platform={pc.platform} className="h-4 w-4" />
                    <span className="truncate">{pc.platformLabel}</span>
                  </span>
                  <div className="flex-1 h-1.5 rounded-full bg-slate-200/70 dark:bg-white/10 overflow-hidden">
                    <div className="h-full rounded-full bg-orange-500/80" style={{ width: `${widthPct}%` }} />
                  </div>
                  <span className="w-24 text-right tabular-nums text-foreground/85">
                    {pc.salaryMedianK != null ? `中位 ${pc.salaryMedianK}K` : '薪资未知'} · {pc.jobCount}岗
                  </span>
                </div>
              )
            })}
          </div>
        )}
      </div>

      {/* 2. 经验与学历门槛 */}
      <div className="space-y-2.5 rounded-xl bg-slate-50/70 dark:bg-white/[0.03] p-3">
        <div className="flex items-center justify-between">
          <h3 className="text-xs font-semibold text-foreground flex items-center gap-1.5">
            <Layers className="h-3.5 w-3.5 text-primary" />
            经验与学历门槛
          </h3>
          <span className="text-[11px] text-muted-foreground">门槛分布</span>
        </div>

        <div className="space-y-1.5">
          {analytics.experienceBuckets.map((b) => (
            <div key={b.label} className="flex items-center gap-2 text-[11px]">
              <span className="w-16 shrink-0 text-muted-foreground truncate">{b.label}</span>
              <div className="flex-1 h-2 rounded-full bg-slate-200/70 dark:bg-white/10 overflow-hidden">
                <div
                  className="h-full rounded-full bg-teal-600/75 dark:bg-teal-400/75"
                  style={{ width: `${Math.max(10, (b.count / maxExpCount) * 100)}%` }}
                />
              </div>
              <span className="w-16 text-right tabular-nums text-foreground/85">
                {b.count} ({b.ratio}%)
              </span>
            </div>
          ))}
        </div>

        {analytics.degreeBuckets.length > 0 && (
          <div className="pt-2 border-t border-slate-200/60 dark:border-white/10 space-y-1.5">
            {analytics.degreeBuckets.map((b) => (
              <div key={b.label} className="flex items-center gap-2 text-[11px]">
                <span className="w-16 shrink-0 text-muted-foreground truncate">{b.label}</span>
                <div className="flex-1 h-2 rounded-full bg-slate-200/70 dark:bg-white/10 overflow-hidden">
                  <div
                    className="h-full rounded-full bg-indigo-500/75 dark:bg-indigo-400/75"
                    style={{ width: `${Math.max(10, (b.count / maxDegCount) * 100)}%` }}
                  />
                </div>
                <span className="w-16 text-right tabular-nums text-foreground/85">
                  {b.count} ({b.ratio}%)
                </span>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* 3. 高频技能与城市 */}
      <div className="space-y-2.5 rounded-xl bg-slate-50/70 dark:bg-white/[0.03] p-3">
        <div className="flex items-center justify-between">
          <h3 className="text-xs font-semibold text-foreground flex items-center gap-1.5">
            <Tag className="h-3.5 w-3.5 text-primary" />
            高频技能词
          </h3>
          <span className="text-[11px] text-muted-foreground">已过滤行业/福利杂词</span>
        </div>

        {analytics.topSkills.length > 0 ? (
          <div className="flex flex-wrap gap-1.5">
            {analytics.topSkills.slice(0, 10).map((sk, idx) => (
              <span
                key={sk.label}
                className={`inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium ${
                  idx < 3
                    ? 'bg-primary/12 text-primary'
                    : 'bg-white dark:bg-white/8 text-foreground/80 border border-slate-200/70 dark:border-white/10'
                }`}
              >
                <span>{sk.label}</span>
                <span className="text-[10px] opacity-70 tabular-nums">{sk.count}</span>
              </span>
            ))}
          </div>
        ) : (
          <div className="py-3 text-center text-xs text-muted-foreground">
            补拉代表岗完整 JD 后可提取更多技能词
          </div>
        )}

        {analytics.topCities.length > 1 && (
          <div className="pt-2 border-t border-slate-200/60 dark:border-white/10 flex flex-wrap items-center gap-1.5 text-[11px]">
            <BarChart3 className="h-3 w-3 text-muted-foreground" />
            <span className="text-muted-foreground">分布：</span>
            {analytics.topCities.slice(0, 6).map((c) => (
              <span key={c.label} className="text-foreground/85 tabular-nums">
                {c.label}({c.count})
              </span>
            ))}
          </div>
        )}
      </div>
    </div>
  )
}
