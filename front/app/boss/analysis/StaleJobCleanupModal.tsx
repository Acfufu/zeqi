"use client"

import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react"
import Link from "next/link"
import { Button } from "@/components/ui/button"
import { API_BASE } from "@/lib/api"
import { getPlatformDescriptor, type PlatformId } from "@/lib/platforms"
import type { BossJob } from "@/app/boss/analysis/BossJobDetailDrawer"
import {
  AlertTriangle,
  Archive,
  CheckCircle2,
  Clock,
  Info,
  Loader2,
  Minimize2,
  PauseCircle,
  Radar,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  SlidersHorizontal,
  X,
  XCircle,
} from "lucide-react"

export type CleanupSampleJob = {
  id: number
  jobName?: string | null
  companyName?: string | null
  salary?: string | null
  location?: string | null
  lastSeenAt?: string | null
  daysUnseen: number
  staleReason: "RESCANNED_MISSED" | "STOPPED_SOURCE" | "NO_RECENT_SCAN" | string
  staleReasonLabel?: string | null
}

export type CleanupPreviewResponse = {
  success: boolean
  platform: string
  olderThanDays: number
  unseenWarnDays: number
  unseenDemoteDays: number
  trackId?: number | null
  excludeDelivered: boolean
  excludeTracked: boolean
  excludeStarred: boolean
  includeStoppedSources: boolean
  totalActiveCount: number
  matchedCount: number
  rescannedMissedCount: number
  stoppedSourceCount: number
  seenOnLatestScanCount: number
  verifiableCount: number
  verifyBatchLimit: number
  verifyDailyLimit: number
  verifyDailyUsed: number
  verifyDailyRemaining: number
  unrestrictedLimits: boolean
  protectedTotalCount: number
  protectedDeliveredCount: number
  protectedTrackedCount: number
  protectedStarredCount: number
  alreadyClosedCount: number
  alreadyStaleArchivedCount: number
  alreadyIgnoredCount: number
  latestPlatformSeenAt?: string | null
  daysSinceLastScan?: number | null
  scanStaleBlocked: boolean
  scanStaleWarningMessage?: string | null
  sampleJobs: CleanupSampleJob[]
}

export type VerifyItemStatusDto = {
  jobId: number
  jobName?: string | null
  companyName?: string | null
  salary?: string | null
  status: "PENDING" | "CHECKING" | "CLOSED" | "ACTIVE" | "UNCONFIRMED" | "SKIPPED"
  message?: string | null
  changeSummaries?: string[]
}

export type VerifyAvailabilitySnapshot = {
  runId: string | null
  platform: string
  state: "IDLE" | "RUNNING" | "COMPLETED" | "STOPPED" | "CIRCUIT_BROKEN"
  total: number
  processed: number
  closedCount: number
  activeCount: number
  unconfirmedCount: number
  skippedCount: number
  currentJobId?: number | null
  currentJobName?: string | null
  waitingNext: boolean
  circuitBreakReason?: string | null
  stopRequested: boolean
  startedAt?: string | null
  finishedAt?: string | null
  items: VerifyItemStatusDto[]
}

export async function fetchVerifyAvailabilityStatus(
  platform: PlatformId,
  signal: AbortSignal
): Promise<VerifyAvailabilitySnapshot> {
  const res = await fetch(`${API_BASE}/api/scoring/${platform}/jobs/verify-status`, {
    cache: "no-store",
    signal,
  })
  const data = res.ok ? await res.json().catch(() => null) : null
  if (!data?.success || !data.snapshot) {
    throw new Error("核验进度暂时无法读取")
  }
  return data.snapshot
}

export type PriorObservationState = {
  id: number
  observationStatus?: string | null
  userIgnored: number
  userArchived: number
}

export interface StaleJobCleanupModalProps {
  open: boolean
  platform: PlatformId
  initialTab: "verify" | "fold" | "monitor"
  selectedTrackId?: number | null
  selectedTrackName?: string | null
  currentObservationFilter: string
  selectedJobsForVerify?: BossJob[]
  activeVerifySnapshot?: VerifyAvailabilitySnapshot | null
  verifyStatusDelayed?: boolean
  onSwitchToDefaultPool?: () => void
  onOpenConfig?: () => void
  onVerifyStarted: (snapshot: VerifyAvailabilitySnapshot) => void
  onVerifyStopRequested: (runId: string) => Promise<void> | void
  onFoldCompleted: (payload: {
    affectedCount: number
    affectedIds: number[]
    previousStates?: PriorObservationState[]
    message: string
  }) => void
  onClose: () => void
}

function isPointerOutsideDialog(event: React.PointerEvent<HTMLDialogElement>, dialog: HTMLDialogElement): boolean {
  const rect = dialog.getBoundingClientRect()
  return (
    event.clientX < rect.left ||
    event.clientX > rect.right ||
    event.clientY < rect.top ||
    event.clientY > rect.bottom
  )
}

function formatDateShort(raw?: string | null): string {
  if (!raw) return "-"
  const clean = raw.replace("T", " ")
  return clean.length >= 16 ? clean.slice(0, 16) : clean
}

export function StaleJobCleanupModal({
  open,
  platform,
  initialTab,
  selectedTrackId,
  selectedTrackName,
  currentObservationFilter,
  selectedJobsForVerify = [],
  activeVerifySnapshot = null,
  verifyStatusDelayed = false,
  onSwitchToDefaultPool,
  onOpenConfig,
  onVerifyStarted,
  onVerifyStopRequested,
  onFoldCompleted,
  onClose,
}: StaleJobCleanupModalProps) {
  const titleId = useId()
  const dialogRef = useRef<HTMLDialogElement | null>(null)
  const pressedOutsideRef = useRef(false)
  const previewReqSeqRef = useRef(0)
  const desc = getPlatformDescriptor(platform)
  const isSoe = platform === "soe"

  const [activeTab, setActiveTab] = useState<"verify" | "fold" | "monitor">(initialTab)
  const [olderThanDays, setOlderThanDays] = useState<number>(7)
  const [daysInitialized, setDaysInitialized] = useState(false)
  const [scopeOnlyTrack, setScopeOnlyTrack] = useState<boolean>(Boolean(selectedTrackId && selectedTrackId > 0))
  const [excludeDelivered, setExcludeDelivered] = useState(true)
  const [excludeTracked, setExcludeTracked] = useState(true)
  const [excludeStarred, setExcludeStarred] = useState(true)
  const [includeStoppedSources, setIncludeStoppedSources] = useState(false)
  const [useSelectedIdsMode, setUseSelectedIdsMode] = useState<boolean>(selectedJobsForVerify.length > 0)
  const [verifiedSelectedIds, setVerifiedSelectedIds] = useState<Set<number>>(() => new Set())

  const [preview, setPreview] = useState<CleanupPreviewResponse | null>(null)
  const [previewKey, setPreviewKey] = useState<string | null>(null)
  const [loadingPreview, setLoadingPreview] = useState(false)
  const [previewError, setPreviewError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const [submitError, setSubmitError] = useState<string | null>(null)
  const [stopping, setStopping] = useState(false)

  const isVerifyRunning = activeVerifySnapshot?.state === "RUNNING"

  const selectedJobsSignature = useMemo(
    () => selectedJobsForVerify.map((j) => j.id).join(","),
    [selectedJobsForVerify]
  )

  useEffect(() => {
    setVerifiedSelectedIds(new Set())
  }, [open, platform, selectedJobsSignature])

  // 记录本轮已实测确认（在招/停招）的勾选岗位 ID，点「返回继续核验下一批」时自动剔除，避免重复消耗详情配额
  useEffect(() => {
    if (!open || !activeVerifySnapshot || activeVerifySnapshot.state === "IDLE") return
    const finishedIds = activeVerifySnapshot.items
      .filter((it) => it.status === "CLOSED" || it.status === "ACTIVE")
      .map((it) => it.jobId)
    if (finishedIds.length === 0) return
    setVerifiedSelectedIds((prev) => {
      let changed = false
      const next = new Set(prev)
      for (const id of finishedIds) {
        if (!next.has(id)) {
          next.add(id)
          changed = true
        }
      }
      return changed ? next : prev
    })
  }, [open, activeVerifySnapshot])

  // 同步打开状态与默认 Tab
  useEffect(() => {
    if (!open) return
    setSubmitError(null)
    setStopping(false)
    setScopeOnlyTrack(Boolean(selectedTrackId && selectedTrackId > 0))
    setUseSelectedIdsMode(selectedJobsForVerify.length > 0)
    if (isVerifyRunning && initialTab !== "fold") {
      setActiveTab("monitor")
    } else {
      setActiveTab(initialTab)
    }
  }, [open, initialTab, selectedTrackId, selectedJobsForVerify.length, isVerifyRunning])

  // 打开/关闭原生 modal dialog
  useEffect(() => {
    const dialog = dialogRef.current
    if (!dialog) return
    if (open) {
      if (!dialog.open) {
        try {
          dialog.showModal()
        } catch {
          dialog.setAttribute("open", "")
        }
      }
    } else if (dialog.open) {
      dialog.close()
    }
  }, [open])

  const effectiveTrackId = scopeOnlyTrack && selectedTrackId && selectedTrackId > 0 ? selectedTrackId : null

  const buildPreviewKey = useCallback(
    (daysVal: number) =>
      JSON.stringify({
        platform,
        days: daysVal,
        trackId: effectiveTrackId,
        excludeDelivered,
        excludeTracked,
        excludeStarred,
        includeStoppedSources,
      }),
    [platform, effectiveTrackId, excludeDelivered, excludeTracked, excludeStarred, includeStoppedSources]
  )

  const currentPreviewKey = useMemo(
    () => buildPreviewKey(daysInitialized ? olderThanDays : 0),
    [buildPreviewKey, daysInitialized, olderThanDays]
  )

  // 加载实时预览（将预览结果严格绑定到本次筛选参数键，超时后自动恢复可点击刷新）
  const loadPreview = useCallback(
    async (parentSignal?: AbortSignal, daysOverride?: number) => {
      const reqSeq = ++previewReqSeqRef.current
      const d = daysOverride ?? (daysInitialized ? olderThanDays : 0)
      const requestedKey = buildPreviewKey(d)
      setLoadingPreview(true)
      setPreviewError(null)

      const reqController = new AbortController()
      let timedOut = false
      const onParentAbort = () => reqController.abort()
      if (parentSignal) {
        if (parentSignal.aborted) {
          reqController.abort()
        } else {
          parentSignal.addEventListener("abort", onParentAbort, { once: true })
        }
      }
      const timer = window.setTimeout(() => {
        timedOut = true
        reqController.abort()
      }, 10000)

      try {
        const params = new URLSearchParams()
        if (d > 0) params.set("olderThanDays", String(d))
        if (effectiveTrackId != null) params.set("trackId", String(effectiveTrackId))
        params.set("excludeDelivered", String(excludeDelivered))
        params.set("excludeTracked", String(excludeTracked))
        params.set("excludeStarred", String(excludeStarred))
        params.set("includeStoppedSources", String(includeStoppedSources))

        const res = await fetch(`${API_BASE}/api/scoring/${platform}/jobs/cleanup-preview?${params.toString()}`, {
          cache: "no-store",
          signal: reqController.signal,
        })
        const data = (await res.json().catch(() => null)) as CleanupPreviewResponse | null
        if (parentSignal?.aborted || reqSeq !== previewReqSeqRef.current) return
        if (!res.ok || !data?.success) {
          setPreviewKey(null)
          setPreviewError("预览数据加载失败，请点击「刷新预览」重试")
          return
        }
        const resolvedDays = data.olderThanDays || data.unseenWarnDays || 7
        const resolvedKey = daysInitialized ? requestedKey : buildPreviewKey(resolvedDays)
        setPreview(data)
        setPreviewKey(resolvedKey)
        if (!daysInitialized) {
          setOlderThanDays(resolvedDays)
          setDaysInitialized(true)
        }
      } catch (err) {
        if (parentSignal?.aborted || reqSeq !== previewReqSeqRef.current) return
        setPreviewKey(null)
        if (timedOut || (err as { name?: string })?.name === "AbortError") {
          setPreviewError("预览请求超时，请点击「刷新预览」重试")
        } else {
          setPreviewError("无法连接后端预览清理范围，请检查服务是否运行")
        }
      } finally {
        window.clearTimeout(timer)
        if (parentSignal) {
          parentSignal.removeEventListener("abort", onParentAbort)
        }
        if (!parentSignal?.aborted && reqSeq === previewReqSeqRef.current) {
          setLoadingPreview(false)
        }
      }
    },
    [
      platform,
      olderThanDays,
      daysInitialized,
      effectiveTrackId,
      excludeDelivered,
      excludeTracked,
      excludeStarred,
      includeStoppedSources,
      buildPreviewKey,
    ]
  )

  useEffect(() => {
    if (!open) return
    const controller = new AbortController()
    void loadPreview(controller.signal)
    return () => {
      controller.abort()
    }
  }, [open, loadPreview])

  const isPreviewFresh = Boolean(preview && !loadingPreview && !previewError && previewKey === currentPreviewKey)

  // 勾选待核验的有效岗位（排除已确认客观停招的，并自动剔除本轮已完成核验的岗位）
  const allEligibleSelectedJobs = useMemo(
    () =>
      selectedJobsForVerify.filter(
        (j) => !(j.platformClosed && !j.userArchived) && j.observationStatus !== "CLOSED_CONFIRMED"
      ),
    [selectedJobsForVerify]
  )
  const eligibleSelectedJobs = useMemo(
    () => allEligibleSelectedJobs.filter((j) => !verifiedSelectedIds.has(j.id)),
    [allEligibleSelectedJobs, verifiedSelectedIds]
  )
  const verifiedSelectedCount = allEligibleSelectedJobs.length - eligibleSelectedJobs.length

  const handleJumpToPlatformConfig = () => {
    onClose()
    if (onOpenConfig) {
      onOpenConfig()
    }
  }

  const handleStartLiveVerify = async () => {
    if (submitting || isVerifyRunning) return
    const isAutoStaleVerify = !(useSelectedIdsMode && eligibleSelectedJobs.length > 0)
    if (!isSoe && isAutoStaleVerify && !isPreviewFresh) return
    setSubmitting(true)
    setSubmitError(null)
    try {
      const payload =
        useSelectedIdsMode && eligibleSelectedJobs.length > 0
          ? {
              mode: "IDS",
              ids: eligibleSelectedJobs.map((j) => j.id),
            }
          : {
              mode: "STALE_UNSEEN",
              olderThanDays: preview?.olderThanDays ?? olderThanDays,
              trackId: preview ? (preview.trackId ?? null) : effectiveTrackId,
              excludeDelivered: preview ? preview.excludeDelivered : excludeDelivered,
              excludeTracked: preview ? preview.excludeTracked : excludeTracked,
              excludeStarred: preview ? preview.excludeStarred : excludeStarred,
              includeStoppedSources: preview ? preview.includeStoppedSources : includeStoppedSources,
            }
      const res = await fetch(`${API_BASE}/api/scoring/${platform}/jobs/verify-status/start`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      })
      const data = await res.json().catch(() => null)
      if (!res.ok || !data?.success || !data.snapshot) {
        setSubmitError(data?.message || "启动原页核验失败，请检查平台登录状态")
        return
      }
      onVerifyStarted(data.snapshot as VerifyAvailabilitySnapshot)
      setActiveTab("monitor")
    } catch {
      setSubmitError("启动核验请求失败，请检查本地服务连接")
    } finally {
      setSubmitting(false)
    }
  }

  const handleExecuteLocalFold = async () => {
    if (submitting || !isPreviewFresh || !preview || preview.matchedCount <= 0 || preview.scanStaleBlocked) return
    setSubmitting(true)
    setSubmitError(null)
    try {
      const res = await fetch(`${API_BASE}/api/scoring/${platform}/jobs/observation-status/batch`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          mode: "STALE_UNSEEN",
          status: "STALE_ARCHIVED",
          olderThanDays: preview.olderThanDays,
          trackId: preview.trackId ?? null,
          excludeDelivered: preview.excludeDelivered,
          excludeTracked: preview.excludeTracked,
          excludeStarred: preview.excludeStarred,
          includeStoppedSources: preview.includeStoppedSources,
        }),
      })
      const data = await res.json().catch(() => null)
      if (!res.ok || !data?.success) {
        setSubmitError(data?.message || "软收起操作失败，请稍后重试")
        return
      }
      onFoldCompleted({
        affectedCount: Number(data.affectedCount ?? 0),
        affectedIds: Array.isArray(data.affectedIds) ? data.affectedIds : [],
        previousStates: Array.isArray(data.previousStates) ? data.previousStates : undefined,
        message: data.message || "已完成久未见岗位软收起",
      })
      onClose()
    } catch {
      setSubmitError("软收起请求失败，请检查本地服务连接")
    } finally {
      setSubmitting(false)
    }
  }

  const handleStopVerify = async () => {
    if (!activeVerifySnapshot?.runId || stopping) return
    setStopping(true)
    try {
      await onVerifyStopRequested(activeVerifySnapshot.runId)
    } finally {
      setStopping(false)
    }
  }

  if (!open) return null

  const verifyQuotaRemaining = preview?.verifyDailyRemaining ?? 0
  const verifyBatchLimit = preview?.verifyBatchLimit ?? 15
  const verifyTargetCount = isSoe
    ? useSelectedIdsMode
      ? eligibleSelectedJobs.length
      : preview?.totalActiveCount ?? 0
    : useSelectedIdsMode
    ? Math.min(eligibleSelectedJobs.length, verifyBatchLimit, verifyQuotaRemaining)
    : Math.min(preview?.verifiableCount ?? 0, verifyBatchLimit, verifyQuotaRemaining)

  const presetDays = Array.from(new Set([1, 3, preview?.unseenWarnDays || 7, preview?.unseenDemoteDays || 14])).sort(
    (a, b) => a - b
  )

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby={titleId}
      {...({ closedby: "any" } as Record<string, string>)}
      onCancel={(e) => {
        e.preventDefault()
        onClose()
      }}
      onClose={() => onClose()}
      onPointerDown={(e) => {
        const dialog = dialogRef.current
        if (!dialog) return
        pressedOutsideRef.current = isPointerOutsideDialog(e, dialog)
      }}
      onPointerUp={(e) => {
        const dialog = dialogRef.current
        if (!dialog) return
        if (pressedOutsideRef.current && isPointerOutsideDialog(e, dialog)) {
          onClose()
        }
        pressedOutsideRef.current = false
      }}
      className="celadon-corners m-auto w-[min(700px,calc(100vw-2rem))] max-h-[88vh] rounded-2xl border border-[#d7e0ec] dark:border-white/[0.14] bg-white dark:bg-[#171d29] p-0 text-foreground shadow-2xl overflow-hidden backdrop:bg-slate-950/45 dark:backdrop:bg-black/65"
    >
      <div className="flex max-h-[88vh] flex-col">
        {/* 顶栏 */}
        <div className="flex items-start justify-between gap-3 border-b border-[#d7e0ec]/80 dark:border-white/10 px-5 py-4 shrink-0">
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-primary/15 text-primary">
                {activeTab === "fold" ? <Archive className="h-3.5 w-3.5" /> : <Radar className="h-3.5 w-3.5" />}
              </span>
              <h1 id={titleId} className="text-base font-bold text-foreground truncate">
                清理与核验下架岗位（{desc.displayName}）
              </h1>
              {!isSoe && preview && (
                onOpenConfig ? (
                  <button
                    type="button"
                    onClick={handleJumpToPlatformConfig}
                    title="择栖完全免费，无任何付费额度；此限额仅用于避免高频打开详情页触发平台风控或封号，点击前往「平台配置」修改上限"
                    className="inline-flex items-center gap-1 rounded-full bg-teal-500/12 hover:bg-teal-500/20 px-2.5 py-0.5 text-[11px] font-medium text-teal-800 dark:text-teal-300 tabular-nums transition-colors cursor-pointer"
                  >
                    <span>
                      防风控详情余量 {preview.verifyDailyRemaining}/{preview.verifyDailyLimit}
                    </span>
                    <SlidersHorizontal className="h-3 w-3 opacity-80" />
                    <span className="underline underline-offset-2">去调整</span>
                  </button>
                ) : (
                  <Link
                    href="/env-config?tab=ai-policy"
                    onClick={onClose}
                    title="择栖完全免费，无任何付费额度；此限额仅用于避免高频打开详情页触发平台风控或封号，点击前往系统设置调整"
                    className="inline-flex items-center gap-1 rounded-full bg-teal-500/12 hover:bg-teal-500/20 px-2.5 py-0.5 text-[11px] font-medium text-teal-800 dark:text-teal-300 tabular-nums transition-colors"
                  >
                    <span>
                      防风控详情余量 {preview.verifyDailyRemaining}/{preview.verifyDailyLimit}
                    </span>
                    <SlidersHorizontal className="h-3 w-3 opacity-80" />
                    <span className="underline underline-offset-2">去调整</span>
                  </Link>
                )
              )}
            </div>
            <p className="mt-1 text-xs text-muted-foreground">
              区分「实测原页确认停招」与「本地软收起久未见岗位」，绝不删库、不碰投递统计，随时可恢复。
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label={isVerifyRunning ? "最小化至后台继续核验" : "关闭清理弹窗"}
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-slate-400 hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground transition-colors"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* 模式切换 Tab */}
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-100 dark:border-white/10 bg-slate-50/70 dark:bg-white/[0.02] px-5 py-2.5 shrink-0">
          <div className="inline-flex items-center gap-1 rounded-lg border border-slate-200/90 dark:border-white/15 bg-white dark:bg-blacksection p-0.5 text-xs">
            <button
              type="button"
              onClick={() => setActiveTab(isVerifyRunning ? "monitor" : "verify")}
              className={`rounded-md px-3 py-1 font-medium transition-colors cursor-pointer ${
                activeTab === "verify" || activeTab === "monitor"
                  ? "bg-primary text-primary-foreground shadow-sm"
                  : "text-muted-foreground hover:text-foreground hover:bg-slate-100/80 dark:hover:bg-white/10"
              }`}
            >
              {isSoe ? "按截止日核验过期岗" : "模式 A：实测原页核验"}
              {isVerifyRunning && activeVerifySnapshot
                ? ` (${activeVerifySnapshot.processed}/${activeVerifySnapshot.total})`
                : ""}
            </button>
            <button
              type="button"
              onClick={() => setActiveTab("fold")}
              className={`rounded-md px-3 py-1 font-medium transition-colors cursor-pointer ${
                activeTab === "fold"
                  ? "bg-primary text-primary-foreground shadow-sm"
                  : "text-muted-foreground hover:text-foreground hover:bg-slate-100/80 dark:hover:bg-white/10"
              }`}
            >
              模式 B：本地快速收起（0 风控）
            </button>
          </div>

          {activeVerifySnapshot && activeVerifySnapshot.state !== "IDLE" && activeTab !== "monitor" && (
            <button
              type="button"
              onClick={() => setActiveTab("monitor")}
              className="text-xs font-medium text-primary hover:underline cursor-pointer"
            >
              查看最近核验结果 ({activeVerifySnapshot.processed}/{activeVerifySnapshot.total})
            </button>
          )}
        </div>

        {/* 滚动主体 */}
        <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3.5 text-xs">
          {/* 误切「全部」视角贴心提示 */}
          {currentObservationFilter === "ALL" && onSwitchToDefaultPool && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-blue-500/30 bg-blue-500/[0.07] px-3.5 py-2.5 text-xs text-blue-900 dark:text-blue-200">
              <span>当前列表停留在「全部」视角，已停招或已收起的岗位也会一并展示。</span>
              <Button
                type="button"
                size="sm"
                variant="outline"
                onClick={() => {
                  onSwitchToDefaultPool()
                  onClose()
                }}
                className="h-7 px-2.5 text-xs border-blue-500/40 bg-white/85 dark:bg-blacksection"
              >
                切回「推荐池」立即隐藏
              </Button>
            </div>
          )}

          {/* ==================== 核验进度与结果监控视图 ==================== */}
          {activeTab === "monitor" && activeVerifySnapshot && (
            <div className="space-y-3">
              <div className="rounded-xl border border-primary/30 bg-primary/[0.06] p-3.5 space-y-2">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2 font-semibold text-foreground">
                    {activeVerifySnapshot.state === "RUNNING" ? (
                      <Loader2 className="h-4 w-4 animate-spin text-primary" />
                    ) : activeVerifySnapshot.state === "CIRCUIT_BROKEN" ? (
                      <ShieldAlert className="h-4 w-4 text-amber-600 dark:text-amber-400" />
                    ) : (
                      <CheckCircle2 className="h-4 w-4 text-emerald-600 dark:text-emerald-400" />
                    )}
                    <span>
                      {activeVerifySnapshot.state === "RUNNING"
                        ? activeVerifySnapshot.stopRequested
                          ? `正在等待当前条结束并停止（${activeVerifySnapshot.processed}/${activeVerifySnapshot.total}）`
                          : activeVerifySnapshot.waitingNext
                          ? `只读核验中（${activeVerifySnapshot.processed}/${activeVerifySnapshot.total}）· 自然停顿 1.5–2.5 秒后继续…`
                          : `只读核验中（${activeVerifySnapshot.processed}/${activeVerifySnapshot.total}）${
                              activeVerifySnapshot.currentJobName ? ` · ${activeVerifySnapshot.currentJobName}` : ""
                            }`
                        : activeVerifySnapshot.state === "STOPPED"
                        ? "已手动停止核验"
                        : activeVerifySnapshot.state === "CIRCUIT_BROKEN"
                        ? "核验已触发安全熔断并暂停"
                        : activeVerifySnapshot.total === 0
                        ? "校验完成：当前没有新增已过报名截止日的岗位"
                        : "本批在招状态实测核验已完成"}
                    </span>
                  </div>
                  <div className="flex items-center gap-2.5 text-[11.5px] tabular-nums">
                    <span className="text-rose-700 dark:text-rose-300 font-medium">
                      确认停招 {activeVerifySnapshot.closedCount}
                    </span>
                    <span className="text-emerald-700 dark:text-emerald-300 font-medium">
                      仍在招 {activeVerifySnapshot.activeCount}
                    </span>
                    {activeVerifySnapshot.unconfirmedCount > 0 && (
                      <span className="text-amber-700 dark:text-amber-300 font-medium">
                        未确认 {activeVerifySnapshot.unconfirmedCount}
                      </span>
                    )}
                    {activeVerifySnapshot.skippedCount > 0 && (
                      <span className="text-muted-foreground">跳过 {activeVerifySnapshot.skippedCount}</span>
                    )}
                  </div>
                </div>
                {activeVerifySnapshot.total > 0 && (
                  <div className="h-1.5 w-full overflow-hidden rounded-full bg-slate-200/80 dark:bg-white/10">
                    <div
                      className="h-full rounded-full bg-primary transition-all duration-300"
                      style={{
                        width: `${Math.round((activeVerifySnapshot.processed / activeVerifySnapshot.total) * 100)}%`,
                      }}
                    />
                  </div>
                )}
                {verifyStatusDelayed && (
                  <p role="status" className="text-muted-foreground">
                    进度暂时无法刷新，正在重试连接…
                  </p>
                )}
              </div>

              {activeVerifySnapshot.circuitBreakReason && (
                <div className="flex items-start gap-2 rounded-xl border border-amber-500/40 bg-amber-500/10 px-3.5 py-2.5 text-xs text-amber-900 dark:text-amber-200 leading-5">
                  <ShieldAlert className="h-4 w-4 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
                  <div className="space-y-1.5">
                    <div>{activeVerifySnapshot.circuitBreakReason}</div>
                    {(activeVerifySnapshot.circuitBreakReason.includes("上限") ||
                      activeVerifySnapshot.circuitBreakReason.includes("配额")) && (
                      <div className="flex flex-wrap items-center gap-3 text-[11px]">
                        {onOpenConfig && (
                          <button
                            type="button"
                            onClick={handleJumpToPlatformConfig}
                            className="font-semibold text-primary underline underline-offset-2 hover:opacity-80 cursor-pointer"
                          >
                            前往「平台配置」调高上限
                          </button>
                        )}
                        <Link
                          href="/env-config?tab=ai-policy"
                          onClick={onClose}
                          className="font-semibold text-amber-800 dark:text-amber-200 underline underline-offset-2 hover:opacity-80"
                        >
                          前往「系统设置」解除防风控限额
                        </Link>
                      </div>
                    )}
                  </div>
                </div>
              )}

              {activeVerifySnapshot.items.length > 0 && (
                <div className="space-y-1.5">
                  {activeVerifySnapshot.items.map((item) => (
                    <div
                      key={item.jobId}
                      className={`rounded-xl border px-3.5 py-2 transition-colors ${
                        item.status === "CLOSED"
                          ? "border-rose-500/30 bg-rose-500/[0.05]"
                          : item.status === "ACTIVE"
                          ? "border-emerald-500/30 bg-emerald-500/[0.05]"
                          : item.status === "CHECKING"
                          ? "border-primary/40 bg-primary/[0.06]"
                          : "border-slate-200/80 dark:border-white/10 bg-slate-50/60 dark:bg-white/[0.02]"
                      }`}
                    >
                      <div className="flex items-center justify-between gap-2">
                        <div className="min-w-0 truncate font-medium text-foreground">
                          <span>{item.jobName || "未命名岗位"}</span>
                          {item.companyName && (
                            <span className="ml-1.5 text-muted-foreground font-normal privacy-mask">
                              · {item.companyName}
                            </span>
                          )}
                        </div>
                        <span
                          className={`shrink-0 inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10.5px] font-semibold ${
                            item.status === "CLOSED"
                              ? "bg-rose-100 text-rose-700 dark:bg-rose-900/40 dark:text-rose-300"
                              : item.status === "ACTIVE"
                              ? "bg-emerald-100 text-emerald-700 dark:bg-emerald-900/40 dark:text-emerald-300"
                              : item.status === "CHECKING"
                              ? "bg-primary/15 text-primary"
                              : item.status === "UNCONFIRMED"
                              ? "bg-amber-100 text-amber-800 dark:bg-amber-900/40 dark:text-amber-300"
                              : "bg-slate-200/80 text-slate-600 dark:bg-white/10 dark:text-slate-300"
                          }`}
                        >
                          {item.status === "CHECKING" && <Loader2 className="h-3 w-3 animate-spin" />}
                          {item.status === "CLOSED" && <XCircle className="h-3 w-3" />}
                          {item.status === "ACTIVE" && <CheckCircle2 className="h-3 w-3" />}
                          {item.status === "CLOSED"
                            ? "确认停招"
                            : item.status === "ACTIVE"
                            ? "仍在招"
                            : item.status === "CHECKING"
                            ? "核验中"
                            : item.status === "UNCONFIRMED"
                            ? "未确认"
                            : item.status === "SKIPPED"
                            ? "已跳过"
                            : "排队中"}
                        </span>
                      </div>
                      {item.message && (
                        <div className="mt-1 text-[11px] text-muted-foreground leading-4 privacy-mask">{item.message}</div>
                      )}
                    </div>
                  ))}
                </div>
              )}

              {activeVerifySnapshot.state !== "RUNNING" && (
                <div className="flex justify-end">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    onClick={() => {
                      setActiveTab("verify")
                      void loadPreview()
                    }}
                    className="h-7 px-3 text-xs"
                  >
                    返回继续核验下一批
                  </Button>
                </div>
              )}
            </div>
          )}

          {/* ==================== 配置与预览视图（模式 A / 模式 B） ==================== */}
          {activeTab !== "monitor" && (
            <>
              {/* 模式说明卡 */}
              {activeTab === "verify" ? (
                <div className="space-y-2">
                  <div className="flex items-start gap-2.5 rounded-xl border border-teal-500/30 bg-teal-500/[0.06] px-3.5 py-2.5 text-teal-950 dark:text-teal-100 leading-5">
                    <ShieldCheck className="h-4 w-4 shrink-0 mt-0.5 text-teal-600 dark:text-teal-400" />
                    <div>
                      {isSoe ? (
                        <span>
                          央国企岗位带有官方报名截止日期，无需启动浏览器、无频次限制；勾选核验仅检查所选岗位，未标注截止日将诚实标为「未确认」。
                        </span>
                      ) : (
                        <span>
                          后端单线程逐个<strong>只读打开原岗详情页</strong>核验（每条间隔 1.5–2.5 秒，可最小化切页不中断）：
                          实测确认下架才标为<strong>「平台已停招」</strong>；实测仍在招会自动刷新在招核验时间、最新薪资与变动异动；遇滑块或掉线立刻自动熔断。
                        </span>
                      )}
                    </div>
                  </div>
                  {!isSoe && (
                    <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/75 dark:bg-white/[0.03] px-3.5 py-2 text-[11px] text-muted-foreground leading-5">
                      <span>
                        <strong className="text-foreground/90">免费本地软件 · 限额仅为防风控</strong>：单次上限{" "}
                        <span className="tabular-nums font-medium text-foreground">{verifyBatchLimit}</span> 岗、今日详情余量{" "}
                        <span className="tabular-nums font-medium text-foreground">
                          {verifyQuotaRemaining}/{preview?.verifyDailyLimit ?? 150}
                        </span>{" "}
                        次，仅用于避免高频打开详情页触发 {desc.shortLabel} 滑块或限制账号，绝非付费门槛。
                      </span>
                      <span className="inline-flex items-center gap-2.5 shrink-0">
                        {onOpenConfig && (
                          <button
                            type="button"
                            onClick={handleJumpToPlatformConfig}
                            className="font-semibold text-primary hover:underline underline-offset-2 cursor-pointer"
                          >
                            修改本平台上限
                          </button>
                        )}
                        <Link
                          href="/env-config?tab=ai-policy"
                          onClick={onClose}
                          className="font-semibold text-foreground/80 hover:text-primary hover:underline underline-offset-2"
                        >
                          系统设置解除限额
                        </Link>
                      </span>
                    </div>
                  )}
                </div>
              ) : (
                <div className="flex items-start gap-2.5 rounded-xl border border-slate-200 dark:border-white/15 bg-slate-50/80 dark:bg-white/[0.04] px-3.5 py-2.5 text-foreground/90 leading-5">
                  <Info className="h-4 w-4 shrink-0 mt-0.5 text-blue-600 dark:text-blue-400" />
                  <div>
                    纯本地 0 风控软收起：仅把久未再次命中的岗位收进「已忽略/关闭」并标为
                    <strong>「久未见已收起」</strong>（<strong>不冒充平台已停招</strong>，不删记录，不拉偏平均招满周期）。
                    后续扫描如果再次翻出该岗位，会自动恢复回「在招」并记一条重开与变动异动；也可随时一键撤销。
                  </div>
                </div>
              )}

              {/* 模式 A 勾选来源切换（仅勾选了岗位打开时显示） */}
              {activeTab === "verify" && allEligibleSelectedJobs.length > 0 && (
                <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-blue-500/30 bg-blue-500/[0.06] px-3.5 py-2.5">
                  <div className="space-y-0.5">
                    <div className="font-medium text-foreground">
                      {useSelectedIdsMode
                        ? eligibleSelectedJobs.length > 0
                          ? verifiedSelectedCount > 0
                            ? `所选 ${allEligibleSelectedJobs.length} 岗已完成 ${verifiedSelectedCount} 岗，剩余 ${eligibleSelectedJobs.length} 岗待核验`
                            : `当前按列表中勾选的 ${eligibleSelectedJobs.length} 个在招岗位核验`
                          : `所勾选的 ${allEligibleSelectedJobs.length} 个岗位本轮均已核验完成`
                        : "当前改为按「久未出现天数」自动挑选候选岗位核验"}
                    </div>
                    {useSelectedIdsMode && eligibleSelectedJobs.length > verifyBatchLimit && !isSoe && (
                      <div className="text-[11px] text-amber-700 dark:text-amber-300">
                        为避免高频访问触发平台风控，单次默认先核验前 {verifyTargetCount} 岗（本批结束后点「返回继续核验下一批」会自动跳过已核验岗位；
                        {onOpenConfig ? (
                          <button
                            type="button"
                            onClick={handleJumpToPlatformConfig}
                            className="ml-0.5 font-semibold underline underline-offset-2 cursor-pointer"
                          >
                            也可前往平台配置调高或解除上限
                          </button>
                        ) : (
                          <Link
                            href="/env-config?tab=ai-policy"
                            onClick={onClose}
                            className="ml-0.5 font-semibold underline underline-offset-2"
                          >
                            也可前往系统设置调高或解除上限
                          </Link>
                        )}
                        ）。
                      </div>
                    )}
                  </div>
                  <button
                    type="button"
                    onClick={() => setUseSelectedIdsMode((v) => !v)}
                    className="text-xs font-medium text-primary hover:underline cursor-pointer shrink-0"
                  >
                    {useSelectedIdsMode ? "改按久未出现自动挑选" : `切回剩余勾选 (${eligibleSelectedJobs.length})`}
                  </button>
                </div>
              )}

              {/* 勾选列表预览（仅模式 A + 勾选模式） */}
              {activeTab === "verify" && useSelectedIdsMode && allEligibleSelectedJobs.length > 0 ? (
                <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-3 space-y-2">
                  <div className="flex items-center justify-between text-[11.5px] font-medium text-muted-foreground">
                    <span>
                      {eligibleSelectedJobs.length > 0
                        ? `待核验勾选岗位（本次执行 ${verifyTargetCount} 岗${verifiedSelectedCount > 0 ? `，已自动跳过已核验 ${verifiedSelectedCount} 岗` : ""}）`
                        : "本批所勾选岗位已全部核验完成"}
                    </span>
                    {!isSoe && (
                      <span className="tabular-nums">
                        单次防风控上限 {verifyBatchLimit} · 今日剩余 {verifyQuotaRemaining}
                      </span>
                    )}
                  </div>
                  {eligibleSelectedJobs.length > 0 && (
                    <div className="max-h-48 overflow-y-auto divide-y divide-slate-100 dark:divide-white/[0.06]">
                      {eligibleSelectedJobs.slice(0, 20).map((job) => (
                        <div key={job.id} className="flex items-center justify-between gap-2 py-1.5">
                          <div className="min-w-0 truncate">
                            <span className="font-medium text-foreground">{job.jobName}</span>
                            <span className="ml-1.5 text-muted-foreground privacy-mask">{job.companyName}</span>
                          </div>
                          <span className="shrink-0 text-[11px] text-muted-foreground tabular-nums">
                            {job.lastSeenAt ? `上次见到 ${formatDateShort(job.lastSeenAt).slice(5, 10)}` : "在招"}
                          </span>
                        </div>
                      ))}
                      {eligibleSelectedJobs.length > 20 && (
                        <div className="pt-1.5 text-[11px] text-muted-foreground text-center">
                          其余 {eligibleSelectedJobs.length - 20} 岗未展开
                        </div>
                      )}
                    </div>
                  )}
                </div>
              ) : (
                !(activeTab === "verify" && isSoe) && (
                  /* 条件配置区（天数 + 方向范围 + 3 项安全保护 + 情况 3 选项） */
                  <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-3.5 space-y-3">
                    {/* 1. 未出现天数阈值 */}
                    <div className="space-y-1.5">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-semibold text-foreground flex items-center gap-1.5">
                          <Clock className="h-3.5 w-3.5 text-primary" />
                          多久未再次出现
                        </span>
                        {preview?.latestPlatformSeenAt && (
                          <span className="text-[11px] text-muted-foreground tabular-nums">
                            本平台最近扫描：{formatDateShort(preview.latestPlatformSeenAt)}
                            {preview.daysSinceLastScan != null && preview.daysSinceLastScan > 0
                              ? `（${preview.daysSinceLastScan} 天前）`
                              : "（今天）"}
                          </span>
                        )}
                      </div>
                      <div className="flex flex-wrap items-center gap-1.5">
                        {presetDays.map((d) => {
                          const tag =
                            d === preview?.unseenWarnDays
                              ? " · 预警线"
                              : d === preview?.unseenDemoteDays
                              ? " · 沉降线"
                              : ""
                          return (
                            <button
                              key={d}
                              type="button"
                              onClick={() => {
                                setOlderThanDays(d)
                                setDaysInitialized(true)
                              }}
                              className={`rounded-full border px-2.5 py-1 text-xs font-medium transition-colors cursor-pointer tabular-nums ${
                                olderThanDays === d
                                  ? "border-primary bg-primary/12 text-primary"
                                  : "border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection text-muted-foreground hover:text-foreground"
                              }`}
                            >
                              超过 {d} 天{tag}
                            </button>
                          )
                        })}
                        <div className="inline-flex items-center gap-1 ml-1">
                          <span className="text-muted-foreground">自定义</span>
                          <input
                            type="number"
                            min={1}
                            max={180}
                            value={olderThanDays}
                            onChange={(e) => {
                              const v = Math.max(1, Math.min(180, Number(e.target.value) || 1))
                              setOlderThanDays(v)
                              setDaysInitialized(true)
                            }}
                            aria-label="自定义未出现天数"
                            className="h-7 w-16 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 text-xs tabular-nums text-center"
                          />
                          <span className="text-muted-foreground">天</span>
                        </div>
                      </div>
                    </div>

                    {/* 2. 求职方向作用域（仅当前选了方向时展示） */}
                    {selectedTrackId && selectedTrackId > 0 && (
                      <div className="flex flex-wrap items-center justify-between gap-2 pt-2 border-t border-slate-100 dark:border-white/10">
                        <span className="font-medium text-foreground">作用范围</span>
                        <div className="inline-flex items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 p-0.5 bg-slate-50 dark:bg-white/5">
                          <button
                            type="button"
                            onClick={() => setScopeOnlyTrack(true)}
                            className={`rounded px-2 py-0.5 text-[11px] font-medium cursor-pointer ${
                              scopeOnlyTrack
                                ? "bg-white dark:bg-blacksection text-foreground shadow-sm"
                                : "text-muted-foreground"
                            }`}
                          >
                            仅当前方向{selectedTrackName ? `（${selectedTrackName}）` : ""}
                          </button>
                          <button
                            type="button"
                            onClick={() => setScopeOnlyTrack(false)}
                            className={`rounded px-2 py-0.5 text-[11px] font-medium cursor-pointer ${
                              !scopeOnlyTrack
                                ? "bg-white dark:bg-blacksection text-foreground shadow-sm"
                                : "text-muted-foreground"
                            }`}
                          >
                            本平台全部方向
                          </button>
                        </div>
                      </div>
                    )}

                    {/* 3. 默认安全保护开关 */}
                    <div className="pt-2 border-t border-slate-100 dark:border-white/10 space-y-1.5">
                      <div className="font-medium text-foreground">自动保护（勾选的岗位不会被收起或占用核验名额）</div>
                      <div className="flex flex-wrap items-center gap-x-4 gap-y-1.5">
                        <label className="inline-flex items-center gap-1.5 cursor-pointer select-none">
                          <input
                            type="checkbox"
                            checked={excludeDelivered}
                            onChange={(e) => setExcludeDelivered(e.target.checked)}
                            className="h-3.5 w-3.5 accent-teal-600"
                          />
                          <span>保留已投递岗位</span>
                        </label>
                        <label className="inline-flex items-center gap-1.5 cursor-pointer select-none">
                          <input
                            type="checkbox"
                            checked={excludeTracked}
                            onChange={(e) => setExcludeTracked(e.target.checked)}
                            className="h-3.5 w-3.5 accent-teal-600"
                          />
                          <span>保留跟进中 / 面试 / Offer</span>
                        </label>
                        <label className="inline-flex items-center gap-1.5 cursor-pointer select-none">
                          <input
                            type="checkbox"
                            checked={excludeStarred}
                            onChange={(e) => setExcludeStarred(e.target.checked)}
                            className="h-3.5 w-3.5 accent-teal-600"
                          />
                          <span>保留星标 / 平台收藏</span>
                        </label>
                      </div>
                    </div>

                    {/* 4. 情况 3 精确开关（仅存在已停扫旧词/寻岗来源岗时突出显示） */}
                    {preview && preview.stoppedSourceCount > 0 && (
                      <div className="pt-2 border-t border-slate-100 dark:border-white/10">
                        <label className="flex items-start gap-2 cursor-pointer select-none text-foreground/90">
                          <input
                            type="checkbox"
                            checked={includeStoppedSources}
                            onChange={(e) => setIncludeStoppedSources(e.target.checked)}
                            className="h-3.5 w-3.5 mt-0.5 accent-amber-600"
                          />
                          <span>
                            一并包含<strong>「原搜索词已停扫 / 主动寻岗或收藏来源」</strong>的久未见岗位（
                            <span className="tabular-nums font-semibold">{preview.stoppedSourceCount}</span> 岗；这些岗位未见可能是因为换了关键词，默认不自动纳入）
                          </span>
                        </label>
                      </div>
                    )}
                  </div>
                )
              )}

              {/* 实时预览统计卡 */}
              {!(activeTab === "verify" && useSelectedIdsMode && allEligibleSelectedJobs.length > 0) &&
                !(activeTab === "verify" && isSoe) && (
                  <div className="rounded-xl border border-slate-200/85 dark:border-white/10 bg-slate-50/60 dark:bg-white/[0.02] p-3.5 space-y-2.5">
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-semibold text-foreground flex items-center gap-2">
                        <span>实时命中预览</span>
                        {loadingPreview && preview && (
                          <span className="inline-flex items-center gap-1 text-[11px] font-normal text-primary">
                            <Loader2 className="h-3 w-3 animate-spin" />
                            正在按新条件刷新…
                          </span>
                        )}
                      </span>
                      <button
                        type="button"
                        disabled={loadingPreview}
                        onClick={() => void loadPreview()}
                        className="inline-flex items-center gap-1 text-[11px] text-muted-foreground hover:text-foreground cursor-pointer disabled:opacity-50"
                      >
                        <RefreshCw className={`h-3 w-3 ${loadingPreview ? "animate-spin" : ""}`} />
                        刷新预览
                      </button>
                    </div>

                    {previewError ? (
                      <div className="text-rose-600 dark:text-rose-400">{previewError}</div>
                    ) : loadingPreview && !preview ? (
                      <div className="flex items-center gap-2 py-2 text-muted-foreground">
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        正在分析本平台岗位观测记录…
                      </div>
                    ) : preview ? (
                      <>
                        {/* 情况 4 久未扫描阻断/警告 */}
                        {preview.scanStaleWarningMessage && (
                          <div className="flex items-start gap-2 rounded-lg border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-amber-900 dark:text-amber-200 leading-5">
                            <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
                            <span>{preview.scanStaleWarningMessage}</span>
                          </div>
                        )}

                        <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 tabular-nums">
                          <div className="rounded-lg bg-white dark:bg-blacksection border border-slate-200/75 dark:border-white/10 px-2.5 py-2">
                            <div className="text-[11px] text-muted-foreground">
                              {activeTab === "verify" ? "本次可实测" : "本次将软收起"}
                            </div>
                            <div className="text-base font-bold text-primary mt-0.5">
                              {activeTab === "verify" ? verifyTargetCount : preview.matchedCount}
                              <span className="text-[11px] font-normal text-muted-foreground ml-1">岗</span>
                            </div>
                          </div>
                          <div className="rounded-lg bg-white dark:bg-blacksection border border-slate-200/75 dark:border-white/10 px-2.5 py-2">
                            <div className="text-[11px] text-muted-foreground">复扫未再命中</div>
                            <div className="text-base font-bold text-foreground mt-0.5">
                              {preview.rescannedMissedCount}
                              <span className="text-[11px] font-normal text-muted-foreground ml-1">岗</span>
                            </div>
                          </div>
                          <div className="rounded-lg bg-white dark:bg-blacksection border border-slate-200/75 dark:border-white/10 px-2.5 py-2">
                            <div className="text-[11px] text-muted-foreground">原词停扫 / 寻岗</div>
                            <div className="text-base font-bold text-amber-700 dark:text-amber-300 mt-0.5">
                              {preview.stoppedSourceCount}
                              <span className="text-[11px] font-normal text-muted-foreground ml-1">岗</span>
                            </div>
                          </div>
                          <div className="rounded-lg bg-white dark:bg-blacksection border border-slate-200/75 dark:border-white/10 px-2.5 py-2">
                            <div className="text-[11px] text-muted-foreground">已自动保护跳过</div>
                            <div className="text-base font-bold text-emerald-700 dark:text-emerald-300 mt-0.5">
                              {preview.protectedTotalCount}
                              <span className="text-[11px] font-normal text-muted-foreground ml-1">岗</span>
                            </div>
                          </div>
                        </div>

                        <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-muted-foreground">
                          {preview.protectedTotalCount > 0 && (
                            <span>
                              保护明细：已投递 {preview.protectedDeliveredCount} · 跟进/Offer {preview.protectedTrackedCount} · 星标收藏 {preview.protectedStarredCount}
                            </span>
                          )}
                          {preview.seenOnLatestScanCount > 0 && activeTab === "fold" && (
                            <span className="text-teal-700 dark:text-teal-300">
                              已跳过最近一轮扫描日仍健在的 {preview.seenOnLatestScanCount} 岗
                            </span>
                          )}
                          {activeTab === "verify" && preview.verifiableCount > verifyTargetCount && (
                            <span>
                              符合条件共 {preview.verifiableCount} 岗，本次按最久未见优先先验 {verifyTargetCount} 岗
                            </span>
                          )}
                        </div>

                        {/* 示例岗位预览 */}
                        {preview.sampleJobs.length > 0 && (
                          <div className="pt-2 border-t border-slate-200/70 dark:border-white/10 space-y-1">
                            <div className="text-[11px] font-medium text-muted-foreground">
                              示例岗位（按最久未出现排序，最多展示 {preview.sampleJobs.length} 条）
                            </div>
                            <div className="divide-y divide-slate-200/60 dark:divide-white/[0.06] rounded-lg border border-slate-200/70 dark:border-white/10 bg-white dark:bg-blacksection px-2.5">
                              {preview.sampleJobs.map((s) => (
                                <div key={s.id} className="flex flex-wrap items-center justify-between gap-2 py-1.5 text-[11.5px]">
                                  <div className="min-w-0 truncate">
                                    <span className="font-medium text-foreground">{s.jobName || "未命名岗位"}</span>
                                    {s.companyName && (
                                      <span className="ml-1.5 text-muted-foreground privacy-mask">{s.companyName}</span>
                                    )}
                                    {s.salary && (
                                      <span className="ml-1.5 text-orange-600 dark:text-orange-400 font-medium privacy-mask tabular-nums">
                                        {s.salary}
                                      </span>
                                    )}
                                  </div>
                                  <div className="flex items-center gap-1.5 shrink-0 text-[10.5px]">
                                    <span className="rounded bg-slate-100 dark:bg-white/10 px-1.5 py-0.5 text-muted-foreground">
                                      {s.staleReasonLabel || "久未出现"}
                                    </span>
                                    <span className="font-semibold text-amber-700 dark:text-amber-300 tabular-nums">
                                      {s.daysUnseen} 天未见
                                    </span>
                                  </div>
                                </div>
                              ))}
                            </div>
                          </div>
                        )}
                      </>
                    ) : null}
                  </div>
                )}

              {submitError && (
                <div className="flex items-start gap-2 rounded-xl border border-rose-500/35 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-700 dark:text-rose-300">
                  <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
                  <span>{submitError}</span>
                </div>
              )}
            </>
          )}
        </div>

        {/* 底部操作栏 */}
        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[#d7e0ec]/80 dark:border-white/10 bg-slate-50/75 dark:bg-white/[0.02] px-5 py-3 shrink-0">
          <div className="text-[11px] text-muted-foreground">
            {activeTab === "monitor" && isVerifyRunning ? (
              "可点击右上角或「转入后台」继续看列表，核验会在后台持续同步。"
            ) : activeTab === "verify" && !isSoe && verifyQuotaRemaining <= 0 ? (
              <span>
                今日防风控详情上限已达阈值（免费软件，仅为护号防封）；可先用模式 B 本地收起，或
                {onOpenConfig ? (
                  <button
                    type="button"
                    onClick={handleJumpToPlatformConfig}
                    className="mx-1 font-semibold text-primary underline underline-offset-2 cursor-pointer"
                  >
                    前往平台配置调高
                  </button>
                ) : null}
                <Link
                  href="/env-config?tab=ai-policy"
                  onClick={onClose}
                  className="ml-0.5 font-semibold text-primary underline underline-offset-2"
                >
                  系统设置解除限额
                </Link>
                。
              </span>
            ) : (
              "所有操作均为软归档，不会删除历史记录或影响投递计数。"
            )}
          </div>
          <div className="flex items-center gap-2">
            {activeTab === "monitor" && isVerifyRunning ? (
              <>
                <Button type="button" size="sm" variant="outline" onClick={onClose} className="h-8 text-xs">
                  <Minimize2 className="mr-1 h-3.5 w-3.5" />
                  转入后台
                </Button>
                <Button
                  type="button"
                  size="sm"
                  variant="destructive"
                  disabled={stopping || Boolean(activeVerifySnapshot?.stopRequested)}
                  onClick={() => void handleStopVerify()}
                  className="h-8 text-xs"
                >
                  <PauseCircle className="mr-1 h-3.5 w-3.5" />
                  {stopping || activeVerifySnapshot?.stopRequested ? "停止中…" : "停止核验"}
                </Button>
              </>
            ) : activeTab === "monitor" ? (
              <Button type="button" size="sm" onClick={onClose} className="h-8 text-xs">
                关闭
              </Button>
            ) : activeTab === "verify" ? (
              <>
                <Button type="button" size="sm" variant="ghost" disabled={submitting} onClick={onClose} className="h-8 text-xs">
                  取消
                </Button>
                <Button
                  type="button"
                  size="sm"
                  disabled={
                    submitting ||
                    isVerifyRunning ||
                    (useSelectedIdsMode && eligibleSelectedJobs.length <= 0) ||
                    (!isSoe && !useSelectedIdsMode && !isPreviewFresh) ||
                    (!isSoe && (verifyQuotaRemaining <= 0 || verifyTargetCount <= 0))
                  }
                  onClick={() => void handleStartLiveVerify()}
                  className="h-8 px-4 text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
                >
                  {submitting ? (
                    <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" />
                  ) : (
                    <Radar className="mr-1.5 h-3.5 w-3.5" />
                  )}
                  {isSoe
                    ? useSelectedIdsMode
                      ? `核验所选 (${verifyTargetCount} 岗)`
                      : "立即核验过期截止日"
                    : `开始实测核验 (${verifyTargetCount} 岗)`}
                </Button>
              </>
            ) : (
              <>
                <Button type="button" size="sm" variant="ghost" disabled={submitting} onClick={onClose} className="h-8 text-xs">
                  取消
                </Button>
                <Button
                  type="button"
                  size="sm"
                  disabled={submitting || !isPreviewFresh || !preview || preview.matchedCount <= 0 || preview.scanStaleBlocked}
                  onClick={() => void handleExecuteLocalFold()}
                  className="h-8 px-4 text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
                >
                  {submitting ? (
                    <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" />
                  ) : (
                    <Archive className="mr-1.5 h-3.5 w-3.5" />
                  )}
                  {loadingPreview ? "正在刷新预览…" : `确认软收起 (${preview?.matchedCount ?? 0} 岗)`}
                </Button>
              </>
            )}
          </div>
        </div>
      </div>
    </dialog>
  )
}
