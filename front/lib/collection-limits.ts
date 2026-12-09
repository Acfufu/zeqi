/**
 * 四平台统一的采集数量上限、3 档一键预设、联动裁剪与外站安全上限解锁工具（与后端 CollectionLimitPolicy 严格对齐）。
 */

import { API_BASE } from '@/lib/api'

export const UNRESTRICTED_LIMIT_MAX = 100_000
export const PLATFORM_LIMITS_MODE_EVENT = 'zeqi:platform-limits-mode-changed'

export interface PlatformLimitsMode {
  unrestricted: boolean
  acknowledgedAt: string | null
}

export async function fetchPlatformLimitsMode(signal?: AbortSignal): Promise<PlatformLimitsMode | null> {
  try {
    const res = await fetch(`${API_BASE}/api/config/platform-limits-mode`, { cache: 'no-store', signal })
    if (!res.ok) return null
    const payload = await res.json()
    const data = payload.data
    if (!payload.success || typeof data?.unrestricted !== 'boolean') return null
    return {
      unrestricted: data.unrestricted,
      acknowledgedAt: typeof data?.acknowledgedAt === 'string' ? data.acknowledgedAt : null,
    }
  } catch {
    return null
  }
}

export async function savePlatformLimitsMode(
  unrestricted: boolean,
  acknowledgedRisk: boolean
): Promise<{ ok: boolean; data?: PlatformLimitsMode; message?: string }> {
  try {
    const res = await fetch(`${API_BASE}/api/config/platform-limits-mode`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ unrestricted, acknowledgedRisk }),
    })
    const payload = await res.json().catch(() => ({}))
    if (!res.ok || !payload?.success || typeof payload?.data?.unrestricted !== 'boolean') {
      return { ok: false, message: payload?.message || '更新安全上限模式失败' }
    }
    const mode: PlatformLimitsMode = {
      unrestricted: payload.data.unrestricted,
      acknowledgedAt: typeof payload?.data?.acknowledgedAt === 'string' ? payload.data.acknowledgedAt : null,
    }
    if (typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent<PlatformLimitsMode>(PLATFORM_LIMITS_MODE_EVENT, { detail: mode }))
    }
    return { ok: true, data: mode, message: payload?.message }
  } catch {
    return { ok: false, message: '无法连接后端服务，请稍后重试' }
  }
}

export function effectiveLimitMax(safeMax: number, unrestricted: boolean): number {
  return unrestricted ? UNRESTRICTED_LIMIT_MAX : safeMax
}

export const COLLECTION_LIMIT_BOUNDS = {
  monitorMaxScan: { min: 5, default: 40, softWarn: 100, max: 150 },
  fullMaxScan: { min: 20, default: 120, softWarn: 200, max: 300 },
  monitorDetailClickLimit: { minBoss: 2, minOther: 0, default: 25, softWarn: 40, max: 50 },
  fullDetailClickLimit: { minBoss: 2, minOther: 0, default: 60, softWarn: 100, max: 150 },
  monitorDailyDetailLimit: { minBoss: 2, minOther: 0, default: 150, softWarn: 250, max: 300 },
  monitorDetailCooldownHours: { min: 1, default: 24, max: 168 },
  monitorIntervalMinutes: { min: 10, default: 30, max: 360 },
  dailyDeliverLimit: { min: 1, default: 30, softWarn: 60, max: 100 },
  manualBatchDeliverLimit: { min: 1, default: 10, softWarn: 15, max: 30 },
  pendingQueueLimit: { min: 20, default: 120, softWarn: 500, max: 500 },
  pendingQueueResumeLimit: { min: 10, default: 90 },
} as const

export type CollectionPresetKey = 'CONSERVATIVE' | 'BALANCED' | 'DEEP_BUILD'

export interface CollectionLimitValues {
  monitorMaxScan: number
  fullMaxScan: number
  monitorDetailClickLimit: number
  fullDetailClickLimit: number
  monitorDailyDetailLimit: number
  fullRefreshExisting?: number
}

type PlatformBudgetValues = CollectionLimitValues & {
  dailyDeliverLimit: number
  manualBatchDeliverLimit: number
}

/** 平台配置接口已按实时保护模式裁剪，只在这里补默认值和数值边界。 */
export function readPlatformBudgets(input: Partial<PlatformBudgetValues>, allowZeroDetail: boolean): PlatformBudgetValues {
  return {
    ...normalizeCollectionLimits(input, allowZeroDetail, true),
    dailyDeliverLimit: clampInt(input.dailyDeliverLimit, COLLECTION_LIMIT_BOUNDS.dailyDeliverLimit.default, 1, UNRESTRICTED_LIMIT_MAX),
    manualBatchDeliverLimit: clampInt(input.manualBatchDeliverLimit, COLLECTION_LIMIT_BOUNDS.manualBatchDeliverLimit.default, 1, UNRESTRICTED_LIMIT_MAX),
  }
}

export interface CollectionPresetSpec {
  key: CollectionPresetKey
  label: string
  badge: string
  description: string
  values: Omit<CollectionLimitValues, 'fullRefreshExisting'>
}

export const COLLECTION_LIMIT_PRESETS: readonly CollectionPresetSpec[] = [
  {
    key: 'CONSERVATIVE',
    label: '保守防风控',
    badge: '新号推荐',
    description: '快扫 30 · 深度 80 · 详情 15/40/日100',
    values: {
      monitorMaxScan: 30,
      fullMaxScan: 80,
      monitorDetailClickLimit: 15,
      fullDetailClickLimit: 40,
      monitorDailyDetailLimit: 100,
    },
  },
  {
    key: 'BALANCED',
    label: '日常均衡',
    badge: '默认推荐',
    description: '快扫 40 · 深度 120 · 详情 25/60/日150',
    values: {
      monitorMaxScan: 40,
      fullMaxScan: 120,
      monitorDetailClickLimit: 25,
      fullDetailClickLimit: 60,
      monitorDailyDetailLimit: 150,
    },
  },
  {
    key: 'DEEP_BUILD',
    label: '首次建库加速',
    badge: '摸底推荐',
    description: '快扫 60 · 深度 180 · 详情 40/90/日240',
    values: {
      monitorMaxScan: 60,
      fullMaxScan: 180,
      monitorDetailClickLimit: 40,
      fullDetailClickLimit: 90,
      monitorDailyDetailLimit: 240,
    },
  },
] as const

export function clampInt(raw: number | undefined | null, fallback: number, min: number, max: number): number {
  if (raw == null || !Number.isFinite(raw)) return fallback
  const n = Math.trunc(raw)
  return Math.max(min, Math.min(max, n))
}

/**
 * 统一裁剪采集数量与详情预算，并强制保证「单轮详情上限 ≤ 每日详情总上限」。
 */
export function normalizeCollectionLimits(
  input: Partial<CollectionLimitValues>,
  allowZeroDetail: boolean,
  unrestricted = false
): CollectionLimitValues {
  const detailMin = allowZeroDetail
    ? COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.minOther
    : COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.minBoss

  const monitorMaxScan = clampInt(
    input.monitorMaxScan,
    COLLECTION_LIMIT_BOUNDS.monitorMaxScan.default,
    COLLECTION_LIMIT_BOUNDS.monitorMaxScan.min,
    effectiveLimitMax(COLLECTION_LIMIT_BOUNDS.monitorMaxScan.max, unrestricted)
  )
  const fullMaxScan = clampInt(
    input.fullMaxScan,
    COLLECTION_LIMIT_BOUNDS.fullMaxScan.default,
    COLLECTION_LIMIT_BOUNDS.fullMaxScan.min,
    effectiveLimitMax(COLLECTION_LIMIT_BOUNDS.fullMaxScan.max, unrestricted)
  )
  const monitorDailyDetailLimit = clampInt(
    input.monitorDailyDetailLimit,
    COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.default,
    detailMin,
    effectiveLimitMax(COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.max, unrestricted)
  )

  const rawMonitorDetail = clampInt(
    input.monitorDetailClickLimit,
    COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.default,
    detailMin,
    effectiveLimitMax(COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.max, unrestricted)
  )
  const rawFullDetail = clampInt(
    input.fullDetailClickLimit,
    COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.default,
    detailMin,
    effectiveLimitMax(COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.max, unrestricted)
  )

  return {
    monitorMaxScan,
    fullMaxScan,
    monitorDetailClickLimit: Math.min(rawMonitorDetail, monitorDailyDetailLimit),
    fullDetailClickLimit: Math.min(rawFullDetail, monitorDailyDetailLimit),
    monitorDailyDetailLimit,
    fullRefreshExisting: input.fullRefreshExisting === 1 ? 1 : 0,
  }
}

export function matchCollectionPreset(
  values: Partial<CollectionLimitValues>
): CollectionPresetKey | 'CUSTOM' {
  for (const preset of COLLECTION_LIMIT_PRESETS) {
    const p = preset.values
    if (
      (values.monitorMaxScan ?? COLLECTION_LIMIT_BOUNDS.monitorMaxScan.default) === p.monitorMaxScan &&
      (values.fullMaxScan ?? COLLECTION_LIMIT_BOUNDS.fullMaxScan.default) === p.fullMaxScan &&
      (values.monitorDetailClickLimit ?? COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.default) === p.monitorDetailClickLimit &&
      (values.fullDetailClickLimit ?? COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.default) === p.fullDetailClickLimit &&
      (values.monitorDailyDetailLimit ?? COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.default) === p.monitorDailyDetailLimit
    ) {
      return preset.key
    }
  }
  return 'CUSTOM'
}

export function getCollectionLimitWarnings(values: Partial<CollectionLimitValues>, unrestricted = false): string[] {
  const warnings: string[] = []
  const monitorMaxScan = values.monitorMaxScan ?? COLLECTION_LIMIT_BOUNDS.monitorMaxScan.default
  const fullMaxScan = values.fullMaxScan ?? COLLECTION_LIMIT_BOUNDS.fullMaxScan.default
  const monitorDetail = values.monitorDetailClickLimit ?? COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.default
  const fullDetail = values.fullDetailClickLimit ?? COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.default
  const dailyDetail = values.monitorDailyDetailLimit ?? COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.default

  if (unrestricted && (
    monitorMaxScan > COLLECTION_LIMIT_BOUNDS.monitorMaxScan.max ||
    fullMaxScan > COLLECTION_LIMIT_BOUNDS.fullMaxScan.max ||
    monitorDetail > COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.max ||
    fullDetail > COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.max ||
    dailyDetail > COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.max
  )) {
    warnings.push('已突破默认安全硬上限（高风险自负）：过高采集与详情频率极易触发滑块、限流或账号异常，请审慎使用并随时留意浏览器状态')
  }
  if (monitorMaxScan > COLLECTION_LIMIT_BOUNDS.monitorMaxScan.softWarn) {
    warnings.push(`增量快扫每词上限偏高（当前 ${monitorMaxScan}，建议 ≤ ${COLLECTION_LIMIT_BOUNDS.monitorMaxScan.softWarn}）`)
  }
  if (fullMaxScan > COLLECTION_LIMIT_BOUNDS.fullMaxScan.softWarn) {
    warnings.push(`深度建库每词上限偏高（当前 ${fullMaxScan}，建议 ≤ ${COLLECTION_LIMIT_BOUNDS.fullMaxScan.softWarn}）`)
  }
  if (monitorDetail > COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.softWarn) {
    warnings.push(`快扫单轮详情偏高（当前 ${monitorDetail}，建议 ≤ ${COLLECTION_LIMIT_BOUNDS.monitorDetailClickLimit.softWarn}）`)
  }
  if (fullDetail > COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.softWarn) {
    warnings.push(`深度单轮详情偏高（当前 ${fullDetail}，建议 ≤ ${COLLECTION_LIMIT_BOUNDS.fullDetailClickLimit.softWarn}）`)
  }
  if (dailyDetail > COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.softWarn) {
    warnings.push(`每日总详情上限偏高（当前 ${dailyDetail}，建议 ≤ ${COLLECTION_LIMIT_BOUNDS.monitorDailyDetailLimit.softWarn}）`)
  }
  if (values.fullRefreshExisting === 1) {
    warnings.push('已开启「深度建库强制重刷完整老岗」：会重复点击已入库岗位详情，耗时与滑块验证风险明显增加')
  }
  return warnings
}

export function effectiveDetailClickLimit(configured: number, inRiskCooldown: boolean): number {
  return inRiskCooldown ? Math.min(configured, Math.max(5, Math.floor(configured / 2))) : configured
}

export function normalizeWaterlineLimits(
  rawLimit?: number | null,
  rawResume?: number | null
): { pendingQueueLimit: number; pendingQueueResumeLimit: number } {
  const limit = rawLimit == null
    ? COLLECTION_LIMIT_BOUNDS.pendingQueueLimit.default
    : rawLimit <= 0
    ? 0
    : clampInt(rawLimit, COLLECTION_LIMIT_BOUNDS.pendingQueueLimit.default, COLLECTION_LIMIT_BOUNDS.pendingQueueLimit.min, UNRESTRICTED_LIMIT_MAX)
  if (limit <= 0) {
    return { pendingQueueLimit: 0, pendingQueueResumeLimit: 0 }
  }
  const maxResume = Math.max(1, limit - 1)
  const minResume = Math.min(COLLECTION_LIMIT_BOUNDS.pendingQueueResumeLimit.min, maxResume)
  const fallbackResume = Math.max(minResume, Math.min(maxResume, Math.floor(limit * 0.75)))
  const resume = rawResume == null || rawResume <= 0
    ? fallbackResume
    : clampInt(rawResume, fallbackResume, minResume, maxResume)
  return { pendingQueueLimit: limit, pendingQueueResumeLimit: resume }
}

export function formatScanQuotaPhrase(totalCap: number, activeTrackCount: number): string {
  if (activeTrackCount > 1) {
    return `${activeTrackCount} 轨按权重分配，每词合计上限 ${totalCap} 岗`
  }
  return `每词最多采前 ${totalCap} 岗`
}
