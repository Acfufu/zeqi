'use client'

import Link from 'next/link'
import { usePathname } from 'next/navigation'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTheme } from 'next-themes'
import {
  Bell,
  Check,
  Eye,
  EyeOff,
  FileText,
  LayoutDashboard,
  Loader2,
  Moon,
  PanelLeftClose,
  PanelLeftOpen,
  Scale,
  Settings2,
  SlidersHorizontal,
  Sparkles,
  Sun,
  TrendingUp,
} from 'lucide-react'
import PlatformBrandLogo from '@/app/components/PlatformBrandLogo'
import BrandLogo from '@/app/components/BrandLogo'
import ChangelogModal from '@/app/components/ChangelogModal'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { Tooltip } from '@/components/ui/tooltip'
import { API_BASE } from '@/lib/api'
import {
  BRAND,
  CHANGELOG,
  SEEN_CHANGELOG_VERSION_KEY,
  formatVersionTag,
} from '@/lib/brand'
import { createSSEWithBackoff } from '@/lib/sse'
import { fetchUpdateStatus, latestUpdateStatus, type UpdateStatusDto } from '@/lib/updater'

type LoginInfo = { isLoggedIn: boolean; checked: boolean; savedSession?: boolean }
type ActiveAiInfo = {
  activeTotal: number
  runningLabel: string
}

const THEME_OPTIONS = [
  {
    id: 'celadon',
    name: '宋瓷天青',
    short: '天青',
    desc: '汝窑青白 · 朱砂点睛',
    dotClass: 'bg-[#196b67]',
    badge: '默认',
  },
  {
    id: 'light',
    name: '经典冷灰',
    short: '冷灰',
    desc: '清爽现代浅色风',
    dotClass: 'bg-blue-600',
    badge: '',
  },
  {
    id: 'dark',
    name: '深邃冷炭',
    short: '深炭',
    desc: '低眩光暗夜模式',
    dotClass: 'bg-indigo-400',
    badge: '',
  },
] as const

export default function Sidebar({
  collapsed = false,
  onToggleCollapse,
}: {
  collapsed?: boolean
  onToggleCollapse?: () => void
}) {
  const pathname = usePathname()
  const { theme, setTheme } = useTheme()
  const { privacyMode, togglePrivacyMode } = usePrivacy()
  const [mounted, setMounted] = useState(false)

  // 服务健康状态：up / degraded / down / unknown
  const [health, setHealth] = useState<'up' | 'degraded' | 'down' | 'unknown'>('unknown')
  const [backendVersion, setBackendVersion] = useState<string | null>(null)
  const [backendBuildTime, setBackendBuildTime] = useState<string | null>(null)
  const [changelogOpen, setChangelogOpen] = useState(false)
  const [hasUnreadRelease, setHasUnreadRelease] = useState(false)
  const [updateStatus, setUpdateStatus] = useState<UpdateStatusDto | null>(null)
  const syncUpdateStatus = useCallback((next: UpdateStatusDto | null) => {
    setUpdateStatus((current) => latestUpdateStatus(current, next))
  }, [])
  const [themeMenuOpen, setThemeMenuOpen] = useState(false)
  const themeMenuRef = useRef<HTMLDivElement | null>(null)
  const checkingRef = useRef(false)

  // 实时各平台登录状态（复用登录态 SSE，0 额外轮询）
  const [loginMap, setLoginMap] = useState<Record<string, LoginInfo>>({})

  // Phase 3 AI 深度分析队列实时状态（复用任务队列 SSE，仅在有活跃任务时浮现）
  const [aiQueue, setAiQueue] = useState<ActiveAiInfo>({ activeTotal: 0, runningLabel: '' })

  useEffect(() => {
    setMounted(true)
    try {
      const seen = window.localStorage.getItem(SEEN_CHANGELOG_VERSION_KEY)
      if (seen !== BRAND.version) {
        setHasUnreadRelease(true)
      }
    } catch {}
  }, [])

  const openChangelog = () => {
    setChangelogOpen(true)
    setHasUnreadRelease(false)
    try {
      window.localStorage.setItem(SEEN_CHANGELOG_VERSION_KEY, BRAND.version)
    } catch {}
  }

  useEffect(() => {
    if (!themeMenuOpen) return
    const onPointerDown = (e: PointerEvent) => {
      if (e.target instanceof Node && !themeMenuRef.current?.contains(e.target)) {
        setThemeMenuOpen(false)
      }
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setThemeMenuOpen(false)
    }
    document.addEventListener('pointerdown', onPointerDown)
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('pointerdown', onPointerDown)
      document.removeEventListener('keydown', onKeyDown)
    }
  }, [themeMenuOpen])

  // 1. 轻量健康检查（仅每 30 秒一次）
  useEffect(() => {
    const check = async () => {
      if (checkingRef.current) return
      checkingRef.current = true
      const baseUrl = API_BASE
      const controller = new AbortController()
      const timeout = setTimeout(() => controller.abort(), 3000)
      try {
        let res = await fetch(`${baseUrl}/api/health`, { signal: controller.signal })
        if (res.status === 404) {
          res = await fetch(`${baseUrl}/actuator/health`, { signal: controller.signal })
        }
        if (!res.ok) throw new Error(`status ${res.status}`)
        const data = await res.json()
        const statusRaw = String(data.status || data.state || '').toUpperCase()
        if (statusRaw === 'UP' || statusRaw === 'HEALTHY') {
          setHealth('up')
        } else if (statusRaw === 'DEGRADED' || statusRaw === 'WARN') {
          setHealth('degraded')
        } else {
          setHealth('down')
        }
        if (typeof data.version === 'string' && data.version.trim()) {
          setBackendVersion(data.version.trim())
        }
        if (typeof data.buildTime === 'string' && data.buildTime.trim()) {
          setBackendBuildTime(data.buildTime.trim())
        }
        const upd = await fetchUpdateStatus(controller.signal)
        if (upd) {
          syncUpdateStatus(upd)
        }
      } catch {
        setHealth('unknown')
      } finally {
        clearTimeout(timeout)
        checkingRef.current = false
      }
    }

    void check()
    const interval = setInterval(check, 30000)
    return () => clearInterval(interval)
  }, [syncUpdateStatus])

  // 2. 订阅平台登录态 SSE
  useEffect(() => {
    if (typeof window === 'undefined' || typeof EventSource === 'undefined') return
    const client = createSSEWithBackoff(`${API_BASE}/api/jobs/login-status/stream`, {
      listeners: [
        {
          name: 'connected',
          handler: (event) => {
            try {
              const p = JSON.parse(event.data)
              setLoginMap({
                boss: {
                  isLoggedIn: Boolean(p.bossLoggedIn),
                  checked: Boolean(p.bossChecked ?? p.bossLoggedIn),
                  savedSession: Boolean(p.bossSavedSession),
                },
                liepin: {
                  isLoggedIn: Boolean(p.liepinLoggedIn),
                  checked: Boolean(p.liepinChecked ?? p.liepinLoggedIn),
                  savedSession: Boolean(p.liepinSavedSession),
                },
                '51job': {
                  isLoggedIn: Boolean(p.job51LoggedIn),
                  checked: Boolean(p.job51Checked ?? p.job51LoggedIn),
                  savedSession: Boolean(p.job51SavedSession),
                },
                zhilian: {
                  isLoggedIn: Boolean(p.zhilianLoggedIn),
                  checked: Boolean(p.zhilianChecked ?? p.zhilianLoggedIn),
                  savedSession: Boolean(p.zhilianSavedSession),
                },
              })
            } catch {}
          },
        },
        {
          name: 'login-status',
          handler: (event) => {
            try {
              const p = JSON.parse(event.data)
              if (p?.platform) {
                const logged = Boolean(p.isLoggedIn)
                setLoginMap((prev) => ({
                  ...prev,
                  [String(p.platform)]: {
                    isLoggedIn: logged,
                    checked: true,
                    savedSession: logged ? false : Boolean(p.savedSession),
                  },
                }))
              }
            } catch {}
          },
        },
        { name: 'ping', handler: () => {} },
      ],
    })
    return () => client.close()
  }, [])

  // 3. 订阅 Phase 3 AI 深度分析队列 SSE
  useEffect(() => {
    if (typeof window === 'undefined' || typeof EventSource === 'undefined') return
    const client = createSSEWithBackoff(`${API_BASE}/api/scoring/analysis/tasks/stream`, {
      listeners: [
        {
          name: 'snapshot',
          handler: (event) => {
            try {
              const payload = JSON.parse(event.data)
              const activeTotal = Number(payload?.summary?.activeTotal ?? 0)
              const tasks = Array.isArray(payload?.tasks) ? payload.tasks : []
              const cur = tasks.find(
                (t: { status?: string }) =>
                  t.status === 'ANALYZING' || t.status === 'COLLECTING' || t.status === 'QUEUED'
              )
              setAiQueue({
                activeTotal,
                runningLabel: cur ? `${cur.companyName || ''}${cur.jobName ? `·${cur.jobName}` : ''}` : '',
              })
            } catch {}
          },
        },
        {
          name: 'task-update',
          handler: (event) => {
            try {
              const payload = JSON.parse(event.data)
              const activeTotal = Number(payload?.summary?.activeTotal ?? 0)
              const task = payload?.task
              setAiQueue((prev) => ({
                activeTotal,
                runningLabel:
                  activeTotal <= 0
                    ? ''
                    : task && (task.status === 'ANALYZING' || task.status === 'COLLECTING' || task.status === 'QUEUED')
                    ? `${task.companyName || ''}${task.jobName ? `·${task.jobName}` : ''}`
                    : prev.runningLabel,
              }))
            } catch {}
          },
        },
        { name: 'ping', handler: () => {} },
      ],
    })
    return () => client.close()
  }, [])

  const platformItems = [
    {
      code: 'boss',
      href: '/boss',
      label: 'Boss直聘',
      activeStyle: 'bg-[#00BEBD]/12 text-[#008b8a] dark:bg-[#00BEBD]/18 dark:text-[#2dd4bf]',
      indicatorColor: 'bg-[#00BEBD]',
    },
    {
      code: 'zhilian',
      href: '/zhilian',
      label: '智联招聘',
      activeStyle: 'bg-blue-500/12 text-blue-700 dark:bg-blue-500/18 dark:text-blue-300',
      indicatorColor: 'bg-blue-600',
    },
    {
      code: 'liepin',
      href: '/liepin',
      label: '猎聘',
      activeStyle: 'bg-orange-500/12 text-orange-700 dark:bg-orange-500/18 dark:text-orange-300',
      indicatorColor: 'bg-orange-500',
    },
    {
      code: '51job',
      href: '/51job',
      label: '51job',
      activeStyle: 'bg-rose-500/12 text-rose-700 dark:bg-rose-500/18 dark:text-rose-300',
      indicatorColor: 'bg-rose-500',
    },
  ]

  const settingsItems = [
    {
      href: '/preferences',
      label: '求职意向',
      icon: SlidersHorizontal,
      activeStyle: 'bg-emerald-500/12 text-emerald-700 dark:bg-emerald-500/18 dark:text-emerald-300',
      iconColor: 'text-emerald-600 dark:text-emerald-400',
      indicatorColor: 'bg-emerald-500',
    },
    {
      href: '/resumes',
      label: '简历中心',
      icon: FileText,
      activeStyle: 'bg-teal-500/12 text-teal-700 dark:bg-teal-500/18 dark:text-teal-300',
      iconColor: 'text-teal-600 dark:text-teal-400',
      indicatorColor: 'bg-teal-500',
    },
    {
      href: '/notifications',
      label: '消息推送',
      icon: Bell,
      activeStyle: 'bg-sky-500/12 text-sky-700 dark:bg-sky-500/18 dark:text-sky-300',
      iconColor: 'text-sky-600 dark:text-sky-400',
      indicatorColor: 'bg-sky-500',
    },
    {
      href: '/env-config',
      label: '设置',
      icon: Settings2,
      activeStyle: 'bg-violet-500/12 text-violet-700 dark:bg-violet-500/18 dark:text-violet-300',
      iconColor: 'text-violet-600 dark:text-violet-400',
      indicatorColor: 'bg-violet-500',
    },
  ]

  const healthMeta =
    health === 'up'
      ? { dot: 'bg-emerald-500', label: '正常' }
      : health === 'degraded'
      ? { dot: 'bg-amber-500', label: '降级' }
      : health === 'down'
      ? { dot: 'bg-rose-500', label: '异常' }
      : { dot: 'bg-slate-400', label: '连线' }

  const isHomeActive = pathname === '/'
  const isMarketActive = pathname === '/market' || pathname.startsWith('/market/')
  const isOffersActive = pathname === '/offers' || pathname.startsWith('/offers/')

  return (
    <aside
      className={`zeqi-sidebar fixed left-0 top-0 z-50 flex h-screen flex-col border-r border-[#d7e0ec] dark:border-white/[0.11] bg-[#fafbfd]/95 dark:bg-[#0e131d] backdrop-blur-xl shadow-[1px_0_12px_rgba(15,23,42,0.04)] dark:shadow-none transition-[width] duration-200 ease-out ${
        collapsed ? 'w-[72px]' : 'w-60'
      }`}
    >
      {/* 1. 极简品牌头 + 一键折叠 */}
      <div
        className={`flex items-center border-b border-slate-200/75 dark:border-white/10 ${
          collapsed ? 'flex-col gap-2 px-2 py-3.5' : 'justify-between gap-2 px-4 py-4'
        }`}
      >
        <Tooltip content={collapsed ? `${BRAND.name} ${BRAND.englishName} · ${BRAND.slogan}` : undefined} side="right">
          <Link
            href="/"
            aria-label={collapsed ? `${BRAND.name}主页` : undefined}
            className="group flex items-center gap-2.5 min-w-0"
          >
            {collapsed ? (
              <BrandLogo
                size={36}
                className="rounded-xl shadow-sm transition-transform duration-150 group-hover:scale-105"
              />
            ) : (
              <div className="min-w-0">
                <div className="flex items-center gap-2">
                  <span className="celadon-serif truncate text-[19px] font-bold tracking-[0.2em] text-slate-900 dark:text-white leading-none">
                    {BRAND.name}
                  </span>
                  <span
                    aria-hidden="true"
                    className="celadon-only-flex h-[17px] w-[17px] shrink-0 items-center justify-center rounded-[3px] bg-[#c84b37] text-[10px] font-bold text-[#fff8f6] shadow-[inset_0_0_0_1px_rgba(255,255,255,0.28)] leading-none"
                    style={{ fontFamily: '"Songti SC", "Noto Serif SC", "STSong", Georgia, serif' }}
                  >
                    栖
                  </span>
                  <span className="celadon-hide inline-flex items-center rounded-md bg-teal-500/12 px-1.5 py-0.5 text-[10px] font-semibold tracking-wider text-teal-700 dark:text-teal-300 leading-none">
                    {BRAND.englishName}
                  </span>
                </div>
                <div className="truncate text-[11px] tracking-wide text-slate-500 dark:text-slate-400 mt-1">
                  {BRAND.slogan}
                </div>
              </div>
            )}
          </Link>
        </Tooltip>

        {onToggleCollapse && (
          <Tooltip content={collapsed ? '展开导航栏' : '折叠导航栏（扩大表格/地图视野）'} side="right">
            <button
              type="button"
              onClick={onToggleCollapse}
              aria-label={collapsed ? '展开导航栏' : '折叠导航栏'}
              className="inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-lg text-slate-400 hover:bg-slate-100 dark:hover:bg-white/10 hover:text-slate-700 dark:hover:text-slate-200 transition-colors"
            >
              {collapsed ? <PanelLeftOpen className="h-4 w-4" /> : <PanelLeftClose className="h-4 w-4" />}
            </button>
          </Tooltip>
        )}
      </div>

      {/* 2. 主导航区（高频在上：决策工作台 → 招聘平台 → 个人与设置；宋瓷天青下在底部留白展示去底水墨仙鹤） */}
      <nav className={`flex-1 overflow-y-auto py-3 ${collapsed ? 'px-2' : 'px-3'}`}>
        <div className="flex min-h-full flex-col space-y-3.5">
        {/* 总览主页、市场行情（查）与面试 Offer 决策（研） */}
        <div className="space-y-0.5">
          <Tooltip content={collapsed ? '总览主页' : undefined} side="right" asBlock>
            <Link
              href="/"
              aria-label={collapsed ? '总览主页' : undefined}
              className={`group relative flex items-center rounded-xl transition-all duration-150 ${
                collapsed ? 'justify-center h-10 w-full' : 'gap-2.5 px-3 py-2'
              } ${
                isHomeActive
                  ? 'bg-blue-500/12 text-blue-700 dark:bg-blue-500/18 dark:text-blue-300 font-semibold shadow-[inset_0_0_0_1px_rgba(59,130,246,0.16)]'
                  : 'text-slate-700 dark:text-slate-300 hover:bg-slate-100/90 dark:hover:bg-white/[0.06] font-medium'
              }`}
            >
              {isHomeActive && !collapsed && (
                <span className="celadon-nav-bar absolute left-0 top-1/2 -translate-y-1/2 h-5 w-[3px] rounded-r-full bg-blue-600 dark:bg-blue-400" />
              )}
              <LayoutDashboard
                className={`h-[18px] w-[18px] shrink-0 transition-transform group-hover:scale-105 ${
                  isHomeActive ? 'text-blue-600 dark:text-blue-400' : 'text-slate-500 dark:text-slate-400'
                }`}
              />
              {!collapsed && <span className="truncate text-[13.5px]">总览主页</span>}
            </Link>
          </Tooltip>

          <Tooltip content={collapsed ? '市场行情（跨 4 平台聚合大盘）' : undefined} side="right" asBlock>
            <Link
              href="/market"
              aria-label={collapsed ? '市场行情' : undefined}
              className={`group relative flex items-center rounded-xl transition-all duration-150 ${
                collapsed ? 'justify-center h-10 w-full' : 'gap-2.5 px-3 py-2'
              } ${
                isMarketActive
                  ? 'bg-teal-500/12 text-teal-700 dark:bg-teal-500/18 dark:text-teal-300 font-semibold shadow-[inset_0_0_0_1px_rgba(20,184,166,0.2)]'
                  : 'text-slate-700 dark:text-slate-300 hover:bg-slate-100/90 dark:hover:bg-white/[0.06] font-medium'
              }`}
            >
              {isMarketActive && !collapsed && (
                <span className="celadon-nav-bar absolute left-0 top-1/2 -translate-y-1/2 h-5 w-[3px] rounded-r-full bg-teal-600 dark:bg-teal-400" />
              )}
              <TrendingUp
                className={`h-[18px] w-[18px] shrink-0 transition-transform group-hover:scale-105 ${
                  isMarketActive ? 'text-teal-600 dark:text-teal-400' : 'text-slate-500 dark:text-slate-400'
                }`}
              />
              {!collapsed && <span className="truncate text-[13.5px]">市场行情</span>}
            </Link>
          </Tooltip>

          <Tooltip content={collapsed ? '面试与 Offer（一手情报、谈薪与多 Offer 决策）' : undefined} side="right" asBlock>
            <Link
              href="/offers"
              aria-label={collapsed ? '面试与 Offer' : undefined}
              className={`group relative flex items-center rounded-xl transition-all duration-150 ${
                collapsed ? 'justify-center h-10 w-full' : 'gap-2.5 px-3 py-2'
              } ${
                isOffersActive
                  ? 'bg-indigo-500/12 text-indigo-700 dark:bg-indigo-500/18 dark:text-indigo-300 font-semibold shadow-[inset_0_0_0_1px_rgba(99,102,241,0.2)]'
                  : 'text-slate-700 dark:text-slate-300 hover:bg-slate-100/90 dark:hover:bg-white/[0.06] font-medium'
              }`}
            >
              {isOffersActive && !collapsed && (
                <span className="celadon-nav-bar absolute left-0 top-1/2 -translate-y-1/2 h-5 w-[3px] rounded-r-full bg-indigo-600 dark:bg-indigo-400" />
              )}
              <Scale
                className={`h-[18px] w-[18px] shrink-0 transition-transform group-hover:scale-105 ${
                  isOffersActive ? 'text-indigo-600 dark:text-indigo-400' : 'text-slate-500 dark:text-slate-400'
                }`}
              />
              {!collapsed && <span className="truncate text-[13.5px]">面试与 Offer</span>}
            </Link>
          </Tooltip>
        </div>

        {/* 招聘平台分组 */}
        <div className="space-y-1">
          {!collapsed ? (
            <div className="px-3 pb-1 text-[11px] font-semibold tracking-wider text-slate-400 dark:text-slate-500">
              招聘平台
            </div>
          ) : (
            <div className="mx-auto my-1 h-px w-6 bg-slate-200/80 dark:bg-white/10" />
          )}

          {platformItems.map((item) => {
            const isActive = pathname === item.href || pathname.startsWith(item.href + '/')
            const login = loginMap[item.code]

            const dotClass =
              login?.isLoggedIn
                ? 'bg-emerald-500'
                : login && !login.checked
                ? 'bg-sky-400 animate-pulse'
                : login?.savedSession
                ? 'bg-teal-500'
                : 'bg-slate-300 dark:bg-slate-600'

            const statusTip =
              login?.isLoggedIn
                ? `${item.label}：已登录`
                : login && !login.checked
                ? `${item.label}：正在检测登录状态`
                : login?.savedSession
                ? `${item.label}：已缓存登录凭证（抓岗浏览器待命，按需唤醒）`
                : `${item.label}：未登录`

            const showPill = Boolean(login?.isLoggedIn || login?.savedSession || (login && !login.checked))

            return (
              <Tooltip
                key={item.href}
                side="right"
                asBlock
                content={collapsed ? statusTip : undefined}
              >
                <Link
                  href={item.href}
                  aria-label={collapsed ? statusTip : undefined}
                  className={`group relative flex items-center rounded-xl transition-all duration-150 ${
                    collapsed ? 'justify-center h-10 w-full' : 'gap-2.5 px-3 py-2'
                  } ${
                    isActive
                      ? `${item.activeStyle} font-semibold`
                      : 'text-slate-800 dark:text-slate-100 hover:bg-slate-100/90 dark:hover:bg-white/[0.06] font-medium'
                  }`}
                >
                  {isActive && !collapsed && (
                    <span
                      className={`celadon-nav-bar absolute left-0 top-1/2 -translate-y-1/2 h-5 w-[3px] rounded-r-full ${item.indicatorColor}`}
                    />
                  )}

                  <PlatformBrandLogo
                    platform={item.code}
                    className="h-[19px] w-[19px] shrink-0 transition-transform group-hover:scale-105"
                  />

                  {!collapsed && (
                    <>
                      <span className="truncate text-[13.5px] flex-1">{item.label}</span>
                      {showPill ? (
                        <Tooltip content={statusTip} side="right">
                          <span
                            className={`inline-flex items-center gap-1 rounded-full px-1.5 py-0.5 text-[10px] font-medium shrink-0 ${
                              login?.isLoggedIn
                                ? 'bg-emerald-500/12 text-emerald-700 dark:text-emerald-300'
                                : login?.savedSession
                                ? 'bg-teal-500/12 text-teal-700 dark:text-teal-300'
                                : 'bg-slate-100/90 dark:bg-white/[0.08] text-slate-600 dark:text-slate-300'
                            }`}
                          >
                            <span className={`h-1.5 w-1.5 rounded-full ${dotClass}`} />
                            {login?.isLoggedIn ? '在线' : login && !login.checked ? '检测' : '待命'}
                          </span>
                        </Tooltip>
                      ) : null}
                    </>
                  )}

                  {collapsed && showPill && (
                    <span
                      className={`absolute right-2 top-2 h-2 w-2 rounded-full ring-2 ring-white dark:ring-neutral-950 ${dotClass}`}
                    />
                  )}
                </Link>
              </Tooltip>
            )
          })}
        </div>

        {/* 个人与设置分组 */}
        <div className="space-y-0.5">
          {!collapsed ? (
            <div className="px-3 pb-1 text-[11px] font-semibold tracking-wider text-slate-400 dark:text-slate-500">
              个人与设置
            </div>
          ) : (
            <div className="mx-auto my-1 h-px w-6 bg-slate-200/80 dark:bg-white/10" />
          )}

          {settingsItems.map((item) => {
            const Icon = item.icon
            const isActive =
              pathname === item.href ||
              pathname.startsWith(item.href + '/') ||
              (item.href === '/env-config' && pathname === '/ai-config')
            return (
              <Tooltip key={item.href} content={collapsed ? item.label : undefined} side="right" asBlock>
                <Link
                  href={item.href}
                  aria-label={collapsed ? item.label : undefined}
                  className={`group relative flex items-center rounded-xl transition-all duration-150 ${
                    collapsed ? 'justify-center h-10 w-full' : 'gap-2.5 px-3 py-2'
                  } ${
                    isActive
                      ? `${item.activeStyle} font-semibold`
                      : 'text-slate-600 dark:text-slate-300 hover:bg-slate-100/90 dark:hover:bg-white/[0.06] hover:text-slate-900 dark:hover:text-white font-medium'
                  }`}
                >
                  {isActive && !collapsed && (
                    <span
                      className={`celadon-nav-bar absolute left-0 top-1/2 -translate-y-1/2 h-5 w-[3px] rounded-r-full ${item.indicatorColor}`}
                    />
                  )}
                  <Icon
                    className={`h-[17px] w-[17px] shrink-0 transition-transform group-hover:scale-105 ${
                      isActive ? '' : item.iconColor
                    }`}
                  />
                  {!collapsed && <span className="truncate text-[13.5px]">{item.label}</span>}
                </Link>
              </Tooltip>
            )
          })}
        </div>

        {/* 宋瓷天青专属：侧边栏下部留白区 · 透明去底水墨「瑞鹤祥云」（折叠/非宋瓷主题/有AI进度条时自动让位） */}
        {!collapsed && aiQueue.activeTotal === 0 && (
          <div
            aria-hidden="true"
            className="celadon-only-flex pointer-events-none select-none !mt-auto pt-4 -mx-2 items-end justify-center overflow-hidden"
          >
            <img
              src="/celadon-crane.png"
              alt=""
              draggable={false}
              className="w-full max-w-[224px] max-h-[296px] object-contain object-bottom opacity-[0.92]"
            />
          </div>
        )}
        </div>
      </nav>

      {/* 3. Phase 3 AI 分析队列实时进度微胶囊（仅后台有运行/排队任务时出现） */}
      {aiQueue.activeTotal > 0 && (
        <div className={collapsed ? 'px-2 pb-2' : 'px-3 pb-2.5'}>
          <Tooltip
            side="right"
            asBlock
            content={`AI 深度分析队列进行中（${aiQueue.activeTotal} 项）${aiQueue.runningLabel ? `：${aiQueue.runningLabel}` : ''}`}
          >
            <Link
              href="/boss?tab=jobs"
              aria-label={collapsed ? `AI 深度分析队列，${aiQueue.activeTotal} 项` : undefined}
              className={`flex items-center rounded-xl border border-violet-500/30 bg-violet-500/10 text-violet-700 dark:text-violet-300 hover:bg-violet-500/15 transition-colors ${
                collapsed ? 'justify-center h-9 w-full' : 'gap-2 px-2.5 py-2'
              }`}
            >
              <Loader2 className="h-3.5 w-3.5 animate-spin shrink-0 text-violet-600 dark:text-violet-400" />
              {!collapsed && (
                <div className="min-w-0 flex-1">
                  <div className="flex items-center justify-between text-[11px] font-semibold leading-tight">
                    <span className="inline-flex items-center gap-1">
                      <Sparkles className="h-3 w-3" /> AI 分析中
                    </span>
                    <span className="tabular-nums">{aiQueue.activeTotal} 项</span>
                  </div>
                  {aiQueue.runningLabel && (
                    <div className="truncate text-[10.5px] opacity-80 mt-0.5">{aiQueue.runningLabel}</div>
                  )}
                </div>
              )}
            </Link>
          </Tooltip>
        </div>
      )}

      {/* 4. 底部紧凑状态、版本日志入口与主题工具栏 */}
      <div
        className={`border-t border-slate-200/75 dark:border-white/10 ${
          collapsed
            ? 'flex flex-col items-center gap-2 py-3 px-2'
            : 'flex items-center justify-between gap-2 px-3.5 py-2.5'
        }`}
      >
        {(() => {
          const displayVersion = formatVersionTag(backendVersion || BRAND.version)
          const versionMismatch = Boolean(backendVersion && backendVersion !== BRAND.version)
          const hasRemoteUpdate = Boolean(updateStatus?.updateAvailable && updateStatus.latestVersion)
          const hasRollbackNotice = Boolean(updateStatus?.lastOutcome && updateStatus.lastOutcome.status !== 'SUCCESS')
          const showBadgeDot = hasUnreadRelease || versionMismatch || hasRemoteUpdate || hasRollbackNotice
          const latestTitle = CHANGELOG[0]?.title || ''
          const tooltipText = versionMismatch
            ? `后端 ${formatVersionTag(backendVersion)} 与前端 ${formatVersionTag(BRAND.version)} 不一致 · 点击查看版本日志`
            : hasRemoteUpdate && updateStatus?.latestVersion
            ? `发现新版本 ${formatVersionTag(updateStatus.latestVersion)} · 点击查看更新详情`
            : hasRollbackNotice
            ? `上次更新状态提醒 · 点击查看详情`
            : `后端服务：${healthMeta.label} · ${displayVersion}${latestTitle ? `（${latestTitle}）` : ''} · 点击查看更新日志`

          return (
            <Tooltip content={tooltipText} side="right">
              <button
                type="button"
                onClick={openChangelog}
                aria-label={`查看 ${BRAND.name} 版本更新日志（当前 ${displayVersion}）`}
                className={`group flex items-center min-w-0 rounded-lg transition-colors ${
                  collapsed
                    ? 'flex-col gap-1 px-1.5 py-1 hover:bg-slate-100 dark:hover:bg-white/10'
                    : 'gap-2 -ml-1.5 px-1.5 py-1 hover:bg-slate-100/90 dark:hover:bg-white/[0.07]'
                }`}
              >
                <span className="relative flex h-2 w-2 shrink-0">
                  <span className={`h-2 w-2 rounded-full ${healthMeta.dot}`} />
                  {collapsed && showBadgeDot && (
                    <span
                      className={`absolute -right-1 -top-1 h-1.5 w-1.5 rounded-full ${
                        versionMismatch || hasRollbackNotice ? 'bg-amber-500' : 'bg-teal-500'
                      }`}
                    />
                  )}
                </span>
                {collapsed ? (
                  <span className="font-mono text-[9.5px] leading-none text-slate-400 dark:text-slate-500 tabular-nums">
                    {displayVersion}
                  </span>
                ) : (
                  <div className="flex items-center gap-1.5 min-w-0">
                    <span className="whitespace-nowrap text-[11.5px] font-medium text-slate-600 dark:text-slate-300">
                      {healthMeta.label}
                    </span>
                    <span
                      className={`relative inline-flex items-center gap-1 rounded-md border px-1.5 py-0.5 font-mono text-[10px] leading-none tabular-nums transition-colors ${
                        versionMismatch || hasRollbackNotice
                          ? 'border-amber-500/35 bg-amber-500/10 text-amber-700 dark:text-amber-300'
                          : hasRemoteUpdate
                          ? 'border-teal-500/40 bg-teal-500/12 text-teal-700 dark:text-teal-300'
                          : 'border-slate-200/80 dark:border-white/10 bg-slate-100/80 dark:bg-white/[0.06] text-slate-500 dark:text-slate-400 group-hover:border-teal-500/30 group-hover:text-teal-700 dark:group-hover:text-teal-300'
                      }`}
                    >
                      {displayVersion}
                      {showBadgeDot && (
                        <span
                          className={`h-1.5 w-1.5 rounded-full ${
                            versionMismatch || hasRollbackNotice ? 'bg-amber-500' : 'bg-teal-500'
                          }`}
                        />
                      )}
                    </span>
                  </div>
                )}
              </button>
            </Tooltip>
          )
        })()}

        {mounted && (() => {
          const currentThemeId = theme || 'celadon'
          const currentTheme = THEME_OPTIONS.find((t) => t.id === currentThemeId) || THEME_OPTIONS[0]
          return (
            <div className={collapsed ? 'flex flex-col items-center gap-1.5 shrink-0' : 'flex items-center gap-1.5 shrink-0'}>
              <Tooltip
                content={
                  privacyMode
                    ? '隐私模式已开启：个人简历、期望薪资、谈薪复盘与密钥已遮蔽（点击或按 Alt+P 关闭）'
                    : '隐私演示模式：一键遮蔽简历、期望薪资、谈薪复盘与密钥（快捷键 Alt+P）'
                }
                side="right"
              >
                <button
                  type="button"
                  onClick={togglePrivacyMode}
                  aria-label={privacyMode ? '关闭隐私演示模式' : '开启隐私演示模式'}
                  aria-pressed={privacyMode}
                  className={`inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border transition-colors ${
                    privacyMode
                      ? 'border-amber-500/45 bg-amber-500/12 text-amber-700 dark:text-amber-300 hover:bg-amber-500/20'
                      : 'border-slate-200/80 dark:border-white/10 bg-slate-50/80 dark:bg-white/5 text-slate-500 dark:text-slate-400 hover:bg-slate-100 dark:hover:bg-white/10 hover:text-slate-900 dark:hover:text-white'
                  }`}
                >
                  {privacyMode ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                </button>
              </Tooltip>

              <div ref={themeMenuRef} className="relative shrink-0">
                <Tooltip
                  content={themeMenuOpen ? undefined : `当前皮肤：${currentTheme.name}（点击切换）`}
                  side="right"
                >
                  <button
                    type="button"
                    onClick={() => setThemeMenuOpen((prev) => !prev)}
                    aria-label={`切换主题皮肤，当前为${currentTheme.name}`}
                    aria-expanded={themeMenuOpen}
                    aria-haspopup="menu"
                    className={`inline-flex h-8 shrink-0 items-center justify-center rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50/80 dark:bg-white/5 text-slate-600 dark:text-slate-300 hover:bg-slate-100 dark:hover:bg-white/10 hover:text-slate-900 dark:hover:text-white transition-colors ${
                      collapsed ? 'w-8' : 'gap-1.5 px-2'
                    }`}
                  >
                    {currentTheme.id === 'dark' ? (
                      <Sun className="h-3.5 w-3.5 text-amber-400" />
                    ) : currentTheme.id === 'light' ? (
                      <Moon className="h-3.5 w-3.5 text-indigo-500" />
                    ) : (
                      <span className={`h-2.5 w-2.5 rounded-full ${currentTheme.dotClass} ring-2 ring-[#196b67]/20`} />
                    )}
                    {!collapsed && (
                      <span className="text-[11px] font-medium leading-none">{currentTheme.short}</span>
                    )}
                  </button>
                </Tooltip>

                {themeMenuOpen && (
                  <div
                    role="menu"
                    aria-label="界面皮肤切换"
                    className={`absolute z-[70] w-48 rounded-xl border border-[#d7e0ec] dark:border-white/15 bg-white dark:bg-[#171d29] p-1.5 shadow-xl ${
                      collapsed ? 'bottom-0 left-full ml-2.5' : 'bottom-10 right-0'
                    }`}
                  >
                    <div className="px-2 py-1 text-[10.5px] font-semibold tracking-wider text-slate-400 dark:text-slate-500">
                      界面皮肤
                    </div>
                    <div className="mt-0.5 space-y-0.5">
                      {THEME_OPTIONS.map((opt) => {
                        const active = currentTheme.id === opt.id
                        return (
                          <button
                            key={opt.id}
                            type="button"
                            role="menuitemradio"
                            aria-checked={active}
                            onClick={() => {
                              setTheme(opt.id)
                              setThemeMenuOpen(false)
                            }}
                            className={`flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-2 text-left transition-colors ${
                              active
                                ? 'bg-blue-500/12 text-blue-700 dark:bg-blue-500/20 dark:text-blue-300'
                                : 'text-slate-700 dark:text-slate-200 hover:bg-slate-100/90 dark:hover:bg-white/[0.06]'
                            }`}
                          >
                            <div className="flex items-center gap-2 min-w-0">
                              <span className={`h-2.5 w-2.5 shrink-0 rounded-full ${opt.dotClass}`} />
                              <div className="min-w-0">
                                <div className="flex items-center gap-1.5 text-xs font-semibold leading-tight">
                                  <span>{opt.name}</span>
                                  {opt.badge && (
                                    <span className="rounded bg-slate-100 dark:bg-white/10 px-1 py-0.5 text-[9.5px] font-medium text-slate-500 dark:text-slate-400 leading-none">
                                      {opt.badge}
                                    </span>
                                  )}
                                </div>
                                <div className="mt-0.5 truncate text-[10px] text-slate-400 dark:text-slate-500">
                                  {opt.desc}
                                </div>
                              </div>
                            </div>
                            {active && <Check className="h-3.5 w-3.5 shrink-0" />}
                          </button>
                        )
                      })}
                    </div>
                  </div>
                )}
              </div>
            </div>
          )
        })()}
      </div>

      <ChangelogModal
        open={changelogOpen}
        onClose={() => setChangelogOpen(false)}
        initialUpdateStatus={updateStatus}
        onUpdateStatusChange={syncUpdateStatus}
        backendMeta={{
          statusLabel: healthMeta.label,
          statusKey: health,
          version: backendVersion,
          buildTime: backendBuildTime,
        }}
      />
    </aside>
  )
}
