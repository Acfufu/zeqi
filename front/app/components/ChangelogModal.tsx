'use client'

import { useEffect, useState } from 'react'
import { createPortal } from 'react-dom'
import { AlertTriangle, Check, Copy, History, Sparkles, X } from 'lucide-react'
import BrandLogo from './BrandLogo'
import {
  BRAND,
  CHANGELOG,
  CHANGELOG_CATEGORY_META,
  formatVersionTag,
} from '@/lib/brand'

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
}: {
  open: boolean
  onClose: () => void
  backendMeta: BackendRuntimeMeta
}) {
  const [copied, setCopied] = useState(false)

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

  if (!open || typeof document === 'undefined') return null

  const frontendTag = formatVersionTag(BRAND.version)
  const backendTag = backendMeta.version ? formatVersionTag(backendMeta.version) : null
  const versionMismatch = Boolean(backendMeta.version && backendMeta.version !== BRAND.version)
  const formattedBuildTime = formatBuildTime(backendMeta.buildTime)

  const handleCopyDiagnostics = async () => {
    const lines = [
      `品牌：${BRAND.name} (${BRAND.englishName}) · ${BRAND.slogan}`,
      `前端版本：${frontendTag}`,
      `后端版本：${backendTag ?? '未连接'}`,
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
      <div className="celadon-corners relative z-10 flex max-h-[84vh] w-full max-w-2xl flex-col overflow-hidden rounded-2xl border border-[#d7e0ec] dark:border-white/[0.12] bg-white dark:bg-[#141a26] shadow-2xl">
        {/* 顶部品牌头 */}
        <div className="flex items-center justify-between gap-3 border-b border-slate-200/80 dark:border-white/10 px-5 py-4 bg-[#fafbfd] dark:bg-[#0e131d]">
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
                {BRAND.slogan} · 版本迭代与里程碑记录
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

        {/* 时间轴滚动体 */}
        <div className="flex-1 overflow-y-auto px-5 py-5">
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

        {/* 底部运行信息 + 一键复制诊断 */}
        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-200/80 dark:border-white/10 bg-[#fafbfd] dark:bg-[#0e131d] px-5 py-3 text-[11.5px] text-slate-500 dark:text-slate-400">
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
