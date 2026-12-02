'use client'

import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import Link from 'next/link'
import { useRouter } from 'next/navigation'
import PageHeader from '@/app/components/PageHeader'
import PlatformBrandLogo from '@/app/components/PlatformBrandLogo'
import TrackFilterBar from '@/app/components/TrackFilterBar'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import MarketInsightsPanel, {
  type MarketInsightsMetaSnapshot,
  type PlatformBreakdownItem,
} from '@/app/boss/analysis/MarketInsightsPanel'
import { DEFAULT_BOSS_FILTER, readJobFilterParams, writeJobFilterParams, type BossFilterState } from '@/app/boss/analysis/AnalysisContent'
import BossJobDetailDrawer, {
  type BossJob,
  type DrawerTab,
  type UserPreferenceHint,
} from '@/app/boss/analysis/BossJobDetailDrawer'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Tooltip } from '@/components/ui/tooltip'
import { API_BASE } from '@/lib/api'
import { isImeSafeEnter } from '@/lib/utils'
import { enqueueAnalysisGroups } from '@/lib/analysis-tasks'
import { getPlatformDescriptor, normalizePlatformId, type PlatformId } from '@/lib/platforms'
import type { JobTrack } from '@/app/preferences/components/job-track-types'
import {
  BiChevronDown,
  BiFilterAlt,
  BiMap,
  BiRefresh,
  BiSearch,
  BiX,
} from 'react-icons/bi'
import { Layers, Loader2, SlidersHorizontal, TrendingUp, Wand2 } from 'lucide-react'

const ALL_PLATFORMS: PlatformId[] = ['boss', 'liepin', 'job51', 'zhilian']

const DEFAULT_PREF_HINT: UserPreferenceHint = {
  homeCity: null,
  coreSkills: [],
  bonusSkills: [],
  preferredDistricts: [],
  expectedSalaryMinK: null,
  expectedSalaryMaxK: null,
  dimensionWeights: {},
}

export default function CrossPlatformMarketPage() {
  const router = useRouter()
  const { privacyMode } = usePrivacy()

  const [tracks, setTracks] = useState<JobTrack[]>([])
  const [selectedTrackId, setSelectedTrackId] = useState<number | null>(null)
  const [selectedPlatforms, setSelectedPlatforms] = useState<PlatformId[]>(ALL_PLATFORMS)

  const [draftFilters, setDraftFilters] = useState<BossFilterState>(DEFAULT_BOSS_FILTER)
  const [appliedFilters, setAppliedFilters] = useState<BossFilterState>(DEFAULT_BOSS_FILTER)
  const [windowDays, setWindowDays] = useState<number>(0)
  const [includeInactive, setIncludeInactive] = useState<boolean>(false)
  const [includeFiltered, setIncludeFiltered] = useState<boolean>(false)
  const [showAdvancedFilters, setShowAdvancedFilters] = useState<boolean>(false)
  const [sourceKeywordCounts, setSourceKeywordCounts] = useState<Array<{ name: string; count: number }>>([])
  const [refreshSignal, setRefreshSignal] = useState<number>(0)
  const [aiSummaryTriggerSeq, setAiSummaryTriggerSeq] = useState<number>(0)
  const [insightsMeta, setInsightsMeta] = useState<MarketInsightsMetaSnapshot>({
    uniqueJobCount: 0,
    crossPlatformMergedCount: 0,
    platformBreakdown: [],
    aiSummaryAvailable: false,
    aiSummaryLoading: false,
    aiSummaryOpen: false,
    loading: true,
  })

  const [prefHint, setPrefHint] = useState<UserPreferenceHint>(DEFAULT_PREF_HINT)
  const [actionNotice, setActionNotice] = useState<{ success: boolean; text: string; privacyText?: string } | null>(null)

  // 原地岗位详情抽屉（点击跨平台地图点位或复扫异动时直接拉取对应平台详情）
  const [drawerPlatform, setDrawerPlatform] = useState<PlatformId>('boss')
  const [drawerJob, setDrawerJob] = useState<BossJob | null>(null)
  const [drawerTab, setDrawerTab] = useState<DrawerTab>('jd')
  const [updatingObsId, setUpdatingObsId] = useState<number | null>(null)
  const [blacklistingCompany, setBlacklistingCompany] = useState<string | null>(null)
  const detailReqRef = useRef(0)
  const closeJobDetail = useCallback(() => {
    detailReqRef.current++
    setDrawerJob(null)
  }, [])
  const selectTrack = useCallback((trackId: number | null) => {
    closeJobDetail()
    setSelectedTrackId(trackId)
  }, [closeJobDetail])

  // 读取 URL 查询参数（?trackId=&location=&keyword=），静态导出安全
  useEffect(() => {
    if (typeof window === 'undefined') return
    const sp = new URLSearchParams(window.location.search)
    const tidRaw = sp.get('trackId')
    if (tidRaw && /^\d+$/.test(tidRaw)) {
      selectTrack(Number(tidRaw))
    }
    const filters = readJobFilterParams(sp)
    if (Object.keys(filters).length) {
      const next = { ...DEFAULT_BOSS_FILTER, ...filters }
      setDraftFilters(next)
      setAppliedFilters(next)
    }
  }, [selectTrack])

  // 加载全部求职岗位轨道
  useEffect(() => {
    let cancelled = false
    fetch(`${API_BASE}/api/tracks`)
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (cancelled) return
        if (Array.isArray(data?.tracks)) {
          setTracks(data.tracks)
        }
      })
      .catch(() => {})
    return () => {
      cancelled = true
    }
  }, [refreshSignal])

  // 加载当前求职岗位（或默认偏好）提示用于详情抽屉高亮
  useEffect(() => {
    let cancelled = false
    const url =
      selectedTrackId != null && selectedTrackId > 0
        ? `${API_BASE}/api/tracks/${selectedTrackId}`
        : `${API_BASE}/api/scoring/profile`
    fetch(url)
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (cancelled || !data?.profile) return
        const p = data.profile
        setPrefHint({
          homeCity: typeof p.homeCity === 'string' && p.homeCity.trim() ? p.homeCity.trim() : null,
          coreSkills: Array.isArray(p.coreSkills) ? p.coreSkills : [],
          bonusSkills: Array.isArray(p.bonusSkills) ? p.bonusSkills : [],
          preferredDistricts: Array.isArray(p.preferredDistricts) ? p.preferredDistricts : [],
          expectedSalaryMinK: p.expectedSalaryMinK ?? null,
          expectedSalaryMaxK: p.expectedSalaryMaxK ?? null,
          dimensionWeights: p.dimensionStars && typeof p.dimensionStars === 'object' ? p.dimensionStars : {},
        })
      })
      .catch(() => {})
    return () => {
      cancelled = true
    }
  }, [selectedTrackId])

  const platformBreakdownMap = useMemo(() => {
    const map = new Map<string, PlatformBreakdownItem>()
    for (const item of insightsMeta.platformBreakdown) {
      map.set(normalizePlatformId(item.platform), item)
    }
    return map
  }, [insightsMeta.platformBreakdown])

  const allPlatformsSelected = selectedPlatforms.length === ALL_PLATFORMS.length

  const togglePlatform = (pf: PlatformId) => {
    setSelectedPlatforms((prev) => {
      if (prev.includes(pf)) {
        if (prev.length === 1) return prev // 至少保留 1 个平台
        return prev.filter((x) => x !== pf)
      }
      return [...prev, pf]
    })
  }

  const updateDraft = (patch: Partial<BossFilterState> | ((prev: BossFilterState) => BossFilterState)) => {
    setDraftFilters((prev) => (typeof patch === 'function' ? patch(prev) : { ...prev, ...patch }))
  }

  const applyFilters = (next?: BossFilterState) => {
    const target = next ?? draftFilters
    setAppliedFilters({ ...target })
    setRefreshSignal((n) => n + 1)
  }

  const resetAllFilters = () => {
    setDraftFilters(DEFAULT_BOSS_FILTER)
    setAppliedFilters(DEFAULT_BOSS_FILTER)
    setSelectedPlatforms(ALL_PLATFORMS)
    setWindowDays(0)
    setIncludeInactive(false)
    setIncludeFiltered(false)
    setRefreshSignal((n) => n + 1)
  }

  const statusOptions = ['未投递', '已投递', '已过滤', '投递失败']

  const advancedFilterCount =
    draftFilters.statuses.length +
    (draftFilters.filterHeadhunter ? 1 : 0) +
    (includeInactive ? 1 : 0) +
    (includeFiltered ? 1 : 0) +
    (draftFilters.experience.trim() ? 1 : 0) +
    (draftFilters.degree.trim() ? 1 : 0) +
    (draftFilters.minK.trim() ? 1 : 0) +
    (draftFilters.maxK.trim() ? 1 : 0)

  const hasAnyFilter =
    !allPlatformsSelected ||
    Boolean(draftFilters.keyword.trim() || draftFilters.location.trim() || draftFilters.industry.trim() || draftFilters.sourceKeyword.trim()) ||
    advancedFilterCount > 0 ||
    windowDays !== 0

  const handleOpenJobDetail = useCallback(
    async (jobId: number, targetPlatform?: PlatformId) => {
      const pf = normalizePlatformId(targetPlatform || 'boss')
      const reqId = ++detailReqRef.current
      try {
        const qs = selectedTrackId != null && selectedTrackId > 0 ? `?trackId=${selectedTrackId}` : ''
        const res = await fetch(`${API_BASE}/api/scoring/${pf}/recommendations/${jobId}${qs}`)
        if (!res.ok) throw new Error(`HTTP ${res.status}`)
        const payload = await res.json()
        if (reqId !== detailReqRef.current) return
        if (payload?.success && payload?.item) {
          setDrawerPlatform(pf)
          setDrawerJob(payload.item as BossJob)
          setDrawerTab('jd')
        } else {
          setActionNotice({ success: false, text: '未找到该岗位记录，可能已被清理' })
        }
      } catch {
        if (reqId === detailReqRef.current) {
          setActionNotice({ success: false, text: '加载岗位详情失败，请确认后端运行正常' })
        }
      }
    },
    [selectedTrackId]
  )

  const primaryPlatformForListJump = useMemo<PlatformId>(() => {
    return [...selectedPlatforms].sort((a, b) =>
      (platformBreakdownMap.get(b)?.uniqueJobCount ?? 0) - (platformBreakdownMap.get(a)?.uniqueJobCount ?? 0)
        || ALL_PLATFORMS.indexOf(a) - ALL_PLATFORMS.indexOf(b)
    )[0] ?? 'boss'
  }, [selectedPlatforms, platformBreakdownMap])

  const handleNavigateToJobs = useCallback(
    (intent: { location?: string; keyword?: string; industry?: string; grades?: string[] }) => {
      const pfDesc = getPlatformDescriptor(primaryPlatformForListJump)
      const params = new URLSearchParams({ tab: 'jobs' })
      if (selectedTrackId != null && selectedTrackId > 0) params.set('trackId', String(selectedTrackId))
      writeJobFilterParams(params, {
        ...appliedFilters,
        keyword: intent.keyword ?? appliedFilters.keyword,
        location: intent.location ?? appliedFilters.location,
        industry: intent.industry ?? appliedFilters.industry,
      })
      if (intent.grades?.length) params.set('grades', intent.grades.join(','))
      if (includeInactive) params.set('observationFilter', 'ALL')
      router.push(`${pfDesc.routePath}?${params.toString()}`)
    },
    [appliedFilters, includeInactive, primaryPlatformForListJump, router, selectedTrackId]
  )

  const handleDrawerToggleIgnore = async (job: BossJob) => {
    if (updatingObsId != null) return
    const nextStatus = job.userIgnored || job.observationStatus === 'IGNORED' ? 'ACTIVE' : 'IGNORED'
    try {
      setUpdatingObsId(job.id)
      const res = await fetch(`${API_BASE}/api/scoring/${drawerPlatform}/jobs/${job.id}/observation-status`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ status: nextStatus }),
      })
      const data = await res.json().catch(() => ({}))
      setActionNotice({
        success: Boolean(res.ok && data.success),
        text: data.message || (nextStatus === 'IGNORED' ? '已忽略该岗位' : '已恢复该岗位'),
      })
      if (res.ok && data.success) {
        setRefreshSignal((n) => n + 1)
        void handleOpenJobDetail(job.id, drawerPlatform)
      }
    } catch {
      setActionNotice({ success: false, text: '更新岗位状态失败' })
    } finally {
      setUpdatingObsId(null)
    }
  }

  const handleDrawerMarkClosed = async (job: BossJob) => {
    if (updatingObsId != null) return
    const nextStatus = job.userArchived ? 'ACTIVE' : 'CLOSED_CONFIRMED'
    try {
      setUpdatingObsId(job.id)
      const res = await fetch(`${API_BASE}/api/scoring/${drawerPlatform}/jobs/${job.id}/observation-status`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ status: nextStatus }),
      })
      const data = await res.json().catch(() => ({}))
      setActionNotice({
        success: Boolean(res.ok && data.success),
        text: data.message || (job.userArchived ? '已取消手动归档' : '已手动归档该岗位'),
      })
      if (res.ok && data.success) {
        setRefreshSignal((n) => n + 1)
        void handleOpenJobDetail(job.id, drawerPlatform)
      }
    } catch {
      setActionNotice({ success: false, text: '归档操作失败' })
    } finally {
      setUpdatingObsId(null)
    }
  }

  const handleDrawerBlacklist = async (companyName?: string) => {
    const name = (companyName || '').trim()
    if (!name || blacklistingCompany) return
    try {
      setBlacklistingCompany(name)
      const res = await fetch(`${API_BASE}/api/boss/config/blacklist`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ type: 'company', value: name }),
      })
      setActionNotice({
        success: res.ok,
        text: res.ok ? `已将「${name}」加入全局黑名单` : '加入黑名单失败',
        privacyText: res.ok ? '已加入全局公司黑名单' : '加入黑名单失败',
      })
      if (res.ok) {
        setRefreshSignal((n) => n + 1)
      }
    } catch {
      setActionNotice({ success: false, text: '加入黑名单失败' })
    } finally {
      setBlacklistingCompany(null)
    }
  }

  const handleDrawerQueueAi = async (jobs: BossJob[], forceRefresh = false, explicitTrackId?: number | null) => {
    try {
      const data = await enqueueAnalysisGroups(
        drawerPlatform,
        jobs,
        explicitTrackId ?? selectedTrackId,
        forceRefresh
      )
      setActionNotice({
        success: Boolean(data.success),
        text: data.message || (data.success ? '已提交 AI 深度分析队列' : '提交 AI 深度分析失败'),
      })
    } catch {
      setActionNotice({ success: false, text: '提交 AI 深度分析队列失败' })
    }
  }

  return (
    <div className="space-y-4">
      <PageHeader
        compact
        celadonArt="bamboo"
        icon={<TrendingUp className="h-6 w-6" />}
        iconClass="text-teal-600 dark:text-teal-400"
        accentBgClass="bg-teal-500/12 dark:bg-teal-500/20"
        title="市场行情大盘"
        badge={
          <span className="inline-flex items-center rounded-full border border-teal-500/30 bg-teal-500/10 px-2 py-0.5 text-[11px] font-medium text-teal-700 dark:text-teal-300">
            查 · 跨 4 平台聚合
          </span>
        }
        subtitle="跨 Boss直聘 / 猎聘 / 51job / 智联去重聚合真实薪资分位、全行业技能需求与商圈聚集，辅助定方向与谈薪议价"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Tooltip
              content={
                insightsMeta.aiSummaryAvailable
                  ? '基于当前筛选样本（本地脱敏）按需提炼词典外的 JD 隐性要求与谈薪锚点，默认 0 Token'
                  : '配置外部 AI 模型后可按需提炼 JD 隐性要求与议价要点（当前图表 100% 离线可用）'
              }
            >
              <Button
                type="button"
                size="sm"
                variant={insightsMeta.aiSummaryOpen ? 'secondary' : 'default'}
                disabled={insightsMeta.aiSummaryLoading || (insightsMeta.loading && insightsMeta.uniqueJobCount === 0) || insightsMeta.uniqueJobCount === 0}
                onClick={() => setAiSummaryTriggerSeq((n) => n + 1)}
                className={
                  insightsMeta.aiSummaryOpen
                    ? 'h-8 text-xs border border-teal-500/40 bg-teal-500/12 text-teal-800 dark:text-teal-200 hover:bg-teal-500/20'
                    : 'h-8 text-xs bg-teal-600 hover:bg-teal-700 text-white'
                }
              >
                {insightsMeta.aiSummaryLoading ? (
                  <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" />
                ) : (
                  <Wand2 className="mr-1.5 h-3.5 w-3.5" />
                )}
                {insightsMeta.aiSummaryLoading
                  ? 'AI 解读中...'
                  : insightsMeta.aiSummaryOpen
                  ? '收起 AI 解读'
                  : 'AI 解读行情'}
              </Button>
            </Tooltip>
            <Link href={selectedTrackId != null ? `/preferences?trackId=${selectedTrackId}` : '/preferences'}>
              <Button type="button" size="sm" variant="outline" className="h-8 text-xs">
                <SlidersHorizontal className="mr-1.5 h-3.5 w-3.5" />
                求职岗位与期望
              </Button>
            </Link>
          </div>
        }
      />

      {/* 多方向求职岗位筛选胶囊 */}
      <TrackFilterBar
        tracks={tracks}
        selectedTrackId={selectedTrackId}
        onSelect={selectTrack}
      />

      {/* 跨平台聚合范围（融合各平台样本数与中位薪资） + 统一筛选条 */}
      <div className="min-w-0 rounded-2xl border border-[#d7e0ec] dark:border-white/[0.11] bg-white dark:bg-[#171d29] px-3.5 py-3 shadow-[0_1px_2px_rgba(15,23,42,0.06),0_4px_12px_rgba(15,23,42,0.03)] dark:shadow-[0_2px_8px_rgba(0,0,0,0.35)] space-y-2.5">
        {/* 平台范围与样本构成一体化芯片条 */}
        <div className="flex flex-wrap items-center justify-between gap-2 pb-2 border-b border-slate-200/75 dark:border-white/10">
          <div className="flex flex-wrap items-center gap-1.5 text-xs min-w-0">
            <span className="inline-flex items-center gap-1 text-[11px] font-semibold text-muted-foreground mr-0.5 shrink-0">
              <Layers className="h-3.5 w-3.5 text-teal-600 dark:text-teal-400" />
              数据平台
            </span>
            <button
              type="button"
              onClick={() => setSelectedPlatforms(ALL_PLATFORMS)}
              className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-medium border transition-colors ${
                allPlatformsSelected
                  ? 'border-teal-600 bg-teal-600 text-white shadow-sm'
                  : 'border-slate-200 dark:border-white/15 bg-slate-50/80 dark:bg-white/5 text-muted-foreground hover:text-foreground'
              }`}
            >
              <span>全部 4 平台</span>
              {insightsMeta.uniqueJobCount > 0 && (
                <span className={`tabular-nums text-[10.5px] ${allPlatformsSelected ? 'opacity-90' : 'opacity-70'}`}>
                  {insightsMeta.uniqueJobCount}岗
                </span>
              )}
            </button>
            {ALL_PLATFORMS.map((pf) => {
              const desc = getPlatformDescriptor(pf)
              const active = selectedPlatforms.includes(pf)
              const stats = platformBreakdownMap.get(pf)
              const count = stats?.uniqueJobCount ?? 0
              const hasJobs = count > 0
              const tipText = stats
                ? `${desc.displayName}：去重 ${stats.uniqueJobCount} 岗 · 在招 ${stats.activeJobCount} 岗${
                    stats.salaryMedianK != null
                      ? ` · 中位 ${stats.salaryMedianK}K${
                          stats.salaryP25K != null && stats.salaryP75K != null
                            ? ` (P25 ${stats.salaryP25K}–P75 ${stats.salaryP75K}K)`
                            : ''
                        }`
                      : ' · 暂无可解析薪资'
                  } · 占比 ${stats.sharePct}%（点击切换纳入/排除）`
                : `${desc.displayName}（点击切换纳入/排除）`

              return (
                <Tooltip key={pf} content={tipText} maxWidth={320}>
                  <button
                    type="button"
                    onClick={() => togglePlatform(pf)}
                    className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs border transition-colors tabular-nums ${
                      active && hasJobs
                        ? `${desc.badgeClassName} font-semibold`
                        : active
                        ? 'border-slate-200/90 dark:border-white/15 bg-slate-50/70 dark:bg-white/[0.04] text-muted-foreground font-medium'
                        : 'border-dashed border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection text-muted-foreground opacity-55 hover:opacity-100'
                    }`}
                  >
                    <PlatformBrandLogo platform={pf} className="h-3.5 w-3.5 shrink-0" />
                    <span>{desc.shortLabel}</span>
                    {stats ? (
                      hasJobs ? (
                        <span className="text-[10.5px] opacity-85 font-normal">
                          {count}岗{stats.salaryMedianK != null ? `·${stats.salaryMedianK}K` : ''}
                        </span>
                      ) : (
                        <span className="text-[10.5px] opacity-60 font-normal">0</span>
                      )
                    ) : null}
                  </button>
                </Tooltip>
              )
            })}
            {insightsMeta.crossPlatformMergedCount > 0 && (
              <Tooltip content="同一公司、同一城市且同一岗位标题在不同平台重复发布时，已自动去重合并并互补缺失的 JD/坐标字段">
                <span className="inline-flex items-center rounded-full bg-teal-500/12 px-2 py-0.5 text-[10.5px] font-medium text-teal-700 dark:text-teal-300 tabular-nums">
                  跨平台去重 -{insightsMeta.crossPlatformMergedCount}
                </span>
              </Tooltip>
            )}
          </div>
        </div>

        {/* 主搜索与时间窗 */}
        <div
          className="flex flex-wrap items-center gap-1.5"
          onKeyDown={(e) => {
            if (e.target instanceof HTMLInputElement && isImeSafeEnter(e)) applyFilters()
          }}
        >
          <div className="relative flex-1 min-w-[140px]">
            <BiSearch className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground text-base" />
            <Input
              value={draftFilters.keyword}
              onChange={(e) => updateDraft({ keyword: e.target.value })}
              placeholder="搜岗位 / 技能 / 公司 / 行业（回车）"
              className="h-9 pl-8 pr-7 text-sm bg-white/90 dark:bg-blacksection/60"
            />
            {draftFilters.keyword && (
              <button
                type="button"
                aria-label="清空关键词"
                onClick={() => {
                  const next = { ...draftFilters, keyword: '' }
                  setDraftFilters(next)
                  applyFilters(next)
                }}
                className="absolute right-2 top-1/2 -translate-y-1/2 text-muted-foreground hover:text-foreground"
              >
                <BiX className="text-base" />
              </button>
            )}
          </div>

          <div className="relative w-32 2xl:w-40 shrink-0">
            <BiMap className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground text-sm" />
            <Input
              value={draftFilters.location}
              onChange={(e) => updateDraft({ location: e.target.value })}
              placeholder="城市/商圈"
              className="h-9 pl-7 text-sm bg-white/90 dark:bg-blacksection/60"
            />
          </div>

          <div className="inline-flex h-9 items-center rounded-lg border border-slate-200 dark:border-white/15 bg-slate-50/90 dark:bg-blacksection/60 p-0.5 shrink-0">
            {([
              { value: 0, label: '全部' },
              { value: 7, label: '7天' },
              { value: 30, label: '30天' },
              { value: 90, label: '90天' },
            ] as const).map((opt) => (
              <button
                key={opt.value}
                type="button"
                onClick={() => setWindowDays(opt.value)}
                className={`h-7 rounded-md px-2 text-xs font-medium transition-colors ${
                  windowDays === opt.value
                    ? 'bg-blue-600 text-white shadow-sm'
                    : 'text-muted-foreground hover:text-foreground'
                }`}
              >
                {opt.label}
              </button>
            ))}
          </div>

          <Input
            value={draftFilters.industry}
            aria-label="行业"
            placeholder="行业（精确匹配）"
            onChange={(e) => updateDraft({ industry: e.target.value })}
            className="h-9 w-28 2xl:w-36 shrink-0 text-xs"
          />

          <Button
            type="button"
            size="sm"
            variant="outline"
            onClick={() => setShowAdvancedFilters((v) => !v)}
            className={`h-9 px-2.5 text-xs shrink-0 ${
              showAdvancedFilters || advancedFilterCount > 0
                ? 'border-blue-500/60 bg-blue-500/10 text-blue-700 dark:text-blue-300'
                : ''
            }`}
          >
            <BiFilterAlt className="mr-1 text-sm" />
            高级筛选
            {advancedFilterCount > 0 && (
              <span className="ml-1 inline-flex h-4 min-w-4 items-center justify-center rounded-full bg-blue-600 px-1 text-[10px] font-semibold text-white">
                {advancedFilterCount}
              </span>
            )}
            <BiChevronDown className={`ml-0.5 text-sm transition-transform ${showAdvancedFilters ? 'rotate-180' : ''}`} />
          </Button>

          <Button type="button" size="sm" onClick={() => applyFilters()} className="h-9 px-3 text-xs shrink-0">
            筛选
          </Button>

          {hasAnyFilter && (
            <Button
              type="button"
              size="sm"
              variant="ghost"
              onClick={resetAllFilters}
              className="h-9 px-2.5 text-xs text-muted-foreground hover:text-foreground shrink-0"
            >
              重置
            </Button>
          )}

          <Tooltip content="重新加载最新聚合行情数据">
            <Button
              type="button"
              size="sm"
              variant="outline"
              onClick={() => setRefreshSignal((n) => n + 1)}
              aria-label="刷新数据"
              className="h-9 w-9 p-0 shrink-0"
            >
              <BiRefresh className="text-base" />
            </Button>
          </Tooltip>
        </div>

        {/* 抓取来源搜索词快捷分流 */}
        {(sourceKeywordCounts.length > 0 || Boolean(draftFilters.sourceKeyword)) && (
          <div className="flex flex-wrap items-center gap-1.5 pt-0.5 text-xs">
            <span className="text-[11px] font-medium text-muted-foreground mr-0.5">抓取来源词：</span>
            <button
              type="button"
              onClick={() => {
                const next = { ...draftFilters, sourceKeyword: '' }
                setDraftFilters(next)
                applyFilters(next)
              }}
              className={`inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11.5px] font-medium transition-colors border ${
                !draftFilters.sourceKeyword
                  ? 'border-teal-600 bg-teal-500/15 text-teal-800 dark:text-teal-200'
                  : 'border-[#d7e0ec] dark:border-white/15 bg-[#f8fafc] dark:bg-white/[0.04] text-muted-foreground hover:text-foreground'
              }`}
            >
              全部词
            </button>
            {sourceKeywordCounts.slice(0, 16).map((item) => {
              const active = draftFilters.sourceKeyword === item.name
              return (
                <button
                  key={item.name}
                  type="button"
                  onClick={() => {
                    const next = { ...draftFilters, sourceKeyword: active ? '' : item.name }
                    setDraftFilters(next)
                    applyFilters(next)
                  }}
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11.5px] font-medium transition-colors border ${
                    active
                      ? 'border-teal-600 bg-teal-500/15 text-teal-800 dark:text-teal-200'
                      : 'border-[#d7e0ec] dark:border-white/15 bg-[#f8fafc] dark:bg-white/[0.04] text-slate-700 dark:text-slate-300 hover:border-teal-500/50'
                  }`}
                >
                  <span>{item.name}</span>
                  <span className="text-[10.5px] opacity-70 tabular-nums">{item.count}</span>
                </button>
              )
            })}
          </div>
        )}

        {/* 展开高级筛选 */}
        {showAdvancedFilters && (
          <div className="pt-2.5 border-t border-slate-200/80 dark:border-white/10 space-y-2">
            <div className="flex flex-wrap items-center gap-1.5">
              <span className="text-[11px] font-medium text-muted-foreground mr-0.5">投递状态：</span>
              {statusOptions.map((s) => {
                const checked = draftFilters.statuses.includes(s)
                return (
                  <label
                    key={s}
                    className={`inline-flex cursor-pointer items-center gap-1 text-xs rounded-full px-2.5 py-0.5 transition-all border ${
                      checked
                        ? 'border-cyan-500 bg-cyan-500/15 text-cyan-800 dark:border-cyan-400 dark:text-cyan-200 font-medium'
                        : 'border-slate-200 bg-white text-slate-600 hover:border-slate-300 dark:border-white/15 dark:bg-white/5 dark:text-foreground/80'
                    }`}
                  >
                    <input
                      type="checkbox"
                      checked={checked}
                      onChange={(e) => {
                        const nextStatuses = e.target.checked
                          ? Array.from(new Set([...draftFilters.statuses, s]))
                          : draftFilters.statuses.filter((x) => x !== s)
                        const next = { ...draftFilters, statuses: nextStatuses }
                        setDraftFilters(next)
                        applyFilters(next)
                      }}
                      className="sr-only"
                    />
                    {checked ? '✓ ' : ''}
                    {s}
                  </label>
                )
              })}
              <span className="text-slate-300 dark:text-white/15 mx-0.5">|</span>
              <label
                className={`inline-flex cursor-pointer items-center gap-1 text-xs rounded-full px-2.5 py-0.5 transition-all border ${
                  draftFilters.filterHeadhunter
                    ? 'border-teal-500 bg-teal-500/15 text-teal-800 dark:text-teal-200 font-medium'
                    : 'border-slate-200 bg-white text-slate-600 hover:border-slate-300 dark:border-white/15 dark:bg-white/5 dark:text-foreground/80'
                }`}
              >
                <input
                  type="checkbox"
                  checked={draftFilters.filterHeadhunter}
                  onChange={(e) => {
                    const next = { ...draftFilters, filterHeadhunter: e.target.checked }
                    setDraftFilters(next)
                    applyFilters(next)
                  }}
                  className="sr-only"
                />
                {draftFilters.filterHeadhunter ? '✓ ' : ''}过滤猎头
              </label>
              <label
                className={`inline-flex cursor-pointer items-center gap-1 text-xs rounded-full px-2.5 py-0.5 transition-all border ${
                  includeInactive
                    ? 'border-amber-500 bg-amber-500/15 text-amber-800 dark:text-amber-200 font-medium'
                    : 'border-slate-200 bg-white text-slate-600 hover:border-slate-300 dark:border-white/15 dark:bg-white/5 dark:text-foreground/80'
                }`}
              >
                <input
                  type="checkbox"
                  checked={includeInactive}
                  onChange={(e) => setIncludeInactive(e.target.checked)}
                  className="sr-only"
                />
                {includeInactive ? '✓ ' : ''}含已关闭/忽略
              </label>
              <label
                className={`inline-flex cursor-pointer items-center gap-1 text-xs rounded-full px-2.5 py-0.5 transition-all border ${
                  includeFiltered
                    ? 'border-pink-500 bg-pink-500/15 text-pink-700 dark:text-pink-300 font-medium'
                    : 'border-slate-200 bg-white text-slate-600 hover:border-slate-300 dark:border-white/15 dark:bg-white/5 dark:text-foreground/80'
                }`}
              >
                <input
                  type="checkbox"
                  checked={includeFiltered}
                  onChange={(e) => setIncludeFiltered(e.target.checked)}
                  className="sr-only"
                />
                {includeFiltered ? '✓ ' : ''}含已过滤
              </label>
            </div>

            <div
              className="grid grid-cols-2 lg:grid-cols-4 gap-2"
              onKeyDown={(e) => {
                if (e.target instanceof HTMLInputElement && isImeSafeEnter(e)) applyFilters()
              }}
            >
              <div className="flex items-center gap-1.5">
                <Label className="text-[11px] text-muted-foreground shrink-0">经验</Label>
                <Input
                  value={draftFilters.experience}
                  onChange={(e) => updateDraft({ experience: e.target.value })}
                  placeholder="如 3-5年"
                  className="h-8 text-xs"
                />
              </div>
              <div className="flex items-center gap-1.5">
                <Label className="text-[11px] text-muted-foreground shrink-0">学历</Label>
                <Input
                  value={draftFilters.degree}
                  onChange={(e) => updateDraft({ degree: e.target.value })}
                  placeholder="如 本科"
                  className="h-8 text-xs"
                />
              </div>
              <div className="flex items-center gap-1.5">
                <Label className="text-[11px] text-muted-foreground shrink-0">最低K</Label>
                <Input
                  type="number"
                  value={draftFilters.minK}
                  onChange={(e) => updateDraft({ minK: e.target.value })}
                  placeholder="8"
                  className="h-8 text-xs"
                />
              </div>
              <div className="flex items-center gap-1.5">
                <Label className="text-[11px] text-muted-foreground shrink-0">最高K</Label>
                <Input
                  type="number"
                  value={draftFilters.maxK}
                  onChange={(e) => updateDraft({ maxK: e.target.value })}
                  placeholder="30"
                  className="h-8 text-xs"
                />
              </div>
            </div>
          </div>
        )}
      </div>

      {actionNotice && (
        <div
          className={`flex items-center justify-between gap-2 rounded-xl border px-3.5 py-2 text-xs ${
            actionNotice.success
              ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300'
              : 'border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300'
          }`}
        >
          <span>{privacyMode && actionNotice.privacyText ? actionNotice.privacyText : actionNotice.text}</span>
          <button type="button" onClick={() => setActionNotice(null)} className="opacity-70 hover:opacity-100">
            ×
          </button>
        </div>
      )}

      {/* 跨平台聚合大盘主体 */}
      <MarketInsightsPanel
        platform="all"
        selectedPlatforms={selectedPlatforms}
        selectedTrackId={selectedTrackId}
        filters={appliedFilters}
        windowDays={windowDays}
        includeInactive={includeInactive}
        includeFiltered={includeFiltered}
        onToggleIncludeFiltered={() => setIncludeFiltered((v) => !v)}
        refreshSignal={refreshSignal}
        onOpenJobDetail={handleOpenJobDetail}
        onNavigateToJobs={handleNavigateToJobs}
        onSourceKeywordsLoaded={setSourceKeywordCounts}
        showCrossPlatformLink={false}
        aiSummaryTriggerSeq={aiSummaryTriggerSeq}
        hideInlineAiTrigger={true}
        onMetaSnapshot={setInsightsMeta}
      />

      {/* 原地复用右侧详情抽屉（点击跨平台地图点位或复扫异动直接查看 JD 与评分） */}
      <BossJobDetailDrawer
        platform={drawerPlatform}
        job={drawerJob}
        selectedTrackId={selectedTrackId}
        activeTab={drawerTab}
        onTabChange={setDrawerTab}
        currentIndex={drawerJob ? 0 : -1}
        totalOnPage={drawerJob ? 1 : 0}
        onPrev={() => {}}
        onNext={() => {}}
        onClose={closeJobDetail}
        prefHint={prefHint}
        deliveringId={null}
        updatingObsId={updatingObsId}
        blacklistingCompany={blacklistingCompany}
        onDeliver={(targetJob, _customGreeting, explicitTrackId) => {
          const desc = getPlatformDescriptor(drawerPlatform)
          const qs = new URLSearchParams({ tab: 'jobs', jobId: String(targetJob.id) })
          const trackId = explicitTrackId ?? selectedTrackId
          if (trackId != null) qs.set('trackId', String(trackId))
          router.push(`${desc.routePath}?${qs.toString()}`)
        }}
        onToggleIgnore={handleDrawerToggleIgnore}
        onMarkClosed={handleDrawerMarkClosed}
        onBlacklistCompany={handleDrawerBlacklist}
        onQueueAiDeep={handleDrawerQueueAi}
        onReportNotice={setActionNotice}
      />
    </div>
  )
}
