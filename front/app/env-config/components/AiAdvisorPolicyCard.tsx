'use client'

import { useEffect, useState } from 'react'
import { Loader2, Sparkles } from 'lucide-react'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Select } from '@/components/ui/select'
import { Switch } from '@/components/ui/switch'
import { InfoTip } from '@/components/ui/tooltip'
import { API_BASE } from '@/lib/api'

type AdvisorPolicy = {
  autoEnabled: boolean
  autoGrades: string[]
  onlyUndelivered: boolean
  dailyLimit: number
  todayAnalyzedCount: number
  todayQuotaUsed?: number
}

const DEFAULT_POLICY: AdvisorPolicy = {
  autoEnabled: false,
  autoGrades: ['S', 'A'],
  onlyUndelivered: true,
  dailyLimit: 10,
  todayAnalyzedCount: 0,
  todayQuotaUsed: 0,
}

export default function AiAdvisorPolicyCard() {
  const [policy, setPolicy] = useState<AdvisorPolicy>(DEFAULT_POLICY)
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [feedback, setFeedback] = useState<{ success: boolean; text: string } | null>(null)

  useEffect(() => {
    let cancelled = false
    const load = async () => {
      try {
        setLoading(true)
        const res = await fetch(`${API_BASE}/api/scoring/boss/advisor/pool`, { cache: 'no-store' })
        if (!res.ok) throw new Error(`HTTP ${res.status}`)
        const data = await res.json()
        if (!cancelled && data?.policy) {
          setPolicy({
            autoEnabled: Boolean(data.policy.autoEnabled),
            autoGrades: Array.isArray(data.policy.autoGrades) && data.policy.autoGrades.length > 0
              ? data.policy.autoGrades
              : ['S', 'A'],
            onlyUndelivered: data.policy.onlyUndelivered !== false,
            dailyLimit: Number(data.policy.dailyLimit) || 10,
            todayAnalyzedCount: Number(data.policy.todayAnalyzedCount ?? 0),
            todayQuotaUsed: Number(data.policy.todayQuotaUsed ?? data.policy.todayAnalyzedCount ?? 0),
          })
        }
      } catch {
        if (!cancelled) {
          setFeedback({ success: false, text: '读取 AI 参谋入池策略失败，请确认后端服务正常' })
        }
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    void load()
    return () => {
      cancelled = true
    }
  }, [])

  const savePolicy = async (patch: Partial<AdvisorPolicy>) => {
    const next: AdvisorPolicy = { ...policy, ...patch }
    setPolicy(next)
    setSaving(true)
    setFeedback(null)
    try {
      const res = await fetch(`${API_BASE}/api/scoring/boss/advisor/policy`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          autoEnabled: next.autoEnabled,
          autoGrades: next.autoGrades,
          onlyUndelivered: next.onlyUndelivered,
          dailyLimit: next.dailyLimit,
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data?.success) {
        if (data.policy) {
          setPolicy((prev) => ({
            ...prev,
            autoEnabled: Boolean(data.policy.autoEnabled),
            autoGrades: Array.isArray(data.policy.autoGrades) ? data.policy.autoGrades : next.autoGrades,
            onlyUndelivered: data.policy.onlyUndelivered !== false,
            dailyLimit: Number(data.policy.dailyLimit) || next.dailyLimit,
            todayAnalyzedCount: Number(data.policy.todayAnalyzedCount ?? prev.todayAnalyzedCount),
            todayQuotaUsed: Number(data.policy.todayQuotaUsed ?? prev.todayQuotaUsed ?? 0),
          }))
        }
        setFeedback({ success: true, text: data.message || '已保存全局 AI 参谋入池策略' })
      } else {
        setFeedback({ success: false, text: data.message || '保存 AI 参谋入池策略失败' })
      }
    } catch {
      setFeedback({ success: false, text: '保存 AI 参谋入池策略失败，请检查后端连接' })
    } finally {
      setSaving(false)
    }
  }

  const gradesValue = policy.autoGrades.join(',')

  return (
    <Card className="animate-in fade-in slide-in-from-bottom-4 duration-300">
      <CardHeader className="pb-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <CardTitle className="flex flex-wrap items-center gap-2 text-base">
            <Sparkles className="h-4 w-4 text-violet-600 dark:text-violet-400 shrink-0" />
            <span>AI 参谋自动入池策略</span>
            <span className="rounded-full bg-violet-500/12 text-violet-700 dark:text-violet-300 px-2 py-0.5 text-[11px] font-medium">
              全平台共享 · 即改即存
            </span>
            <InfoTip
              maxWidth={360}
              content="控制增量快扫 / 定时监控捕获新岗位后，是否自动把命中指定初筛等级的岗位送入「AI 参谋」后台队列深度研判；今日额度由所有平台自动与手动任务共同计数。"
            />
          </CardTitle>

          <div className="flex items-center gap-2.5 shrink-0">
            {saving && <Loader2 className="h-3.5 w-3.5 animate-spin text-violet-600" />}
            <span className={`text-xs font-medium ${policy.autoEnabled ? 'text-violet-700 dark:text-violet-300' : 'text-muted-foreground'}`}>
              {policy.autoEnabled ? '自动入池已开启' : '自动入池已关闭'}
            </span>
            <Switch
              checked={policy.autoEnabled}
              disabled={loading || saving}
              onCheckedChange={(checked) => void savePolicy({ autoEnabled: checked })}
              aria-label="全局 AI 参谋自动研判入池开关"
            />
          </div>
        </div>
      </CardHeader>

      <CardContent className="space-y-4">
        <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
          <div className="space-y-1.5">
            <div className="flex items-center gap-1.5">
              <Label htmlFor="advisorAutoGrades" className="text-xs font-medium">
                自动入池规则等级
              </Label>
              <InfoTip content="10 维规则初筛达到所选等级的新岗将自动排队进入 AI 参谋深度研判。" />
            </div>
            <Select
              id="advisorAutoGrades"
              value={gradesValue}
              disabled={loading || saving}
              onChange={(e) =>
                void savePolicy({
                  autoGrades: e.target.value
                    .split(',')
                    .map((s) => s.trim())
                    .filter(Boolean),
                })
              }
              className="h-9 text-xs"
            >
              <option value="S,A">命中规则 S / A 级（推荐）</option>
              <option value="S">仅命中规则 S 级（极省额度）</option>
              <option value="S,A,B">命中规则 S / A / B 级</option>
            </Select>
          </div>

          <div className="space-y-1.5">
            <div className="flex items-center gap-1.5">
              <Label htmlFor="advisorDailyLimit" className="text-xs font-medium">
                每日 AI 研判额度上限（1–50 岗）
              </Label>
              <InfoTip content="防止单日批量扫岗消耗过多大模型 Token；今日已用额度实时展示在右侧。" />
            </div>
            <div className="flex items-center gap-2">
              <Input
                id="advisorDailyLimit"
                type="number"
                min={1}
                max={50}
                value={policy.dailyLimit}
                disabled={loading || saving}
                onChange={(e) => {
                  const v = Math.max(1, Math.min(50, Number(e.target.value) || 10))
                  setPolicy((prev) => ({ ...prev, dailyLimit: v }))
                }}
                onBlur={() => void savePolicy({ dailyLimit: policy.dailyLimit })}
                className="h-9 w-24 text-center text-xs tabular-nums"
              />
              <span className="text-xs text-muted-foreground tabular-nums">
                今日已用 <strong className="text-foreground">{policy.todayQuotaUsed ?? policy.todayAnalyzedCount}</strong> / {policy.dailyLimit} 岗
              </span>
            </div>
          </div>

          <div className="space-y-1.5">
            <div className="flex items-center gap-1.5">
              <Label className="text-xs font-medium">仅分析未投递岗位</Label>
              <InfoTip content="开启后跳过已投递或已沟通的岗位，把 AI 额度集中在待决策机会上。" />
            </div>
            <div className="flex h-9 items-center justify-between rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/70 dark:bg-white/[0.03] px-3">
              <span className="text-xs text-muted-foreground">
                {policy.onlyUndelivered ? '跳过已投递岗位' : '包含已投递岗位'}
              </span>
              <Switch
                size="sm"
                checked={policy.onlyUndelivered}
                disabled={loading || saving}
                onCheckedChange={(checked) => void savePolicy({ onlyUndelivered: checked })}
                aria-label="仅分析未投递岗位"
              />
            </div>
          </div>
        </div>

        {feedback && (
          <div
            className={`rounded-xl border px-3 py-2 text-xs flex items-center justify-between gap-2 ${
              feedback.success
                ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300'
                : 'border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300'
            }`}
          >
            <span>{feedback.text}</span>
            <button
              type="button"
              onClick={() => setFeedback(null)}
              className="opacity-70 hover:opacity-100 shrink-0"
            >
              ×
            </button>
          </div>
        )}
      </CardContent>
    </Card>
  )
}
