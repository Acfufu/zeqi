import { API_BASE } from "@/lib/api"
import type { AnalysisTask, QueueSummary } from "@/app/boss/analysis/AiDeepReportPanel"

export function isActiveAnalysisTask(task: AnalysisTask) {
  return task.status === "QUEUED" || task.status === "COLLECTING" || task.status === "ANALYZING"
}

export function mergeAnalysisTasks(current: AnalysisTask[], updates: AnalysisTask[], historyLimit: number) {
  const seen = new Set<number>()
  const active: AnalysisTask[] = []
  const history: AnalysisTask[] = []
  for (const task of [...updates, ...current]) {
    if (seen.has(task.id)) continue
    seen.add(task.id)
    if (isActiveAnalysisTask(task)) {
      active.push(task)
    } else if (history.length < historyLimit) {
      history.push(task)
    }
  }
  return [...active, ...history]
}


export function jobTrackKey(jobId: number, trackId?: number | null) {
  return `${jobId}:${trackId ?? "default"}`
}

type EnqueueGroupResult = { success?: boolean; message?: string; tasks?: AnalysisTask[]; summary?: QueueSummary }

export async function enqueueAnalysisGroups(
  platform: string,
  jobs: { id: number; bestTrackId?: number | null }[],
  trackId: number | null,
  forceRefreshCompany: boolean,
) {
  const groups = new Map<number | null, number[]>()
  for (const job of jobs) {
    const effectiveTrackId = trackId ?? job.bestTrackId ?? null
    const group = groups.get(effectiveTrackId) ?? []
    group.push(job.id)
    groups.set(effectiveTrackId, group)
  }
  const results: EnqueueGroupResult[] = []
  for (const [effectiveTrackId, jobIds] of groups) {
    try {
      const res = await fetch(`${API_BASE}/api/scoring/analysis/tasks`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ platform, jobIds, forceRefreshCompany, trackId: effectiveTrackId }),
      })
      const data: EnqueueGroupResult = await res.json().catch(() => ({}))
      results.push({ ...data, success: res.ok && Boolean(data.success) })
    } catch {
      results.push({ success: false, message: "提交 AI 深度分析队列失败，请检查后端连接" })
    }
  }
  return {
    success: results.every((r) => r.success),
    message: results.map((r) => r.message).filter(Boolean).join("；"),
    tasks: results.flatMap((r) => r.tasks ?? []),
    summary: results.findLast((r) => r.summary != null)?.summary,
  }
}
