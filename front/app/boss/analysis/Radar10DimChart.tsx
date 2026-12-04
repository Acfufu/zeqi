"use client"

import { useId, useState, useSyncExternalStore } from "react"
import { useTheme } from "next-themes"
import type { DimensionScore } from "./BossJobDetailDrawer"

const DIMENSION_ORDER: Array<{ key: string; shortLabel: string; axis: "SUBJECTIVE" | "OBJECTIVE" }> = [
  { key: "role_skill_fit", shortLabel: "技能匹配", axis: "SUBJECTIVE" },
  { key: "personal_growth_fit", shortLabel: "履历增值", axis: "SUBJECTIVE" },
  { key: "salary_fit", shortLabel: "薪资匹配", axis: "SUBJECTIVE" },
  { key: "location_fit", shortLabel: "地点通勤", axis: "SUBJECTIVE" },
  { key: "welfare_fit", shortLabel: "作息福利", axis: "SUBJECTIVE" },
  { key: "role_coreness", shortLabel: "岗位核心", axis: "OBJECTIVE" },
  { key: "company_stability", shortLabel: "公司稳定", axis: "OBJECTIVE" },
  { key: "job_freshness", shortLabel: "新鲜活跃", axis: "OBJECTIVE" },
  { key: "project_funding", shortLabel: "项目资金", axis: "OBJECTIVE" },
  { key: "industry_outlook", shortLabel: "行业前景", axis: "OBJECTIVE" },
]

export type RadarCompareSeries = {
  id: string
  label: string
  color: string
  dimensions?: Record<string, DimensionScore> | null
}

const emptySubscribe = () => () => {}

export default function Radar10DimChart({
  aiDimensions,
  preScreenDimensions,
  compareSeries,
  size = 264,
  title,
  badge,
  defaultShowPreOverlay = true,
}: {
  aiDimensions?: Record<string, DimensionScore> | null
  preScreenDimensions?: Record<string, DimensionScore> | null
  compareSeries?: RadarCompareSeries[] | null
  size?: number
  title?: string
  badge?: string
  defaultShowPreOverlay?: boolean
}) {
  const gradId = `radar-fill-${useId().replace(/:/g, "")}`
  const { theme, resolvedTheme } = useTheme()
  const mounted = useSyncExternalStore(emptySubscribe, () => true, () => false)
  const [showPreOverlay, setShowPreOverlay] = useState(defaultShowPreOverlay)
  const [hoverSeriesId, setHoverSeriesId] = useState<string | null>(null)

  const isCeladon = mounted ? (theme === "celadon" || resolvedTheme === "celadon") : true
  const isWhale = mounted && (theme === "whale" || resolvedTheme === "whale")
  const isCompareMode = Array.isArray(compareSeries) && compareSeries.length > 0

  const padX = 56
  const vbW = size + padX * 2
  const vbH = size
  const cx = vbW / 2
  const cy = vbH / 2
  const maxR = size * 0.355
  const labelGap = size >= 250 ? 17 : 15
  const n = DIMENSION_ORDER.length

  const pointAtRadius = (idx: number, radius: number): [number, number] => {
    const angle = -Math.PI / 2 + (idx * 2 * Math.PI) / n
    return [cx + radius * Math.cos(angle), cy + radius * Math.sin(angle)]
  }

  const pointAt = (idx: number, pct: number): [number, number] =>
    pointAtRadius(idx, (Math.max(0, Math.min(100, pct)) / 100) * maxR)

  const extractValues = (dims?: Record<string, DimensionScore> | null) =>
    DIMENSION_ORDER.map((d) => {
      const item = dims?.[d.key]
      return item?.status === "SCORED" && item.score != null ? Math.max(0, Math.min(100, Number(item.score))) : null
    })

  const buildClosedPath = (values: Array<number | null>, indices: number[]) => {
    if (indices.length < 2) return ""
    const d = indices
      .map((idx, step) => {
        const [x, y] = pointAt(idx, values[idx] ?? 0)
        return `${step === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`
      })
      .join(" ")
    return indices.length >= 3 ? `${d} Z` : d
  }

  const aiValues = extractValues(aiDimensions)
  const preValues = extractValues(preScreenDimensions)
  const aiScoredIndices = aiValues.map((v, i) => (v != null ? i : -1)).filter((i) => i >= 0)
  const preScoredIndices = preValues.map((v, i) => (v != null ? i : -1)).filter((i) => i >= 0)
  const hasPreOverlay = !isCompareMode && preScoredIndices.length >= 2

  const gridLevels = [25, 50, 75, 100]

  const parsedCompare = isCompareMode
    ? compareSeries!.map((s) => {
        const values = extractValues(s.dimensions)
        const indices = values.map((v, i) => (v != null ? i : -1)).filter((i) => i >= 0)
        return { ...s, values, indices }
      })
    : []

  return (
    <div className="flex flex-col items-center justify-between w-full flex-1">
      {(title || badge || hasPreOverlay) && (
        <div className="w-full flex items-center justify-between gap-2 mb-1.5">
          <div className="flex items-center gap-2 min-w-0">
            {title && <span className="text-xs font-bold text-foreground truncate">{title}</span>}
            {badge && (
              <span className="rounded-full border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-white/[0.05] px-2 py-0.5 text-[10.5px] text-muted-foreground shrink-0">
                {badge}
              </span>
            )}
          </div>
          {hasPreOverlay && (
            <label
              className={`inline-flex items-center gap-1.5 rounded-lg border px-2 py-0.5 text-[11px] cursor-pointer select-none shrink-0 transition-colors ${
                showPreOverlay
                  ? isCeladon
                    ? "border-[#196b67]/35 bg-[#196b67]/[0.09] text-[#145552] font-medium"
                    : isWhale
                    ? "border-[#3262ae]/35 bg-[#3262ae]/[0.09] text-[#233f78] font-medium"
                    : "border-violet-500/35 bg-violet-500/[0.08] text-violet-800 dark:text-violet-300 font-medium"
                  : "border-slate-200 dark:border-white/15 bg-slate-50/80 dark:bg-white/[0.04] text-muted-foreground hover:text-foreground"
              }`}
            >
              <input
                type="checkbox"
                checked={showPreOverlay}
                onChange={(e) => setShowPreOverlay(e.target.checked)}
                className={`h-3 w-3 rounded cursor-pointer ${
                  isCeladon ? "accent-[#196b67]" : isWhale ? "accent-[#3262ae]" : "accent-violet-600"
                }`}
              />
              <span>对照初筛</span>
            </label>
          )}
        </div>
      )}

      <svg
        viewBox={`0 0 ${vbW} ${vbH}`}
        style={{ maxWidth: `${vbW}px` }}
        className="w-full h-auto my-auto select-none"
        role="img"
        aria-label={isCompareMode ? "多岗位 10 维叠加对比雷达图" : "10维主客观深度雷达图"}
      >
        <defs>
          <linearGradient id={gradId} x1="0%" y1="0%" x2="100%" y2="100%">
            <stop
              offset="0%"
              stopColor={isCeladon ? "#196b67" : isWhale ? "#3262ae" : "#8b5cf6"}
              stopOpacity={isCeladon ? "0.24" : isWhale ? "0.25" : "0.26"}
            />
            <stop
              offset="100%"
              stopColor={isCeladon ? "#2b628e" : isWhale ? "#4fa2d8" : "#0ea5e9"}
              stopOpacity={isCeladon ? "0.16" : isWhale ? "0.17" : "0.18"}
            />
          </linearGradient>
        </defs>

        {gridLevels.map((lvl) => (
          <circle
            key={lvl}
            cx={cx}
            cy={cy}
            r={((maxR * lvl) / 100).toFixed(1)}
            fill={
              lvl === 100
                ? isCeladon
                  ? "rgba(25,107,103,0.03)"
                  : isWhale
                  ? "rgba(50,98,174,0.035)"
                  : "rgba(148,163,184,0.035)"
                : "none"
            }
            stroke="currentColor"
            className={isCeladon ? "text-[#c8d6ce]" : isWhale ? "text-[#c5d7ee]" : "text-slate-200 dark:text-white/10"}
            strokeOpacity={lvl === 100 ? 0.95 : 0.65}
            strokeWidth={lvl === 100 ? 1 : 0.8}
          />
        ))}

        {DIMENSION_ORDER.map((dim, i) => {
          const [x2, y2] = pointAt(i, 100)
          const isUnknown = !isCompareMode && aiValues[i] == null
          return (
            <line
              key={dim.key}
              x1={cx}
              y1={cy}
              x2={x2.toFixed(1)}
              y2={y2.toFixed(1)}
              stroke="currentColor"
              className={isCeladon ? "text-[#cfdcd5]" : isWhale ? "text-[#cbddf1]" : "text-slate-200 dark:text-white/10"}
              strokeOpacity={isUnknown ? 0.48 : 0.82}
              strokeWidth={0.8}
              strokeDasharray={isUnknown ? "2 3" : undefined}
            />
          )
        })}

        {isCompareMode ? (
          <>
            {parsedCompare.map((s) => {
              const dimmed = hoverSeriesId != null && hoverSeriesId !== s.id
              return (
                <g key={s.id} opacity={dimmed ? 0.2 : 1} className="transition-opacity duration-150">
                  {s.indices.length >= 2 && (
                    <path
                      d={buildClosedPath(s.values, s.indices)}
                      fill={s.indices.length >= 3 ? s.color : "none"}
                      fillOpacity={hoverSeriesId === s.id ? 0.24 : 0.13}
                      stroke={s.color}
                      strokeOpacity={0.92}
                      strokeWidth={hoverSeriesId === s.id ? 2.4 : 1.75}
                      strokeLinejoin="round"
                    />
                  )}
                  {s.indices.map((idx) => {
                    const [x, y] = pointAt(idx, s.values[idx] ?? 0)
                    return (
                      <circle
                        key={`${s.id}-${idx}`}
                        cx={x.toFixed(1)}
                        cy={y.toFixed(1)}
                        r={hoverSeriesId === s.id ? 4.2 : 3.2}
                        fill={s.color}
                        className="stroke-white dark:stroke-[#171d29]"
                        strokeWidth={1.4}
                      >
                        <title>
                          {s.label} · {DIMENSION_ORDER[idx].shortLabel}：{Math.round(s.values[idx] ?? 0)} 分
                        </title>
                      </circle>
                    )
                  })}
                </g>
              )
            })}
            {DIMENSION_ORDER.map((dim, i) => {
              const [lx, ly] = pointAtRadius(i, maxR + labelGap)
              const anchor = Math.abs(lx - cx) < 10 ? "middle" : lx > cx ? "start" : "end"
              const baseline = i === 0 ? "auto" : i === 5 ? "hanging" : "central"
              const yAdj = i === 0 ? ly + 2 : i === 5 ? ly - 2 : ly
              return (
                <text
                  key={dim.key}
                  x={lx.toFixed(1)}
                  y={yAdj.toFixed(1)}
                  textAnchor={anchor}
                  dominantBaseline={baseline}
                  fontSize="10.5"
                  fontWeight="600"
                  className="fill-slate-600 dark:fill-slate-300"
                >
                  {dim.shortLabel}
                </text>
              )
            })}
          </>
        ) : (
          <>
            {showPreOverlay && hasPreOverlay && (
              <path
                d={buildClosedPath(preValues, preScoredIndices)}
                fill={
                  preScoredIndices.length >= 3
                    ? isCeladon
                      ? "rgba(184,138,68,0.07)"
                      : isWhale
                      ? "rgba(197,160,89,0.08)"
                      : "rgba(148,163,184,0.09)"
                    : "none"
                }
                stroke={isCeladon ? "#b88a44" : isWhale ? "#c5a059" : "#94a3b8"}
                strokeWidth={1.25}
                strokeDasharray="3 3"
                strokeLinejoin="round"
              />
            )}

            {aiScoredIndices.length >= 2 && (
              <path
                d={buildClosedPath(aiValues, aiScoredIndices)}
                fill={aiScoredIndices.length >= 3 ? `url(#${gradId})` : "none"}
                stroke={isCeladon ? "#196b67" : isWhale ? "#3262ae" : "#7c3aed"}
                strokeOpacity={0.86}
                strokeWidth={1.85}
                strokeLinejoin="round"
                strokeLinecap="round"
              />
            )}

            {aiScoredIndices.map((idx) => {
              const dim = DIMENSION_ORDER[idx]
              const val = aiValues[idx] ?? 0
              const preVal = preValues[idx]
              const [x, y] = pointAt(idx, val)
              const color = isCeladon
                ? val >= 90
                  ? "#c84b37"
                  : dim.axis === "SUBJECTIVE"
                  ? "#196b67"
                  : "#2b628e"
                : isWhale
                ? val >= 90
                  ? "#c59a45"
                  : dim.axis === "SUBJECTIVE"
                  ? "#3262ae"
                  : "#2b7db8"
                : dim.axis === "SUBJECTIVE"
                ? "#7c3aed"
                : "#0284c7"
              return (
                <circle
                  key={`dot-${dim.key}`}
                  cx={x.toFixed(1)}
                  cy={y.toFixed(1)}
                  r={4}
                  fill={color}
                  className="stroke-white dark:stroke-[#171d29]"
                  strokeWidth={1.8}
                >
                  <title>
                    {dim.shortLabel}：AI {Math.round(val)} 分
                    {preVal != null ? `（初筛 ${Math.round(preVal)} 分）` : ""}
                  </title>
                </circle>
              )
            })}

            {DIMENSION_ORDER.map((dim, i) => {
              const [lx, ly] = pointAtRadius(i, maxR + labelGap)
              const val = aiValues[i]
              const anchor = Math.abs(lx - cx) < 10 ? "middle" : lx > cx ? "start" : "end"
              const baseline = i === 0 ? "auto" : i === 5 ? "hanging" : "central"
              const yAdj = i === 0 ? ly + 2 : i === 5 ? ly - 2 : ly
              const isSub = dim.axis === "SUBJECTIVE"
              return (
                <text
                  key={dim.key}
                  x={lx.toFixed(1)}
                  y={yAdj.toFixed(1)}
                  textAnchor={anchor}
                  dominantBaseline={baseline}
                  fontSize="10.5"
                  fontWeight={val == null ? "400" : "600"}
                  className={
                    val == null
                      ? isCeladon || isWhale
                        ? "fill-[#9a7432]"
                        : "fill-slate-400/80 dark:fill-slate-500"
                      : isCeladon
                      ? isSub
                        ? "fill-[#145552]"
                        : "fill-[#214d70]"
                      : isWhale
                      ? isSub
                        ? "fill-[#244a8a]"
                        : "fill-[#236194]"
                      : isSub
                      ? "fill-violet-700 dark:fill-violet-300"
                      : "fill-sky-700 dark:fill-sky-300"
                  }
                >
                  <title>
                    {val == null
                      ? `${dim.shortLabel}：待查证 (UNKNOWN)`
                      : `${dim.shortLabel}：${Math.round(val)} 分`}
                  </title>
                  {dim.shortLabel} {val == null ? "?" : Math.round(val)}
                </text>
              )
            })}
          </>
        )}
      </svg>

      {isCompareMode ? (
        <div className="mt-2 flex flex-wrap items-center justify-center gap-2 text-[11px]">
          {parsedCompare.map((s) => (
            <button
              key={s.id}
              type="button"
              onMouseEnter={() => setHoverSeriesId(s.id)}
              onMouseLeave={() => setHoverSeriesId(null)}
              onClick={() => setHoverSeriesId((prev) => (prev === s.id ? null : s.id))}
              className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 transition-all ${
                hoverSeriesId === s.id
                  ? "border-slate-400 dark:border-white/30 bg-slate-100 dark:bg-white/10 font-semibold text-foreground"
                  : "border-slate-200/80 dark:border-white/10 bg-white dark:bg-[#171d29] text-muted-foreground hover:text-foreground"
              }`}
            >
              <span className="h-2.5 w-2.5 rounded-full shrink-0" style={{ backgroundColor: s.color }} />
              <span className="max-w-[160px] truncate">{s.label}</span>
            </button>
          ))}
        </div>
      ) : (
        <div className="mt-2 flex flex-wrap items-center justify-center gap-x-3.5 gap-y-1 text-[11px] text-muted-foreground">
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-flex items-center gap-0.5">
              <span
                className={`inline-block h-2 w-2 rounded-full ${
                  isCeladon ? "bg-[#196b67]" : isWhale ? "bg-[#3262ae]" : "bg-violet-600"
                }`}
              />
              <span
                className={`inline-block h-2 w-2 rounded-full ${
                  isCeladon ? "bg-[#2b628e]" : isWhale ? "bg-[#2b7db8]" : "bg-sky-600"
                }`}
              />
              {isCeladon && <span className="inline-block h-2 w-2 rounded-full bg-[#c84b37]" />}
              {isWhale && <span className="inline-block h-2 w-2 rounded-full bg-[#c59a45]" />}
            </span>
            {isCeladon
              ? "AI 深度（青主观 / 靛客观 / 朱砂≥90）"
              : isWhale
              ? "AI 深度（鲸蓝主观 / 晴海客观 / 鎏金≥90）"
              : "AI 深度（紫主观 / 蓝客观）"}
          </span>
          {showPreOverlay && hasPreOverlay && (
            <span className="inline-flex items-center gap-1.5">
              <span
                className={`inline-block h-0.5 w-3.5 border-t-2 border-dashed ${
                  isCeladon ? "border-[#b88a44]" : isWhale ? "border-[#c5a059]" : "border-slate-400"
                }`}
              />
              规则初筛对照
            </span>
          )}
        </div>
      )}
    </div>
  )
}
