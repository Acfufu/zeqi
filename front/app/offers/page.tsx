'use client'

import { Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import Link from 'next/link'
import { useSearchParams } from 'next/navigation'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'
import { Input } from '@/components/ui/input'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { API_BASE } from '@/lib/api'
import { getPlatformDescriptor, type PlatformId } from '@/lib/platforms'
import { trackerStageMeta, TRACKER_STAGES, type ApplicationStage, type ApplicationTracker } from '@/app/boss/analysis/ApplicationTrackerBar'
import JobIntelPanel, { type ScoreDiff } from '@/app/boss/analysis/JobIntelPanel'
import NegotiationCard from '@/app/boss/analysis/NegotiationCard'
import Radar10DimChart, { type RadarCompareSeries } from '@/app/boss/analysis/Radar10DimChart'
import type { DimensionScore } from '@/app/boss/analysis/BossJobDetailDrawer'
import type { RedFlagItem } from '@/app/boss/analysis/AiDeepReportPanel'
import {
  AlertTriangle,
  CalendarClock,
  Check,
  ExternalLink,
  Loader2,
  MessageSquarePlus,
  Plus,
  RefreshCw,
  Save,
  Scale,
  Search,
  Sparkles,
  Trash2,
  Trophy,
  Wallet,
  X,
} from 'lucide-react'

type WorkspaceItem = {
  platform: PlatformId
  platformLabel: string
  jobId: number
  jobKey: string
  trackId?: number | null
  companyName: string
  jobName: string
  location?: string
  listedSalary?: string
  stage?: string | null
  stageLabel?: string
  interviewRound?: string | null
  nextActionAt?: string | null
  salaryNotes?: string | null
  userNotes?: string | null
  tracked: boolean
  totalScore?: number | null
  grade?: string | null
  evalStage?: string | null
  coverageRatio?: number | null
  intelCount: number
  hasUnappliedIntel: boolean
  redFlagCount: number
  latestDiff?: ScoreDiff | null
  annualCashMidWan?: number | null
  effectiveHourlyWageYuan?: number | null
  compensationSource?: string
  workScheduleLabel?: string
  updatedAt?: string | null
  tracker?: ApplicationTracker | null
}

type WorkspaceData = {
  totalCount: number
  interviewingCount: number
  offerCount: number
  repliedCount: number
  intelEnrichedCount: number
  stageCounts: Record<string, number>
  items: WorkspaceItem[]
  aiConfigured: boolean
}

type CandidateItem = {
  platform: PlatformId
  platformLabel: string
  jobId: number
  jobKey: string
  companyName: string
  jobName: string
  salary?: string
  location?: string
  deliveryStatus?: string
  totalScore?: number | null
  grade?: string | null
  trackId?: number | null
  trackingStatus?: 'ACTIVE' | 'REMOVED' | null
  removedAt?: string | null
}

type OfferRef = Pick<WorkspaceItem, 'platform' | 'jobId' | 'jobKey' | 'trackId'>
type TrackerChanges = { stage?: ApplicationStage; interviewRound?: string; nextActionAt?: string }

type CompareItem = {
  compositeId: string
  platform: PlatformId
  platformLabel: string
  jobId: number
  jobKey: string
  trackId?: number | null
  companyName: string
  jobName: string
  location?: string
  stage?: string | null
  stageLabel?: string
  listedSalary?: string
  totalScore?: number | null
  grade?: string | null
  evalStage?: string | null
  coverageRatio?: number | null
  scoredCount: number
  totalDimensionCount: number
  riskPenalty?: number | null
  dimensions: Record<string, DimensionScore>
  annualCashLowWan?: number | null
  annualCashMidWan?: number | null
  effectiveHourlyWageYuan?: number | null
  workOnlyHourlyWageYuan?: number | null
  compensationSource?: string
  marketPositionLabel?: string
  workScheduleLabel?: string
  commuteMinutesOneWay?: number | null
  probationSummary?: string
  offerDeadline?: string | null
  intelCount: number
  verifiedIntelHighlights: string[]
  pros: string[]
  cons: string[]
  redFlags: RedFlagItem[]
  latestDiff?: ScoreDiff | null
}

type DecisionSummary = {
  focusMode: string
  focusModeLabel: string
  recommendedCompositeId?: string | null
  recommendedLabel?: string | null
  cashWinnerLabel?: string
  hourlyWinnerLabel?: string
  scoreWinnerLabel?: string
  lowRiskWinnerLabel?: string
  tradeOffBullets: string[]
  blindSpotWarnings: string[]
  aiExecutiveReport?: string | null
  modelUsed?: string | null
  generatedAt?: string | null
}

type CompareResponse = {
  items: CompareItem[]
  decisionSummary: DecisionSummary
  aiConfigured: boolean
}

type FocusMode = 'BALANCED' | 'CASH_WLB' | 'GROWTH_PLATFORM'

const STAGE_FILTERS = [
  { key: 'ALL', label: '全部' },
  { key: 'ACTIVE', label: '进行中' },
  { key: 'INTERVIEW', label: '面试中' },
  { key: 'OFFER', label: '已拿 Offer' },
  { key: 'INTEL', label: '已有情报' },
  { key: 'CLOSED', label: '已结束' },
] as const

const COMPARE_COLORS = ['#196b67', '#2563eb', '#d97706', '#7c3aed', '#e11d48']

function compositeKey(platform: string, jobId: number) {
  return `${platform}:${jobId}`
}

function offerKey(item: OfferRef) {
  return `${item.platform}:${item.jobKey}`
}

function comparisonKey(refs: OfferRef[], mode: FocusMode) {
  return JSON.stringify([mode, refs.map(({ platform, jobId, jobKey, trackId }) => [platform, jobId, jobKey, trackId])])
}

function OffersWorkbenchInner() {
  const { privacyMode } = usePrivacy()
  const searchParams = useSearchParams()

  const [mainTab, setMainTab] = useState<'follow' | 'compare'>('follow')
  const [stageFilter, setStageFilter] = useState<string>('ALL')
  const [loading, setLoading] = useState(true)
  const [workspace, setWorkspace] = useState<WorkspaceData | null>(null)
  const [selectedKey, setSelectedKey] = useState<string | null>(null)
  const [detailSubTab, setDetailSubTab] = useState<'intel' | 'negotiation'>('intel')
  const [detailRefreshTick, setDetailRefreshTick] = useState(0)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const stageFilterRef = useRef('ALL')
  const workspaceReqSeq = useRef(0)
  const deepLinkConsumed = useRef<string | null>(null)
  const focusAfterJoin = useRef<string | null>(null)
  const urlPlatform = searchParams.get('platform')
  const urlJobId = Number(searchParams.get('jobId'))
  const deepLinkKey = urlPlatform && Number.isSafeInteger(urlJobId) && urlJobId > 0 ? compositeKey(urlPlatform, urlJobId) : null

  // 多 Offer 横向对比篮子（支持 2~5 项）
  const [compareRefs, setCompareRefs] = useState<OfferRef[]>([])
  const [focusMode, setFocusMode] = useState<FocusMode>('BALANCED')
  const [comparing, setComparing] = useState(false)
  const [generatingAiReport, setGeneratingAiReport] = useState(false)
  const [comparisonResult, setComparisonResult] = useState<{ key: string; result: CompareResponse } | null>(null)
  const comparison = comparisonResult?.key === comparisonKey(compareRefs, focusMode) ? comparisonResult.result : null
  const compareReqSeq = useRef(0)

  // 从岗位库添加跟进 / 对比弹窗
  const [pickerOpen, setPickerOpen] = useState(false)
  const [pickerPurpose, setPickerPurpose] = useState<'follow' | 'compare'>('follow')
  const [pickerFilter, setPickerFilter] = useState<'all' | 'removed'>('all')
  const [removedCandidateCount, setRemovedCandidateCount] = useState(0)
  const [pickerQuery, setPickerQuery] = useState('')
  const [pickerLoading, setPickerLoading] = useState(false)
  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [pickerError, setPickerError] = useState('')
  const candidateReqSeq = useRef(0)
  const [addingCandidateKey, setAddingCandidateKey] = useState<string | null>(null)

  // 专属进度栏：快捷阶段切换 + 面试节点微编辑
  const [stageUpdating, setStageUpdating] = useState(false)
  const [editingSchedule, setEditingSchedule] = useState(false)
  const [draftRound, setDraftRound] = useState('')
  const [draftNextAction, setDraftNextAction] = useState('')

  // 移出跟进确认弹窗（支持可选清空笔记与情报）
  const [removeTarget, setRemoveTarget] = useState<WorkspaceItem | null>(null)
  const [purgeOnRemove, setPurgeOnRemove] = useState(false)
  const [removing, setRemoving] = useState(false)

  // 成功提示条 3.5 秒自动收起
  useEffect(() => {
    if (!notice || !notice.ok) return
    const timer = window.setTimeout(() => setNotice(null), 3500)
    return () => window.clearTimeout(timer)
  }, [notice])

  const loadWorkspace = useCallback(async (stage = stageFilterRef.current) => {
    const seq = ++workspaceReqSeq.current
    const isCurrent = () => seq === workspaceReqSeq.current && stage === stageFilterRef.current
    try {
      setLoading(true)
      const res = await fetch(`${API_BASE}/api/scoring/offers/workspace?stage=${encodeURIComponent(stage)}`, {
        cache: 'no-store',
      })
      const data = await res.json().catch(() => ({}))
      if (!isCurrent()) return
      if (!res.ok || !data.success || !data.workspace) {
        setNotice({ ok: false, text: data.message || '加载面试与 Offer 工作台失败' })
        return
      }
      const next: WorkspaceData = data.workspace
      setWorkspace(next)

      const urlFocus = deepLinkKey !== deepLinkConsumed.current ? deepLinkKey : null
      deepLinkConsumed.current = deepLinkKey
      const joined = focusAfterJoin.current
      focusAfterJoin.current = null
      const target = joined
        ? next.items.find((item) => offerKey(item) === joined)
        : next.items.find((item) => compositeKey(item.platform, item.jobId) === urlFocus)
      const keys = next.items.map((item) => compositeKey(item.platform, item.jobId))
      setSelectedKey((prev) => target ? compositeKey(target.platform, target.jobId) : prev && keys.includes(prev) ? prev : keys[0] ?? null)
    } catch {
      if (isCurrent()) setNotice({ ok: false, text: '无法连接后端加载面试与 Offer 数据' })
    } finally {
      if (isCurrent()) setLoading(false)
    }
  }, [deepLinkKey])

  const selectStageFilter = (stage: string) => {
    stageFilterRef.current = stage
    setStageFilter(stage)
  }

  useEffect(() => {
    void loadWorkspace(stageFilter)
    return () => { workspaceReqSeq.current++ }
  }, [loadWorkspace, stageFilter])

  const selectedItem = useMemo(() => {
    if (!workspace || !selectedKey) return null
    return workspace.items.find((i) => compositeKey(i.platform, i.jobId) === selectedKey) || null
  }, [workspace, selectedKey])

  // 切换选中岗位时同步面试节点草稿并关闭编辑态
  useEffect(() => {
    setEditingSchedule(false)
    setDraftRound(selectedItem?.interviewRound || '')
    setDraftNextAction(selectedItem?.nextActionAt || '')
  }, [selectedKey, selectedItem?.interviewRound, selectedItem?.nextActionAt])

  // 阶段筛选芯片实时计数
  const filterCounts = useMemo<Partial<Record<string, number>>>(() => {
    if (!workspace) return {}
    const sc = workspace.stageCounts || {}
    const closed = (sc.REJECTED ?? 0) + (sc.WITHDRAWN ?? 0)
    return {
      ALL: workspace.totalCount,
      ACTIVE: Math.max(0, workspace.totalCount - closed),
      INTERVIEW: workspace.interviewingCount,
      OFFER: workspace.offerCount,
      INTEL: workspace.intelEnrichedCount,
      CLOSED: closed,
    }
  }, [workspace])

  const updateJobStageOrSchedule = async (
    item: WorkspaceItem,
    changes: TrackerChanges,
    customSuccessMsg?: string
  ) => {
    if (stageUpdating) return false
    try {
      setStageUpdating(true)
      const res = await fetch(`${API_BASE}/api/scoring/${item.platform}/jobs/${item.jobId}/tracker?allowResurrect=false`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(changes),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || !data.success) {
        setNotice({ ok: false, text: data.message || '更新跟进状态失败' })
        return false
      }
      setEditingSchedule(false)
      setNotice({ ok: true, text: customSuccessMsg || data.message || '已更新跟进' })
      await loadWorkspace()
      return true
    } catch {
      setNotice({ ok: false, text: '更新跟进状态失败，请检查后端连接' })
      return false
    } finally {
      setStageUpdating(false)
    }
  }

  const openRemoveDialog = (item: WorkspaceItem) => {
    setPurgeOnRemove(false)
    setRemoveTarget(item)
  }

  const handleConfirmRemoveFromWorkspace = async () => {
    if (!removeTarget || removing || stageUpdating) return
    const target = removeTarget
    const purgeIntel = purgeOnRemove
    const key = compositeKey(target.platform, target.jobId)
    setRemoving(true)
    try {
      const res = await fetch(
        `${API_BASE}/api/scoring/offers/workspace/${target.platform}/${target.jobId}?purgeIntel=${purgeIntel ? 'true' : 'false'}`,
        { method: 'DELETE' }
      )
      const data = await res.json().catch(() => ({}))
      if (!res.ok || !data.success) {
        setNotice({ ok: false, text: data.message || '移出跟进失败' })
        return
      }
      setCompareRefs((prev) => prev.filter((r) => offerKey(r) !== offerKey(target)))
      setSelectedKey((prev) => prev === key ? null : prev)
      setRemoveTarget(null)
      setPurgeOnRemove(false)
      setNotice({ ok: true, text: data.message || (purgeIntel ? '已清空笔记与情报并移出跟进' : '已移出跟进列表') })
      await loadWorkspace()
    } catch {
      setNotice({ ok: false, text: '移出跟进请求失败，请检查后端连接' })
    } finally {
      setRemoving(false)
    }
  }

  const toggleCompareItem = ({ platform, jobId, jobKey, trackId }: OfferRef) => {
    const key = offerKey({ platform, jobId, jobKey })
    setCompareRefs((prev) => {
      if (prev.some((r) => offerKey(r) === key)) {
        return prev.filter((r) => offerKey(r) !== key)
      }
      if (prev.length >= 5) {
        setNotice({ ok: false, text: '单次最多支持横向对比 5 个岗位' })
        return prev
      }
      return [...prev, { platform, jobId, jobKey, trackId }]
    })
  }

  const runCompare = useCallback(async (
    refs: OfferRef[],
    mode: FocusMode,
    useAi: boolean
  ) => {
    const seq = ++compareReqSeq.current
    if (!useAi || refs.length === 0) setComparisonResult(null)
    setComparing(!useAi && refs.length > 0)
    setGeneratingAiReport(useAi && refs.length > 0)
    if (refs.length === 0) {
      return
    }
    try {
      const res = await fetch(`${API_BASE}/api/scoring/offers/compare`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ items: refs.map(({ platform, jobId, trackId }) => ({ platform, jobId, trackId })), focusMode: mode, useAi }),
      })
      const data = await res.json().catch(() => ({}))
      if (seq !== compareReqSeq.current) return
      if (!res.ok || !data.success || !data.comparison) {
        setNotice({ ok: false, text: data.message || '生成多 Offer 对比失败' })
        return
      }
      setComparisonResult({ key: comparisonKey(refs, mode), result: data.comparison })
    } catch {
      if (seq === compareReqSeq.current) setNotice({ ok: false, text: '请求横向对比失败' })
    } finally {
      if (seq === compareReqSeq.current) {
        setComparing(false)
        setGeneratingAiReport(false)
      }
    }
  }, [])

  // 切换到对比页或调整勾选/模式时，自动刷新 0-Key 横向对比矩阵
  useEffect(() => {
    if (mainTab !== 'compare') return
    void runCompare(compareRefs, focusMode, false)
    return () => { compareReqSeq.current++ }
  }, [mainTab, compareRefs, focusMode, runCompare])

  const loadCandidates = useCallback(async (keyword: string, onlyRemoved = false) => {
    const seq = ++candidateReqSeq.current
    setCandidates([])
    setPickerError('')
    try {
      setPickerLoading(true)
      const params = new URLSearchParams({
        keyword: keyword.trim(),
        limit: '24',
        onlyRemoved: onlyRemoved ? 'true' : 'false',
      })
      const res = await fetch(
        `${API_BASE}/api/scoring/offers/candidates?${params.toString()}`,
        { cache: 'no-store' }
      )
      const data = await res.json().catch(() => ({}))
      if (seq !== candidateReqSeq.current) return
      if (res.ok && data.success && Array.isArray(data.items)) {
        setCandidates(data.items)
        if (typeof data.removedCount === 'number') {
          setRemovedCandidateCount(data.removedCount)
        }
      } else {
        setPickerError(data.message || '搜索失败，请重试')
      }
    } catch {
      if (seq === candidateReqSeq.current) setPickerError('搜索失败，请检查后端连接')
    } finally {
      if (seq === candidateReqSeq.current) setPickerLoading(false)
    }
  }, [])

  const openPicker = (purpose: 'follow' | 'compare') => {
    setPickerPurpose(purpose)
    setPickerFilter('all')
    setPickerQuery('')
    setPickerOpen(true)
    void loadCandidates('', false)
  }

  const closePicker = useCallback(() => {
    candidateReqSeq.current++
    setPickerOpen(false)
  }, [])

  useEffect(() => {
    if (!pickerOpen) return
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !addingCandidateKey) {
        event.preventDefault()
        closePicker()
      }
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [pickerOpen, addingCandidateKey, closePicker])

  const handlePickCandidate = async (c: CandidateItem) => {
    const key = compositeKey(c.platform, c.jobId)
    if (pickerPurpose === 'compare') {
      toggleCompareItem(c)
      return
    }
    if (addingCandidateKey) return
    try {
      setAddingCandidateKey(key)
      const res = await fetch(`${API_BASE}/api/scoring/offers/workspace/${c.platform}/${c.jobId}/join`, {
        method: 'POST',
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || !data.success) {
        setNotice({ ok: false, text: data.message || '加入跟进失败' })
        return
      }
      closePicker()
      setNotice({ ok: true, text: `已在跟进中打开「${c.companyName} · ${c.jobName}」` })
      focusAfterJoin.current = offerKey(c)
      if (stageFilterRef.current === 'ALL') {
        await loadWorkspace()
      } else {
        selectStageFilter('ALL')
      }
    } catch {
      setNotice({ ok: false, text: '加入跟进请求失败' })
    } finally {
      setAddingCandidateKey(null)
    }
  }

  const compareRadarSeries: RadarCompareSeries[] = useMemo(() => {
    if (!comparison) return []
    return comparison.items.map((it, idx) => ({
      id: it.compositeId,
      label: `${it.companyName} · ${it.jobName}`,
      color: COMPARE_COLORS[idx % COMPARE_COLORS.length],
      dimensions: it.dimensions,
    }))
  }, [comparison])

  const maxCashInCompare = useMemo(() => {
    if (!comparison) return 1
    return Math.max(1, ...comparison.items.map((i) => i.annualCashMidWan ?? 0))
  }, [comparison])

  const maxHourlyInCompare = useMemo(() => {
    if (!comparison) return 1
    return Math.max(1, ...comparison.items.map((i) => i.effectiveHourlyWageYuan ?? 0))
  }, [comparison])

  return (
    <div className="space-y-5 min-w-0">
      {/* 顶部统一天青控栏 */}
      <div className="celadon-corners relative flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[#d7e0ec] dark:border-white/[0.11] bg-white dark:bg-[#171d29] px-5 py-3.5 shadow-[0_1px_2px_rgba(15,23,42,0.06),0_4px_12px_rgba(15,23,42,0.03)] dark:shadow-[0_2px_8px_rgba(0,0,0,0.35)]">
        <div
          className="celadon-only pointer-events-none select-none absolute inset-0 overflow-hidden rounded-2xl"
          aria-hidden="true"
        >
          <img
            src="/celadon-bamboo.png"
            alt=""
            className="hidden md:block absolute right-0 -top-1 h-[96px] w-auto object-contain object-right opacity-40 [mask-image:linear-gradient(to_right,transparent_0%,black_35%,black_100%)]"
          />
        </div>

        <div className="relative z-10 flex items-center gap-3 min-w-0">
          <div className="p-2.5 rounded-xl bg-primary/10 dark:bg-primary/20 text-primary shrink-0">
            <Scale className="h-5 w-5" />
          </div>
          <div className="flex flex-wrap items-center gap-2.5 min-w-0">
            <h1 className="text-xl font-bold tracking-tight text-slate-900 dark:text-slate-100">面试与 Offer</h1>
            {workspace && (
              <span className="inline-flex items-center gap-2 rounded-full bg-slate-100 dark:bg-white/10 px-2.5 py-0.5 text-[11px] font-medium text-muted-foreground tabular-nums">
                <span>跟进 {workspace.totalCount}</span>
                <span className="opacity-40">·</span>
                <span>面试 {workspace.interviewingCount}</span>
                <span className="opacity-40">·</span>
                <span className={workspace.offerCount > 0 ? 'text-emerald-700 dark:text-emerald-300 font-semibold' : ''}>
                  Offer {workspace.offerCount}
                </span>
              </span>
            )}
          </div>
        </div>

        <div className="relative z-10 flex flex-wrap items-center gap-2.5 shrink-0">
          <div className="inline-flex rounded-xl border border-slate-200/90 dark:border-white/12 bg-slate-50/80 dark:bg-white/[0.04] p-0.5 text-xs">
            <button
              type="button"
              onClick={() => setMainTab('follow')}
              className={`rounded-lg px-3 py-1 font-medium transition-colors ${
                mainTab === 'follow'
                  ? 'bg-white dark:bg-[#171d29] text-foreground shadow-xs'
                  : 'text-muted-foreground hover:text-foreground'
              }`}
            >
              跟进与情报
            </button>
            <button
              type="button"
              onClick={() => setMainTab('compare')}
              className={`rounded-lg px-3 py-1 font-medium transition-colors inline-flex items-center gap-1.5 ${
                mainTab === 'compare'
                  ? 'bg-white dark:bg-[#171d29] text-foreground shadow-xs'
                  : 'text-muted-foreground hover:text-foreground'
              }`}
            >
              <span>多 Offer 对比</span>
              {compareRefs.length > 0 && (
                <span className="rounded-full bg-primary px-1.5 py-0.2 text-[10px] text-primary-foreground tabular-nums">
                  {compareRefs.length}
                </span>
              )}
            </button>
          </div>

          <Button
            type="button"
            size="sm"
            onClick={() => openPicker(mainTab)}
            className="h-8 px-3 text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
          >
            <Plus className="mr-1 h-3.5 w-3.5" />
            {mainTab === 'compare' ? '选择对比岗位' : '添加跟进'}
          </Button>
        </div>
      </div>

      {notice && (
        <div
          className={`flex items-center justify-between gap-2 rounded-xl border px-3.5 py-2 text-xs ${
            notice.ok
              ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300'
              : 'border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300'
          }`}
        >
          <span>{notice.text}</span>
          <button type="button" onClick={() => setNotice(null)} className="opacity-70 hover:opacity-100" aria-label="关闭提示">
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}

      {/* ==================== 视图 1：跟进与情报 ==================== */}
      {mainTab === 'follow' && (
        <div className="space-y-3">
          {/* 阶段筛选芯片条（带实时计数） */}
          <div className="flex flex-wrap items-center justify-between gap-2 px-0.5">
            <div className="flex flex-wrap items-center gap-1.5">
              {STAGE_FILTERS.map((f) => {
                const count = filterCounts[f.key]
                const active = stageFilter === f.key
                return (
                  <button
                    key={f.key}
                    type="button"
                    onClick={() => selectStageFilter(f.key)}
                    className={`inline-flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium transition-colors ${
                      active
                        ? 'border-primary bg-primary text-primary-foreground'
                        : 'border-slate-200/90 dark:border-white/12 bg-white dark:bg-[#171d29] text-muted-foreground hover:text-foreground'
                    }`}
                  >
                    <span>{f.label}</span>
                    {count !== undefined && (
                      <span
                        className={`text-[10.5px] tabular-nums ${
                          active ? 'text-primary-foreground/85' : 'text-muted-foreground/75'
                        }`}
                      >
                        {count}
                      </span>
                    )}
                  </button>
                )
              })}
            </div>
            <div className="flex items-center gap-2 text-xs">
              {compareRefs.length >= 2 && (
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  onClick={() => setMainTab('compare')}
                  className="h-7 px-2.5 text-xs border-primary/40 text-primary"
                >
                  <Scale className="mr-1 h-3 w-3" />
                  对比已选 {compareRefs.length} 个岗位 →
                </Button>
              )}
              <button
                type="button"
                onClick={() => void loadWorkspace(stageFilter)}
                aria-label="刷新列表"
                className="rounded-lg p-1.5 text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground"
              >
                <RefreshCw className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>

          {loading && !workspace ? (
            <Card className="py-14 text-center text-xs text-muted-foreground">正在加载跨平台跟进与情报档案...</Card>
          ) : !workspace || workspace.items.length === 0 ? (
            <Card className="p-6">
              <div className="flex flex-wrap items-center justify-between gap-4">
                <div className="space-y-1">
                  <div className="text-sm font-semibold text-foreground">当前筛选下暂无跟进岗位</div>
                  <div className="text-xs text-muted-foreground">
                    从 4 平台岗位库挑一个正在沟通、面试或意向中的机会加入，即可记录一手情报、增量重评与测算有效时薪。
                  </div>
                </div>
                <Button
                  type="button"
                  size="sm"
                  onClick={() => openPicker('follow')}
                  className="h-8 px-3.5 text-xs bg-primary hover:bg-primary/90 text-primary-foreground shrink-0"
                >
                  <Plus className="mr-1 h-3.5 w-3.5" />
                  从岗位库添加跟进
                </Button>
              </div>
            </Card>
          ) : (
            <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 items-start">
              {/* 左侧紧凑跟进列表（4 列） */}
              <Card className="lg:col-span-4 overflow-hidden">
                <div className="divide-y divide-slate-100 dark:divide-white/[0.07] max-h-[74vh] overflow-y-auto">
                  {workspace.items.map((item) => {
                    const key = compositeKey(item.platform, item.jobId)
                    const active = key === selectedKey
                    const inCompare = compareRefs.some((r) => offerKey(r) === offerKey(item))
                    const stMeta = trackerStageMeta(item.stage)
                    return (
                      <div
                        key={key}
                        className={`group px-3.5 py-3 transition-colors cursor-pointer ${
                          active
                            ? 'bg-primary/[0.07] dark:bg-primary/[0.14]'
                            : 'hover:bg-slate-50/80 dark:hover:bg-white/[0.025]'
                        }`}
                        onClick={() => setSelectedKey(key)}
                      >
                        <div className="flex items-start justify-between gap-2">
                          <div className="min-w-0 flex-1">
                            <div className="flex flex-wrap items-center gap-1.5">
                              <span className="text-[13px] font-semibold text-foreground truncate">{item.jobName}</span>
                              {item.grade && (
                                <span className="rounded bg-primary/12 px-1.5 py-0.2 text-[10px] font-bold text-primary tabular-nums">
                                  {item.grade} · {item.totalScore != null ? item.totalScore.toFixed(1) : '-'}
                                </span>
                              )}
                            </div>
                            <div className="text-[11.5px] text-muted-foreground truncate mt-0.5">
                              {item.companyName}
                              <span className="mx-1 opacity-40">·</span>
                              {item.platformLabel}
                              {item.location ? ` · ${item.location}` : ''}
                            </div>
                          </div>

                          <div className="flex items-center gap-1 shrink-0" onClick={(e) => e.stopPropagation()}>
                            <button
                              type="button"
                              onClick={() => toggleCompareItem(item)}
                              title={inCompare ? '移出对比' : '加入多 Offer 对比'}
                              className={`inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 text-[10.5px] font-medium transition-colors ${
                                inCompare
                                  ? 'border-primary bg-primary text-primary-foreground'
                                  : 'border-slate-200 dark:border-white/15 bg-white dark:bg-[#171d29] text-muted-foreground hover:text-foreground'
                              }`}
                            >
                              {inCompare ? <Check className="h-3 w-3" /> : <Scale className="h-3 w-3" />}
                              对比
                            </button>
                            <button
                              type="button"
                              onClick={() => openRemoveDialog(item)}
                              title="移出跟进列表"
                              aria-label="移出跟进列表"
                              className="rounded-md p-1 text-muted-foreground/70 hover:text-rose-600 hover:bg-rose-500/10 transition-colors"
                            >
                              <Trash2 className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </div>

                        {(item.interviewRound || item.nextActionAt) && (
                          <div className="mt-1.5 inline-flex items-center gap-1.5 rounded-md bg-violet-500/[0.08] px-2 py-0.5 text-[11px] text-violet-800 dark:text-violet-300 max-w-full">
                            <CalendarClock className="h-3 w-3 shrink-0" />
                            <span className="truncate tabular-nums privacy-mask">
                              {[item.interviewRound, item.nextActionAt].filter(Boolean).join(' · ')}
                            </span>
                          </div>
                        )}

                        <div className="mt-2 flex flex-wrap items-center justify-between gap-2 text-[11px]">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span className={`rounded-full border px-2 py-0.2 text-[10.5px] font-medium ${stMeta.chipCls}`}>
                              {item.stageLabel || stMeta.label}
                            </span>
                            {item.intelCount > 0 && (
                              <span className="inline-flex items-center gap-1 rounded-full bg-slate-100 dark:bg-white/10 px-2 py-0.2 text-muted-foreground tabular-nums">
                                <MessageSquarePlus className="h-3 w-3 text-primary" />
                                {item.intelCount} 条
                                {item.hasUnappliedIntel && (
                                  <span className="h-1.5 w-1.5 rounded-full bg-amber-500" title="有新情报待增量重评" />
                                )}
                              </span>
                            )}
                            {item.redFlagCount > 0 && (
                              <span className="inline-flex items-center gap-0.5 text-rose-600 dark:text-rose-400 tabular-nums">
                                <AlertTriangle className="h-3 w-3" />
                                {item.redFlagCount}
                              </span>
                            )}
                          </div>

                          <div className={`text-muted-foreground tabular-nums ${privacyMode ? 'privacy-mask-strong' : ''}`}>
                            {item.annualCashMidWan != null ? `${item.annualCashMidWan.toFixed(1)}万` : item.listedSalary || '-'}
                            {item.effectiveHourlyWageYuan != null && (
                              <span className="ml-1.5 font-medium text-foreground">
                                ¥{Math.round(item.effectiveHourlyWageYuan)}/时
                              </span>
                            )}
                          </div>
                        </div>
                      </div>
                    )
                  })}
                </div>
              </Card>

              {/* 右侧详情与情报/谈薪工作区（8 列） */}
              <Card className="lg:col-span-8 overflow-hidden">
                {!selectedItem ? (
                  <div className="py-16 text-center text-xs text-muted-foreground">请在左侧选择一个跟进岗位</div>
                ) : (
                  <div className="divide-y divide-slate-100 dark:divide-white/[0.07]">
                    {/* 岗位头 + 专属轻量进度栏 */}
                    <div className="p-4 sm:p-5 space-y-3">
                      <div className="flex flex-wrap items-start justify-between gap-2.5">
                        <div className="min-w-0">
                          <div className="flex flex-wrap items-center gap-2">
                            <h2 className="text-base font-bold text-foreground">{selectedItem.jobName}</h2>
                            {selectedItem.grade && (
                              <span className="rounded-md bg-primary/12 px-2 py-0.5 text-xs font-bold text-primary tabular-nums">
                                {selectedItem.grade} · {selectedItem.totalScore != null ? selectedItem.totalScore.toFixed(1) : '-'}
                              </span>
                            )}
                          </div>
                          <div className="text-xs text-muted-foreground mt-0.5 flex flex-wrap items-center gap-2">
                            <span>{selectedItem.companyName}</span>
                            <span>·</span>
                            <span>{selectedItem.platformLabel}</span>
                            {selectedItem.listedSalary && (
                              <>
                                <span>·</span>
                                <span className={privacyMode ? 'privacy-mask-strong' : ''}>{selectedItem.listedSalary}</span>
                              </>
                            )}
                          </div>
                        </div>

                        <div className="flex items-center gap-1.5 shrink-0">
                          <Link
                            href={`${getPlatformDescriptor(selectedItem.platform).routePath}?tab=jobs&jobId=${selectedItem.jobId}`}
                            className="inline-flex items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 px-2.5 py-1 text-xs text-muted-foreground hover:text-foreground transition-colors"
                          >
                            原岗详情
                            <ExternalLink className="h-3 w-3" />
                          </Link>
                          <button
                            type="button"
                            onClick={() => openRemoveDialog(selectedItem)}
                            className="inline-flex items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 px-2.5 py-1 text-xs text-muted-foreground hover:border-rose-300 hover:text-rose-600 dark:hover:text-rose-400 transition-colors"
                            title="移出跟进列表"
                          >
                            <Trash2 className="h-3 w-3" />
                            移出
                          </button>
                        </div>
                      </div>

                      {/* 专属极简阶段进度 + 面试节点条（消除与下方情报/谈薪重叠） */}
                      <div className="rounded-xl bg-slate-50/70 dark:bg-white/[0.025] border border-slate-200/75 dark:border-white/10 px-3 py-2.5 space-y-2 text-xs">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex flex-wrap items-center gap-1">
                            {TRACKER_STAGES.map((s) => {
                              const isCurrent = selectedItem.stage === s.key
                              const isClosed = s.key === 'REJECTED' || s.key === 'WITHDRAWN'
                              return (
                                <button
                                  key={s.key}
                                  type="button"
                                  disabled={stageUpdating}
                                  onClick={() => {
                                    if (!isCurrent) void updateJobStageOrSchedule(selectedItem, { stage: s.key })
                                  }}
                                  className={`rounded-full border px-2.5 py-0.5 text-[11px] font-medium transition-colors cursor-pointer disabled:opacity-60 ${
                                    isCurrent
                                      ? s.activeCls
                                      : isClosed
                                      ? 'border-transparent text-muted-foreground/75 hover:border-slate-200 dark:hover:border-white/15 hover:text-foreground'
                                      : 'border-slate-200/80 dark:border-white/10 bg-white dark:bg-[#171d29] text-slate-600 dark:text-slate-300 hover:border-primary/40 hover:text-foreground'
                                  }`}
                                >
                                  {s.label}
                                </button>
                              )
                            })}
                          </div>

                          <button
                            type="button"
                            onClick={() => setEditingSchedule((v) => !v)}
                            className="inline-flex items-center gap-1 text-[11px] font-medium text-muted-foreground hover:text-primary shrink-0 transition-colors"
                          >
                            <CalendarClock className="h-3.5 w-3.5" />
                            <span>
                              {selectedItem.interviewRound || selectedItem.nextActionAt ? (
                                <span className="privacy-mask">{[selectedItem.interviewRound, selectedItem.nextActionAt].filter(Boolean).join(' · ')}</span>
                              ) : '记面试时间 / 轮次'}
                            </span>
                          </button>
                        </div>

                        {editingSchedule && (
                          <div className="flex flex-wrap items-center gap-2 pt-2 border-t border-slate-200/60 dark:border-white/10">
                            <Input
                              value={draftRound}
                              onChange={(e) => setDraftRound(e.target.value)}
                              maxLength={60}
                              placeholder="当前轮次，如：一面业务面"
                              className="h-8 text-xs flex-1 min-w-[140px] bg-white dark:bg-[#171d29] privacy-mask"
                            />
                            <Input
                              value={draftNextAction}
                              onChange={(e) => setDraftNextAction(e.target.value)}
                              maxLength={40}
                              placeholder="下次时间，如：周四 14:30 腾讯会议"
                              className="h-8 text-xs flex-1 min-w-[160px] bg-white dark:bg-[#171d29] privacy-mask"
                            />
                            <Button
                              type="button"
                              size="sm"
                              disabled={stageUpdating}
                              onClick={() =>
                                void updateJobStageOrSchedule(
                                  selectedItem,
                                  {
                                    stage: selectedItem.tracked ? undefined : 'REPLIED',
                                    interviewRound: draftRound.trim(),
                                    nextActionAt: draftNextAction.trim(),
                                  },
                                  '已更新面试轮次与时间节点'
                                )
                              }
                              className="h-8 px-2.5 text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
                            >
                              {stageUpdating ? <Loader2 className="mr-1 h-3 w-3 animate-spin" /> : <Save className="mr-1 h-3 w-3" />}
                              保存节点
                            </Button>
                            <button
                              type="button"
                              onClick={() => setEditingSchedule(false)}
                              className="text-[11px] text-muted-foreground hover:text-foreground px-1"
                            >
                              取消
                            </button>
                          </div>
                        )}
                      </div>

                      {/* 详情子切换：一手情报 | 谈薪与时薪 */}
                      <div className="flex items-center gap-1.5 pt-0.5">
                        <button
                          type="button"
                          onClick={() => setDetailSubTab('intel')}
                          className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium transition-colors ${
                            detailSubTab === 'intel'
                              ? 'bg-primary text-primary-foreground'
                              : 'text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground'
                          }`}
                        >
                          <MessageSquarePlus className="h-3.5 w-3.5" />
                          一手情报与重评 ({selectedItem.intelCount})
                        </button>
                        <button
                          type="button"
                          onClick={() => setDetailSubTab('negotiation')}
                          className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium transition-colors ${
                            detailSubTab === 'negotiation'
                              ? 'bg-primary text-primary-foreground'
                              : 'text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground'
                          }`}
                        >
                          <Wallet className="h-3.5 w-3.5" />
                          谈薪与有效时薪
                        </button>
                      </div>
                    </div>

                    <div className="p-4 sm:p-5">
                      {detailSubTab === 'intel' ? (
                        <JobIntelPanel
                          key={`offers-intel:${selectedItem.platform}:${selectedItem.jobId}`}
                          platform={selectedItem.platform}
                          jobId={selectedItem.jobId}
                          trackId={selectedItem.trackId}
                          refreshKey={detailRefreshTick}
                          onIntelChanged={() => {
                            setDetailRefreshTick((v) => v + 1)
                            void loadWorkspace()
                          }}
                          onReevalQueued={(msg) => setNotice({ ok: true, text: msg })}
                        />
                      ) : (
                        <NegotiationCard
                          key={`offers-neg:${selectedItem.platform}:${selectedItem.jobId}`}
                          platform={selectedItem.platform}
                          jobId={selectedItem.jobId}
                          trackId={selectedItem.trackId}
                          refreshKey={detailRefreshTick}
                          onFactsSaved={() => {
                            setDetailRefreshTick((v) => v + 1)
                            setNotice({ ok: true, text: '已保存实聊条件并重算有效时薪' })
                            void loadWorkspace()
                          }}
                        />
                      )}
                    </div>
                  </div>
                )}
              </Card>
            </div>
          )}
        </div>
      )}

      {/* ==================== 视图 2：多 Offer / 意向横向对比台 ==================== */}
      {mainTab === 'compare' && (
        <div className="space-y-4">
          {/* 顶部候选条 + 决策偏好切换 */}
          <Card className="p-4 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2.5">
              <div className="flex flex-wrap items-center gap-2">
                <span className="text-xs font-semibold text-foreground">对比篮子（{compareRefs.length}/5）：</span>
                {compareRefs.map((ref, idx) => {
                  const key = compositeKey(ref.platform, ref.jobId)
                  const info =
                    workspace?.items.find((i) => offerKey(i) === offerKey(ref)) ||
                    comparison?.items.find((i) => offerKey(i) === offerKey(ref))
                  return (
                    <span
                      key={key}
                      className="inline-flex items-center gap-1.5 rounded-full border border-slate-200 dark:border-white/15 bg-slate-50 dark:bg-white/[0.04] px-2.5 py-0.5 text-xs"
                    >
                      <span
                        className="h-2 w-2 rounded-full shrink-0"
                        style={{ backgroundColor: COMPARE_COLORS[idx % COMPARE_COLORS.length] }}
                      />
                      <span className="max-w-[160px] truncate font-medium">
                        {info ? `${info.companyName} · ${info.jobName}` : key}
                      </span>
                      <button
                        type="button"
                        onClick={() => toggleCompareItem(ref)}
                        aria-label="移出对比"
                        className="text-muted-foreground hover:text-rose-600"
                      >
                        <X className="h-3 w-3" />
                      </button>
                    </span>
                  )
                })}
                {compareRefs.length < 5 && (
                  <button
                    type="button"
                    onClick={() => openPicker('compare')}
                    className="inline-flex items-center gap-1 rounded-full border border-dashed border-primary/50 px-2.5 py-0.5 text-xs font-medium text-primary hover:bg-primary/10"
                  >
                    <Plus className="h-3 w-3" /> 添加岗位
                  </button>
                )}
              </div>

              <div className="flex flex-wrap items-center gap-2">
                <div className="inline-flex rounded-lg border border-slate-200 dark:border-white/12 bg-slate-50 dark:bg-white/[0.03] p-0.5 text-[11.5px]">
                  {([
                    { key: 'BALANCED', label: '综合均衡' },
                    { key: 'CASH_WLB', label: '高薪与 WLB' },
                    { key: 'GROWTH_PLATFORM', label: '成长与平台' },
                  ] as const).map((m) => (
                    <button
                      key={m.key}
                      type="button"
                      onClick={() => setFocusMode(m.key)}
                      className={`rounded-md px-2.5 py-1 font-medium transition-colors ${
                        focusMode === m.key
                          ? 'bg-primary text-primary-foreground'
                          : 'text-muted-foreground hover:text-foreground'
                      }`}
                    >
                      {m.label}
                    </button>
                  ))}
                </div>

                {compareRefs.length >= 2 && (
                  <Button
                    type="button"
                    size="sm"
                    disabled={generatingAiReport || !comparison?.aiConfigured}
                    onClick={() => void runCompare(compareRefs, focusMode, true)}
                    className="h-8 px-3 text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
                  >
                    {generatingAiReport ? (
                      <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Sparkles className="mr-1 h-3.5 w-3.5" />
                    )}
                    {comparison?.aiConfigured ? 'AI 深度权衡报告' : '0-Key 本地权衡'}
                  </Button>
                )}
              </div>
            </div>

            {/* 未选满 2 个时，展示当前跟进列表的一键速选芯片 */}
            {compareRefs.length < 2 && workspace && workspace.items.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5 pt-2 border-t border-slate-100 dark:border-white/[0.07] text-xs">
                <span className="text-muted-foreground">快速从跟进中勾选（至少 2 个）：</span>
                {workspace.items.slice(0, 8).map((it) => {
                  const key = compositeKey(it.platform, it.jobId)
                  const selected = compareRefs.some((r) => offerKey(r) === offerKey(it))
                  return (
                    <button
                      key={key}
                      type="button"
                      onClick={() => toggleCompareItem(it)}
                      className={`rounded-full border px-2.5 py-0.5 text-[11.5px] transition-colors ${
                        selected
                          ? 'border-primary bg-primary/12 text-primary font-medium'
                          : 'border-slate-200 dark:border-white/12 text-muted-foreground hover:text-foreground'
                      }`}
                    >
                      {selected ? '✓ ' : '+ '}
                      {it.companyName} · {it.jobName}
                    </button>
                  )
                })}
              </div>
            )}
          </Card>

          {comparing ? (
            <Card className="py-14 text-center text-xs text-muted-foreground flex items-center justify-center gap-2">
              <Loader2 className="h-4 w-4 animate-spin" />
              正在生成多 Offer 量化对比矩阵...
            </Card>
          ) : !comparison || comparison.items.length === 0 ? (
            <Card className="py-14 text-center space-y-3">
              <div className="text-sm font-semibold text-foreground">请勾选 2~5 个意向或 Offer 岗位开始横向对比</div>
              <div className="text-xs text-muted-foreground">
                支持跨 Boss / 猎聘 / 51job / 智联同屏对比现金总包、折算有效时薪、10 维雷达图与风险盲区
              </div>
              <Button
                type="button"
                size="sm"
                onClick={() => openPicker('compare')}
                className="h-8 px-4 text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
              >
                <Plus className="mr-1 h-3.5 w-3.5" />
                挑选对比岗位
              </Button>
            </Card>
          ) : (
            <>
              {/* 1. 决策权衡总览卡（0-Key + 可选 AI） */}
              <Card className="p-4 sm:p-5 space-y-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2 text-sm font-bold text-foreground">
                    <Trophy className="h-4 w-4 text-primary" />
                    <span>量化权衡结论 · {comparison.decisionSummary.focusModeLabel}</span>
                  </div>
                  {comparison.decisionSummary.recommendedLabel && (
                    <span className="rounded-full bg-primary/12 px-3 py-0.5 text-xs font-semibold text-primary">
                      当前倾向优先：{comparison.decisionSummary.recommendedLabel}
                    </span>
                  )}
                </div>

                <div className="grid grid-cols-2 lg:grid-cols-4 gap-2.5 text-xs">
                  <div className="rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/60 dark:bg-white/[0.02] p-3">
                    <div className="text-[11px] text-muted-foreground">现金总包最高</div>
                    <div className={`font-semibold text-foreground mt-0.5 truncate ${privacyMode ? 'privacy-mask-strong' : ''}`}>
                      {comparison.decisionSummary.cashWinnerLabel || '-'}
                    </div>
                  </div>
                  <div className="rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/60 dark:bg-white/[0.02] p-3">
                    <div className="text-[11px] text-muted-foreground">折算有效时薪最高</div>
                    <div className={`font-semibold text-primary mt-0.5 truncate ${privacyMode ? 'privacy-mask-strong' : ''}`}>
                      {comparison.decisionSummary.hourlyWinnerLabel || '-'}
                    </div>
                  </div>
                  <div className="rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/60 dark:bg-white/[0.02] p-3">
                    <div className="text-[11px] text-muted-foreground">10 维匹配总分最高</div>
                    <div className="font-semibold text-foreground mt-0.5 truncate">
                      {comparison.decisionSummary.scoreWinnerLabel || '-'}
                    </div>
                  </div>
                  <div className="rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/60 dark:bg-white/[0.02] p-3">
                    <div className="text-[11px] text-muted-foreground">风险最稳健</div>
                    <div className="font-semibold text-emerald-700 dark:text-emerald-300 mt-0.5 truncate">
                      {comparison.decisionSummary.lowRiskWinnerLabel || '待评估'}
                    </div>
                  </div>
                </div>

                {comparison.decisionSummary.tradeOffBullets.length > 0 && (
                  <ul className={`space-y-1 text-xs text-foreground/90 leading-5 ${privacyMode ? 'privacy-mask' : ''}`}>
                    {comparison.decisionSummary.tradeOffBullets.map((b, i) => (
                      <li key={i} className="flex items-start gap-2">
                        <span className="mt-1.5 h-1.5 w-1.5 rounded-full bg-primary shrink-0" />
                        <span>{b}</span>
                      </li>
                    ))}
                  </ul>
                )}

                {comparison.decisionSummary.blindSpotWarnings.length > 0 && (
                  <div className="rounded-xl border border-amber-500/30 bg-amber-500/[0.07] px-3.5 py-2.5 space-y-1 text-xs text-amber-900 dark:text-amber-200">
                    <div className="font-semibold flex items-center gap-1.5">
                      <AlertTriangle className="h-3.5 w-3.5" /> 决策前注意盲区
                    </div>
                    {comparison.decisionSummary.blindSpotWarnings.map((w, i) => (
                      <div key={i} className="text-[11.5px]">· {w}</div>
                    ))}
                  </div>
                )}

                {comparison.decisionSummary.aiExecutiveReport && (
                  <div className={`rounded-xl border border-primary/25 bg-primary/[0.04] p-4 space-y-1.5 text-xs ${privacyMode ? 'privacy-mask' : ''}`}>
                    <div className="flex items-center justify-between gap-2 font-semibold text-primary">
                      <span className="inline-flex items-center gap-1.5">
                        <Sparkles className="h-3.5 w-3.5" /> AI 综合入职决策分析
                      </span>
                      {comparison.decisionSummary.modelUsed && (
                        <span className="text-[10.5px] text-muted-foreground font-normal">
                          {comparison.decisionSummary.modelUsed}
                        </span>
                      )}
                    </div>
                    <pre className="whitespace-pre-wrap break-words font-sans text-xs leading-6 text-foreground/90">
                      {comparison.decisionSummary.aiExecutiveReport}
                    </pre>
                  </div>
                )}
              </Card>

              {/* 2. 左 10 维雷达叠加图 + 右年包/有效时薪可视化对比 */}
              <div className="grid grid-cols-1 xl:grid-cols-2 gap-4">
                <Card className="p-4 flex flex-col">
                  <Radar10DimChart
                    title="10 维主客观叠加对比"
                    badge="悬停标签高亮单岗"
                    compareSeries={compareRadarSeries}
                    size={268}
                  />
                </Card>

                <Card className="p-4 sm:p-5 space-y-4">
                  <div className="text-xs font-bold text-foreground">现金总包 vs 折算真实有效时薪</div>

                  <div className="space-y-3">
                    {comparison.items.map((it, idx) => {
                      const color = COMPARE_COLORS[idx % COMPARE_COLORS.length]
                      const cashPct = it.annualCashMidWan != null ? Math.min(100, (it.annualCashMidWan / maxCashInCompare) * 100) : 0
                      const hourlyPct = it.effectiveHourlyWageYuan != null ? Math.min(100, (it.effectiveHourlyWageYuan / maxHourlyInCompare) * 100) : 0
                      return (
                        <div key={it.compositeId} className="space-y-1.5 text-xs">
                          <div className="flex items-center justify-between gap-2">
                            <span className="inline-flex items-center gap-1.5 font-semibold text-foreground truncate">
                              <span className="h-2.5 w-2.5 rounded-full shrink-0" style={{ backgroundColor: color }} />
                              {it.companyName} · {it.jobName}
                            </span>
                            <span className="text-[11px] text-muted-foreground shrink-0">
                              {it.compensationSource === 'FIRST_HAND' ? '一手核实' : '挂牌估算'}
                            </span>
                          </div>
                          <div className={`grid grid-cols-2 gap-3 ${privacyMode ? 'privacy-mask-strong' : ''}`}>
                            <div className="space-y-1">
                              <div className="flex justify-between text-[11px] text-muted-foreground tabular-nums">
                                <span>预期年包</span>
                                <span className="font-semibold text-foreground">
                                  {it.annualCashMidWan != null ? `${it.annualCashMidWan.toFixed(1)} 万` : '-'}
                                </span>
                              </div>
                              <div className="h-2 rounded-full bg-slate-100 dark:bg-white/10 overflow-hidden">
                                <div className="h-full rounded-full" style={{ width: `${Math.max(4, cashPct)}%`, backgroundColor: color }} />
                              </div>
                            </div>
                            <div className="space-y-1">
                              <div className="flex justify-between text-[11px] text-muted-foreground tabular-nums">
                                <span>有效时薪</span>
                                <span className="font-semibold text-primary">
                                  {it.effectiveHourlyWageYuan != null ? `¥${Math.round(it.effectiveHourlyWageYuan)}/时` : '-'}
                                </span>
                              </div>
                              <div className="h-2 rounded-full bg-slate-100 dark:bg-white/10 overflow-hidden">
                                <div
                                  className="h-full rounded-full opacity-80"
                                  style={{ width: `${Math.max(4, hourlyPct)}%`, backgroundColor: color }}
                                />
                              </div>
                            </div>
                          </div>
                        </div>
                      )
                    })}
                  </div>
                </Card>
              </div>

              {/* 3. 全维度横向对比表 */}
              <Card className="overflow-hidden">
                <div className="overflow-x-auto">
                  <table className="w-full text-xs border-collapse">
                    <thead>
                      <tr className="border-b border-slate-200/80 dark:border-white/10 bg-slate-50/70 dark:bg-white/[0.02]">
                        <th className="py-3 px-4 text-left font-semibold text-muted-foreground w-32 shrink-0">对比维度</th>
                        {comparison.items.map((it, idx) => (
                          <th key={it.compositeId} className="py-3 px-4 text-left font-semibold text-foreground min-w-[180px]">
                            <div className="flex items-center gap-1.5">
                              <span
                                className="h-2.5 w-2.5 rounded-full shrink-0"
                                style={{ backgroundColor: COMPARE_COLORS[idx % COMPARE_COLORS.length] }}
                              />
                              <span className="truncate">{it.companyName}</span>
                            </div>
                            <div className="text-[11px] font-normal text-muted-foreground truncate mt-0.5">
                              {it.jobName} · {it.stageLabel}
                            </div>
                          </th>
                        ))}
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-slate-100 dark:divide-white/[0.07]">
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">综合评分</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className="py-2.5 px-4 font-bold tabular-nums">
                            {it.totalScore != null ? `${it.totalScore.toFixed(1)} 分 (${it.grade || '-'})` : '未评'}
                            <span className="ml-1.5 text-[11px] font-normal text-muted-foreground">
                              覆盖 {it.coverageRatio != null ? `${Math.round(it.coverageRatio * 100)}%` : '-'}
                            </span>
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">现金年包</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className={`py-2.5 px-4 tabular-nums ${privacyMode ? 'privacy-mask-strong' : ''}`}>
                            <div className="font-semibold text-foreground">
                              {it.annualCashMidWan != null ? `${it.annualCashMidWan.toFixed(1)} 万/年` : '-'}
                            </div>
                            <div className="text-[11px] text-muted-foreground">
                              保守 {it.annualCashLowWan != null ? `${it.annualCashLowWan.toFixed(1)}万` : '-'} · {it.listedSalary || '-'}
                            </div>
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">折算有效时薪</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className={`py-2.5 px-4 tabular-nums ${privacyMode ? 'privacy-mask-strong' : ''}`}>
                            <div className="font-semibold text-primary">
                              {it.effectiveHourlyWageYuan != null ? `¥${Math.round(it.effectiveHourlyWageYuan)} / 时` : '-'}
                            </div>
                            <div className="text-[11px] text-muted-foreground">
                              纯在岗 ¥{it.workOnlyHourlyWageYuan != null ? Math.round(it.workOnlyHourlyWageYuan) : '-'}/时
                            </div>
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">市场薪资分位</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className="py-2.5 px-4 text-foreground/90">
                            <span className="privacy-mask">{it.marketPositionLabel || '-'}</span>
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">作息与通勤</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className="py-2.5 px-4 text-foreground/90 privacy-mask">
                            <div>{it.workScheduleLabel || '-'}</div>
                            <div className="text-[11px] text-muted-foreground">
                              单程通勤：{it.commuteMinutesOneWay ? `${it.commuteMinutesOneWay} 分钟` : '未填'}
                            </div>
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">试用期 / 截止</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className="py-2.5 px-4 text-foreground/90 privacy-mask-strong">
                            <div>{it.probationSummary || '待核实'}</div>
                            {it.offerDeadline && (
                              <div className="text-[11px] text-amber-700 dark:text-amber-300">截止：{it.offerDeadline}</div>
                            )}
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">一手核实要点</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className={`py-2.5 px-4 align-top ${privacyMode ? 'privacy-mask' : ''}`}>
                            {it.verifiedIntelHighlights.length === 0 ? (
                              <span className="text-muted-foreground">暂无一手核实</span>
                            ) : (
                              <ul className="space-y-1 text-[11.5px] leading-4">
                                {it.verifiedIntelHighlights.map((h, i) => (
                                  <li key={i}>· {h}</li>
                                ))}
                              </ul>
                            )}
                          </td>
                        ))}
                      </tr>
                      <tr>
                        <td className="py-2.5 px-4 text-muted-foreground font-medium">风险红旗</td>
                        {comparison.items.map((it) => (
                          <td key={it.compositeId} className="py-2.5 px-4 align-top">
                            {it.redFlags.length === 0 ? (
                              <span className="text-muted-foreground">{it.evalStage ? '暂无已知高危红旗' : '待评估'}</span>
                            ) : (
                              <ul className="space-y-1 text-[11.5px] text-rose-600 dark:text-rose-400 privacy-mask">
                                {it.redFlags.slice(0, 3).map((rf, i) => (
                                  <li key={i}>· {rf.title}</li>
                                ))}
                              </ul>
                            )}
                          </td>
                        ))}
                      </tr>
                    </tbody>
                  </table>
                </div>
              </Card>
            </>
          )}
        </div>
      )}

      {/* ==================== 候选岗位选择弹窗 ==================== */}
      {pickerOpen &&
        typeof document !== 'undefined' &&
        createPortal(
          <div
            className="fixed inset-0 z-[9990] flex items-center justify-center bg-slate-950/45 dark:bg-black/65 backdrop-blur-[2px] p-4 animate-in fade-in duration-150"
            role="dialog"
            aria-modal="true"
            onMouseDown={(e) => {
              if (e.target === e.currentTarget && !addingCandidateKey) closePicker()
            }}
          >
            <div
              className="celadon-corners w-full max-w-xl max-h-[82vh] flex flex-col rounded-2xl border border-[#d7e0ec] dark:border-white/[0.12] bg-white dark:bg-[#171d29] shadow-2xl overflow-hidden animate-in zoom-in-95 duration-150"
              onClick={(e) => e.stopPropagation()}
            >
              <div className="flex items-center justify-between gap-2 border-b border-slate-200/80 dark:border-white/10 px-5 py-3.5 shrink-0">
                <div className="celadon-serif text-sm font-semibold text-foreground">
                  {pickerPurpose === 'compare' ? '选择岗位加入多 Offer 横向对比' : '从 4 平台岗位库添加跟进'}
                </div>
                <button
                  type="button"
                  onClick={closePicker}
                  aria-label="关闭弹窗"
                  className="rounded-md p-1 text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>

              <div className="p-4 border-b border-slate-100 dark:border-white/[0.07] space-y-2.5">
                {pickerPurpose === 'follow' && (
                  <div className="flex items-center justify-between gap-2">
                    <div className="inline-flex items-center rounded-lg border border-slate-200/85 dark:border-white/10 bg-slate-100/75 dark:bg-white/[0.04] p-0.5 text-xs">
                      <button
                        type="button"
                        onClick={() => {
                          if (pickerFilter === 'all') return
                          setPickerFilter('all')
                          void loadCandidates(pickerQuery, false)
                        }}
                        className={`rounded-md px-2.5 py-1 text-xs font-medium transition-colors ${
                          pickerFilter === 'all'
                            ? 'bg-white dark:bg-[#171d29] text-foreground shadow-xs'
                            : 'text-muted-foreground hover:text-foreground'
                        }`}
                      >
                        全部岗位
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          if (pickerFilter === 'removed') return
                          setPickerFilter('removed')
                          void loadCandidates(pickerQuery, true)
                        }}
                        className={`inline-flex items-center gap-1 rounded-md px-2.5 py-1 text-xs font-medium transition-colors ${
                          pickerFilter === 'removed'
                            ? 'bg-white dark:bg-[#171d29] text-foreground shadow-xs'
                            : 'text-muted-foreground hover:text-foreground'
                        }`}
                      >
                        <span>曾移出</span>
                        {removedCandidateCount > 0 && (
                          <span className="rounded-full bg-amber-500/15 px-1.5 py-0 text-[10px] font-semibold text-amber-700 dark:text-amber-300 tabular-nums">
                            {removedCandidateCount}
                          </span>
                        )}
                      </button>
                    </div>
                    {pickerFilter === 'removed' && (
                      <span className="text-[11px] text-muted-foreground">按最近移出排序，点右侧一键恢复</span>
                    )}
                  </div>
                )}
                <div className="flex items-center gap-2">
                  <div className="relative flex-1">
                    <Search className="absolute left-3 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-muted-foreground" />
                    <Input
                      value={pickerQuery}
                      onChange={(e) => setPickerQuery(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter') void loadCandidates(pickerQuery, pickerFilter === 'removed')
                      }}
                      placeholder={pickerFilter === 'removed' ? '在曾移出岗位中搜公司名或岗位名...' : '搜公司名、岗位名或城市...'}
                      className="h-8 pl-8 text-xs"
                    />
                  </div>
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    onClick={() => void loadCandidates(pickerQuery, pickerFilter === 'removed')}
                    className="h-8 text-xs"
                  >
                    搜索
                  </Button>
                </div>
              </div>

              <div className="flex-1 overflow-y-auto divide-y divide-slate-100 dark:divide-white/[0.07]">
                {pickerLoading ? (
                  <div className="py-10 text-center text-xs text-muted-foreground">正在检索跨平台岗位...</div>
                ) : pickerError ? (
                  <div role="alert" className="py-10 text-center text-xs text-rose-600 dark:text-rose-400">{pickerError}</div>
                ) : candidates.length === 0 ? (
                  <div className="py-10 text-center text-xs text-muted-foreground">
                    {pickerFilter === 'removed' ? '暂无曾移出的跟进岗位' : '未找到匹配岗位'}
                  </div>
                ) : (
                  candidates.map((c) => {
                    const key = compositeKey(c.platform, c.jobId)
                    const inCompare = compareRefs.some((r) => offerKey(r) === offerKey(c))
                    return (
                      <div key={key} className="px-5 py-3 flex items-center justify-between gap-3 text-xs">
                        <div className="min-w-0 flex-1">
                          <div className="flex items-center gap-1.5">
                            <span className="font-semibold text-foreground truncate">{c.jobName}</span>
                            {c.grade && (
                              <span className="rounded bg-primary/10 px-1.5 py-0.2 text-[10px] font-semibold text-primary tabular-nums">
                                {c.grade} · {c.totalScore != null ? c.totalScore.toFixed(1) : '-'}
                              </span>
                            )}
                            {c.trackingStatus && (
                              <span className="text-[10.5px] text-muted-foreground shrink-0">
                                {c.trackingStatus === 'ACTIVE' ? '已在跟进' : '曾移出'}
                              </span>
                            )}
                          </div>
                          <div className="text-[11px] text-muted-foreground truncate mt-0.5">
                            {c.companyName} · {c.platformLabel}
                            {c.salary ? ` · ${privacyMode ? '***' : c.salary}` : ''}
                            {c.location ? ` · ${c.location}` : ''}
                            {pickerFilter === 'removed' && c.removedAt ? ` · ${c.removedAt} 移出` : ''}
                          </div>
                        </div>
                        <Button
                          type="button"
                          size="sm"
                          variant={pickerPurpose === 'compare' && inCompare ? 'default' : 'outline'}
                          disabled={addingCandidateKey !== null}
                          onClick={() => void handlePickCandidate(c)}
                          className={`h-7 px-2.5 text-xs shrink-0 ${
                            pickerPurpose === 'compare' && inCompare ? 'bg-primary text-primary-foreground' : ''
                          }`}
                        >
                          {pickerPurpose === 'compare'
                            ? inCompare
                              ? '已选对比'
                              : '+ 加入对比'
                            : addingCandidateKey === key
                            ? '加入中...'
                            : c.trackingStatus === 'ACTIVE' ? '查看跟进' : c.trackingStatus === 'REMOVED' ? '恢复跟进' : '+ 加入跟进'}
                        </Button>
                      </div>
                    )
                  })
                )}
              </div>
            </div>
          </div>,
          document.body
        )}

      {/* ==================== 统一移出跟进确认弹窗（方案 A） ==================== */}
      {(() => {
        const hasExtraRecords = Boolean(
          removeTarget &&
          (removeTarget.intelCount > 0 ||
            removeTarget.userNotes?.trim() ||
            removeTarget.salaryNotes?.trim())
        )
        return (
          <ConfirmDialog
            open={Boolean(removeTarget)}
            onClose={() => {
              setRemoveTarget(null)
              setPurgeOnRemove(false)
            }}
            onConfirm={handleConfirmRemoveFromWorkspace}
            tone={purgeOnRemove ? 'danger' : 'warning'}
            title={removeTarget ? `移出「${removeTarget.jobName}」？` : ''}
            subtitle={removeTarget?.companyName}
            description={
              purgeOnRemove
                ? `移出并永久清空笔记${removeTarget && removeTarget.intelCount > 0 ? `及 ${removeTarget.intelCount} 条情报` : ''}，原岗位库不受影响。`
                : '原岗位与记录均会保留，可在「+ 添加跟进 → 曾移出」随时恢复。'
            }
            confirmLabel={purgeOnRemove ? '清空并移出' : '确认移出'}
            loading={removing}
            loadingLabel={purgeOnRemove ? '清空中...' : '移出中...'}
          >
            {hasExtraRecords && (
              <label className="flex items-center gap-2 rounded-lg border border-destructive/20 dark:border-rose-500/25 bg-destructive/[0.04] dark:bg-rose-500/[0.08] px-2.5 py-1.5 text-[11.5px] cursor-pointer select-none">
                <input
                  type="checkbox"
                  checked={purgeOnRemove}
                  disabled={removing}
                  onChange={(e) => setPurgeOnRemove(e.target.checked)}
                  className="h-3.5 w-3.5 shrink-0 rounded accent-rose-600 cursor-pointer"
                />
                <span className="text-foreground">
                  同时清空笔记{removeTarget && removeTarget.intelCount > 0 ? `与 ${removeTarget.intelCount} 条情报` : ''}
                  <span className="text-destructive dark:text-rose-400">（不可恢复）</span>
                </span>
              </label>
            )}
          </ConfirmDialog>
        )
      })()}
    </div>
  )
}

export default function OffersPage() {
  return (
    <Suspense fallback={<div className="py-12 text-center text-xs text-muted-foreground">正在加载面试与 Offer 工作台...</div>}>
      <OffersWorkbenchInner />
    </Suspense>
  )
}
