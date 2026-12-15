'use client'

import Link from 'next/link'
import { useCallback, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { Check, ChevronDown, RefreshCw, Users } from 'lucide-react'
import { Tooltip } from '@/components/ui/tooltip'
import {
  PRESENCE_STATUS_CHANGED_EVENT,
  type PresenceStatusDto,
  type PresenceUserMode,
  describePresencePayload,
  fetchPresenceStatus,
  getPresenceBadgeDisplay,
  refreshPresenceStatus,
  updatePresenceMode,
} from '@/lib/presence'

const LOCAL_POLL_MS = 60_000

export default function PresenceStatusBadge({ collapsed = false }: { collapsed?: boolean }) {
  const [status, setStatus] = useState<PresenceStatusDto | null>(null)
  const [loadFailed, setLoadFailed] = useState(false)
  const [open, setOpen] = useState(false)
  const [saving, setSaving] = useState(false)
  const [refreshing, setRefreshing] = useState(false)
  const [cooldownLeft, setCooldownLeft] = useState(0)
  const [showPayload, setShowPayload] = useState(false)
  const [errorTip, setErrorTip] = useState<string | null>(null)
  const [popoverPos, setPopoverPos] = useState<{ top: number; left: number } | null>(null)

  const triggerRef = useRef<HTMLButtonElement | null>(null)
  const panelRef = useRef<HTMLDivElement | null>(null)
  const statusRef = useRef<PresenceStatusDto | null>(null)
  const hadCooldownRef = useRef(false)
  const timersRef = useRef<number[]>([])

  useEffect(() => {
    statusRef.current = status
  }, [status])

  useEffect(() => {
    return () => {
      for (const id of timersRef.current) {
        window.clearTimeout(id)
      }
      timersRef.current = []
    }
  }, [])

  const loadLocalStatus = useCallback(async () => {
    const data = await fetchPresenceStatus()
    if (data) {
      setStatus(data)
      setLoadFailed(false)
    } else if (!statusRef.current) {
      setLoadFailed(true)
    }
  }, [])

  useEffect(() => {
    void loadLocalStatus()
    const onChanged = (ev: Event) => {
      const custom = ev as CustomEvent<PresenceStatusDto | null>
      if (custom.detail) {
        setStatus(custom.detail)
        setLoadFailed(false)
      } else {
        void loadLocalStatus()
      }
    }
    window.addEventListener(PRESENCE_STATUS_CHANGED_EVENT, onChanged)

    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') {
        void loadLocalStatus()
      }
    }, LOCAL_POLL_MS)

    return () => {
      window.removeEventListener(PRESENCE_STATUS_CHANGED_EVENT, onChanged)
      window.clearInterval(timer)
    }
  }, [loadLocalStatus])

  useEffect(() => {
    const nextCooldown = Math.max(0, status?.refreshCooldownSeconds ?? 0)
    hadCooldownRef.current = nextCooldown > 0
    setCooldownLeft(nextCooldown)
  }, [status])

  const isCoolingDown = cooldownLeft > 0
  useEffect(() => {
    if (!isCoolingDown) return
    const timer = window.setInterval(() => {
      setCooldownLeft((prev) => (prev <= 1 ? 0 : prev - 1))
    }, 1000)
    return () => window.clearInterval(timer)
  }, [isCoolingDown])

  useEffect(() => {
    if (cooldownLeft === 0 && hadCooldownRef.current) {
      hadCooldownRef.current = false
      void loadLocalStatus()
    }
  }, [cooldownLeft, loadLocalStatus])

  // 当刚切换到 ONLINE 且处于 PENDING 时，2.5 秒后补拉一次本机状态以尽快显示人数
  useEffect(() => {
    if (status?.mode !== 'ONLINE' || status.syncState !== 'PENDING') return
    const timer = window.setTimeout(() => {
      void loadLocalStatus()
    }, 2500)
    return () => window.clearTimeout(timer)
  }, [status?.mode, status?.syncState, loadLocalStatus])

  const updatePosition = useCallback(() => {
    const rect = triggerRef.current?.getBoundingClientRect()
    if (!rect) return
    const width = 248
    const left = collapsed
      ? Math.min(rect.right + 10, window.innerWidth - width - 12)
      : Math.max(12, Math.min(rect.left, window.innerWidth - width - 12))
    const top = collapsed ? Math.max(12, rect.top - 4) : rect.bottom + 8
    setPopoverPos({ top, left })
  }, [collapsed])

  useEffect(() => {
    if (!open) return
    updatePosition()
    const onDocDown = (e: MouseEvent) => {
      const target = e.target as Node
      if (triggerRef.current?.contains(target) || panelRef.current?.contains(target)) return
      setOpen(false)
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false)
    }
    const onResize = () => updatePosition()
    document.addEventListener('mousedown', onDocDown)
    window.addEventListener('keydown', onKeyDown)
    window.addEventListener('resize', onResize)
    return () => {
      document.removeEventListener('mousedown', onDocDown)
      window.removeEventListener('keydown', onKeyDown)
      window.removeEventListener('resize', onResize)
    }
  }, [open, updatePosition])

  const handleSelectMode = async (nextMode: PresenceUserMode) => {
    if (saving || status?.mode === nextMode) return
    setSaving(true)
    setErrorTip(null)
    try {
      const next = await updatePresenceMode(nextMode)
      if (next) setStatus(next)
    } catch (e) {
      setErrorTip(e instanceof Error ? e.message : '切换失败，请稍后重试')
    } finally {
      setSaving(false)
    }
  }

  const canClickRefresh = Boolean(
    status &&
      status.mode === 'ONLINE' &&
      cooldownLeft === 0 &&
      (status.canRefresh || status.refreshCooldownSeconds > 0)
  )

  const handleManualRefresh = async () => {
    if (refreshing) return
    if (loadFailed && !status) {
      setRefreshing(true)
      setErrorTip(null)
      try {
        await loadLocalStatus()
      } finally {
        setRefreshing(false)
      }
      return
    }
    if (!canClickRefresh) return
    setRefreshing(true)
    setErrorTip(null)
    try {
      const next = await refreshPresenceStatus()
      if (next) {
        setStatus(next)
        setLoadFailed(false)
      }
      const id = window.setTimeout(() => {
        timersRef.current = timersRef.current.filter((t) => t !== id)
        void loadLocalStatus()
      }, 2200)
      timersRef.current.push(id)
    } finally {
      setRefreshing(false)
    }
  }

  const isUnknown = loadFailed && !status
  const display = isUnknown
    ? {
        label: '未知',
        isGreen: false,
        tooltip: '暂时无法读取在线状态（点击重试）',
        summary: '暂时无法读取当前在线状态，请稍后重试',
      }
    : getPresenceBadgeDisplay(status)
  const payloadInfo = describePresencePayload(status?.previewPayloadJson)
  const isOnlineSelected = !isUnknown && status?.mode === 'ONLINE'
  const isOfflineSelected = !isUnknown && Boolean(status) && status?.mode !== 'ONLINE'
  const showNumberIcon = display.isGreen && status?.syncState === 'OK' && (status.onlineCount ?? 0) >= 2

  return (
    <>
      <Tooltip content={!open ? display.tooltip : undefined} side={collapsed ? 'right' : 'bottom'}>
        {collapsed ? (
          <button
            ref={triggerRef}
            type="button"
            onClick={() => setOpen((v) => !v)}
            aria-label={display.tooltip}
            aria-expanded={open}
            className="inline-flex h-5 w-5 items-center justify-center rounded-full border border-slate-200/80 dark:border-white/12 bg-white/80 dark:bg-white/[0.06] hover:border-primary/45 transition-colors cursor-pointer"
          >
            <span
              className={`h-2 w-2 rounded-full ${
                display.isGreen
                  ? 'bg-emerald-500 shadow-[0_0_6px_rgba(16,185,129,0.55)]'
                  : 'bg-slate-400/75 dark:bg-slate-500'
              }`}
            />
          </button>
        ) : (
          <button
            ref={triggerRef}
            type="button"
            onClick={() => setOpen((v) => !v)}
            aria-label={display.tooltip}
            aria-expanded={open}
            className={`inline-flex h-[20px] max-w-[68px] shrink-0 items-center gap-1 rounded-full border px-1.5 text-[10.5px] font-medium leading-none transition-colors cursor-pointer select-none ${
              display.isGreen
                ? 'border-emerald-500/30 bg-emerald-500/[0.09] text-emerald-700 dark:text-emerald-300 hover:bg-emerald-500/[0.15]'
                : 'border-slate-200/90 dark:border-white/12 bg-slate-100/75 dark:bg-white/[0.05] text-slate-500 dark:text-slate-400 hover:border-primary/40 hover:text-slate-700 dark:hover:text-slate-200'
            }`}
          >
            <span
              className={`h-1.5 w-1.5 shrink-0 rounded-full ${
                display.isGreen ? 'bg-emerald-500' : 'bg-slate-400/80 dark:bg-slate-500'
              }`}
            />
            {showNumberIcon && <Users className="h-2.5 w-2.5 shrink-0 opacity-80" />}
            <span className="truncate tabular-nums">{display.label}</span>
          </button>
        )}
      </Tooltip>

      {open &&
        popoverPos &&
        typeof document !== 'undefined' &&
        createPortal(
          <div
            ref={panelRef}
            role="dialog"
            aria-label="在线状态设置"
            style={{ top: popoverPos.top, left: popoverPos.left }}
            className="fixed z-[10050] w-[248px] rounded-xl border border-slate-200/90 dark:border-white/[0.14] bg-white dark:bg-[#151c29] p-3 text-foreground shadow-[0_14px_36px_rgba(15,23,42,0.16)] dark:shadow-[0_18px_44px_rgba(0,0,0,0.6)] animate-in fade-in zoom-in-95 duration-120"
          >
            <div className="flex items-start justify-between gap-2 pb-2.5 border-b border-border/60">
              <div className="min-w-0 space-y-0.5">
                <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
                  <span
                    className={`h-2 w-2 shrink-0 rounded-full ${
                      display.isGreen ? 'bg-emerald-500' : 'bg-slate-400 dark:bg-slate-500'
                    }`}
                  />
                  <span>在线状态</span>
                </div>
                <p className="text-[11px] leading-4 text-muted-foreground">{display.summary}</p>
              </div>
              {(isUnknown || (isOnlineSelected && status?.syncState === 'UNREACHABLE')) && (
                <button
                  type="button"
                  disabled={refreshing || (!isUnknown && !canClickRefresh)}
                  onClick={() => void handleManualRefresh()}
                  className="inline-flex h-6 shrink-0 items-center gap-1 rounded-md border border-border/80 bg-muted/40 px-2 text-[10.5px] font-medium text-foreground hover:border-primary/45 hover:text-primary disabled:opacity-50 transition-colors cursor-pointer"
                >
                  <RefreshCw className={`h-3 w-3 ${refreshing ? 'animate-spin' : ''}`} />
                  <span className="tabular-nums">
                    {!isUnknown && cooldownLeft > 0 ? `${cooldownLeft}s` : '重试'}
                  </span>
                </button>
              )}
            </div>

            <div className="mt-2.5 space-y-1.5" role="radiogroup" aria-label="切换在线或离线">
              <button
                type="button"
                role="radio"
                aria-checked={isOnlineSelected}
                disabled={saving || isUnknown}
                onClick={() => void handleSelectMode('ONLINE')}
                className={`w-full flex items-start justify-between gap-2 rounded-lg border px-2.5 py-2 text-left transition-colors cursor-pointer disabled:opacity-55 ${
                  isOnlineSelected
                    ? 'border-primary/45 bg-primary/[0.07]'
                    : 'border-transparent hover:bg-muted/50'
                }`}
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5 text-xs font-medium text-foreground">
                    <span className="h-1.5 w-1.5 rounded-full bg-emerald-500" />
                    <span>在线</span>
                  </div>
                  <p className="mt-0.5 text-[10.5px] leading-4 text-muted-foreground">
                    同步看到一起努力找工作的小伙伴人数
                  </p>
                </div>
                {isOnlineSelected && <Check className="mt-0.5 h-3.5 w-3.5 shrink-0 text-primary" />}
              </button>

              <button
                type="button"
                role="radio"
                aria-checked={isOfflineSelected}
                disabled={saving || isUnknown}
                onClick={() => void handleSelectMode('OFFLINE')}
                className={`w-full flex items-start justify-between gap-2 rounded-lg border px-2.5 py-2 text-left transition-colors cursor-pointer disabled:opacity-55 ${
                  isOfflineSelected
                    ? 'border-primary/45 bg-primary/[0.07]'
                    : 'border-transparent hover:bg-muted/50'
                }`}
              >
                <div className="min-w-0">
                  <div className="flex items-center gap-1.5 text-xs font-medium text-foreground">
                    <span className="h-1.5 w-1.5 rounded-full bg-slate-400" />
                    <span>离线</span>
                  </div>
                  <p className="mt-0.5 text-[10.5px] leading-4 text-muted-foreground">
                    已关闭，不连接公益统计服务器
                  </p>
                </div>
                {isOfflineSelected && <Check className="mt-0.5 h-3.5 w-3.5 shrink-0 text-primary" />}
              </button>
            </div>

            {errorTip && (
              <p role="alert" className="mt-2 text-[10.5px] text-rose-600 dark:text-rose-400">
                {errorTip}
              </p>
            )}

            <div className="mt-2.5 pt-2 border-t border-border/60 space-y-1.5">
              <button
                type="button"
                onClick={() => setShowPayload((v) => !v)}
                aria-expanded={showPayload}
                className="flex w-full items-center justify-between text-[10.5px] font-medium text-muted-foreground hover:text-primary transition-colors cursor-pointer"
              >
                <span>{showPayload ? '收起发送内容说明' : '会发送哪些信息？'}</span>
                <ChevronDown className={`h-3 w-3 transition-transform ${showPayload ? 'rotate-180' : ''}`} />
              </button>

              {showPayload && (
                <ul className="rounded-lg bg-muted/55 dark:bg-white/[0.05] p-2 space-y-1 text-[10.5px] leading-4 text-muted-foreground">
                  <li>
                    <span className="font-medium text-foreground/90">临时随机编号：</span>
                    本次打开随机生成，关闭失效
                  </li>
                  <li>
                    <span className="font-medium text-foreground/90">择栖版本：</span>
                    {payloadInfo.versionLabel}
                  </li>
                  <li>
                    <span className="font-medium text-foreground/90">系统类型：</span>
                    {payloadInfo.systemLabel}
                  </li>
                  <li className="pt-0.5 text-[10px] text-primary/90">
                    {isOnlineSelected
                      ? '仅向公益服务器统计在线人数，不含任何简历或个人求职数据。'
                      : '当前已关闭，不连接公益统计服务器；上方为开启后发送的内容。'}
                  </li>
                </ul>
              )}

              <div className="flex items-center justify-between pt-0.5 text-[10.5px] text-muted-foreground">
                <span>个人求职数据 100% 留在本机</span>
                <Link
                  href="/env-config?tab=about"
                  onClick={() => setOpen(false)}
                  className="text-primary hover:underline"
                >
                  关于与隐私
                </Link>
              </div>
            </div>
          </div>,
          document.body
        )}
    </>
  )
}
