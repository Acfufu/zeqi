'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import {
  AlertTriangle,
  ArrowUpCircle,
  Check,
  CheckCircle2,
  Clock,
  Copy,
  Download,
  ExternalLink,
  History,
  Loader2,
  RefreshCw,
  RotateCcw,
  Sparkles,
  X,
} from 'lucide-react'
import BrandLogo from './BrandLogo'
import { createTimeoutSignal } from '@/lib/utils'
import {
  BRAND,
  CHANGELOG,
  CHANGELOG_CATEGORY_META,
  formatVersionTag,
} from '@/lib/brand'
import {
  applyDownloadedUpdate,
  cancelUpdateDownload,
  dismissUpdateOutcome,
  fetchUpdateStatus,
  formatByteSize,
  latestUpdateStatus,
  saveUpdateSettings,
  triggerUpdateCheck,
  triggerUpdateDownload,
  type UpdateStatusDto,
} from '@/lib/updater'

export interface BackendRuntimeMeta {
  statusLabel: string
  statusKey: 'up' | 'degraded' | 'down' | 'unknown'
  version: string | null
  buildTime: string | null
}

function formatBuildTime(iso?: string | null): string | null {
  if (!iso) return null
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

export default function ChangelogModal({
  open,
  onClose,
  backendMeta,
  initialUpdateStatus = null,
  onUpdateStatusChange,
}: {
  open: boolean
  onClose: () => void
  backendMeta: BackendRuntimeMeta
  initialUpdateStatus?: UpdateStatusDto | null
  onUpdateStatusChange?: (next: UpdateStatusDto | null) => void
}) {
  const [copied, setCopied] = useState(false)
  const [update, setUpdate] = useState<UpdateStatusDto | null>(null)
  const [action, setAction] = useState<'check' | 'download' | 'cancel' | 'NOW' | 'NEXT_BOOT' | 'settings' | 'dismiss' | null>(null)
  const [actionFeedback, setActionFeedback] = useState<{ ok: boolean; text: string } | null>(null)
  const requestSeqRef = useRef(0)
  const statusRequest = useRef<AbortController | null>(null)
  const operationRef = useRef(false)

  const effectiveUpdate = latestUpdateStatus(initialUpdateStatus, update)
  const checkingUpdate = action === 'check' || effectiveUpdate?.state === 'CHECKING'
  const applyingMode = action === 'NOW' || action === 'NEXT_BOOT' ? action : null
  const applyPending = effectiveUpdate?.state === 'APPLYING'

  const syncUpdate = useCallback((next: UpdateStatusDto) => {
    setUpdate((current) => latestUpdateStatus(current, next))
    onUpdateStatusChange?.(next)
  }, [onUpdateStatusChange])

  useEffect(() => {
    if (!open) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    const prevOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    window.addEventListener('keydown', onKeyDown)
    return () => {
      document.body.style.overflow = prevOverflow
      window.removeEventListener('keydown', onKeyDown)
    }
  }, [open, onClose])

  const pollMs = effectiveUpdate?.state === 'DOWNLOADING' ? 600 : effectiveUpdate?.busyReason ? 1200 : 2500
  useEffect(() => {
    if (!open) return
    let stopped = false
    let timer: number
    let controller: AbortController | null = null
    const poll = async () => {
      if (!operationRef.current) {
        controller = new AbortController()
        statusRequest.current = controller
        const seq = requestSeqRef.current
        const { signal, cleanup } = createTimeoutSignal(controller.signal, 3000)
        try {
          const next = await fetchUpdateStatus(signal)
          if (next && !stopped && !controller.signal.aborted && requestSeqRef.current === seq) syncUpdate(next)
        } finally {
          cleanup()
        }
        if (statusRequest.current === controller) statusRequest.current = null
      }
      if (!stopped) timer = window.setTimeout(poll, pollMs)
    }
    void poll()
    return () => {
      stopped = true
      controller?.abort()
      window.clearTimeout(timer)
    }
  }, [open, pollMs, syncUpdate])

  if (!open || typeof document === 'undefined') return null

  const frontendTag = formatVersionTag(BRAND.version)
  const backendTag = backendMeta.version ? formatVersionTag(backendMeta.version) : null
  const versionMismatch = Boolean(backendMeta.version && backendMeta.version !== BRAND.version)
  const formattedBuildTime = formatBuildTime(backendMeta.buildTime)

  async function runAction(kind: NonNullable<typeof action>, callback: () => Promise<void>) {
    if (operationRef.current) return
    operationRef.current = true
    requestSeqRef.current += 1
    statusRequest.current?.abort()
    setAction(kind)
    setActionFeedback(null)
    try {
      await callback()
    } catch {
      setActionFeedback({ ok: false, text: '无法完成更新操作，请稍后重试。' })
    } finally {
      operationRef.current = false
      setAction(null)
    }
  }

  const handleCheckUpdate = () => runAction('check', async () => {
    const next = await triggerUpdateCheck()
    if (!next) throw new Error('No update status')
    syncUpdate(next)
    if (next.state === 'UP_TO_DATE') setActionFeedback({ ok: true, text: '当前已是最新版本。' })
  })

  const handleStartDownload = () => runAction('download', async () => {
    const res = await triggerUpdateDownload()
    if (res.update) syncUpdate(res.update)
    if (!res.ok) setActionFeedback({ ok: false, text: res.message || '无法开始下载，请重试。' })
  })

  const handleCancelDownload = () => runAction('cancel', async () => {
    const next = await cancelUpdateDownload()
    if (!next) throw new Error('No update status')
    syncUpdate(next)
  })

  const handleApplyUpdate = (mode: 'NOW' | 'NEXT_BOOT') => runAction(mode, async () => {
    const res = await applyDownloadedUpdate(mode)
    setActionFeedback({ ok: res.ok, text: res.message })
    if (res.ok || res.busy) {
      const next = await fetchUpdateStatus(AbortSignal.timeout(3000))
      if (next) syncUpdate(next)
    }
  })

  const handleDismissOutcome = () => runAction('dismiss', async () => {
    const next = await dismissUpdateOutcome()
    if (!next) throw new Error('No update status')
    syncUpdate(next)
  })

  const handleAutoCheckSetting = (enabled: boolean) => runAction('settings', async () => {
    const next = await saveUpdateSettings(enabled)
    if (!next) throw new Error('No update status')
    syncUpdate(next)
  })

  const handleCopyDiagnostics = async () => {
    const lines = [
      `品牌：${BRAND.name} (${BRAND.englishName}) · ${BRAND.slogan}`,
      `前端版本：${frontendTag}`,
      `后端版本：${backendTag ?? '未连接'}`,
      ...(effectiveUpdate?.shellVersion ? [`桌面外壳：${formatVersionTag(effectiveUpdate.shellVersion)}`] : []),
      ...(effectiveUpdate?.runMode ? [`运行模式：${effectiveUpdate.runMode}`] : []),
      `服务状态：${backendMeta.statusLabel}`,
      ...(formattedBuildTime ? [`构建时间：${formattedBuildTime}`] : []),
      `采样时间：${new Date().toLocaleString('zh-CN')}`,
    ]
    try {
      await navigator.clipboard.writeText(lines.join('\n'))
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    } catch {
      // 忽略剪贴板权限异常
    }
  }

  const releaseUrl =
    effectiveUpdate?.releasePageUrl || 'https://github.com/banbanzhige/zeqi/releases'
  const manualDownloadUrl = effectiveUpdate?.fullPackageUrl || releaseUrl
  const outcome = effectiveUpdate?.lastOutcome ?? null

  return createPortal(
    <div
      className="fixed inset-0 z-[100] flex items-center justify-center p-4 sm:p-6"
      role="dialog"
      aria-modal="true"
      aria-labelledby="zeqi-changelog-title"
    >
      {/* 柔和暗色遮罩 */}
      <div
        className="absolute inset-0 bg-slate-950/45 dark:bg-black/65 backdrop-blur-[2px]"
        onClick={onClose}
      />

      {/* 弹窗主体 */}
      <div className="celadon-corners relative z-10 flex max-h-[86vh] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-[#d7e0ec] dark:border-white/[0.12] bg-white dark:bg-[#141a26] shadow-2xl">
        {/* 顶部品牌头 */}
        <div className="flex shrink-0 items-center justify-between gap-3 border-b border-slate-200/80 dark:border-white/10 px-5 py-4 bg-[#fafbfd] dark:bg-[#0e131d]">
          <div className="flex items-center gap-3 min-w-0">
            <BrandLogo size={42} className="shadow-sm" />
            <div className="min-w-0">
              <div className="flex flex-wrap items-center gap-2">
                <h2
                  id="zeqi-changelog-title"
                  className="celadon-serif text-base font-bold tracking-widest text-slate-900 dark:text-white"
                >
                  {BRAND.name}
                </h2>
                <span className="rounded-md border border-slate-200/90 dark:border-white/12 bg-slate-100/80 dark:bg-white/[0.06] px-1.5 py-0.5 font-mono text-[11px] font-medium text-slate-600 dark:text-slate-300">
                  {BRAND.englishName}
                </span>
                <span className="inline-flex items-center gap-1 rounded-full border border-teal-500/25 bg-teal-500/10 px-2 py-0.5 font-mono text-[11px] font-semibold text-teal-700 dark:text-teal-300">
                  <Sparkles className="h-3 w-3" />
                  {frontendTag}
                </span>
              </div>
              <p className="mt-0.5 text-xs text-slate-500 dark:text-slate-400">
                {BRAND.slogan} · 版本检查与迭代记录
              </p>
            </div>
          </div>

          <button
            type="button"
            onClick={onClose}
            aria-label="关闭版本日志"
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-slate-400 hover:bg-slate-200/70 dark:hover:bg-white/10 hover:text-slate-700 dark:hover:text-slate-200 transition-colors"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto">
        {/* 前后端版本不一致提示（仅异常时出现） */}
        {versionMismatch && (
          <div className="flex items-center gap-2 border-b border-amber-500/25 bg-amber-500/10 px-5 py-2.5 text-xs text-amber-800 dark:text-amber-200">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
            <span>
              检测到前端版本（{frontendTag}）与后端实时版本（{backendTag}）不一致，建议重新构建前端静态资源（
              <code className="font-mono">gradlew buildFrontend -PrebuildFrontend</code>）并重启服务。
            </span>
          </div>
        )}

        {/* 上次更新/自动回滚结果回执 */}
        {outcome && (
          <div
            className={`flex items-start justify-between gap-2 border-b px-5 py-2.5 text-xs ${
              outcome.status === 'SUCCESS'
                ? 'border-emerald-500/25 bg-emerald-500/10 text-emerald-800 dark:text-emerald-200'
                : 'border-amber-500/25 bg-amber-500/10 text-amber-900 dark:text-amber-200'
            }`}
          >
            <div className="flex items-start gap-2">
              {outcome.status === 'SUCCESS' ? (
                <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0" />
              ) : (
                <RotateCcw className="mt-0.5 h-3.5 w-3.5 shrink-0" />
              )}
              <span className="privacy-mask">{outcome.message}</span>
            </div>
            <button
              type="button"
              onClick={handleDismissOutcome}
              disabled={action !== null}
              aria-label="关闭更新结果提示"
              className="shrink-0 rounded p-0.5 opacity-75 hover:opacity-100"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        )}

        {/* 在线检查更新与一键安全升级卡片 */}
        <div className="border-b border-slate-200/80 dark:border-white/10 bg-slate-50/70 dark:bg-white/[0.02] px-5 py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 min-w-0">
              <ArrowUpCircle className="h-4 w-4 shrink-0 text-teal-600 dark:text-teal-400" />
              <div className="text-xs font-semibold text-slate-800 dark:text-slate-100">
                {effectiveUpdate?.updateAvailable && effectiveUpdate.latestVersion ? (
                  <span className="inline-flex flex-wrap items-center gap-1.5">
                    <span>发现新版本 {formatVersionTag(effectiveUpdate.latestVersion)}</span>
                    {effectiveUpdate.state === 'READY_TO_APPLY' && (
                      <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[10.5px] font-medium text-emerald-700 dark:text-emerald-300">
                        已下载并验签通过
                      </span>
                    )}
                    {effectiveUpdate.state === 'SCHEDULED_NEXT_BOOT' && (
                      <span className="rounded-full bg-teal-500/15 px-2 py-0.5 text-[10.5px] font-medium text-teal-700 dark:text-teal-300">
                        已预约下次启动自动更新
                      </span>
                    )}
                  </span>
                ) : effectiveUpdate?.state === 'UP_TO_DATE' ? (
                  <span>当前已是最新版本</span>
                ) : (
                  <span>版本更新与安全校验</span>
                )}
              </div>
            </div>

            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={action !== null || checkingUpdate || effectiveUpdate?.state === 'DOWNLOADING' || applyPending}
                onClick={handleCheckUpdate}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200/90 dark:border-white/12 bg-white dark:bg-white/[0.06] px-2.5 py-1 text-[11.5px] font-medium text-slate-700 dark:text-slate-200 hover:border-teal-400/70 hover:text-teal-700 dark:hover:text-teal-300 disabled:opacity-50 transition-colors"
              >
                <RefreshCw className={`h-3 w-3 ${checkingUpdate ? 'animate-spin' : ''}`} />
                {checkingUpdate ? '检查中…' : '检查更新'}
              </button>
              <a
                href={releaseUrl}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11.5px] font-medium text-slate-500 dark:text-slate-400 hover:text-teal-700 dark:hover:text-teal-300 transition-colors"
              >
                <span>发布页</span>
                <ExternalLink className="h-3 w-3" />
              </a>
            </div>
          </div>

          {effectiveUpdate?.autoCheckConfigurable && (
            <label className="mt-2 inline-flex min-h-8 items-center gap-2 text-[11.5px] text-slate-700 dark:text-slate-200">
              <input
                type="checkbox"
                checked={effectiveUpdate.autoCheckEnabled}
                disabled={action !== null || applyPending}
                onChange={(event) => void handleAutoCheckSetting(event.currentTarget.checked)}
                className="h-4 w-4 rounded accent-teal-600 focus-visible:ring-2 focus-visible:ring-teal-500"
              />
              启动时自动检查更新
            </label>
          )}

          {/* 发现新版本时的详情与操作区 */}
          {effectiveUpdate?.updateAvailable && effectiveUpdate.latestVersion && (
            <div className="mt-3 space-y-2.5 rounded-xl border border-teal-500/20 bg-white dark:bg-[#141a26] p-3 text-xs">
              {effectiveUpdate.highlights.length > 0 && (
                <ul className="max-h-36 space-y-1 overflow-y-auto pr-1 text-slate-600 dark:text-slate-300">
                  {effectiveUpdate.highlights.map((item, idx) => (
                    <li key={idx} className="flex items-start gap-1.5 leading-relaxed">
                      <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-teal-500" />
                      <span className="min-w-0 break-words">{item}</span>
                    </li>
                  ))}
                </ul>
              )}

              {effectiveUpdate.changedComponents.length > 0 && !effectiveUpdate.shellUpgradeRequired && (
                <p className="text-[11px] text-slate-500 dark:text-slate-400">
                  按组件差异更新：{effectiveUpdate.changedComponents.map((c) => c.label).join('、')} · 共需下载{' '}
                  <span className="font-mono font-semibold text-slate-700 dark:text-slate-200">
                    {formatByteSize(effectiveUpdate.totalDownloadBytes)}
                  </span>
                  （升级前备份本地数据库）
                </p>
              )}

              {effectiveUpdate.shellUpgradeRequired && (
                <div className="rounded-lg border border-amber-500/25 bg-amber-500/10 px-3 py-2 text-[11.5px] text-amber-800 dark:text-amber-200">
                  当前桌面外壳需要更新才能使用自动升级{effectiveUpdate.minShellVersion ? `（最低 ${formatVersionTag(effectiveUpdate.minShellVersion)}）` : ''}。请下载完整便携包并保留{' '}
                  <code className="font-mono">data/</code> 文件夹。
                </div>
              )}

              {effectiveUpdate.shellUpgradeOptional && !effectiveUpdate.shellUpgradeRequired && (
                <p className="text-[11px] text-slate-500 dark:text-slate-400">
                  提示：桌面外壳另有可选更新，不影响当前直接热更新核心应用。
                </p>
              )}

              {/* 下载进度条 */}
              {effectiveUpdate.state === 'DOWNLOADING' && (
                <div className="space-y-1.5">
                  <div className="flex items-center justify-between text-[11px] text-slate-600 dark:text-slate-300">
                    <span className="truncate">
                      正在下载：{effectiveUpdate.currentFile || '更新组件'}…
                    </span>
                    <span className="font-mono tabular-nums">
                      {effectiveUpdate.progressPercent}%（{formatByteSize(effectiveUpdate.downloadedBytes)} /{' '}
                      {formatByteSize(effectiveUpdate.totalDownloadBytes)}）
                    </span>
                  </div>
                  <div className="h-1.5 w-full overflow-hidden rounded-full bg-slate-200/90 dark:bg-white/10">
                    <div
                      className="h-full rounded-full bg-teal-600 dark:bg-teal-400 transition-all duration-300"
                      style={{ width: `${Math.max(4, effectiveUpdate.progressPercent)}%` }}
                    />
                  </div>
                </div>
              )}

              {effectiveUpdate.busyReason &&
                (effectiveUpdate.state === 'READY_TO_APPLY' || effectiveUpdate.state === 'SCHEDULED_NEXT_BOOT') && (
                  <p className="text-[11px] text-amber-700 dark:text-amber-300">
                    {effectiveUpdate.busyReason}
                  </p>
                )}

              <div className="flex flex-wrap items-center gap-2 pt-0.5">
                {!effectiveUpdate.shellUpgradeRequired && effectiveUpdate.autoApplySupported ? (
                  <>
                    {(effectiveUpdate.state === 'AVAILABLE' || effectiveUpdate.state === 'ERROR') && (
                      <button
                        type="button"
                        onClick={handleStartDownload}
                        disabled={action !== null || checkingUpdate}
                        className="inline-flex items-center gap-1.5 rounded-lg bg-teal-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-teal-700 transition-colors"
                      >
                        <Download className="h-3.5 w-3.5" />
                        下载更新
                      </button>
                    )}

                    {effectiveUpdate.state === 'DOWNLOADING' && (
                      <button
                        type="button"
                        onClick={handleCancelDownload}
                        disabled={action !== null}
                        className="inline-flex items-center gap-1.5 rounded-lg border border-slate-300 dark:border-white/15 px-3 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-white/10 disabled:opacity-60 transition-colors"
                      >
                        {action === 'cancel' ? '正在取消…' : '取消下载'}
                      </button>
                    )}

                    {(effectiveUpdate.state === 'READY_TO_APPLY' || effectiveUpdate.state === 'SCHEDULED_NEXT_BOOT') && (
                      <>
                        <button
                          type="button"
                          disabled={Boolean(action || effectiveUpdate.busyReason)}
                          onClick={() => handleApplyUpdate('NOW')}
                          className="inline-flex items-center gap-1.5 rounded-lg bg-teal-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-teal-700 disabled:opacity-50 transition-colors"
                        >
                          {applyingMode === 'NOW' ? (
                            <Loader2 className="h-3.5 w-3.5 animate-spin" />
                          ) : (
                            <RefreshCw className="h-3.5 w-3.5" />
                          )}
                          立即重启并更新
                        </button>
                        {effectiveUpdate.state === 'READY_TO_APPLY' && (
                          <button
                            type="button"
                            disabled={Boolean(action || effectiveUpdate.busyReason)}
                            onClick={() => handleApplyUpdate('NEXT_BOOT')}
                            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-white/[0.04] px-3 py-1.5 text-xs font-medium text-slate-700 dark:text-slate-200 hover:border-teal-400/70 disabled:opacity-50 transition-colors"
                          >
                            <Clock className="h-3.5 w-3.5" />
                            下次启动时更新
                          </button>
                        )}
                      </>
                    )}

                    {effectiveUpdate.state === 'APPLYING' && (
                      <span className="inline-flex items-center gap-1.5 text-xs font-medium text-teal-700 dark:text-teal-300">
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        正在准备并校验更新…
                      </span>
                    )}
                  </>
                ) : (
                  <a
                    href={manualDownloadUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex items-center gap-1.5 rounded-lg bg-teal-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-teal-700 transition-colors"
                  >
                    <ExternalLink className="h-3.5 w-3.5" />
                    前往浏览器下载最新版
                  </a>
                )}

                {effectiveUpdate.autoApplySupported && !effectiveUpdate.shellUpgradeRequired && (
                  <a
                    href={manualDownloadUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    className="inline-flex items-center gap-1 text-[11px] text-slate-500 dark:text-slate-400 hover:text-teal-700 dark:hover:text-teal-300 underline-offset-2 hover:underline"
                  >
                    手动下载安装包
                  </a>
                )}
              </div>
            </div>
          )}

          {/* 错误或操作回执 */}
          {(effectiveUpdate?.errorMessage || actionFeedback) && (
            <p
              className={`privacy-mask mt-2 break-words text-[11.5px] leading-relaxed ${
                actionFeedback?.ok
                  ? 'text-emerald-700 dark:text-emerald-300'
                  : 'text-rose-700 dark:text-rose-300'
              }`}
            >
              {actionFeedback?.text || effectiveUpdate?.errorMessage}
            </p>
          )}
        </div>

        {/* 版本时间轴 */}
        <div className="px-5 py-5">
          <div className="relative space-y-6 before:absolute before:left-[7px] before:top-2 before:bottom-2 before:w-px before:bg-slate-200 dark:before:bg-white/10">
            {CHANGELOG.map((release, idx) => {
              const isCurrent = idx === 0
              return (
                <section key={release.version} className="relative pl-6">
                  {/* 时间轴圆点 */}
                  <span
                    className={`absolute left-0 top-1.5 flex h-[15px] w-[15px] items-center justify-center rounded-full border-2 ${
                      isCurrent
                        ? 'border-teal-500 bg-teal-500/20 dark:bg-teal-400/25'
                        : 'border-slate-300 dark:border-slate-600 bg-white dark:bg-[#141a26]'
                    }`}
                  >
                    {isCurrent && <span className="h-1.5 w-1.5 rounded-full bg-teal-600 dark:bg-teal-300" />}
                  </span>

                  <div
                    className={`rounded-xl border p-4 ${
                      isCurrent
                        ? 'border-teal-500/25 bg-gradient-to-br from-teal-500/[0.04] via-transparent to-blue-500/[0.04] dark:border-teal-400/20'
                        : 'border-slate-200/80 dark:border-white/[0.08] bg-slate-50/50 dark:bg-white/[0.02]'
                    }`}
                  >
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-mono text-sm font-bold text-slate-900 dark:text-white">
                          {formatVersionTag(release.version)}
                        </span>
                        {isCurrent && (
                          <span className="rounded-full bg-teal-500/12 px-2 py-0.5 text-[10.5px] font-semibold text-teal-700 dark:bg-teal-500/20 dark:text-teal-300">
                            当前版本
                          </span>
                        )}
                        <span className="text-xs font-semibold text-slate-700 dark:text-slate-200">
                          {release.title}
                        </span>
                      </div>
                      <span className="font-mono text-[11px] text-slate-400 dark:text-slate-500 tabular-nums">
                        {release.date}
                      </span>
                    </div>

                    <p className="mt-1.5 text-xs leading-relaxed text-slate-500 dark:text-slate-400">
                      {release.summary}
                    </p>

                    <ul className="mt-3 space-y-2">
                      {release.items.map((item, itemIdx) => {
                        const meta = CHANGELOG_CATEGORY_META[item.category]
                        return (
                          <li key={itemIdx} className="flex items-start gap-2 text-xs leading-relaxed">
                            <span
                              className={`mt-0.5 inline-flex shrink-0 items-center rounded border px-1.5 py-0 text-[10px] font-semibold leading-4 ${meta.className}`}
                            >
                              {meta.label}
                            </span>
                            <span className="text-slate-700 dark:text-slate-300">{item.text}</span>
                          </li>
                        )
                      })}
                    </ul>
                  </div>
                </section>
              )
            })}
          </div>
        </div>
        </div>

        {/* 底部运行信息 + 一键复制诊断 */}
        <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-t border-slate-200/80 dark:border-white/10 bg-[#fafbfd] dark:bg-[#0e131d] px-5 py-3 text-[11.5px] text-slate-500 dark:text-slate-400">
          <div className="flex flex-wrap items-center gap-x-3 gap-y-1 font-mono tabular-nums">
            <span className="inline-flex items-center gap-1.5 font-sans">
              <History className="h-3.5 w-3.5 text-slate-400" />
              前端 {frontendTag}
            </span>
            <span className="text-slate-300 dark:text-white/15">|</span>
            <span>
              后端 {backendTag ?? '未连接'}（{backendMeta.statusLabel}）
            </span>
            {formattedBuildTime && (
              <>
                <span className="text-slate-300 dark:text-white/15">|</span>
                <span>构建 {formattedBuildTime}</span>
              </>
            )}
          </div>

          <button
            type="button"
            onClick={handleCopyDiagnostics}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-200/90 dark:border-white/12 bg-white dark:bg-white/[0.05] px-2.5 py-1 text-[11px] font-medium text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-white/10 transition-colors"
          >
            {copied ? (
              <>
                <Check className="h-3.5 w-3.5 text-emerald-500" />
                已复制诊断信息
              </>
            ) : (
              <>
                <Copy className="h-3.5 w-3.5" />
                复制诊断信息
              </>
            )}
          </button>
        </div>
      </div>
    </div>,
    document.body
  )
}
