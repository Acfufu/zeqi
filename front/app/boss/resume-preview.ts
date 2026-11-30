import { API_BASE } from '@/lib/api'

export type BossResumeSelection = {
  resumeId: number | null
  trackId: number | null
  source: string
  imageSha256: string | null
}

export type BossResumePreview = {
  resumeId: number | null
  title: string | null
  source: string
  hasImage: boolean
  imageUrl: string | null
  directGreetingText: string | null
  selection: BossResumeSelection
}

export async function fetchBossResumePreview(
  params: { jobId: number; resumeId: number | null; trackId?: number | null } | { defaultResumeId: number | null },
  signal?: AbortSignal,
): Promise<BossResumePreview> {
  const query = new URLSearchParams()
  if ('jobId' in params) {
    query.set('jobId', String(params.jobId))
    if (params.resumeId != null) query.set('resumeId', String(params.resumeId))
    if (params.trackId != null && params.trackId > 0) query.set('trackId', String(params.trackId))
  } else {
    query.set('previewDefault', 'true')
    if (params.defaultResumeId != null) query.set('defaultResumeId', String(params.defaultResumeId))
  }
  const res = await fetch(`${API_BASE}/api/boss/config/resume-preview?${query}`, { signal, cache: 'no-store' })
  const data = await res.json().catch(() => ({}))
  if (!res.ok || typeof data.hasImage !== 'boolean' || !data.selection) throw new Error(data.message || '暂时无法预览简历，请重试')
  return data
}
