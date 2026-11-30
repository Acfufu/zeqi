'use client'

// Boss platform settings, delivery controls, and configuration persistence.

import { useState, useEffect, useRef, useCallback } from 'react'
import Image from 'next/image'
import Link from 'next/link'
import { createSSEWithBackoff } from '@/lib/sse'
import { createPortal } from 'react-dom'
import { BiBriefcase, BiSave, BiSearch, BiMap, BiMoney, BiBuilding, BiTrash, BiPlus, BiPlay, BiStop, BiLogOut, BiImage, BiZoomIn, BiX, BiRadar, BiSlider, BiChevronDown, BiBarChart, BiListUl, BiHistory, BiCog, BiBrain } from 'react-icons/bi'
import { FileText, Loader2, Send } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { CollapsibleSection } from '@/components/ui/collapsible-section'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Select } from '@/components/ui/select'
import { Switch } from '@/components/ui/switch'
import { InfoTip, Tooltip } from '@/components/ui/tooltip'
import BossBrandLogo from '@/app/boss/components/BossBrandLogo'
import BossMissionControlBar, { MonitorStatus } from '@/app/boss/components/BossMissionControlBar'
import AnalysisContent, { BossFilterState, DEFAULT_BOSS_FILTER, readJobFilterParams } from '@/app/boss/analysis/AnalysisContent'
import AiAdvisorPanel from '@/app/boss/analysis/AiAdvisorPanel'
import TrackFilterBar from '@/app/components/TrackFilterBar'
import PlatformBoundTracksCard from '@/app/components/PlatformBoundTracksCard'
import type { JobTrack } from '@/app/preferences/components/job-track-types'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { API_BASE } from '@/lib/api'
import { fetchBossResumePreview, type BossResumePreview } from './resume-preview'

interface BossConfig {
  id?: number
  debugger?: number
  waitTime?: number
  keywords?: string
  cityCode?: string
  industry?: string
  jobType?: string
  experience?: string
  degree?: string
  salary?: string
  scale?: string
  stage?: string
  sayHi?: string
  enableAi?: number
  sendImgResume?: number
  allowRepeatChat?: number
  repeatChatMessages?: string
  filterDeadHr?: number
  deadStatus?: string
  autoGreet?: number
  monitorEnabled?: number
  monitorIntervalMinutes?: number
  monitorActiveHours?: string
  monitorMaxScan?: number
  monitorDetailClickLimit?: number
  monitorDailyDetailLimit?: number
  monitorDetailCooldownHours?: number
  monitorRescanGrades?: string
  monitorPreferLatestSort?: number
  dailyGreetLimit?: number
  defaultResumeId?: number | null
}

interface BossOption {
  id: number
  type: string
  name: string
  code: string
  // 可选的排序字段（来自后端/数据库），用于前端排序显示
  sort_order?: number
  sortOrder?: number
}

interface BossOptions {
  city: BossOption[]
  industry: BossOption[]
  experience: BossOption[]
  jobType: BossOption[]
  salary: BossOption[]
  degree: BossOption[]
  scale: BossOption[]
  stage: BossOption[]
}

interface BlacklistItem {
  id: number
  value: string
  type: string
}

interface ResumeImageInfo {
  exists: boolean
  fileName?: string
  contentType?: string
  size?: number
  updatedAt?: number
  previewUrl?: string
}

interface BossResumeOption {
  id: number
  title: string
  fileName: string
  fileExt: string
  hasImageResume?: boolean
  imageUrl?: string | null
  imageSize?: number | null
  roleTags?: string[]
  active?: boolean
}

interface BossFilterDefaults {
  keywords?: string[]
  cityCode?: string
  cityName?: string
  jobType?: string
  jobTypeName?: string
  salary?: string[]
  salaryNames?: string[]
  expectedSalaryMinK?: number | null
  expectedSalaryMaxK?: number | null
  experience?: string[]
  experienceNames?: string[]
  degree?: string[]
  degreeNames?: string[]
  industry?: string[]
  industryNames?: string[]
  scale?: string[]
  scaleNames?: string[]
  stage?: string[]
  stageNames?: string[]
  filterDeadHr?: number
}

function formatNextScanCountdown(nextScanAt?: string | null, nowMs?: number): string {
  if (!nextScanAt) return ''
  const parsed = Date.parse(nextScanAt.replace(' ', 'T'))
  if (!Number.isFinite(parsed)) return ''
  const diffSec = Math.round((parsed - (nowMs ?? Date.now())) / 1000)
  if (diffSec <= 15) return '即将执行'
  if (diffSec < 60) return `${diffSec}秒后`
  const mins = Math.ceil(diffSec / 60)
  if (mins < 60) return `约 ${mins} 分钟后`
  const h = Math.floor(mins / 60)
  const rm = mins % 60
  return rm > 0 ? `约 ${h} 小时 ${rm} 分后` : `约 ${h} 小时后`
}

function normalizeMultiCodes(codes: string[], opts: BossOption[]): string[] {
  const unlimitedCodes = new Set(['0', ''])
  for (const o of opts) {
    if (o.name === '不限') unlimitedCodes.add(String(o.code).trim())
  }
  return Array.from(
    new Set(
      codes
        .map((c) => String(c ?? '').trim())
        .filter((c) => c.length > 0 && !unlimitedCodes.has(c))
    )
  ).sort()
}

const RESCAN_GRADE_OPTIONS = ['S', 'A', 'B', 'C', 'D'] as const

function parseRescanGrades(raw?: string | null): string[] {
  if (raw == null) return ['S', 'A']
  const s = raw.trim()
  if (!s || s.toUpperCase() === 'NONE') return []
  const cleaned = s.startsWith('[') && s.endsWith(']') ? s.slice(1, -1) : s
  const set = new Set(
    cleaned
      .split(/[,，、;；\s]+/)
      .map((t) => t.replace(/^"|"$/g, '').trim().toUpperCase())
      .filter((t) => (RESCAN_GRADE_OPTIONS as readonly string[]).includes(t))
  )
  if (set.size === 0) return ['S', 'A']
  return RESCAN_GRADE_OPTIONS.filter((g) => set.has(g))
}

function sameStringArray(a: string[], b: string[]): boolean {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false
  }
  return true
}

export default function BossPage() {
  const { privacyMode } = usePrivacy()
  const [config, setConfig] = useState<BossConfig>({
    keywords: '',
    cityCode: '',
    industry: '',
    jobType: '',
    experience: '',
    degree: '',
    salary: '',
    scale: '',
    stage: '',
    sendImgResume: 0,
    allowRepeatChat: 0,
    filterDeadHr: 0,
    autoGreet: 0,
    monitorEnabled: 0,
    monitorIntervalMinutes: 30,
    monitorActiveHours: '09:00-21:00',
    monitorMaxScan: 40,
    monitorDetailClickLimit: 15,
    monitorDailyDetailLimit: 150,
    monitorDetailCooldownHours: 24,
    monitorRescanGrades: 'S,A',
    monitorPreferLatestSort: 0,
    dailyGreetLimit: 30,
  })
  const [showMonitorAdvanced, setShowMonitorAdvanced] = useState(false)
  const [monitorStatus, setMonitorStatus] = useState<MonitorStatus | null>(null)
  const [effectiveAutoGreet, setEffectiveAutoGreet] = useState(false)
  const latestAutoGreetSignalRef = useRef(-Infinity)
  const applyEffectiveAutoGreet = useCallback((enabled: boolean, observedAt: number) => {
    if (observedAt < latestAutoGreetSignalRef.current) return
    latestAutoGreetSignalRef.current = observedAt
    setEffectiveAutoGreet(enabled)
  }, [])
  const lastLoginSignalRef = useRef(-Infinity)
  const [monitorRefreshSeq, setMonitorRefreshSeq] = useState(0)
  const [dataRefreshSeq, setDataRefreshSeq] = useState(0)
  const [showRunMenu, setShowRunMenu] = useState(false)
  const [runMenuPos, setRunMenuPos] = useState<{ top: number; right: number }>({ top: 0, right: 0 })
  const runMenuRef = useRef<HTMLDivElement>(null)
  const runDropdownRef = useRef<HTMLDivElement>(null)
  const [scanningNow, setScanningNow] = useState(false)
  const [runMode, setRunMode] = useState<'monitor' | 'full' | 'single'>('monitor')
  const [openingLogin, setOpeningLogin] = useState(false)
  const [applyingGlobalPref, setApplyingGlobalPref] = useState(false)
  // 融合顶栏中间 4 态紧凑分段：数据洞察 / 岗位列表 / AI 参谋（独立深度研判与备战工作台）/ 平台配置
  const [activeView, setActiveView] = useState<'charts' | 'jobs' | 'advisor' | 'config'>('charts')
  const [advisorFocusJobId, setAdvisorFocusJobId] = useState<number | null>(null)
  const [jobsFocusJobId, setJobsFocusJobId] = useState<number | null>(null)
  const [advisorPoolMeta, setAdvisorPoolMeta] = useState<{ total: number; active: number }>({ total: 0, active: 0 })
  const [historyToggleSignal, setHistoryToggleSignal] = useState(0)
  const [missionMeta, setMissionMeta] = useState<{ recentRunCount: number; liveLogCount: number }>({
    recentRunCount: 0,
    liveLogCount: 0,
  })
  const [showAccountMenu, setShowAccountMenu] = useState(false)
  const [accountMenuPos, setAccountMenuPos] = useState<{ top: number; left: number }>({ top: 0, left: 0 })
  const accountMenuRef = useRef<HTMLDivElement>(null)
  const accountDropdownRef = useRef<HTMLDivElement>(null)
  const [jobsGradesIntent, setJobsGradesIntent] = useState<{ grades: string[]; seq: number; observationFilter?: "DEFAULT" | "ALL" } | null>(null)
  const [sharedFilters, setSharedFilters] = useState<BossFilterState>(DEFAULT_BOSS_FILTER)
  const [platformTracks, setPlatformTracks] = useState<JobTrack[]>([])
  const [boundTracks, setBoundTracks] = useState<JobTrack[]>([])
  const [selectedTrackId, setSelectedTrackId] = useState<number | null>(null)
  const [showLegacyFilters, setShowLegacyFilters] = useState(false)

  // 支持从首页指挥台直达具体视图、预设筛选或平台配置（纯客户端读取 URL 参数，兼容 Next.js 静态导出）
  useEffect(() => {
    if (typeof window === 'undefined') return
    const params = new URLSearchParams(window.location.search)
    const tab = params.get('tab')
    if (tab === 'charts' || tab === 'jobs' || tab === 'advisor' || tab === 'config') {
      setActiveView(tab)
    }
    const trackIdParam = params.get('trackId')
    if (trackIdParam) {
      const parsedTid = Number(trackIdParam)
      if (Number.isFinite(parsedTid) && parsedTid > 0) {
        setSelectedTrackId(parsedTid)
      }
    }
    const jobIdParam = params.get('jobId')
    if (jobIdParam) {
      const parsedId = Number(jobIdParam)
      if (Number.isFinite(parsedId) && parsedId > 0) {
        if (tab === 'advisor') {
          setAdvisorFocusJobId(parsedId)
        } else {
          if (!tab) setActiveView('jobs')
          setJobsFocusJobId(parsedId)
        }
      }
    }
    const subtab = params.get('subtab')
    if (subtab === 'blacklist') {
      window.location.replace('/env-config?tab=blacklist')
      return
    }
    const grades = (params.get('grades') ?? '').split(',')
      .map((grade) => grade.trim().toUpperCase())
      .filter((grade) => ['S', 'A', 'B', 'C', 'D'].includes(grade))
    const observationFilter = params.get('observationFilter') === 'ALL' ? 'ALL' : undefined
    if (grades.length || observationFilter) {
      setJobsGradesIntent({ grades, observationFilter, seq: Date.now() })
    }
    const filterParams = readJobFilterParams(params)
    if (Object.keys(filterParams).length) {
      setSharedFilters((prev) => ({ ...prev, ...filterParams }))
      setDataRefreshSeq((n) => n + 1)
    }
  }, [])

  const handleNavigateFromChartsToJobs = useCallback((intent: { location?: string; keyword?: string; grades?: string[]; filters?: BossFilterState; observationFilter?: "DEFAULT" | "ALL" }) => {
    if (intent.filters || intent.keyword !== undefined || intent.location !== undefined) {
      setSharedFilters((prev) => ({
        ...prev,
        ...intent.filters,
        ...(intent.keyword !== undefined ? { keyword: intent.keyword ?? '' } : {}),
        ...(intent.location !== undefined ? { location: intent.location ?? '' } : {}),
      }))
    }
    if (intent.grades !== undefined || intent.observationFilter) {
      setJobsGradesIntent((prev) => ({ grades: intent.grades ?? [], observationFilter: intent.observationFilter, seq: (prev?.seq ?? 0) + 1 }))
    }
    setActiveView('jobs')
  }, [])

  const triggerMonitorRefresh = useCallback(() => {
    setMonitorRefreshSeq((n) => n + 1)
  }, [])

  const handleTaskCompleted = useCallback(() => {
    // 扫描/采集彻底完成后仅触发一次无感数据刷新（运行中绝不干扰图表）
    setDataRefreshSeq((n) => n + 1)
  }, [])

  const handleOpenScheduleConfig = useCallback(() => {
    setActiveView('config')
    setShowRunMenu(false)
  }, [])
  // 关键词显示用（无括号无引号，逗号分隔）
  const [keywordsDisplay, setKeywordsDisplay] = useState<string>('')
  // 多选选中的代码集合（按括号列表保存）
  const [selectedIndustry, setSelectedIndustry] = useState<string[]>([])
  const [selectedExperience, setSelectedExperience] = useState<string[]>([])
  const [selectedDegree, setSelectedDegree] = useState<string[]>([])
  const [selectedScale, setSelectedScale] = useState<string[]>([])
  const [selectedStage, setSelectedStage] = useState<string[]>([])
  const [selectedSalary, setSelectedSalary] = useState<string[]>([])
  const [options, setOptions] = useState<BossOptions>({
    city: [],
    industry: [],
    experience: [],
    jobType: [],
    salary: [],
    degree: [],
    scale: [],
    stage: [],
  })
  const [blacklist, setBlacklist] = useState<BlacklistItem[]>([])
  const [newBlacklistKeyword, setNewBlacklistKeyword] = useState('')
  const [blacklistType, setBlacklistType] = useState('company') // 默认为公司
  const [loading, setLoading] = useState(true)
  const [isLoggedIn, setIsLoggedIn] = useState(false)
  const [hasSavedSession, setHasSavedSession] = useState(false)
  const [isDelivering, setIsDelivering] = useState(false)
  const [stoppingTask, setStoppingTask] = useState(false)
  const stopRequestedAtRef = useRef<number | null>(null)
  const taskStartedAtRef = useRef(-Infinity)
  const seenRunningRef = useRef(false)
  const [checkingLogin, setCheckingLogin] = useState(true)
  const [showLogoutDialog, setShowLogoutDialog] = useState(false)
  const [showSaveDialog, setShowSaveDialog] = useState(false)
  // title 可选：这个弹框既用于保存结果，也用于投递启动失败等提示
  const [saveResult, setSaveResult] = useState<{ success: boolean; message: string; title?: string } | null>(null)
  const [showLogoutResultDialog, setShowLogoutResultDialog] = useState(false)
  const [logoutResult, setLogoutResult] = useState<{ success: boolean; message: string } | null>(null)
  const [resumeImage, setResumeImage] = useState<ResumeImageInfo>({ exists: false })
  const [bossResumes, setBossResumes] = useState<BossResumeOption[]>([])
  const [resolvedResume, setResolvedResume] = useState<BossResumePreview | null>(null)
  const [savedDefaultResumeId, setSavedDefaultResumeId] = useState<number | null>(null)
  const [draftResumePreview, setDraftResumePreview] = useState<{
    id: number | null
    preview: BossResumePreview | null
    error?: string
  } | null>(null)
  const [resumeImageCacheBuster, setResumeImageCacheBuster] = useState<number>(() => Date.now())
  const [showResumePreview, setShowResumePreview] = useState(false)
  const [globalFilterDefaults, setGlobalFilterDefaults] = useState<BossFilterDefaults | null>(null)
  const [nowClockMs, setNowClockMs] = useState<number>(() => Date.now())

  // 加载挂载到 Boss 平台的求职岗位列表（供顶部岗位胶囊与配置区多轨挂载卡使用）
  useEffect(() => {
    let cancelled = false
    fetch(`${API_BASE}/api/tracks/platform/boss`, { cache: 'no-store' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (!cancelled && data?.success) {
          setPlatformTracks(Array.isArray(data.tracks) ? data.tracks : [])
          setBoundTracks(Array.isArray(data.boundTracks) ? data.boundTracks : [])
        }
      })
      .catch(() => {})
    return () => {
      cancelled = true
    }
  }, [dataRefreshSeq])

  // 轻量同步「AI 参谋」顶栏角标计数（即使当前不在 AI 参谋页也能感知已研判数与队列运行状态）
  useEffect(() => {
    const qs = selectedTrackId != null ? `?trackId=${selectedTrackId}` : ''
    fetch(`${API_BASE}/api/scoring/boss/advisor/pool${qs}`, { cache: 'no-store' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (data?.success) {
          setAdvisorPoolMeta({
            total: Number(data.counts?.total ?? 0),
            active: Number(data.queueSummary?.activeTotal ?? data.counts?.active ?? 0),
          })
        }
      })
      .catch(() => {})
  }, [dataRefreshSeq, selectedTrackId])

  // 仅在开启定时监控时每 30 秒刷新一次倒计时文本（轻量且不影响图表）
  useEffect(() => {
    if (!monitorStatus?.monitorEnabled) return
    setNowClockMs(Date.now())
    const timer = setInterval(() => setNowClockMs(Date.now()), 30000)
    return () => clearInterval(timer)
  }, [monitorStatus?.monitorEnabled, monitorStatus?.nextScanAt])

  useEffect(() => {
    if (!showResumePreview) return

    const previousOverflow = document.body.style.overflow
    const handleEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setShowResumePreview(false)
    }
    document.body.style.overflow = 'hidden'
    document.addEventListener('keydown', handleEscape)
    return () => {
      document.body.style.overflow = previousOverflow
      document.removeEventListener('keydown', handleEscape)
    }
  }, [showResumePreview])

  useEffect(() => {
    if (!showRunMenu) return
    const syncPos = () => {
      const rect = runMenuRef.current?.getBoundingClientRect()
      if (!rect) return
      setRunMenuPos({
        top: rect.bottom + 8,
        right: Math.max(12, window.innerWidth - rect.right),
      })
    }
    syncPos()
    const handlePointerDown = (event: MouseEvent) => {
      const target = event.target as Node
      if (
        !runMenuRef.current?.contains(target) &&
        !runDropdownRef.current?.contains(target)
      ) {
        setShowRunMenu(false)
      }
    }
    const handleEsc = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setShowRunMenu(false)
    }
    window.addEventListener('resize', syncPos)
    window.addEventListener('scroll', syncPos, true)
    document.addEventListener('mousedown', handlePointerDown)
    document.addEventListener('keydown', handleEsc)
    return () => {
      window.removeEventListener('resize', syncPos)
      window.removeEventListener('scroll', syncPos, true)
      document.removeEventListener('mousedown', handlePointerDown)
      document.removeEventListener('keydown', handleEsc)
    }
  }, [showRunMenu])

  // 账号状态下拉菜单定位与点击外部关闭
  useEffect(() => {
    if (!showAccountMenu) return
    const syncPos = () => {
      const rect = accountMenuRef.current?.getBoundingClientRect()
      if (!rect) return
      setAccountMenuPos({
        top: rect.bottom + 8,
        left: Math.max(12, rect.left),
      })
    }
    syncPos()
    const handlePointerDown = (event: MouseEvent) => {
      const target = event.target as Node
      if (
        !accountMenuRef.current?.contains(target) &&
        !accountDropdownRef.current?.contains(target)
      ) {
        setShowAccountMenu(false)
      }
    }
    const handleEsc = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setShowAccountMenu(false)
    }
    window.addEventListener('resize', syncPos)
    window.addEventListener('scroll', syncPos, true)
    document.addEventListener('mousedown', handlePointerDown)
    document.addEventListener('keydown', handleEsc)
    return () => {
      window.removeEventListener('resize', syncPos)
      window.removeEventListener('scroll', syncPos, true)
      document.removeEventListener('mousedown', handlePointerDown)
      document.removeEventListener('keydown', handleEsc)
    }
  }, [showAccountMenu])

  const applyLoginStatus = useCallback((logged: boolean, observedAt: number, savedSession?: boolean) => {
    if (observedAt < lastLoginSignalRef.current) return
    lastLoginSignalRef.current = observedAt
    setIsLoggedIn(logged)
    if (logged) {
      setHasSavedSession(false)
    } else if (typeof savedSession === 'boolean') {
      setHasSavedSession(savedSession)
    }
    setCheckingLogin(false)
  }, [])

  useEffect(() => {
    fetchAllData()

    // 确保在客户端环境且 EventSource 可用
    if (typeof window === 'undefined' || typeof EventSource === 'undefined') {
      console.warn('EventSource 不可用，无法连接SSE')
      setCheckingLogin(false)
      return
    }

    const client = createSSEWithBackoff(`${API_BASE}/api/jobs/login-status/stream`, {
      onOpen: () => {
        console.log('[SSE] 连接已打开')
      },
      onError: (e, attempt, delay) => {
        console.warn(`[SSE] 连接错误，准备第${attempt}次重连，延迟 ${delay}ms`, e)
        setCheckingLogin(false)
      },
      listeners: [
        {
          name: 'connected',
          handler: (event) => {
            try {
              const data = JSON.parse(event.data)
              const logged = Boolean(data.bossLoggedIn)
              const checked = Boolean(data.bossChecked ?? logged)
              const savedSession = Boolean(data.bossSavedSession)
              if (checked || logged) {
                applyLoginStatus(logged, event.timeStamp, savedSession)
              }
            } catch (error) {
              console.error('[SSE] 解析连接消息失败:', error)
            }
          },
        },
        {
          name: 'login-status',
          handler: (event) => {
            try {
              const data = JSON.parse(event.data)
              if (data.platform === 'boss') {
                const logged = Boolean(data.isLoggedIn)
                applyLoginStatus(logged, event.timeStamp, logged ? false : Boolean(data.savedSession))
              }
            } catch (error) {
              console.error('[SSE] 解析登录状态消息失败:', error)
            }
          },
        },
        { name: 'ping', handler: () => {} },
      ],
    })

    // 兜底：若启动阶段 SSE 较久未收到检查结果，12 秒后结束检查中转圈，并交由 monitorStatus 实时同步
    const checkFallbackTimer = window.setTimeout(() => {
      setCheckingLogin(false)
    }, 12000)

    return () => {
      window.clearTimeout(checkFallbackTimer)
      client.close()
    }
  }, [applyLoginStatus])

  // 与后端 /api/boss/monitor/status 交叉对齐登录态与停止过渡态（避免仅依赖 SSE 导致状态滞后）
  const syncMonitorStatus = useCallback((status: MonitorStatus, requestStartedAt: number, snapshotChanged: boolean) => {
    if (snapshotChanged) setMonitorStatus(status)
    if (typeof status.autoGreet === 'boolean') applyEffectiveAutoGreet(status.autoGreet, requestStartedAt)
    if (requestStartedAt > lastLoginSignalRef.current && (status.bossLoginChecked || status.isLoggedIn)) {
      applyLoginStatus(Boolean(status.isLoggedIn), requestStartedAt, Boolean(status.bossSavedSession))
    }
    if (requestStartedAt < taskStartedAtRef.current || requestStartedAt < (stopRequestedAtRef.current ?? -Infinity)) return
    if (status.isRunning) {
      seenRunningRef.current = true
      setIsDelivering(true)
      if (status.stopping) setStoppingTask(true)
    } else if (seenRunningRef.current || requestStartedAt >= taskStartedAtRef.current + 1200) {
      seenRunningRef.current = false
      stopRequestedAtRef.current = null
      setStoppingTask(false)
      setIsDelivering(false)
    }
  }, [applyEffectiveAutoGreet, applyLoginStatus])

  const fetchAllData = async () => {
    const requestStartedAt = performance.now()
    try {
      const [bossRes, profileRes] = await Promise.allSettled([
        fetch(`${API_BASE}/api/boss/config`),
        fetch(`${API_BASE}/api/scoring/profile`),
      ])
      if (profileRes.status === 'fulfilled' && profileRes.value.ok) {
        const profilePayload = await profileRes.value.json().catch(() => null)
        if (profilePayload?.bossExpectedDefaults) {
          setGlobalFilterDefaults(profilePayload.bossExpectedDefaults as BossFilterDefaults)
        }
      }
      if (bossRes.status !== 'fulfilled') {
        throw bossRes.reason
      }
      const data = await bossRes.value.json()

      console.log('Fetched data:', data)
      console.log('Blacklist:', data.blacklist)

      const fetchedResumeImage: ResumeImageInfo = data.resumeImage?.exists
        ? data.resumeImage
        : { exists: false }
      const fetchedResumes: BossResumeOption[] = Array.isArray(data.resumes) ? data.resumes : []
      const fetchedResolved: BossResumePreview | null = data.resolvedResume ?? null
      setResumeImage(fetchedResumeImage)
      setBossResumes(fetchedResumes)
      setResolvedResume(fetchedResolved)
      setSavedDefaultResumeId(data.config?.defaultResumeId ?? null)
      setDraftResumePreview(null)
      setResumeImageCacheBuster(Date.now())

      if (data.config) {
        applyEffectiveAutoGreet(Number(data.config.autoGreet ?? 0) === 1, requestStartedAt)
        // 规范化城市编码：后端可能返回单值或括号列表，此处取第一个值用于下拉回显
        const normalizeCityCode = (raw?: string): string => {
          if (!raw) return ''
          const list = parseListString(raw)
          if (list.length > 0) return list[0]
          return raw
        }
        // 规范化职位类型：后端可能返回单值或括号列表，此处取第一个值用于下拉回显
        const normalizeJobType = (raw?: string): string => {
          if (!raw) return ''
          const list = parseListString(raw)
          if (list.length > 0) return list[0]
          return raw
        }
        const normalizedDefaultResumeId =
          typeof data.config.defaultResumeId === 'number' && data.config.defaultResumeId > 0
            ? data.config.defaultResumeId
            : null
        const matchedExplicit = normalizedDefaultResumeId
          ? fetchedResumes.find((r) => r.id === normalizedDefaultResumeId) ?? null
          : null
        const initialHasImg = matchedExplicit
          ? Boolean(matchedExplicit.hasImageResume)
          : Boolean(fetchedResolved?.hasImage || fetchedResumeImage.exists)

        setConfig({
          ...data.config,
          allowRepeatChat: data.config.allowRepeatChat ?? 0,
          repeatChatMessages: data.config.repeatChatMessages ?? '',
          cityCode: normalizeCityCode(data.config.cityCode),
          jobType: normalizeJobType(data.config.jobType),
          defaultResumeId: normalizedDefaultResumeId,
          // 没有配套图片简历时不能保留开启状态，否则开关会处于“开启但不可用”。
          sendImgResume: initialHasImg ? (data.config.sendImgResume ?? 0) : 0,
          autoGreet: data.config.autoGreet ?? 0,
          monitorEnabled: data.config.monitorEnabled ?? 0,
          monitorIntervalMinutes: data.config.monitorIntervalMinutes ?? 30,
          monitorActiveHours: data.config.monitorActiveHours ?? '09:00-21:00',
          monitorMaxScan: data.config.monitorMaxScan ?? 40,
          monitorDetailClickLimit: data.config.monitorDetailClickLimit ?? 15,
          monitorDailyDetailLimit: data.config.monitorDailyDetailLimit ?? 150,
          monitorDetailCooldownHours: data.config.monitorDetailCooldownHours ?? 24,
          monitorRescanGrades: data.config.monitorRescanGrades ?? 'S,A',
          monitorPreferLatestSort: data.config.monitorPreferLatestSort ?? 0,
          dailyGreetLimit: data.config.dailyGreetLimit ?? 30,
        })
        // 将后端存储的关键词（可能是 JSON 数组或括号列表）转为展示用逗号分隔文本
        const toDisplayKeywords = (raw?: string): string => {
          if (!raw) return ''
          const s = raw.trim()
          // 尝试作为 JSON 数组解析
          if (s.startsWith('[') && s.endsWith(']')) {
            try {
              const arr = JSON.parse(s)
              if (Array.isArray(arr)) {
                return arr.map((v) => String(v).trim()).filter((v) => v.length > 0).join(', ')
              }
            } catch (_) {
              // 非严格 JSON，如 [a,b]，走拆括号与逗号分隔
              const inner = s.slice(1, -1)
              return inner
                .split(',')
                .map((v) => v.trim().replace(/^"|"$/g, ''))
                .filter((v) => v.length > 0)
                .join(', ')
            }
          }
          // 普通文本：直接返回，去掉多余空格
          return s
        }
        setKeywordsDisplay(toDisplayKeywords(data.config.keywords))
        // 解析括号列表为数组
        setSelectedIndustry(parseListString(data.config.industry))
        setSelectedExperience(parseListString(data.config.experience))
        setSelectedDegree(parseListString(data.config.degree))
        setSelectedScale(parseListString(data.config.scale))
        setSelectedStage(parseListString(data.config.stage))
        setSelectedSalary(parseListString(data.config.salary))
      }
      if (data.options) {
        // 按 sort_order 或固定名称顺序排序；都没有时按名称兜底
        const CITY_ORDER = [
          // 顶层：全国 + 一线（北上广深）
          '全国','北京','上海','广州','深圳',
          // 准一线（图片顺序，从上到下）
          '杭州','成都','南京',
          '武汉','苏州','重庆','天津',
          '长沙','青岛','宁波','无锡',
          '西安','郑州','合肥','厦门','东莞',
          // 二线（图片顺序）
          '济南','福州','佛山','昆明','大连','沈阳','常州','哈尔滨','南昌','泉州',
          '南通','烟台','温州','贵阳','南宁','石家庄','长春','嘉兴','珠海','太原',
          '绍兴','金华','潍坊','徐州','惠州','台州','扬州','中山','乌鲁木齐','兰州',
          // 省会补充（图片底部出现的省会/直辖市）
          '海口','呼和浩特','银川'
        ]
        const orderMap = new Map<string, number>(CITY_ORDER.map((n, i) => [n, i + 1]))
        // 城市排序：仅在后端提供 sortOrder 时按其排序；否则保留后端返回顺序
        const cityList = data.options.city || []
        const cityHasOrder = cityList.some((o: BossOption) => o.sortOrder != null || o.sort_order != null)
        let sortedCity = cityHasOrder
          ? [...cityList]
              .map((o, idx) => ({ o, idx }))
              .sort((a, b) => {
                const ar = a.o.sortOrder ?? a.o.sort_order
                const br = b.o.sortOrder ?? b.o.sort_order
                if (ar == null && br == null) return a.idx - b.idx // 都无排序，保持原序
                if (ar == null) return 1 // 无排序的排在已排序之后，保持原序
                if (br == null) return -1
                if (ar !== br) return ar - br
                return a.idx - b.idx // 稳定排序
              })
              .map(({ o }) => o)
          : cityList

        // 兜底：如果后端未返回『不限』（code='0'），前端补充一个，确保可选
        const hasUnlimitedCity = sortedCity.some((c: BossOption) => c.code === '0' || c.name === '不限')
        if (!hasUnlimitedCity) {
          sortedCity = [{ id: -1, type: 'city', name: '不限', code: '0', sortOrder: 0 }, ...sortedCity]
        }

        // 行业排序：仅在后端提供 sortOrder 时按其排序；否则保留后端返回顺序
        const industryList = data.options.industry || []
        const industryHasOrder = industryList.some((o: BossOption) => o.sortOrder != null || o.sort_order != null)
        const sortedIndustry = industryHasOrder
          ? [...industryList]
              .map((o, idx) => ({ o, idx }))
              .sort((a, b) => {
                const ar = a.o.sortOrder ?? a.o.sort_order
                const br = b.o.sortOrder ?? b.o.sort_order
                if (ar == null && br == null) return a.idx - b.idx
                if (ar == null) return 1
                if (br == null) return -1
                if (ar !== br) return ar - br
                return a.idx - b.idx
              })
              .map(({ o }) => o)
          : industryList

        setOptions({
          ...data.options,
          city: sortedCity,
          industry: sortedIndustry,
        })

        // 将配置中的中文值映射为代码，用于UI显示与选择匹配
        const toCodes = (opts: BossOption[], items: string[]) => {
          const codeSet = new Set(opts.map(o => o.code))
          return items.map(it => {
            if (codeSet.has(it)) return it
            const byName = opts.find(o => o.name === it)
            return byName ? byName.code : it
          })
        }

        // 城市：若当前为中文名，转换为对应的 code 以在下拉中回显
        const currentCityRaw = data.config?.cityCode || ''
        const currentCityHead = (() => {
          const list = parseListString(currentCityRaw)
          return list.length > 0 ? list[0] : currentCityRaw
        })()
        const cityMatchByCode = sortedCity.find((c: BossOption) => c.code === currentCityHead)
        const cityMatchByName = sortedCity.find((c: BossOption) => c.name === currentCityHead)
        const normalizedCityCode = cityMatchByCode ? cityMatchByCode.code : (cityMatchByName ? cityMatchByName.code : '0')
        setConfig(prev => ({ ...prev, cityCode: normalizedCityCode }))

        // 职位类型：若当前为中文名，转换为对应的 code 以在下拉中回显
        const currentJobTypeRaw = data.config?.jobType || ''
        const currentJobTypeHead = (() => {
          const list = parseListString(currentJobTypeRaw)
          return list.length > 0 ? list[0] : currentJobTypeRaw
        })()
        const jobTypeMatchByCode = (data.options.jobType || []).find((t: BossOption) => t.code === currentJobTypeHead)
        const jobTypeMatchByName = (data.options.jobType || []).find((t: BossOption) => t.name === currentJobTypeHead)
        const normalizedJobType = jobTypeMatchByCode ? jobTypeMatchByCode.code : (jobTypeMatchByName ? jobTypeMatchByName.code : '')
        setConfig(prev => ({ ...prev, jobType: normalizedJobType }))

        // HR活跃过滤开关：后端为 0/1，前端直接回显为数字
        const normalizedFilterDeadHr = (data.config?.filterDeadHr ?? 0)
        setConfig(prev => ({ ...prev, filterDeadHr: normalizedFilterDeadHr }))

        // 其它多选选项：将中文名称转换为代码以匹配 MultiSelect 的 selected
        setSelectedIndustry(toCodes(data.options.industry || [], parseListString(data.config?.industry)))
        setSelectedExperience(toCodes(data.options.experience || [], parseListString(data.config?.experience)))
        setSelectedDegree(toCodes(data.options.degree || [], parseListString(data.config?.degree)))
        setSelectedScale(toCodes(data.options.scale || [], parseListString(data.config?.scale)))
        setSelectedStage(toCodes(data.options.stage || [], parseListString(data.config?.stage)))
        setSelectedSalary(toCodes(data.options.salary || [], parseListString(data.config?.salary)))
      }
      if (data.blacklist) {
        // 兼容处理：将type为'boss'的旧数据视为'company'
        const normalizedBlacklist = data.blacklist.map((item: BlacklistItem) => ({
          ...item,
          type: item.type === 'boss' ? 'company' : item.type
        }))
        console.log('Normalized blacklist:', normalizedBlacklist)
        setBlacklist(normalizedBlacklist)
      }
    } catch (error) {
      console.error('Failed to fetch data:', error)
    } finally {
      setLoading(false)
    }
  }

  // 工具：解析括号列表字符串为数组，如 "[a,b]" 或 "a,b"
  const parseListString = (raw?: string): string[] => {
    if (!raw) return []
    let s = raw.trim()
    if (s.startsWith('[') && s.endsWith(']')) {
      s = s.slice(1, -1)
    }
    if (!s) return []
    return s
      .split(',')
      .map(v => v.trim().replace(/^"|"$/g, ''))
      .filter(v => v.length > 0)
  }

  // 工具：将数组转为括号列表字符串
  const toBracketList = (list: string[]): string => {
    if (!list || list.length === 0) return ''
    return `[${list.join(',')}]`
  }

  const handleSave = async (silent: boolean = false, overrides?: Partial<BossConfig>) => {
    try {
      // 组装要保存的负载：多选使用括号列表
      const effectiveDefaultResumeId =
        overrides && 'defaultResumeId' in overrides ? overrides.defaultResumeId : config.defaultResumeId
      const payload: BossConfig = {
        ...config,
        // 覆盖字段（用于失焦时使用当前控件值，避免异步状态滞后）
        ...(overrides || {}),
        // 显式传 0 表示清除 Boss 覆盖、恢复自动跟随「简历中心」全局默认
        defaultResumeId:
          effectiveDefaultResumeId && effectiveDefaultResumeId > 0 ? effectiveDefaultResumeId : 0,
        // 关键词：前端发送逗号分隔的纯文本，后端统一组装为 JSON 列表
        keywords: keywordsDisplay,
        industry: toBracketList(selectedIndustry),
        experience: toBracketList(selectedExperience),
        degree: toBracketList(selectedDegree),
        scale: toBracketList(selectedScale),
        stage: toBracketList(selectedStage),
        salary: toBracketList(selectedSalary),
      }
      const response = await fetch(`${API_BASE}/api/boss/config`, {
        method: 'PUT',
        headers: {
          'Content-Type': 'application/json',
        },
        body: JSON.stringify(payload),
      })

      if (response.ok) {
        applyEffectiveAutoGreet(payload.autoGreet === 1, performance.now())
        // 统一保存 Cookie（Boss）
        try {
          await fetch(`${API_BASE}/api/cookie/save?platform=boss`, { method: 'POST' })
        } catch (e) {
          console.warn('保存 Cookie 失败（Boss）:', e)
        }

        fetchAllData()
        triggerMonitorRefresh()
        if (!silent) {
          setSaveResult({ success: true, message: '保存成功，配置与Cookie已更新。' })
          setShowSaveDialog(true)
        }
      } else {
        // 保存失败：不弹框，记录日志
        console.warn('保存失败：后端返回非 2xx 状态')
        if (!silent) {
          setSaveResult({ success: false, message: '保存失败：后端返回异常状态。' })
          setShowSaveDialog(true)
        }
      }
    } catch (error) {
      console.error('Failed to save config:', error)
      // 保存失败：不弹框
      if (!silent) {
        setSaveResult({ success: false, message: '保存失败：网络或服务异常。' })
        setShowSaveDialog(true)
      }
    }
  }

  const formatFileSize = (size?: number) => {
    if (size == null) return ''
    return size >= 1024 * 1024
      ? `${(size / 1024 / 1024).toFixed(2)} MB`
      : `${Math.max(1, Math.round(size / 1024))} KB`
  }

  const defaultResumeId = config.defaultResumeId ?? null
  const previewingDraft = defaultResumeId !== savedDefaultResumeId
  useEffect(() => {
    if (!previewingDraft) return
    const controller = new AbortController()
    fetchBossResumePreview({ defaultResumeId }, controller.signal)
      .then((preview) => {
        if (!controller.signal.aborted) setDraftResumePreview({ id: defaultResumeId, preview })
      })
      .catch((error) => {
        if (!controller.signal.aborted) setDraftResumePreview({ id: defaultResumeId, preview: null, error: error.message })
      })
    return () => controller.abort()
  }, [defaultResumeId, previewingDraft])
  const draftPreview = draftResumePreview?.id === defaultResumeId ? draftResumePreview : null
  const effectiveResume = previewingDraft ? draftPreview?.preview : resolvedResume
  const resumePreviewUrl = effectiveResume?.hasImage && effectiveResume.imageUrl
    ? `${API_BASE}${effectiveResume.imageUrl}?v=${resumeImageCacheBuster}`
    : null
  const imageSize = effectiveResume?.imageUrl
    ? bossResumes.find((r) => r.imageUrl === effectiveResume.imageUrl)?.imageSize
      ?? (resumeImage.previewUrl === effectiveResume.imageUrl ? resumeImage.size : undefined)
    : undefined
  const resumeSourceLabel = effectiveResume?.source === 'PLATFORM_DEFAULT' ? 'Boss 默认版本'
    : effectiveResume?.source === 'ACTIVE_RESUME' ? '简历中心全局默认'
    : '历史版本'

  const handleAddBlacklist = async () => {
    if (!newBlacklistKeyword.trim()) {
      // 输入为空：不弹框，直接返回
      return
    }

    try {
      const response = await fetch(`${API_BASE}/api/boss/config/blacklist`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          value: newBlacklistKeyword,
          type: blacklistType, // 使用选中的类型
        }),
      })

      if (response.ok) {
        setNewBlacklistKeyword('')
        fetchAllData()
      } else {
        // 添加失败：不弹框
        console.warn('添加黑名单失败：后端返回非 2xx 状态')
      }
    } catch (error) {
      console.error('Failed to add blacklist:', error)
      // 添加失败：不弹框
    }
  }

  const handleDeleteBlacklist = async (id: number) => {
    try {
      const response = await fetch(`${API_BASE}/api/boss/config/blacklist/${id}`, {
        method: 'DELETE',
      })

      if (response.ok) {
        fetchAllData()
      } else {
        // 删除失败：不弹框
        console.warn('删除黑名单失败：后端返回非 2xx 状态')
      }
    } catch (error) {
      console.error('Failed to delete blacklist:', error)
      // 删除失败：不弹框
    }
  }

  const handleStartDelivery = async (explicitTrackId?: number | null) => {
    setShowRunMenu(false)
    const hasTrack = typeof explicitTrackId === 'number' && explicitTrackId > 0
    if (!hasTrack && platformTracks.length > 0 && boundTracks.filter((t) => t.enabled).length === 0) {
      setSaveResult({
        success: false,
        title: '尚未选择采集岗位',
        message: 'Boss直聘当前未选择参与采集的求职岗位，请先在「平台配置 → 参与采集」中勾选至少 1 个岗位（或点击某个岗位右侧的 ▷ 仅扫此岗）。',
      })
      setShowSaveDialog(true)
      return
    }
    try {
      taskStartedAtRef.current = Infinity
      seenRunningRef.current = false
      setStoppingTask(false)
      setIsDelivering(true)
      const response = await fetch(`${API_BASE}/api/boss/start`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ expectedAutoGreet: effectiveAutoGreet, ...(hasTrack ? { trackId: explicitTrackId } : {}) }),
      })
      const data = await response.json()

      if (data.success) {
        taskStartedAtRef.current = performance.now()
        triggerMonitorRefresh()
      } else {
        taskStartedAtRef.current = -Infinity
        triggerMonitorRefresh()
        console.warn('启动失败：', data.message)
        setSaveResult({ success: false, title: '启动失败', message: data.message || '启动投递失败，请查看后端日志' })
        setShowSaveDialog(true)
        setIsDelivering(false)
      }
    } catch (error) {
      taskStartedAtRef.current = -Infinity
      console.error('Failed to start delivery:', error)
      setSaveResult({
        success: false,
        title: '启动失败',
        message: `无法连接后端服务（${API_BASE}），请确认服务已启动`,
      })
      setShowSaveDialog(true)
      setIsDelivering(false)
    }
  }

  const handleApplyGlobalPreference = async () => {
    try {
      setApplyingGlobalPref(true)
      const res = await fetch(`${API_BASE}/api/scoring/apply-to-boss`, { method: 'POST' })
      const data = await res.json().catch(() => ({}))
      if (data.success) {
        await fetchAllData()
        setSaveResult({
          success: true,
          title: '已套用全局求职偏好默认条件',
          message: data.message || '已套用求职偏好默认条件，可以继续调整 Boss 专属筛选。',
        })
      } else {
        setSaveResult({
          success: false,
          title: '套用失败',
          message: data.message || '无法读取全局求职偏好，请先前往「求职偏好」页面保存配置',
        })
      }
      setShowSaveDialog(true)
    } catch (error) {
      setSaveResult({
        success: false,
        title: '套用失败',
        message: `无法连接后端服务（${API_BASE}）`,
      })
      setShowSaveDialog(true)
    } finally {
      setApplyingGlobalPref(false)
    }
  }

  const handleOpenBossLogin = async () => {
    try {
      setOpeningLogin(true)
      const response = await fetch(`${API_BASE}/api/boss/login`, { method: 'POST' })
      const data = await response.json().catch(() => ({}))
      if (data.alreadyLoggedIn) {
        applyLoginStatus(true, performance.now())
        triggerMonitorRefresh()
      }
      setSaveResult({
        success: Boolean(data.success),
        title: !data.success
          ? '打开受控浏览器失败'
          : data.alreadyLoggedIn
          ? '已登录 Boss'
          : '请在受控浏览器扫码登录',
        message: data.message || '已打开 Boss 登录页，请前往任务栏独立的受控浏览器窗口扫码登录。',
      })
      setShowSaveDialog(true)
    } catch (error) {
      console.error('Failed to open Boss login:', error)
      setSaveResult({
        success: false,
        title: '打开登录页失败',
        message: `无法连接后端服务（${API_BASE}）`,
      })
      setShowSaveDialog(true)
    } finally {
      setOpeningLogin(false)
    }
  }

  const handleScanNow = async (explicitTrackId?: number | null) => {
    setShowRunMenu(false)
    const hasTrack = typeof explicitTrackId === 'number' && explicitTrackId > 0
    if (!hasTrack && platformTracks.length > 0 && boundTracks.filter((t) => t.enabled).length === 0) {
      setSaveResult({
        success: false,
        title: '尚未选择采集岗位',
        message: 'Boss直聘当前未选择参与采集的求职岗位，请先在「平台配置 → 参与采集」中勾选至少 1 个岗位（或点击某个岗位右侧的 ▷ 仅扫此岗）。',
      })
      setShowSaveDialog(true)
      return
    }
    try {
      setScanningNow(true)
      const response = await fetch(`${API_BASE}/api/boss/monitor/scan-now`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ expectedAutoGreet: effectiveAutoGreet, ...(hasTrack ? { trackId: explicitTrackId } : {}) }),
      })
      const data = await response.json()
      if (data.success) {
        taskStartedAtRef.current = performance.now()
        seenRunningRef.current = false
        setStoppingTask(false)
        setIsDelivering(true)
        triggerMonitorRefresh()
      } else {
        triggerMonitorRefresh()
        setSaveResult({ success: false, title: '扫描启动失败', message: data.message || '无法启动扫描，请检查登录状态' })
        setShowSaveDialog(true)
      }
    } catch (error) {
      console.error('Failed to trigger scan:', error)
      setSaveResult({ success: false, title: '扫描启动失败', message: `无法连接后端服务（${API_BASE}）` })
      setShowSaveDialog(true)
    } finally {
      setScanningNow(false)
    }
  }

  const handleStopDelivery = async () => {
    if (stoppingTask) return
    stopRequestedAtRef.current = performance.now()
    setStoppingTask(true)
    try {
      const response = await fetch(`${API_BASE}/api/boss/stop`, {
        method: 'POST',
      })
      const data = await response.json().catch(() => ({}))

      if (response.ok && data.success) {
        // 不提前置 isDelivering=false；保持「停止中…」直到后端确认任务彻底停稳
        triggerMonitorRefresh()
        window.setTimeout(triggerMonitorRefresh, 600)
      } else {
        console.warn('停止失败：', data.message)
        stopRequestedAtRef.current = null
        setIsDelivering(false)
        setStoppingTask(false)
        triggerMonitorRefresh()
      }
    } catch (error) {
      console.error('Failed to stop delivery:', error)
      stopRequestedAtRef.current = null
      setStoppingTask(false)
      triggerMonitorRefresh()
    }
  }

  const triggerLogout = async () => {
    try {
      const response = await fetch(`${API_BASE}/api/boss/logout`, { method: 'POST' })
      const data = await response.json()
      if (data.success) {
        applyLoginStatus(false, performance.now())
        setIsDelivering(false)
        setStoppingTask(false)
        console.info('已退出登录，数据库Cookie已置空')
        setLogoutResult({ success: true, message: '已退出登录，Cookie已清空。' })
        setShowLogoutResultDialog(true)
      } else {
        console.warn('退出登录失败：', data.message)
        setLogoutResult({ success: false, message: `退出登录失败：${data.message || '服务返回异常。'}` })
        setShowLogoutResultDialog(true)
      }
    } catch (error) {
      console.error('Failed to logout:', error)
      setLogoutResult({ success: false, message: '退出登录失败：网络或服务异常。' })
      setShowLogoutResultDialog(true)
    }
  }

  if (loading) {
    return <div className="flex items-center justify-center h-screen">加载中...</div>
  }

  // 与全局「求职偏好」逐字段比对（10 项 Boss 抓取条件，100% 复用后端 computeExpectedBossFilterDefaults 映射结果）
  const parseDisplayKeywords = (raw: string) =>
    raw
      .split(/[,，、;\n]/)
      .map((s) => s.trim())
      .filter((s) => s.length > 0)

  const expectedKeywords = (globalFilterDefaults?.keywords ?? []).map((s) => s.trim()).filter(Boolean)
  const currentKeywords = parseDisplayKeywords(keywordsDisplay)
  const keywordsOverridden =
    globalFilterDefaults != null &&
    !sameStringArray(
      currentKeywords.map((s) => s.toLowerCase()),
      expectedKeywords.map((s) => s.toLowerCase())
    )

  const expectedCityCode = (globalFilterDefaults?.cityCode ?? '').trim()
  const currentCityCode = (config.cityCode ?? '').trim()
  const cityOverridden =
    globalFilterDefaults != null &&
    expectedCityCode.length > 0 &&
    currentCityCode !== expectedCityCode

  const expectedJobType = (globalFilterDefaults?.jobType ?? '').trim()
  const currentJobType = (config.jobType ?? '').trim()
  const jobTypeOverridden =
    globalFilterDefaults != null &&
    expectedJobType.length > 0 &&
    currentJobType !== expectedJobType

  const expectedSalaryCodes = normalizeMultiCodes(globalFilterDefaults?.salary ?? [], options.salary)
  const currentSalaryCodes = normalizeMultiCodes(selectedSalary, options.salary)
  const salaryOverridden =
    globalFilterDefaults != null && !sameStringArray(currentSalaryCodes, expectedSalaryCodes)

  const expectedExpCodes = normalizeMultiCodes(globalFilterDefaults?.experience ?? [], options.experience)
  const currentExpCodes = normalizeMultiCodes(selectedExperience, options.experience)
  const experienceOverridden =
    globalFilterDefaults != null && !sameStringArray(currentExpCodes, expectedExpCodes)

  const expectedDegCodes = normalizeMultiCodes(globalFilterDefaults?.degree ?? [], options.degree)
  const currentDegCodes = normalizeMultiCodes(selectedDegree, options.degree)
  const degreeOverridden =
    globalFilterDefaults != null && !sameStringArray(currentDegCodes, expectedDegCodes)

  const expectedIndCodes = normalizeMultiCodes(globalFilterDefaults?.industry ?? [], options.industry)
  const currentIndCodes = normalizeMultiCodes(selectedIndustry, options.industry)
  const industryOverridden =
    globalFilterDefaults != null && !sameStringArray(currentIndCodes, expectedIndCodes)

  const expectedScaleCodes = normalizeMultiCodes(globalFilterDefaults?.scale ?? [], options.scale)
  const currentScaleCodes = normalizeMultiCodes(selectedScale, options.scale)
  const scaleOverridden =
    globalFilterDefaults != null && !sameStringArray(currentScaleCodes, expectedScaleCodes)

  const expectedStageCodes = normalizeMultiCodes(globalFilterDefaults?.stage ?? [], options.stage)
  const currentStageCodes = normalizeMultiCodes(selectedStage, options.stage)
  const stageOverridden =
    globalFilterDefaults != null && !sameStringArray(currentStageCodes, expectedStageCodes)

  const expectedDeadHr = Number(globalFilterDefaults?.filterDeadHr ?? 0)
  const currentDeadHr = Number(config.filterDeadHr ?? 0)
  const deadHrOverridden = globalFilterDefaults != null && currentDeadHr !== expectedDeadHr

  const overriddenFlags = [
    keywordsOverridden,
    cityOverridden,
    jobTypeOverridden,
    salaryOverridden,
    experienceOverridden,
    degreeOverridden,
    industryOverridden,
    scaleOverridden,
    stageOverridden,
    deadHrOverridden,
  ]
  const overriddenFilterCount = overriddenFlags.filter(Boolean).length
  const syncedFilterCount = overriddenFlags.length - overriddenFilterCount

  const salaryGlobalText = (() => {
    if (privacyMode) return '**~**K（已隐私隐藏）'
    const names = globalFilterDefaults?.salaryNames ?? []
    const minK = globalFilterDefaults?.expectedSalaryMinK
    const maxK = globalFilterDefaults?.expectedSalaryMaxK
    const rangePrefix = minK != null || maxK != null ? `${minK ?? '?'}~${maxK ?? '?'}K` : ''
    if (names.length === 0) return rangePrefix || '不限'
    return rangePrefix ? `${rangePrefix}（${names.join('、')}）` : names.join('、')
  })()

  const formatNamesOrUnlimited = (names?: string[]) =>
    names && names.length > 0 ? names.join('、') : '不限'

  const renderFieldHeader = (
    label: string,
    htmlFor: string | undefined,
    isOverridden: boolean,
    onRevert: () => void,
    tip?: string
  ) => (
    <div className="flex h-5 items-center justify-between gap-2">
      <div className="inline-flex items-center gap-1.5 min-w-0">
        <Label htmlFor={htmlFor} className="text-sm font-medium leading-none">
          {label}
        </Label>
        {tip && <InfoTip content={tip} />}
      </div>
      {globalFilterDefaults != null &&
        (isOverridden ? (
          <div className="flex items-center gap-1.5 shrink-0">
            <span className="rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 px-2 py-0.2 text-[10.5px] font-semibold">
              已覆写
            </span>
            <Tooltip content="将此项还原为全局求职偏好默认值（点击上方「保存配置」生效）">
              <button
                type="button"
                onClick={onRevert}
                className="text-[11px] font-medium text-blue-600 dark:text-blue-400 hover:underline"
              >
                ↺ 还原
              </button>
            </Tooltip>
          </div>
        ) : (
          <span className="inline-flex items-center gap-1 text-[10.5px] text-emerald-700/80 dark:text-emerald-400/85 shrink-0">
            <span className="h-1.5 w-1.5 rounded-full bg-emerald-500" />
            同全局
          </span>
        ))}
    </div>
  )

  const overrideInputClass =
    'border-amber-400/80 bg-amber-50/40 dark:border-amber-500/50 dark:bg-amber-950/15'
  const countdownText = formatNextScanCountdown(monitorStatus?.nextScanAt, nowClockMs)
  const selectedRescanGrades = parseRescanGrades(config.monitorRescanGrades)
  const highDetailBudgetRisk =
    (config.monitorDetailClickLimit ?? 15) > 40 || (config.monitorDailyDetailLimit ?? 150) > 300
  const toggleRescanGrade = (grade: string) => {
    const exists = selectedRescanGrades.includes(grade)
    const next = exists
      ? selectedRescanGrades.filter((g) => g !== grade)
      : RESCAN_GRADE_OPTIONS.filter((g) => g === grade || selectedRescanGrades.includes(g))
    setConfig((prev) => ({
      ...prev,
      monitorRescanGrades: next.length === 0 ? 'NONE' : next.join(','),
    }))
  }

  return (
    <div className="space-y-4">
      {/* 方案 A · 一体化工作台顶栏：品牌状态 | 主视图切换（优先图表） | 运行控制 + 记录 + 平台配置抽屉 */}
      <div className="relative flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[#d7e0ec] dark:border-white/[0.11] bg-white dark:bg-[#171d29] px-4 py-2.5 shadow-[0_1px_2px_rgba(15,23,42,0.06),0_4px_12px_rgba(15,23,42,0.03)] dark:shadow-[0_2px_8px_rgba(0,0,0,0.35)]">
        <div className="celadon-only pointer-events-none select-none absolute inset-0 overflow-hidden rounded-2xl" aria-hidden="true">
          <img
            src="/celadon-bamboo.png"
            alt=""
            className="hidden lg:block absolute right-0 -top-1 h-[96px] w-auto object-contain object-right opacity-45 [mask-image:linear-gradient(to_right,transparent_0%,black_32%,black_100%)]"
          />
        </div>
        {/* 左：品牌 + 账号态（点击已登录展开退出入口） + 轻量运行摘要 */}
        <div className="relative z-10 flex items-center gap-3 min-w-0">
          <BossBrandLogo className="h-9 w-9 rounded-xl shadow-sm shrink-0" />
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-2">
              <h1 className="text-[17px] font-bold tracking-tight text-slate-900 dark:text-slate-100 leading-tight">
                Boss直聘
              </h1>
              {checkingLogin ? (
                <span className="inline-flex items-center gap-1.5 rounded-full bg-slate-100 dark:bg-white/10 px-2 py-0.5 text-[11px] text-muted-foreground">
                  <span className="h-1.5 w-1.5 rounded-full bg-slate-400 animate-pulse" />
                  检查登录
                </span>
              ) : isLoggedIn ? (
                <div ref={accountMenuRef} className="relative inline-flex">
                  <Tooltip content="点击查看账号状态或退出登录">
                    <button
                      type="button"
                      onClick={() => setShowAccountMenu((v) => !v)}
                      className="inline-flex items-center gap-1 rounded-full bg-emerald-500/12 hover:bg-emerald-500/20 text-emerald-700 dark:text-emerald-300 px-2 py-0.5 text-[11px] font-medium transition-colors cursor-pointer"
                    >
                      <span className="h-1.5 w-1.5 rounded-full bg-emerald-500" />
                      已登录
                      <BiChevronDown className={`text-xs transition-transform ${showAccountMenu ? 'rotate-180' : ''}`} />
                    </button>
                  </Tooltip>
                  {showAccountMenu && typeof document !== 'undefined' && createPortal(
                    <div
                      ref={accountDropdownRef}
                      style={{ top: `${accountMenuPos.top}px`, left: `${accountMenuPos.left}px` }}
                      className="fixed z-[9999] w-56 rounded-xl border border-[#d7e0ec] dark:border-white/[0.14] bg-white dark:bg-[#1a2130] shadow-xl p-1.5 space-y-1 animate-in fade-in zoom-in-95 duration-150"
                    >
                      <div className="px-2.5 py-1.5 border-b border-slate-100 dark:border-white/10">
                        <div className="text-xs font-semibold text-foreground flex items-center gap-1.5">
                          <span className="h-2 w-2 rounded-full bg-emerald-500" />
                          Boss 账号在线
                        </div>
                        <div className="text-[11px] text-muted-foreground mt-0.5">
                          {effectiveAutoGreet
                            ? `自动打招呼 · 上限 ${config.dailyGreetLimit ?? 30}/日`
                            : '纯采集模式（不自动发消息）'}
                        </div>
                      </div>
                      <button
                        type="button"
                        onClick={() => {
                          setShowAccountMenu(false)
                          setShowLogoutDialog(true)
                        }}
                        className="w-full flex items-center gap-2 rounded-lg px-2.5 py-1.5 text-xs font-medium text-rose-600 dark:text-rose-400 hover:bg-rose-50 dark:hover:bg-rose-950/40 transition-colors"
                      >
                        <BiLogOut className="text-sm" />
                        退出登录并清空 Cookie
                      </button>
                    </div>,
                    document.body
                  )}
                </div>
              ) : hasSavedSession ? (
                <Tooltip content="已检测到本地缓存的 Boss 登录凭证，抓岗浏览器按需休眠中；直接点右侧「增量快扫」会自动唤醒，或点此处立即打开校验">
                  <button
                    type="button"
                    onClick={handleOpenBossLogin}
                    disabled={openingLogin}
                    className="inline-flex items-center gap-1 rounded-full bg-teal-500/12 hover:bg-teal-500/20 text-teal-700 dark:text-teal-300 px-2 py-0.5 text-[11px] font-medium transition-colors cursor-pointer"
                  >
                    <span className="h-1.5 w-1.5 rounded-full bg-teal-500" />
                    {openingLogin ? '唤醒浏览器中…' : '已存凭证 · 按需唤醒'}
                  </button>
                </Tooltip>
              ) : (
                <button
                  type="button"
                  onClick={handleOpenBossLogin}
                  disabled={openingLogin}
                  className="inline-flex items-center gap-1 rounded-full bg-amber-500/15 hover:bg-amber-500/25 text-amber-800 dark:text-amber-300 px-2 py-0.5 text-[11px] font-medium transition-colors"
                >
                  <span className="h-1.5 w-1.5 rounded-full bg-amber-500" />
                  {openingLogin ? '打开登录中…' : '未登录 · 点击扫码'}
                </button>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 mt-0.5 text-[11px] text-muted-foreground">
              <span>{effectiveAutoGreet ? `自动打招呼 (${config.dailyGreetLimit ?? 30}/日)` : '纯采集模式'}</span>
              <span className="opacity-40">·</span>
              <Tooltip content="点击管理定时增量监控计划">
                <button
                  type="button"
                  onClick={handleOpenScheduleConfig}
                  className={`inline-flex items-center gap-1 transition-colors ${
                    monitorStatus?.pausedByRisk
                      ? 'rounded-full bg-amber-500/15 px-2 py-0.2 font-medium text-amber-800 dark:text-amber-300'
                      : monitorStatus?.monitorEnabled
                      ? 'rounded-full bg-[#00BEBD]/15 px-2 py-0.2 font-medium text-[#008483] dark:text-[#2dd4bf]'
                      : 'hover:text-[#008483] dark:hover:text-[#2dd4bf]'
                  }`}
                >
                  {monitorStatus?.pausedByRisk ? (
                    <>
                      <span className="h-1.5 w-1.5 rounded-full bg-amber-500" />
                      监控风控暂停
                    </>
                  ) : monitorStatus?.monitorEnabled ? (
                    <>
                      <span className="h-1.5 w-1.5 rounded-full bg-[#00BEBD] animate-pulse" />
                      定时每 {monitorStatus.intervalMinutes ?? config.monitorIntervalMinutes ?? 30} 分
                      {monitorStatus.nextScanAt ? ` · 下次 ${monitorStatus.nextScanAt.slice(11, 16)}` : ''}
                    </>
                  ) : (
                    '定时未开'
                  )}
                </button>
              </Tooltip>
              {monitorStatus?.lastRun && (
                <>
                  <span className="opacity-40 hidden sm:inline">·</span>
                  <Tooltip content="点击展开最近执行记录与实时日志">
                    <button
                      type="button"
                      onClick={() => setHistoryToggleSignal((n) => n + 1)}
                      className="hidden sm:inline hover:text-foreground transition-colors tabular-nums"
                    >
                      上次 {monitorStatus.lastRun.finishedAt?.slice(11, 16) || '-'}（扫 {monitorStatus.lastRun.scannedCount} / 新 {monitorStatus.lastRun.newJobCount}）
                    </button>
                  </Tooltip>
                </>
              )}
            </div>
          </div>
        </div>

        {/* 中：紧凑 3 态主视图切换（数据洞察 / 岗位列表 / 平台配置，去紫绿渐变、不占额外一行） */}
        <div
          role="tablist"
          aria-label="Boss直聘主视图切换"
          className="relative z-10 inline-flex max-w-full flex-wrap items-center gap-1 rounded-xl bg-[#eef2f7] dark:bg-[#0d111a] p-1 border border-[#dfe6f0] dark:border-white/[0.08]"
        >
          <button
            type="button"
            role="tab"
            aria-selected={activeView === 'charts'}
            onClick={() => setActiveView('charts')}
            className={`inline-flex items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 xl:px-3.5 py-1.5 text-[13px] xl:text-sm font-medium transition-all ${
              activeView === 'charts'
                ? 'bg-white dark:bg-[#21293a] text-[#008483] dark:text-[#2dd4bf] font-semibold shadow-sm'
                : 'text-slate-600 dark:text-slate-400 hover:text-foreground'
            }`}
          >
            <BiBarChart className="text-base" />
            <span>数据洞察</span>
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeView === 'jobs'}
            onClick={() => setActiveView('jobs')}
            className={`inline-flex items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 xl:px-3.5 py-1.5 text-[13px] xl:text-sm font-medium transition-all ${
              activeView === 'jobs'
                ? 'bg-white dark:bg-[#21293a] text-[#008483] dark:text-[#2dd4bf] font-semibold shadow-sm'
                : 'text-slate-600 dark:text-slate-400 hover:text-foreground'
            }`}
          >
            <BiListUl className="text-base" />
            <span>岗位列表</span>
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeView === 'advisor'}
            onClick={() => setActiveView('advisor')}
            className={`inline-flex items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 xl:px-3.5 py-1.5 text-[13px] xl:text-sm font-medium transition-all ${
              activeView === 'advisor'
                ? 'bg-white dark:bg-[#21293a] text-violet-700 dark:text-violet-300 font-semibold shadow-sm'
                : 'text-slate-600 dark:text-slate-400 hover:text-foreground'
            }`}
          >
            <BiBrain className="text-base" />
            <span>AI 参谋</span>
            {advisorPoolMeta.active > 0 ? (
              <Tooltip content={`队列运行中 ${advisorPoolMeta.active} 项`}>
                <span className="inline-flex h-2 w-2 rounded-full bg-violet-500 animate-pulse" />
              </Tooltip>
            ) : advisorPoolMeta.total > 0 ? (
              <span className="rounded-full bg-violet-500/15 text-violet-700 dark:text-violet-300 px-1.5 py-0.2 text-[10.5px] font-bold tabular-nums">
                {advisorPoolMeta.total}
              </span>
            ) : null}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeView === 'config'}
            onClick={() => setActiveView('config')}
            className={`inline-flex items-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 xl:px-3.5 py-1.5 text-[13px] xl:text-sm font-medium transition-all ${
              activeView === 'config'
                ? 'bg-white dark:bg-[#21293a] text-[#008483] dark:text-[#2dd4bf] font-semibold shadow-sm'
                : 'text-slate-600 dark:text-slate-400 hover:text-foreground'
            }`}
          >
            <BiCog className="text-base" />
            <span>平台配置</span>
            {(config.monitorEnabled === 1 || effectiveAutoGreet) && (
              <Tooltip content="已启用定时监控或自动打招呼">
                <span className="h-1.5 w-1.5 rounded-full bg-[#00BEBD]" />
              </Tooltip>
            )}
          </button>
        </div>

        {/* 右：核心运行操作 + 记录 + 平台配置宽抽屉入口 */}
        <div className="relative z-10 flex items-center gap-2 shrink-0">
          {checkingLogin ? (
            <Button size="sm" disabled className="h-9 rounded-xl px-3.5 text-xs">
              <BiPlay className="mr-1" /> 检查登录…
            </Button>
          ) : !isLoggedIn && !hasSavedSession ? (
            <Button
              onClick={handleOpenBossLogin}
              disabled={openingLogin}
              size="sm"
              className="h-9 rounded-xl bg-gradient-to-r from-amber-500 to-orange-500 hover:from-amber-600 hover:to-orange-600 text-white px-3.5 text-xs shadow-sm"
            >
              <BiPlay className="mr-1 text-sm" /> {openingLogin ? '正在打开…' : '去登录 Boss'}
            </Button>
          ) : isDelivering ? (
            <Button
              onClick={handleStopDelivery}
              disabled={stoppingTask}
              size="sm"
              className={`h-9 rounded-xl text-white px-3.5 text-xs shadow-sm ${
                stoppingTask
                  ? 'bg-amber-500 hover:bg-amber-500 cursor-wait opacity-90'
                  : 'bg-rose-500 hover:bg-rose-600'
              }`}
            >
              {stoppingTask ? (
                <>
                  <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" /> 停止中…
                </>
              ) : (
                <>
                  <BiStop className="mr-1 text-sm" /> 停止任务
                </>
              )}
            </Button>
          ) : (() => {
            const activeBoundTracks = boundTracks.filter((t) => t.enabled)
            const activeTrackNames = activeBoundTracks.map((t) => t.name)
            const activeSelectedTrack =
              selectedTrackId != null ? platformTracks.find((t) => t.id === selectedTrackId) ?? null : null
            const effectiveRunMode = runMode === 'single' && !activeSelectedTrack ? 'monitor' : runMode
            const fullActionShort = effectiveAutoGreet ? '全量投递' : '全量采集'
            const primaryLabel = scanningNow
              ? '启动中…'
              : effectiveRunMode === 'single' && activeSelectedTrack
              ? `单扫 · ${activeSelectedTrack.name}`
              : effectiveRunMode === 'full'
              ? activeTrackNames.length === 1
                ? `${effectiveAutoGreet ? '全投' : '全量'} · ${activeTrackNames[0]}`
                : activeTrackNames.length > 1
                ? `${fullActionShort} (${activeTrackNames.length}轨)`
                : platformTracks.length > 0
                ? '未选采集岗'
                : fullActionShort
              : activeTrackNames.length === 1
              ? `快扫 · ${activeTrackNames[0]}`
              : activeTrackNames.length > 1
              ? `增量快扫 (${activeTrackNames.length}轨)`
              : platformTracks.length > 0
              ? '未选采集岗'
              : '增量快扫'
            const targetHint =
              effectiveRunMode === 'single' && activeSelectedTrack
                ? `单轨定向快扫「${activeSelectedTrack.name}」 · `
                : activeTrackNames.length === 1
                ? `目标岗位：${activeTrackNames[0]} · `
                : activeTrackNames.length > 1
                ? `轮转扫描 ${activeTrackNames.length} 轨：${activeTrackNames.join('、')} · `
                : platformTracks.length > 0
                ? '当前未勾选参与采集的岗位，请前往「平台配置」勾选 · '
                : ''
            const primaryTooltip =
              effectiveRunMode === 'full'
                ? `${targetHint}点击开始${effectiveAutoGreet ? '全量采集并投递' : '全量深度采集'}（不受 ${config.monitorMaxScan ?? 40} 条上限限制）`
                : `${targetHint}点击开始增量快扫 · 每词仅扫前 ${config.monitorMaxScan ?? 40} 岗${config.monitorPreferLatestSort === 1 ? ' · 优先最新排序' : ''} · 低风控`
            const primaryBgClass =
              effectiveRunMode === 'full'
                ? 'bg-emerald-600'
                : effectiveRunMode === 'single'
                ? 'bg-teal-600'
                : 'bg-[#00BEBD]'
            const handlePrimaryClick = () => {
              if (effectiveRunMode === 'full') {
                void handleStartDelivery()
              } else if (effectiveRunMode === 'single' && activeSelectedTrack) {
                void handleScanNow(activeSelectedTrack.id)
              } else {
                void handleScanNow()
              }
            }
            return (
            /* 分体下拉主按钮：点右侧箭头切换模式（不自动启动），点左侧主区才开始执行 */
            <div ref={runMenuRef} className="relative inline-flex items-center">
              <div className={`inline-flex h-9 items-stretch rounded-xl shadow-sm overflow-hidden text-white transition-colors ${primaryBgClass}`}>
                <Tooltip content={primaryTooltip}>
                  <button
                    type="button"
                    disabled={scanningNow}
                    onClick={handlePrimaryClick}
                    className="inline-flex h-full items-center gap-1.5 pl-3.5 pr-2.5 text-xs font-semibold hover:bg-black/10 transition-colors disabled:opacity-60 cursor-pointer"
                  >
                    {effectiveRunMode === 'full' ? (
                      <BiPlay className="text-base shrink-0" />
                    ) : (
                      <BiRadar className={`text-sm shrink-0 ${scanningNow ? 'animate-spin' : ''}`} />
                    )}
                    <span className="max-w-[116px] truncate">{primaryLabel}</span>
                  </button>
                </Tooltip>
                <span className="w-px bg-white/30 my-2" />
                <button
                  type="button"
                  aria-label="切换扫描与采集模式"
                  aria-expanded={showRunMenu}
                  onClick={() => setShowRunMenu((v) => !v)}
                  className="inline-flex items-center justify-center px-2 hover:bg-black/10 transition-colors cursor-pointer"
                >
                  <BiChevronDown className={`text-base transition-transform ${showRunMenu ? 'rotate-180' : ''}`} />
                </button>
              </div>

              {showRunMenu && typeof document !== 'undefined' && createPortal(
                <div
                  ref={runDropdownRef}
                  style={{ top: `${runMenuPos.top}px`, right: `${runMenuPos.right}px` }}
                  className="fixed z-[9999] w-80 rounded-2xl border border-[#d7e0ec] dark:border-white/[0.14] bg-white dark:bg-[#1a2130] shadow-2xl p-2 space-y-1.5 animate-in fade-in zoom-in-95 duration-150"
                >
                  <div className="px-2.5 pt-0.5 pb-1 text-[11px] text-muted-foreground">
                    选择采集模式后，点击顶部主按钮开始执行
                  </div>

                  {activeSelectedTrack && (
                    <button
                      type="button"
                      onClick={() => {
                        setRunMode('single')
                        setShowRunMenu(false)
                      }}
                      className={`w-full text-left rounded-xl p-2.5 transition-colors border ${
                        effectiveRunMode === 'single'
                          ? 'border-teal-500/60 bg-teal-500/10'
                          : 'border-teal-500/20 bg-teal-500/[0.04] hover:bg-teal-500/10'
                      }`}
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="text-sm font-semibold text-foreground flex items-center gap-1.5 truncate">
                          <BiRadar className="text-teal-600 dark:text-teal-400 shrink-0" />
                          <span className="truncate">仅快扫「{activeSelectedTrack.name}」</span>
                        </span>
                        <span className={`rounded-full px-2 py-0.5 text-[10.5px] font-medium shrink-0 ${
                          effectiveRunMode === 'single'
                            ? 'bg-teal-600 text-white'
                            : 'bg-teal-500/15 text-teal-700 dark:text-teal-300'
                        }`}>
                          {effectiveRunMode === 'single' ? '✓ 当前模式' : '单轨定向'}
                        </span>
                      </div>
                      <p className="mt-1 text-xs text-muted-foreground leading-relaxed">
                        仅按当前选中的求职岗位关键词与城市执行本轮增量快扫，不轮转其他岗位。
                      </p>
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => {
                      setRunMode('monitor')
                      setShowRunMenu(false)
                    }}
                    className={`w-full text-left rounded-xl p-2.5 transition-colors border ${
                      effectiveRunMode === 'monitor'
                        ? 'border-[#00BEBD]/60 bg-[#00BEBD]/10'
                        : 'border-transparent hover:bg-[#00BEBD]/10 hover:border-[#00BEBD]/30'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-sm font-semibold text-foreground flex items-center gap-1.5">
                        <BiRadar className="text-[#00BEBD]" />
                        {activeTrackNames.length > 1 ? `轮转增量快扫（${activeTrackNames.length} 轨）` : '增量快扫'}
                      </span>
                      <span className={`rounded-full px-2 py-0.5 text-[10.5px] font-medium shrink-0 ${
                        effectiveRunMode === 'monitor'
                          ? 'bg-[#00BEBD] text-white'
                          : 'bg-[#00BEBD]/15 text-[#008483] dark:text-[#2dd4bf]'
                      }`}>
                        {effectiveRunMode === 'monitor' ? '✓ 当前模式' : '日常推荐 · 低风控'}
                      </span>
                    </div>
                    <p className="mt-1 text-xs text-muted-foreground leading-relaxed">
                      {activeTrackNames.length > 0 ? `本轮扫描：${activeTrackNames.join('、')} · ` : ''}
                      每词仅抓前 {config.monitorMaxScan ?? 40} 岗{config.monitorPreferLatestSort === 1 ? '（优先尝试切「最新」排序）' : ''}，老岗零点击刷新，详情上限 {config.monitorDetailClickLimit ?? 15}/轮 · {config.monitorDailyDetailLimit ?? 150}/日；遇安全验证立即暂停保护账号。
                    </p>
                  </button>

                  <button
                    type="button"
                    onClick={() => {
                      setRunMode('full')
                      setShowRunMenu(false)
                    }}
                    className={`w-full text-left rounded-xl p-2.5 transition-colors border ${
                      effectiveRunMode === 'full'
                        ? 'border-emerald-500/60 bg-emerald-50/90 dark:bg-emerald-950/40'
                        : 'border-transparent hover:bg-emerald-50/80 dark:hover:bg-emerald-950/35 hover:border-emerald-500/30'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-sm font-semibold text-foreground flex items-center gap-1.5">
                        <BiPlay className="text-emerald-600 dark:text-emerald-400" /> {effectiveAutoGreet ? '全量采集并投递' : '全量深度采集'}{activeTrackNames.length > 1 ? `（${activeTrackNames.length} 轨）` : ''}
                      </span>
                      <span className={`rounded-full px-2 py-0.5 text-[10.5px] font-medium shrink-0 ${
                        effectiveRunMode === 'full'
                          ? 'bg-emerald-600 text-white'
                          : 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                      }`}>
                        {effectiveRunMode === 'full' ? '✓ 当前模式' : '首次建库 / 补全'}
                      </span>
                    </div>
                    <p className="mt-1 text-xs text-muted-foreground leading-relaxed">
                      {activeTrackNames.length > 0 ? `本轮采集：${activeTrackNames.join('、')} · ` : ''}
                      滚动抓取已选岗位全部可加载职位（不受 {config.monitorMaxScan ?? 40} 条上限限制）并全面更新老岗；遇验证最多等待 5 分钟。
                    </p>
                  </button>

                  <div className="flex items-center justify-between pt-1.5 px-2.5 border-t border-slate-100 dark:border-white/10 text-[11px] text-muted-foreground">
                    <span>打招呼开关：{effectiveAutoGreet ? '已开启' : '已关闭（纯采集）'}</span>
                    <button
                      type="button"
                      onClick={handleOpenScheduleConfig}
                      className="text-[#008483] dark:text-[#2dd4bf] hover:underline font-medium"
                    >
                      去配置 →
                    </button>
                  </div>
                </div>,
                document.body
              )}
            </div>
            )
          })()}

          {/* 执行记录与实时日志开关 */}
          <Tooltip content="查看最近扫描执行记录与实时日志">
            <Button
              type="button"
              size="sm"
              variant="outline"
              onClick={() => setHistoryToggleSignal((n) => n + 1)}
              aria-label={missionMeta.recentRunCount > 0 ? `查看执行记录（${missionMeta.recentRunCount} 条）` : "查看执行记录"}
              className="h-9 rounded-xl px-3 text-xs gap-1.5"
            >
              <BiHistory className="text-base text-slate-500 dark:text-slate-400" />
              <span className="hidden sm:inline">记录</span>
              {missionMeta.recentRunCount > 0 && (
                <span className="rounded-full bg-slate-100 dark:bg-white/10 px-1.5 py-0.2 text-[10.5px] tabular-nums text-foreground">
                  {missionMeta.recentRunCount}
                </span>
              )}
            </Button>
          </Tooltip>
        </div>
      </div>

      {/* 按需任务掌控条（独立隔离 SSE + 秒级计时：空闲态 0 占位，仅运行中 / 风控暂停 / 点「记录」时出现） */}
      <BossMissionControlBar
        refreshTrigger={monitorRefreshSeq}
        stopping={stoppingTask}
        fallbackTrackNames={boundTracks.filter((t) => t.enabled).map((t) => t.name)}
        hideIdleBar
        historyToggleSignal={historyToggleSignal}
        onMetaSync={setMissionMeta}
        runningHint={isDelivering}
        onStatusSync={syncMonitorStatus}
        onTaskCompleted={handleTaskCompleted}
        onResumeScan={() => void handleScanNow()}
        onOpenScheduleConfig={handleOpenScheduleConfig}
      />

      {activeView !== 'config' && (
        <TrackFilterBar
          tracks={platformTracks}
          selectedTrackId={selectedTrackId}
          onSelect={setSelectedTrackId}
          activeScanningTrackId={monitorStatus?.activeTrackId ?? null}
          boundTrackIds={boundTracks.filter((t) => t.enabled).map((t) => t.id)}
          onOpenCollectionConfig={() => {
            setActiveView('config')
            if (typeof window !== 'undefined') window.scrollTo({ top: 0, behavior: 'smooth' })
          }}
        />
      )}

      {/* 主视图区：默认优先「数据洞察」，平级切换「岗位列表」与宽幅舒展的「平台配置」 */}
      {activeView === 'charts' && (
        <AnalysisContent
          viewMode="charts"
          selectedTrackId={selectedTrackId}
          filters={sharedFilters}
          onFiltersChange={setSharedFilters}
          onNavigateToJobs={handleNavigateFromChartsToJobs}
          externalRefreshSignal={dataRefreshSeq}
        />
      )}

      {activeView === 'jobs' && (
        <AnalysisContent
          viewMode="jobs"
          selectedTrackId={selectedTrackId}
          filters={sharedFilters}
          onFiltersChange={setSharedFilters}
          onDataMutated={triggerMonitorRefresh}
          externalGradesIntent={jobsGradesIntent}
          externalRefreshSignal={dataRefreshSeq}
          focusJobId={jobsFocusJobId}
          onFocusJobConsumed={() => setJobsFocusJobId(null)}
        />
      )}

      {activeView === 'advisor' && (
        <AiAdvisorPanel
          selectedTrackId={selectedTrackId}
          focusJobId={advisorFocusJobId}
          onFocusConsumed={() => setAdvisorFocusJobId(null)}
          externalRefreshSignal={dataRefreshSeq}
          onNavigateToJobs={() => setActiveView('jobs')}
          onDataMutated={() => {
            triggerMonitorRefresh()
            setDataRefreshSeq((n) => n + 1)
          }}
          onPoolCountSync={setAdvisorPoolMeta}
        />
      )}

      {activeView === 'config' && (
        <div className="space-y-4">
          <PlatformBoundTracksCard
            platform="boss"
            platformLabel="Boss直聘"
            allTracks={platformTracks}
            boundTracks={boundTracks}
            isRunning={isDelivering}
            sticky
            rightSlot={
              <Button
                type="button"
                size="sm"
                onClick={() => handleSave(false)}
                className="h-7 shrink-0 rounded-lg px-3 text-xs font-semibold shadow-sm"
              >
                <BiSave className="mr-1.5 text-sm" /> 保存配置
              </Button>
            }
            onBindingsUpdated={(nextAll, nextBound) => {
              setPlatformTracks(nextAll)
              setBoundTracks(nextBound)
            }}
            onScanSingleTrack={(tid) => void handleScanNow(tid)}
          />

          <div className="space-y-4">
              {/* 卡片 1：定时增量监控（纯开关驱动折叠：关闭即静默收起排期参数） */}
              <Card className={config.monitorEnabled === 1 ? 'border-primary/45' : undefined}>
                <CardHeader className={config.monitorEnabled === 1 || monitorStatus?.pausedByRisk ? 'pb-3' : 'py-4'}>
                  <div className="flex items-center justify-between gap-4">
                    <CardTitle className="flex flex-wrap items-center gap-2 text-base">
                      <BiRadar className={config.monitorEnabled === 1 ? 'text-primary' : 'text-slate-400'} />
                      <span>定时增量监控（雷达采集）</span>
                      <InfoTip
                        maxWidth={340}
                        content="开启后按设定间隔自动巡检最新岗位并推送企微；关闭时仅保留顶部「增量快扫」手动触发，不占后台定时器。"
                      />
                      {monitorStatus?.pausedByRisk ? (
                        <span className="inline-flex items-center gap-1 rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 px-2.5 py-0.5 text-[11px] font-semibold">
                          ⚠ 风控验证暂停
                        </span>
                      ) : monitorStatus?.monitorEnabled && config.monitorEnabled !== 1 ? (
                        <span className="inline-flex items-center rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 px-2.5 py-0.5 text-[11px] font-semibold">
                          待保存关闭（当前仍运行）
                        </span>
                      ) : monitorStatus?.monitorEnabled ? (
                        <span className="inline-flex items-center gap-1.5 rounded-full bg-primary/12 text-primary px-2.5 py-0.5 text-[11px] font-semibold">
                          <span className="h-1.5 w-1.5 rounded-full bg-primary animate-pulse" />
                          运行待命中
                          {monitorStatus.nextScanAt
                            ? ` · 下次 ${monitorStatus.nextScanAt.slice(11, 16)}${countdownText ? `（${countdownText}）` : ''}`
                            : ''}
                        </span>
                      ) : config.monitorEnabled === 1 ? (
                        <span className="inline-flex items-center rounded-full bg-primary/10 text-primary px-2.5 py-0.5 text-[11px] font-medium">
                          待保存生效
                        </span>
                      ) : (
                        <span className="inline-flex items-center rounded-full bg-slate-100 dark:bg-white/10 text-muted-foreground px-2.5 py-0.5 text-[11px] font-medium">
                          已关闭 · 仅手动快扫
                        </span>
                      )}
                    </CardTitle>
                    <Switch
                      id="monitorEnabled"
                      checked={config.monitorEnabled === 1}
                      onCheckedChange={(checked) =>
                        setConfig(prev => ({ ...prev, monitorEnabled: checked ? 1 : 0 }))
                      }
                      aria-label="定时自动刷新监控"
                    />
                  </div>
                </CardHeader>
                {(config.monitorEnabled === 1 || monitorStatus?.pausedByRisk) && (
                  <CardContent className="space-y-4">
                    {monitorStatus?.pausedByRisk && (
                      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-amber-500/40 bg-amber-500/10 px-3.5 py-2.5 text-xs text-amber-800 dark:text-amber-300">
                        <span>
                          ⚠️ {monitorStatus.pauseReason || '监控已因风控验证自动暂停，请在 Chrome 完成滑块后恢复。'}
                        </span>
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          onClick={() => void handleScanNow()}
                          className="h-7 px-2.5 text-xs border-amber-500/50 text-amber-800 dark:text-amber-200 hover:bg-amber-500/20"
                        >
                          完成验证 · 立即恢复扫描
                        </Button>
                      </div>
                    )}

                    {config.monitorEnabled === 1 && (
                      <>
                        {/* 排期状态条（手动立即快扫统一收口至顶部栏「增量快扫」按钮） */}
                        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-primary/25 bg-primary/[0.06] dark:bg-primary/10 px-3.5 py-2.5 text-xs">
                          <div className="flex flex-wrap items-center gap-x-3 gap-y-1 text-slate-700 dark:text-slate-200">
                            {monitorStatus?.monitorEnabled ? (
                              <>
                                <span>允许时段：<strong className="text-foreground">{monitorStatus.activeHours || config.monitorActiveHours || '09:00-21:00'}</strong></span>
                                <span className="opacity-40">·</span>
                                <span>上次扫描：<strong className="text-foreground">{monitorStatus.lastScanAt ? monitorStatus.lastScanAt.slice(11, 16) : '暂无'}</strong></span>
                                {monitorStatus.lastRun && (
                                  <span className="text-muted-foreground tabular-nums">
                                    （扫 {monitorStatus.lastRun.scannedCount} / 新 {monitorStatus.lastRun.newJobCount}）
                                  </span>
                                )}
                                <span className="opacity-40">·</span>
                                <span className="text-primary font-semibold">
                                  下次预计：{monitorStatus.nextScanAt ? `${monitorStatus.nextScanAt.slice(11, 16)}${countdownText ? `（${countdownText}）` : ''}` : '即将排期'}
                                </span>
                              </>
                            ) : (
                              <span className="text-primary">
                                已开启定时开关，点击上方「保存配置」后约 15 秒自动启动首轮定时巡检。
                              </span>
                            )}
                          </div>
                        </div>

                        {/* 定时排期核心参数 */}
                        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
                          <div className="space-y-1.5">
                            <div className="flex h-5 items-center gap-1.5">
                              <Label htmlFor="monitorIntervalMinutes">刷新间隔（分钟）</Label>
                              <InfoTip content="最低 10 分钟，自动加 ±15% 随机抖动以降低风控概率。" />
                            </div>
                            <Input
                              id="monitorIntervalMinutes"
                              type="number"
                              min={10}
                              value={config.monitorIntervalMinutes ?? 30}
                              onChange={e => setConfig(prev => ({ ...prev, monitorIntervalMinutes: Math.max(10, Number(e.target.value) || 10) }))}
                            />
                          </div>
                          <div className="space-y-1.5">
                            <div className="flex h-5 items-center gap-1.5">
                              <Label htmlFor="monitorActiveHours">允许运行时段</Label>
                              <InfoTip content="格式 HH:mm-HH:mm，非此时段自动静默不扫描。" />
                            </div>
                            <Input
                              id="monitorActiveHours"
                              value={config.monitorActiveHours ?? '09:00-21:00'}
                              onChange={e => setConfig(prev => ({ ...prev, monitorActiveHours: e.target.value }))}
                              placeholder="09:00-21:00"
                            />
                          </div>
                        </div>
                      </>
                    )}
                  </CardContent>
                )}
              </Card>

              {/* 卡片 2：采集策略与风控预算（常驻独立区，手动快扫与定时监控共用，不随定时开关跳位） */}
              <Card>
                <CardHeader className="pb-3">
                  <CardTitle className="flex flex-wrap items-center gap-2 text-base">
                    <BiSlider className="text-primary" />
                    <span>采集策略与风控预算</span>
                    <InfoTip
                      maxWidth={340}
                      content="以下扫描深度、排序偏好与详情页点击预算由顶部手动「增量快扫」与「定时增量监控」共同遵守，无论定时开关是否开启均可随时调整。"
                    />
                    <span className="inline-flex items-center rounded-full bg-slate-100 dark:bg-white/10 text-muted-foreground px-2.5 py-0.5 text-[11px] font-medium">
                      快扫与定时共用
                    </span>
                  </CardTitle>
                </CardHeader>
                <CardContent className="space-y-3.5">
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    <div className="rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] px-3.5 py-2.5 flex items-center justify-between gap-3">
                      <div className="inline-flex items-center gap-1.5 min-w-0">
                        <Label htmlFor="monitorMaxScan" className="text-xs font-medium whitespace-nowrap">
                          单轮每词扫描上限
                        </Label>
                        <InfoTip content="按「抓取筛选」里的每个关键词逐词最多扫 N 岗；老岗走 0 点击刷新，调高至 80~150 可覆盖更深列表。" />
                      </div>
                      <Input
                        id="monitorMaxScan"
                        type="number"
                        min={5}
                        value={config.monitorMaxScan ?? 40}
                        onChange={e => setConfig(prev => ({ ...prev, monitorMaxScan: Math.max(5, Number(e.target.value) || 5) }))}
                        className="h-8 w-24 text-right tabular-nums"
                      />
                    </div>

                    <div className="rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] px-3.5 py-2.5 flex items-center justify-between gap-3">
                      <div className="inline-flex items-center gap-1.5 min-w-0">
                        <Label htmlFor="monitorPreferLatestSort" className="text-xs font-medium cursor-pointer">
                          优先尝试切换「最新」排序（兼容回退）
                        </Label>
                        <InfoTip
                          maxWidth={340}
                          content="开启后，增量快扫与定时监控进入搜索列表页时优先尝试点击 Boss 网页「最新」排序控件；若当前账号或网页版本不提供该入口，将自动平滑回退默认推荐排序并在实时日志提示。"
                        />
                      </div>
                      <Switch
                        id="monitorPreferLatestSort"
                        checked={config.monitorPreferLatestSort === 1}
                        onCheckedChange={(checked) =>
                          setConfig((prev) => ({
                            ...prev,
                            monitorPreferLatestSort: checked ? 1 : 0,
                          }))
                        }
                        aria-label="优先尝试切换最新排序"
                      />
                    </div>
                  </div>

                  {/* 统一折叠区：低风控复扫预算与老岗抽检策略 */}
                  <CollapsibleSection
                    open={showMonitorAdvanced}
                    onOpenChange={setShowMonitorAdvanced}
                    variant="nested"
                    icon={<BiSlider className="text-sm" />}
                    title="低风控复扫预算与老岗抽检策略"
                    summary={`单轮 ${config.monitorDetailClickLimit ?? 15} · 每日 ${monitorStatus?.todayDetailFetchCount ?? 0}/${config.monitorDailyDetailLimit ?? 150} · 冷却 ${config.monitorDetailCooldownHours ?? 24}h · 抽检 ${selectedRescanGrades.length > 0 ? selectedRescanGrades.join('/') : '关'}`}
                    expandLabel="展开预算"
                    collapseLabel="收起"
                  >
                    <div className="grid grid-cols-1 gap-4 sm:grid-cols-3">
                      <div className="space-y-1.5">
                        <div className="flex h-5 items-center gap-1.5">
                          <Label htmlFor="monitorDetailClickLimit" className="text-xs font-medium">
                            单轮详情点击上限
                          </Label>
                          <InfoTip
                            maxWidth={320}
                            content="整轮扫描所有关键词共享的详情页点开次数上限（老岗 0 点击刷新不耗额度；超额纯新岗自动记断点顺延到下一轮）。触发滑块风控后 24 小时内自动减半降速，日常建议 15~40。"
                          />
                        </div>
                        <Input
                          id="monitorDetailClickLimit"
                          type="number"
                          min={1}
                          value={config.monitorDetailClickLimit ?? 15}
                          onChange={(e) =>
                            setConfig((prev) => ({
                              ...prev,
                              monitorDetailClickLimit: Math.max(1, Number(e.target.value) || 1),
                            }))
                          }
                        />
                      </div>

                      <div className="space-y-1.5">
                        <div className="flex h-5 items-center justify-between gap-2">
                          <div className="inline-flex items-center gap-1.5">
                            <Label htmlFor="monitorDailyDetailLimit" className="text-xs font-medium">
                              每日详情点击上限
                            </Label>
                            <InfoTip
                              maxWidth={320}
                              content="当日所有监控/快扫轮次共享的详情点击总预算（持久化记入本地数据库，重启不重置）。建议 150~300，过高易增加 Boss 滑块验证频率。"
                            />
                          </div>
                          <span className="text-[11px] text-muted-foreground tabular-nums">
                            今日已用 <strong className="text-foreground">{monitorStatus?.todayDetailFetchCount ?? 0}</strong>
                          </span>
                        </div>
                        <Input
                          id="monitorDailyDetailLimit"
                          type="number"
                          min={1}
                          value={config.monitorDailyDetailLimit ?? 150}
                          onChange={(e) =>
                            setConfig((prev) => ({
                              ...prev,
                              monitorDailyDetailLimit: Math.max(1, Number(e.target.value) || 1),
                            }))
                          }
                        />
                      </div>

                      <div className="space-y-1.5">
                        <div className="flex h-5 items-center gap-1.5">
                          <Label htmlFor="monitorDetailCooldownHours" className="text-xs font-medium">
                            老岗复查冷却（小时）
                          </Label>
                          <InfoTip
                            maxWidth={320}
                            content="已入库且命中下方抽检评级的老岗，距上次点详情满 N 小时后允许在预算内抽检一次详情（用于捕获 JD 改写与 HR 活跃度变化）；薪资/经验/学历变动与停招重开不受冷却限制。"
                          />
                        </div>
                        <Input
                          id="monitorDetailCooldownHours"
                          type="number"
                          min={1}
                          value={config.monitorDetailCooldownHours ?? 24}
                          onChange={(e) =>
                            setConfig((prev) => ({
                              ...prev,
                              monitorDetailCooldownHours: Math.max(1, Number(e.target.value) || 1),
                            }))
                          }
                        />
                      </div>
                    </div>

                    <div className="space-y-2 pt-1 border-t border-slate-200/70 dark:border-white/10">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div className="inline-flex items-center gap-1.5">
                          <Label className="text-xs font-medium">冷却到期后允许抽检详情的老岗评级</Label>
                          <InfoTip
                            maxWidth={340}
                            content="决定哪些评级的未投递老岗在冷却到期后会被抽检详情以追踪 JD 改写与 HR 活跃变化。默认仅 S/A；全不选则关闭周期抽检（纯新岗、薪资/经验/学历变动岗与停招重开岗仍不受影响）。"
                          />
                        </div>
                        <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
                          <button
                            type="button"
                            onClick={() => setConfig((prev) => ({ ...prev, monitorRescanGrades: 'S,A' }))}
                            className="rounded-md px-2 py-0.5 text-muted-foreground hover:text-foreground hover:bg-slate-200/60 dark:hover:bg-white/10 transition-colors"
                          >
                            默认 S/A
                          </button>
                          <button
                            type="button"
                            onClick={() => setConfig((prev) => ({ ...prev, monitorRescanGrades: 'S,A,B' }))}
                            className="rounded-md px-2 py-0.5 text-muted-foreground hover:text-foreground hover:bg-slate-200/60 dark:hover:bg-white/10 transition-colors"
                          >
                            扩至 S/A/B
                          </button>
                          <button
                            type="button"
                            onClick={() => setConfig((prev) => ({ ...prev, monitorRescanGrades: 'NONE' }))}
                            className="rounded-md px-2 py-0.5 text-muted-foreground hover:text-foreground hover:bg-slate-200/60 dark:hover:bg-white/10 transition-colors"
                          >
                            关闭抽检
                          </button>
                        </div>
                      </div>

                      <div className="flex flex-wrap items-center gap-2">
                        {RESCAN_GRADE_OPTIONS.map((grade) => {
                          const active = selectedRescanGrades.includes(grade)
                          return (
                            <button
                              key={grade}
                              type="button"
                              aria-pressed={active}
                              onClick={() => toggleRescanGrade(grade)}
                              className={`inline-flex items-center gap-1.5 rounded-lg border px-3 py-1 text-xs font-semibold transition-all cursor-pointer ${
                                active
                                  ? 'border-primary bg-primary/12 text-primary shadow-sm'
                                  : 'border-slate-200 dark:border-white/15 bg-white dark:bg-[#171d29] text-muted-foreground hover:border-slate-300 dark:hover:border-white/25'
                              }`}
                            >
                              <span>{grade} 级</span>
                              {active && <span className="text-[10px]">✓</span>}
                            </button>
                          )
                        })}
                        {selectedRescanGrades.length === 0 && (
                          <span className="text-[11px] text-muted-foreground">
                            已关闭老岗周期抽检（仅抓取纯新岗与列表条件变动岗）
                          </span>
                        )}
                      </div>
                    </div>

                    {highDetailBudgetRisk && (
                      <div className="rounded-lg border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-[11.5px] text-amber-800 dark:text-amber-300 leading-relaxed">
                        ⚠️ 当前详情点击预算偏高（建议单轮 ≤ 40、每日 ≤ 300）：短时间高频点开岗位详情容易触发 Boss 滑块安全验证；若触发风控，系统会自动暂停并在 24 小时内将单轮预算减半保护。
                      </div>
                    )}
                  </CollapsibleSection>
                </CardContent>
              </Card>

              {/* 卡片 3：无人值守自动批量打招呼（高敏外发开关独立隔离区） */}
              <Card className={config.autoGreet === 1 ? 'border-amber-400/70 dark:border-amber-500/40' : undefined}>
                <CardHeader className={config.autoGreet === 1 ? 'pb-3' : 'py-4'}>
                  <div className="flex items-center justify-between gap-4">
                    <CardTitle className="flex flex-wrap items-center gap-2 text-base">
                      <Send className={`h-4 w-4 shrink-0 ${config.autoGreet === 1 ? 'text-amber-600 dark:text-amber-400' : 'text-slate-400'}`} />
                      <span>自动批量打招呼</span>
                      <InfoTip
                        maxWidth={340}
                        content="仅控制「增量快扫 / 定时监控 / 全量采集」期间是否自动向 HR 发消息；关闭时为纯采集安全模式（0 LLM 消耗、绝不主动发信），手动点「打招呼」仍会先弹确认框。"
                      />
                      {config.autoGreet === 1 ? (
                        <span className="inline-flex items-center rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 px-2.5 py-0.5 text-[11px] font-semibold">
                          已开启 · 今日 {monitorStatus?.todayDeliveredCount ?? 0} / {config.dailyGreetLimit ?? 30}
                        </span>
                      ) : (
                        <span className="inline-flex items-center rounded-full bg-emerald-500/12 text-emerald-700 dark:text-emerald-300 px-2.5 py-0.5 text-[11px] font-medium">
                          纯采集安全模式（推荐）
                        </span>
                      )}
                    </CardTitle>
                    <Switch
                      id="autoGreet"
                      tone="caution"
                      checked={config.autoGreet === 1}
                      onCheckedChange={(checked) =>
                        setConfig(prev => ({ ...prev, autoGreet: checked ? 1 : 0 }))
                      }
                      aria-label="自动批量打招呼开关"
                    />
                  </div>
                </CardHeader>
                {config.autoGreet === 1 && (
                <CardContent className="space-y-4">
                  <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
                    <div className="space-y-1.5 rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-4">
                      <div className="flex h-5 items-center justify-between gap-2">
                        <div className="inline-flex items-center gap-1.5">
                          <Label htmlFor="dailyGreetLimit">每日自动打招呼上限</Label>
                          <InfoTip content="达到上限后自动退回纯采集推送，防止触发账号风控。" />
                        </div>
                        <span className="text-[11px] text-muted-foreground tabular-nums">
                          今日已发 <strong className="text-foreground">{monitorStatus?.todayDeliveredCount ?? 0}</strong> 次
                        </span>
                      </div>
                      <Input
                        id="dailyGreetLimit"
                        type="number"
                        min={1}
                        value={config.dailyGreetLimit ?? 30}
                        onChange={e => setConfig(prev => ({ ...prev, dailyGreetLimit: Math.max(1, Number(e.target.value) || 1) }))}
                      />
                    </div>

                    <div className="rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-4 flex items-center justify-between gap-3">
                      <div className="inline-flex items-center gap-1.5">
                        <Label htmlFor="allowRepeatChat" className="text-sm font-medium cursor-pointer">
                          允许向已沟通 Boss 再次发消息
                        </Label>
                        <InfoTip content="开启后遇到「继续沟通」会从下方话术库随机发一条；关闭时自动跳过防打扰。" />
                      </div>
                      <Switch
                        id="allowRepeatChat"
                        checked={config.allowRepeatChat === 1}
                        onCheckedChange={(checked) =>
                          setConfig(prev => ({ ...prev, allowRepeatChat: checked ? 1 : 0 }))
                        }
                        aria-label="向已沟通 Boss 再次发送消息"
                      />
                    </div>
                  </div>

                  {config.allowRepeatChat === 1 && (
                    <div className="space-y-1.5 rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-4">
                      <div className="flex h-5 items-center gap-1.5">
                        <Label htmlFor="repeatChatMessages" className="text-xs font-medium">
                          重复沟通消息话术库
                        </Label>
                        <InfoTip content="每行一条，遇到「继续沟通」时随机选取发送。" />
                      </div>
                      <textarea
                        id="repeatChatMessages"
                        rows={4}
                        value={config.repeatChatMessages ?? ''}
                        onChange={event => setConfig(prev => ({ ...prev, repeatChatMessages: event.target.value }))}
                        placeholder="每行填写一条二次跟进消息"
                        className="flex w-full rounded-xl border border-[#cbd5e1] dark:border-white/[0.16] bg-white dark:bg-[#0d111a] px-3.5 py-2.5 text-sm leading-6 text-foreground placeholder:text-slate-400 dark:placeholder:text-slate-500 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500/25 focus-visible:border-blue-500/70"
                      />
                    </div>
                  )}
                </CardContent>
                )}
              </Card>

              {/* 卡片 4：打招呼底稿与图片简历 */}
              <Card>
                <CardHeader className="pb-3">
                  <CardTitle className="flex items-center gap-2 text-base">
                    <BiImage className="text-primary" />
                    <span>打招呼底稿与选用简历</span>
                    <InfoTip content="手动点「打招呼」确认框与自动投递共用此默认底稿及选用简历模板；所有简历上传、PDF 一键转图与多版本管理统一在「简历中心」维护。" />
                  </CardTitle>
                </CardHeader>
                <CardContent className="space-y-4">
                  {/* 紧凑单行全局 AI 状态条 */}
                  {config.enableAi === 1 ? (
                    <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-violet-300/80 dark:border-violet-500/35 bg-violet-50/90 dark:bg-violet-950/25 px-3.5 py-2 text-xs text-violet-950 dark:text-violet-200">
                      <div className="flex items-center gap-1.5 font-semibold">
                        <span className="h-2 w-2 rounded-full bg-violet-500" />
                        <span>全局 AI 自动改写已开启（下方文本作参考/兜底底稿）</span>
                        <InfoTip
                          maxWidth={340}
                          content="自动投递时，下方文本作为参考底稿交由全局 AI 按岗位 JD 定制改写（AI 异常时兜底）；手动点「打招呼」时会先弹确认框，支持一键 AI 现场生成或手动微调。"
                        />
                      </div>
                      <Link href="/env-config?tab=ai-policy" className="shrink-0">
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          className="h-7 rounded-lg border-violet-400/60 bg-white dark:bg-[#171d29] text-violet-700 dark:text-violet-300 hover:bg-violet-100/70 dark:hover:bg-violet-900/40 text-xs font-medium"
                        >
                          查看 / 测试 AI 模板 →
                        </Button>
                      </Link>
                    </div>
                  ) : (
                    <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[#d7e0ec] dark:border-white/15 bg-[#f8fafc] dark:bg-white/[0.03] px-3.5 py-2 text-xs text-slate-700 dark:text-slate-300">
                      <div className="flex items-center gap-1.5 font-medium text-foreground">
                        <span>当前使用固定底稿发送（全局 AI 自动改写未开启）</span>
                        <InfoTip content="自动投递将直接原样发送下方底稿；手动点「打招呼」确认框内仍可随时按需点击「AI 现场生成一句」。" />
                      </div>
                      <Link href="/env-config?tab=ai-policy" className="shrink-0">
                        <Button type="button" size="sm" variant="outline" className="h-7 rounded-lg text-xs">
                          去开启全局 AI →
                        </Button>
                      </Link>
                    </div>
                  )}

                  <div className="space-y-1.5 rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-4">
                    <div className="flex h-5 items-center gap-1.5">
                      <Label htmlFor="sayHi" className="text-sm font-medium">
                        默认打招呼语
                      </Label>
                      <InfoTip content="作为 AI 改写参考底稿；未开启 AI 或接口异常时作兜底话术直接发送。" />
                    </div>
                    <textarea
                      id="sayHi"
                      rows={3}
                      value={config.sayHi ?? ''}
                      onChange={event => setConfig(prev => ({ ...prev, sayHi: event.target.value }))}
                      placeholder="请输入你的自我介绍和求职意向"
                      className="flex w-full rounded-xl border border-[#cbd5e1] dark:border-white/[0.16] bg-white dark:bg-[#0d111a] px-3.5 py-2.5 text-sm leading-6 text-foreground placeholder:text-slate-400 dark:placeholder:text-slate-500 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500/25 focus-visible:border-blue-500/70 privacy-mask-strong"
                    />
                  </div>

                  <div className="grid gap-4 rounded-xl border border-[#d7e0ec]/80 dark:border-white/10 bg-[#f8fafc] dark:bg-white/[0.03] p-4 md:grid-cols-[minmax(0,1fr)_220px]">
                    <div className="space-y-3.5">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <div className="inline-flex items-center gap-1.5">
                          <FileText className="h-4 w-4 text-teal-600 dark:text-teal-400" />
                          <Label htmlFor="bossDefaultResume" className="text-sm font-medium">
                            Boss 选用简历模板
                          </Label>
                          <InfoTip
                            maxWidth={340}
                            content="统一从「简历中心」选择该平台默认使用的简历版本（自动投递与 AI 打招呼共用其画像、打招呼简介与配套图片简历；手动单岗投递时仍可在确认框内临时切换版本）。"
                          />
                        </div>
                        <Link href="/resumes" className="shrink-0">
                          <Button type="button" size="sm" variant="outline" className="h-7 rounded-lg text-xs">
                            管理简历中心 →
                          </Button>
                        </Link>
                      </div>

                      <div className="space-y-1.5">
                        <Select
                          id="bossDefaultResume"
                          value={config.defaultResumeId ? String(config.defaultResumeId) : ''}
                          onChange={(e) => {
                            const raw = e.target.value
                            const nextId = raw ? Number(raw) : null
                            setDraftResumePreview(null)
                            setConfig((prev) => ({
                              ...prev,
                              defaultResumeId: nextId,
                            }))
                          }}
                          className="h-9 text-xs privacy-mask-strong"
                        >
                          <option value="">
                            自动跟随「简历中心」全局默认
                          </option>
                          {bossResumes.map((r) => (
                            <option key={r.id} value={String(r.id)}>
                              {r.title || r.fileName}（{r.fileExt.toUpperCase()}
                              {r.active ? ' · 全局默认' : ''}）
                            </option>
                          ))}
                        </Select>
                        <p className="text-[11px] text-muted-foreground">
                          选择不同版本会独立隔离其打招呼简介与图片简历，保存配置后对自动投递生效。
                        </p>
                      </div>

                      <div className="flex flex-wrap items-center justify-between gap-3 border-t border-border/60 pt-3">
                        <div className="space-y-0.5">
                          <div className="inline-flex items-center gap-1.5">
                            <Label htmlFor="sendImgResume" className="text-sm font-medium">
                              自动发送配套图片简历
                            </Label>
                            <InfoTip
                              maxWidth={320}
                              content="开启后作为默认选项：打招呼成功后自动补发当前选用简历的配套图片（手动确认框内也可单次临时勾选或取消）。"
                            />
                          </div>
                          {effectiveResume ? (
                            <p className="text-xs text-muted-foreground privacy-mask-strong">
                              {resumeSourceLabel}：{effectiveResume.title || '历史简历'}
                              {imageSize != null ? `（${formatFileSize(imageSize)}）` : ''}
                            </p>
                          ) : previewingDraft ? (
                            <p className="text-xs text-muted-foreground" role="status">
                              {draftPreview?.error || '正在解析所选简历…'}
                            </p>
                          ) : null}
                          {effectiveResume && !effectiveResume.hasImage && (
                            <p className="text-xs text-amber-600 dark:text-amber-400">
                              {bossResumes.length === 0 ? (
                                <>
                                  尚未上传简历，请先{' '}
                                  <Link href="/resumes" className="underline underline-offset-2 font-medium hover:text-amber-700">
                                    前往简历中心上传 →
                                  </Link>
                                </>
                              ) : (
                                <>
                                  当前版本尚未配置图片简历，可{' '}
                                  <Link href="/resumes" className="underline underline-offset-2 font-medium hover:text-amber-700">
                                    在简历中心一键从 PDF 生成或上传 →
                                  </Link>
                                </>
                              )}
                            </p>
                          )}
                        </div>
                        <Switch
                          id="sendImgResume"
                          disabled={!resumePreviewUrl}
                          checked={!!resumePreviewUrl && config.sendImgResume === 1}
                          onCheckedChange={(checked) =>
                            setConfig(prev => ({ ...prev, sendImgResume: checked ? 1 : 0 }))
                          }
                          aria-label="自动发送配套图片简历"
                        />
                      </div>
                    </div>
                    <div className="flex min-h-32 items-center justify-center overflow-hidden rounded-xl border border-[#d7e0ec] dark:border-white/10 bg-white dark:bg-[#0d111a]">
                      {resumePreviewUrl ? (
                        <button
                          type="button"
                          onClick={() => setShowResumePreview(true)}
                          className="group relative flex h-full w-full cursor-zoom-in items-center justify-center focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary focus-visible:ring-inset"
                          aria-label="放大查看图片简历"
                          title="点击查看大图"
                        >
                          <Image
                            src={resumePreviewUrl}
                            alt="图片简历预览"
                            width={220}
                            height={224}
                            unoptimized
                            className="max-h-44 w-full object-contain privacy-mask-strong"
                          />
                          <span className="absolute inset-x-0 bottom-0 flex items-center justify-center gap-1 bg-black/60 py-1 text-xs text-white opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100">
                            <BiZoomIn className="text-base" /> 点击查看大图
                          </span>
                        </button>
                      ) : (
                        <div className="px-4 text-center text-xs text-muted-foreground space-y-1">
                          <div>{previewingDraft && !draftPreview ? '正在解析简历…' : effectiveResume ? '当前版本未配图' : '简历预览不可用'}</div>
                          <Link href="/resumes" className="inline-block text-[11px] text-teal-600 dark:text-teal-400 hover:underline">
                            去简历中心配置 →
                          </Link>
                        </div>
                      )}
                    </div>
                  </div>
                </CardContent>
              </Card>
            </div>
        </div>
      )}

      {/* 图片简历大图预览 */}
      {showResumePreview && resumePreviewUrl && createPortal(
        <div
          className="fixed inset-0 z-[100] overflow-auto bg-black/85 p-4 backdrop-blur-sm sm:p-8"
          role="dialog"
          aria-modal="true"
          aria-label="图片简历大图预览"
          onMouseDown={(event) => {
            if (event.target === event.currentTarget) setShowResumePreview(false)
          }}
        >
          <button
            type="button"
            onClick={() => setShowResumePreview(false)}
            className="fixed right-4 top-4 z-[101] inline-flex h-12 w-12 items-center justify-center rounded-full border-2 border-white bg-white text-3xl text-gray-900 shadow-[0_4px_20px_rgba(0,0,0,0.65)] transition duration-200 hover:border-red-500 hover:bg-red-500 hover:text-white hover:scale-105 focus-visible:outline-none focus-visible:ring-4 focus-visible:ring-white/70 sm:right-6 sm:top-6"
            aria-label="关闭大图预览"
            title="关闭（Esc）"
          >
            <BiX />
          </button>
          <div className="flex min-h-full items-start justify-center py-10">
            <Image
              src={resumePreviewUrl}
              alt="图片简历大图"
              width={1400}
              height={2000}
              unoptimized
              priority
              className="h-auto w-[94vw] max-w-[1200px] rounded-md bg-white shadow-2xl privacy-mask-strong"
              onMouseDown={(event) => event.stopPropagation()}
            />
          </div>
        </div>,
        document.body
      )}

      {/* 统计卡片已移除 */}
      {/* 退出确认弹框 */}
      {showLogoutDialog && (
        <div className="fixed inset-0 z-[90] flex items-center justify-center bg-black/45 backdrop-blur-[1px]">
          <div className="bg-white dark:bg-[#171d29] rounded-2xl shadow-2xl w-[92%] max-w-sm border border-[#d7e0ec] dark:border-white/[0.12] animate-in fade-in zoom-in-95">
            <Card className="border-0 shadow-none">
              <CardHeader className="pb-2">
                <CardTitle className="text-lg flex items-center gap-2">
                  <BiLogOut className="text-red-500" />
                  确认退出登录
                </CardTitle>
              </CardHeader>
              <CardContent className="pt-0">
                <p className="text-sm text-muted-foreground mb-4">退出后将清除Cookie并切换为未登录状态。</p>
                <div className="flex justify-end gap-2">
                  <Button
                    variant="ghost"
                    onClick={() => setShowLogoutDialog(false)}
                    className="rounded-xl px-4"
                  >
                    取消
                  </Button>
                  <Button
                    onClick={async () => {
                      await triggerLogout()
                      setShowLogoutDialog(false)
                    }}
                    className="rounded-xl bg-rose-500 hover:bg-rose-600 text-white px-4"
                  >
                    确认退出
                  </Button>
                </div>
              </CardContent>
            </Card>
          </div>
        </div>
      )}

      {/* 退出登录结果弹框 */}
      {showLogoutResultDialog && logoutResult && (
        <div className="fixed inset-0 z-[90] flex items-center justify-center bg-black/35 backdrop-blur-[1px]" role="dialog" aria-modal="true">
          <div className="bg-white dark:bg-[#171d29] rounded-2xl shadow-2xl w-[92%] max-w-sm border border-[#d7e0ec] dark:border-white/[0.12] animate-in fade-in zoom-in-95">
            <Card className="border-0 shadow-none">
              <CardHeader className="pb-2">
                <CardTitle className="text-lg flex items-center gap-2">
                  <BiLogOut className={logoutResult.success ? 'text-green-500' : 'text-red-500'} />
                  {logoutResult.success ? '退出登录成功' : '退出登录失败'}
                </CardTitle>
              </CardHeader>
              <CardContent className="pt-0">
                <p className="text-sm text-muted-foreground mb-4">{logoutResult.message}</p>
                <div className="flex justify-end gap-2">
                  <Button
                    onClick={() => setShowLogoutResultDialog(false)}
                    className={`rounded-xl px-4 ${logoutResult.success ? 'bg-emerald-600 hover:bg-emerald-700 text-white' : 'bg-rose-500 hover:bg-rose-600 text-white'}`}
                  >
                    知道了
                  </Button>
                </div>
              </CardContent>
            </Card>
          </div>
        </div>
      )}

      {/* 保存结果弹框 */}
      {showSaveDialog && saveResult && (
        <div className="fixed inset-0 z-[90] flex items-center justify-center bg-black/35 backdrop-blur-[1px]" role="dialog" aria-modal="true">
          <div className="bg-white dark:bg-[#171d29] rounded-2xl shadow-2xl w-[92%] max-w-sm border border-[#d7e0ec] dark:border-white/[0.12] animate-in fade-in zoom-in-95">
            <Card className="border-0 shadow-none">
              <CardHeader className="pb-2">
                <CardTitle className="text-lg flex items-center gap-2">
                  <BiSave className={saveResult.success ? 'text-green-500' : 'text-red-500'} />
                  {saveResult.title ?? (saveResult.success ? '保存成功' : '保存失败')}
                </CardTitle>
              </CardHeader>
              <CardContent className="pt-0">
                <p className="text-sm text-muted-foreground mb-4">{saveResult.message}</p>
                <div className="flex justify-end gap-2">
                  <Button
                    onClick={() => setShowSaveDialog(false)}
                    className={`rounded-xl px-4 ${saveResult.success ? 'bg-emerald-600 hover:bg-emerald-700 text-white' : 'bg-rose-500 hover:bg-rose-600 text-white'}`}
                  >
                    知道了
                  </Button>
                </div>
              </CardContent>
            </Card>
          </div>
        </div>
      )}
    </div>
  )
}

// 多选下拉组件（简单版），按代码选择并显示名称
function MultiSelect({
  options,
  selected,
  onChange,
  placeholder,
  onClose,
  className,
}: {
  options: BossOption[]
  selected: string[]
  onChange: (v: string[]) => void
  placeholder?: string
  onClose?: () => void
  className?: string
}) {
  const [open, setOpen] = useState(false)
  const [mounted, setMounted] = useState(false)
  const wrapperRef = useRef<HTMLDivElement>(null)
  const buttonRef = useRef<HTMLButtonElement>(null)
  const dropdownRef = useRef<HTMLDivElement>(null)
  const [dropdownPosition, setDropdownPosition] = useState({ top: 0, left: 0, width: 0 })

  // 确保组件已挂载（解决 SSR 问题）
  useEffect(() => {
    setMounted(true)
  }, [])

  // 计算下拉框位置
  const updatePosition = useCallback(() => {
    if (buttonRef.current) {
      const rect = buttonRef.current.getBoundingClientRect()
      setDropdownPosition({
        top: rect.bottom + 8,
        left: rect.left,
        width: rect.width,
      })
    }
  }, [])

  // 打开时计算位置
  useEffect(() => {
    if (open) {
      updatePosition()
      // 监听滚动和窗口大小变化，更新位置
      const handleUpdate = () => updatePosition()
      window.addEventListener('scroll', handleUpdate, true)
      window.addEventListener('resize', handleUpdate)
      return () => {
        window.removeEventListener('scroll', handleUpdate, true)
        window.removeEventListener('resize', handleUpdate)
      }
    }
  }, [open, updatePosition])

  // 点击组件外部或焦点移出时关闭下拉
  useEffect(() => {
    const handleOutsideClick = (e: MouseEvent) => {
      if (!open) return
      const target = e.target as Node
      // 检查点击是否在按钮或下拉框内
      const clickedButton = wrapperRef.current?.contains(target)
      const clickedDropdown = dropdownRef.current?.contains(target)

      console.log('[MultiSelect] 外部点击检测', {
        clickedButton,
        clickedDropdown,
        targetElement: (target as HTMLElement)?.tagName,
        targetClass: (target as HTMLElement)?.className
      })

      if (!clickedButton && !clickedDropdown) {
        console.log('[MultiSelect] 检测到外部点击，关闭下拉框')
        setOpen(false)
        onClose?.()
      } else {
        console.log('[MultiSelect] 点击在组件内部，保持打开')
      }
    }
    const handleEscape = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        console.log('[MultiSelect] ESC 键关闭')
        setOpen(false)
        onClose?.()
      }
    }

    if (open) {
      console.log('[MultiSelect] 下拉框打开，注册监听器')
      // 使用 setTimeout 确保 DOM 已更新
      setTimeout(() => {
        document.addEventListener('mousedown', handleOutsideClick)
        document.addEventListener('keydown', handleEscape)
      }, 0)
    }

    return () => {
      if (open) {
        console.log('[MultiSelect] 移除监听器')
      }
      document.removeEventListener('mousedown', handleOutsideClick)
      document.removeEventListener('keydown', handleEscape)
    }
  }, [open, onClose])

  const toggle = (code: string) => {
    console.log('[MultiSelect] toggle 被调用', { code, currentSelected: selected })
    if (selected.includes(code)) {
      const newSelected = selected.filter((c) => c !== code)
      console.log('[MultiSelect] 取消选择，新值:', newSelected)
      onChange(newSelected)
    } else {
      const newSelected = [...selected, code]
      console.log('[MultiSelect] 添加选择，新值:', newSelected)
      onChange(newSelected)
    }
  }

  const selectedNames = options
    .filter((o) => selected.includes(o.code))
    .map((o) => o.name)

  return (
    <div className="relative" ref={wrapperRef}>
      <button
        ref={buttonRef}
        type="button"
        onClick={() => { const next = !open; setOpen(next); if (!next) onClose?.() }}
        className={`flex h-10 w-full items-center justify-between rounded-xl border border-[#cbd5e1] dark:border-white/[0.16] bg-[#f8fafc] focus:bg-white dark:bg-[#0d111a] px-3.5 py-2 text-sm text-foreground shadow-[0_1px_2px_rgba(15,23,42,0.03)] dark:shadow-none transition-colors duration-150 hover:border-slate-400/80 dark:hover:border-white/25 focus:outline-none focus:ring-2 focus:ring-blue-500/25 focus:border-blue-500/70 ${className || ''}`}
      >
        <span className={`truncate text-sm ${selectedNames.length === 0 ? 'text-slate-400 dark:text-slate-500' : ''}`}>
          {selectedNames.length > 0 ? selectedNames.join('，') : (placeholder || '请选择')}
        </span>
        <span className={`ml-2 text-[10px] text-muted-foreground transition-transform duration-200 ${open ? 'rotate-180' : ''}`}>▼</span>
      </button>
      {open && mounted && createPortal(
        <div
          ref={dropdownRef}
          className="dropdown-panel p-1.5"
          style={{
            top: `${dropdownPosition.top}px`,
            left: `${dropdownPosition.left}px`,
            width: `${dropdownPosition.width}px`,
          }}
        >
          <div className="flex flex-col gap-1">
            {options.map((opt) => {
              const checked = selected.includes(opt.code)
              return (
                <div
                  key={opt.id}
                  className={`group flex items-center gap-2.5 rounded-lg px-2.5 py-1.5 cursor-pointer transition-colors text-sm ${
                    checked
                      ? 'bg-[#00BEBD]/12 text-[#007a79] dark:bg-[#00BEBD]/20 dark:text-[#2dd4bf] font-medium'
                      : 'text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-white/[0.07]'
                  }`}
                  onClick={() => toggle(opt.code)}
                >
                  <span
                    className={`inline-flex h-4 w-4 shrink-0 items-center justify-center rounded border text-[10px] transition-colors ${
                      checked
                        ? 'bg-[#00BEBD] border-[#00BEBD] text-white'
                        : 'border-slate-300 dark:border-white/25 bg-white dark:bg-transparent'
                    }`}
                  >
                    {checked ? '✓' : ''}
                  </span>
                  <span className="text-sm truncate">{opt.name}</span>
                </div>
              )
            })}
          </div>
        </div>,
        document.body
      )}
    </div>
  )
}
