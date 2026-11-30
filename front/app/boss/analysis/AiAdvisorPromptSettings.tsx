"use client"

import { useEffect, useState } from "react"
import { createPortal } from "react-dom"
import { Button } from "@/components/ui/button"
import { CollapsibleSection } from "@/components/ui/collapsible-section"
import { Textarea } from "@/components/ui/textarea"
import { InfoTip } from "@/components/ui/tooltip"
import { API_BASE } from "@/lib/api"
import { type PlatformId } from "@/lib/platforms"
import {
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Copy,
  Loader2,
  RotateCcw,
  Save,
  ShieldCheck,
  SlidersHorizontal,
  Sparkles,
  X,
} from "lucide-react"

type ScoringStyle = "STRICT" | "BALANCED" | "EXPLORE"

type PromptConfigPayload = {
  success: boolean
  scoringStyle: ScoringStyle
  stage1CustomPrompt: string
  stage2CustomPrompt: string
  stage1UsingCustom?: boolean
  stage2UsingCustom?: boolean
  defaultStage1Prompt: string
  defaultStage1Presets: Record<string, string>
  defaultStage2Prompt: string
  protectedContractNote: string
}

const STYLE_OPTIONS: Array<{
  key: ScoringStyle
  title: string
  badge: string
  desc: string
}> = [
  {
    key: "STRICT",
    title: "严格把关型",
    badge: "默认推荐",
    desc: "宁缺毋滥，严打伪 AI 岗、宽薪资带赌提成与一人顶全队，拉大 S/A/B/C/D 分差。",
  },
  {
    key: "BALANCED",
    title: "均衡客观型",
    badge: "中立",
    desc: "客观平衡机会与隐患，不因次要工具差异过度扣分，适合常规稳定求职。",
  },
  {
    key: "EXPLORE",
    title: "探索机会型",
    badge: "转行 / 跨界",
    desc: "认可底层可迁移能力，适合跨行业或探索新赛道，同时仍严格拦截电销/高危坑。",
  },
]

function PromptSettingsBody({
  platform = "boss",
  compact = false,
  onSaved,
}: {
  platform?: PlatformId
  compact?: boolean
  onSaved?: (msg: string) => void
}) {
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [scoringStyle, setScoringStyle] = useState<ScoringStyle>("STRICT")
  const [stage1Custom, setStage1Custom] = useState("")
  const [stage2Custom, setStage2Custom] = useState("")
  const [stage1Presets, setStage1Presets] = useState<Record<string, string>>({})
  const [defaultStage2, setDefaultStage2] = useState("")
  const [contractNote, setContractNote] = useState("")
  const [showStage1Default, setShowStage1Default] = useState(false)
  const [showStage2Default, setShowStage2Default] = useState(false)
  const [feedback, setFeedback] = useState<{ success: boolean; text: string } | null>(null)
  const [loaded, setLoaded] = useState<{ scoringStyle: ScoringStyle; stage1CustomPrompt: string; stage2CustomPrompt: string } | null>(null)
  const [loadAttempt, setLoadAttempt] = useState(0)

  const applySettings = (data: PromptConfigPayload) => {
    const settings = {
      scoringStyle: (data.scoringStyle || "STRICT") as ScoringStyle,
      stage1CustomPrompt: data.stage1CustomPrompt || "",
      stage2CustomPrompt: data.stage2CustomPrompt || "",
    }
    setLoaded(settings)
    setScoringStyle(settings.scoringStyle)
    setStage1Custom(settings.stage1CustomPrompt)
    setStage2Custom(settings.stage2CustomPrompt)
  }

  useEffect(() => {
    let cancelled = false
    const load = async () => {
      try {
        setLoading(true)
        setFeedback(null)
        const res = await fetch(`${API_BASE}/api/scoring/${platform}/advisor/prompt-config`, { cache: "no-store" })
        if (!res.ok) throw new Error(`HTTP ${res.status}`)
        const data: PromptConfigPayload = await res.json()
        if (cancelled) return
        if (!data.success) throw new Error("配置响应不完整")
        applySettings(data)
        setStage1Presets(data.defaultStage1Presets || { STRICT: data.defaultStage1Prompt || "" })
        setDefaultStage2(data.defaultStage2Prompt || "")
        setContractNote(data.protectedContractNote || "")
      } catch (e) {
        if (!cancelled) {
          setFeedback({
            success: false,
            text: e instanceof Error ? `加载高级提示词配置失败：${e.message}` : "加载高级提示词配置失败",
          })
        }
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    void load()
    return () => {
      cancelled = true
    }
  }, [platform, loadAttempt])

  const currentDefaultStage1 = stage1Presets[scoringStyle] || stage1Presets.STRICT || ""
  const changes = Object.fromEntries(Object.entries({
    scoringStyle, stage1CustomPrompt: stage1Custom, stage2CustomPrompt: stage2Custom,
  }).filter(([key, value]) => loaded && loaded[key as keyof typeof loaded] !== value))

  const handleSave = async () => {
    if (!loaded || saving || !Object.keys(changes).length) return
    try {
      setSaving(true)
      setFeedback(null)
      const res = await fetch(`${API_BASE}/api/scoring/${platform}/advisor/prompt-config`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(changes),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || !data.success) {
        setFeedback({ success: false, text: data.message || "保存 AI 参谋高级设置失败" })
        return
      }
      applySettings(data)
      const msg = data.message || "已保存 AI 参谋高级设置（下次重评或生成面试攻略立即生效）"
      setFeedback({ success: true, text: msg })
      onSaved?.(msg)
    } catch {
      setFeedback({ success: false, text: "保存失败，请检查后端连接" })
    } finally {
      setSaving(false)
    }
  }

  if (loading) {
    return (
      <div className="py-10 flex items-center justify-center gap-2 text-xs text-muted-foreground">
        <Loader2 className="h-4 w-4 animate-spin text-violet-500" />
        <span>加载 AI 参谋提示词配置...</span>
      </div>
    )
  }
  if (!loaded) {
    return (
      <div role="alert" className="flex items-center justify-between gap-3 text-xs">
        <span>{feedback?.text || "加载 AI 参谋提示词配置失败"}</span>
        <Button type="button" size="sm" variant="outline" onClick={() => setLoadAttempt((n) => n + 1)}>重试读取</Button>
      </div>
    )
  }

  return (
    <div className="space-y-4">
      {/* 1. 评估严格度风格预设 */}
      <div className="space-y-2">
        <div className="flex items-center justify-between gap-2">
          <span className="text-xs font-bold text-foreground">1. 10 维打分与研判风格预设</span>
          <span className="text-[11px] text-muted-foreground">
            {stage1Custom.trim() ? "当前启用了下方自定义 Stage 1 提示词（将覆盖预设文案）" : "未填写自定义提示词时生效"}
          </span>
        </div>
        <div className="grid grid-cols-1 sm:grid-cols-3 gap-2.5">
          {STYLE_OPTIONS.map((opt) => {
            const active = scoringStyle === opt.key
            return (
              <button
                key={opt.key}
                type="button"
                onClick={() => setScoringStyle(opt.key)}
                className={`text-left rounded-xl border p-3 transition-all cursor-pointer space-y-1 ${
                  active
                    ? "border-violet-500 bg-violet-500/[0.07] dark:bg-violet-500/15 shadow-sm"
                    : "border-slate-200 dark:border-white/10 bg-slate-50/70 dark:bg-white/[0.03] hover:border-slate-300"
                }`}
              >
                <div className="flex items-center justify-between gap-1.5">
                  <span className={`text-xs font-bold ${active ? "text-violet-700 dark:text-violet-300" : "text-foreground"}`}>
                    {opt.title}
                  </span>
                  <span
                    className={`rounded-full px-1.5 py-0.2 text-[10px] font-semibold ${
                      active
                        ? "bg-violet-600 text-white"
                        : "bg-slate-200/80 dark:bg-white/10 text-muted-foreground"
                    }`}
                  >
                    {opt.badge}
                  </span>
                </div>
                <p className="text-[11px] leading-4.5 text-muted-foreground">{opt.desc}</p>
              </button>
            )
          })}
        </div>
      </div>

      {/* 2. Stage 1：岗位深度研判 & 10 维雷达打分策略提示词 */}
      <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-3.5 space-y-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <span className="text-xs font-bold text-foreground">2. Stage 1 · 深度研判与 10 维雷达打分提示词</span>
            <span
              className={`rounded-full px-2 py-0.5 text-[10.5px] font-semibold ${
                stage1Custom.trim()
                  ? "bg-amber-500/15 text-amber-800 dark:text-amber-300"
                  : "bg-emerald-500/12 text-emerald-700 dark:text-emerald-300"
              }`}
            >
              {stage1Custom.trim() ? "已自定义" : "使用内置预设"}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-2 text-[11px]">
            <button
              type="button"
              onClick={() => setShowStage1Default((v) => !v)}
              className="inline-flex items-center gap-0.5 text-muted-foreground hover:text-foreground"
            >
              {showStage1Default ? "收起默认模板" : "查看内置默认提示词"}
              {showStage1Default ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
            </button>
            <button
              type="button"
              onClick={() => setStage1Custom(currentDefaultStage1)}
              className="inline-flex items-center gap-1 font-medium text-violet-700 dark:text-violet-300 hover:underline"
            >
              <Copy className="h-3 w-3" /> 填入默认模板再改写
            </button>
            {stage1Custom.trim() && (
              <button
                type="button"
                onClick={() => setStage1Custom("")}
                className="inline-flex items-center gap-1 text-rose-600 dark:text-rose-400 hover:underline"
              >
                <RotateCcw className="h-3 w-3" /> 恢复默认
              </button>
            )}
          </div>
        </div>

        {showStage1Default && (
          <pre className="max-h-48 overflow-y-auto whitespace-pre-wrap break-words rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-black/25 p-2.5 text-[11px] leading-5 text-foreground/80 font-sans">
            {currentDefaultStage1}
          </pre>
        )}

        <Textarea
          value={stage1Custom}
          onChange={(e) => setStage1Custom(e.target.value)}
          rows={compact ? 5 : 6}
          placeholder="留空即自动使用上方所选风格的内置研判提示词。点击右上角「填入默认模板再改写」即可直接修改打分标尺、暗坑规则、偏好侧重或开场白风格..."
          className="text-xs leading-5 resize-y"
        />
      </div>

      {/* 3. Stage 2：面试攻略 & STAR 腹稿策略提示词 */}
      <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-3.5 space-y-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <span className="text-xs font-bold text-foreground">3. Stage 2 · 面试攻略与 STAR 腹稿提示词</span>
            <span
              className={`rounded-full px-2 py-0.5 text-[10.5px] font-semibold ${
                stage2Custom.trim()
                  ? "bg-amber-500/15 text-amber-800 dark:text-amber-300"
                  : "bg-emerald-500/12 text-emerald-700 dark:text-emerald-300"
              }`}
            >
              {stage2Custom.trim() ? "已自定义" : "使用内置预设"}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-2 text-[11px]">
            <button
              type="button"
              onClick={() => setShowStage2Default((v) => !v)}
              className="inline-flex items-center gap-0.5 text-muted-foreground hover:text-foreground"
            >
              {showStage2Default ? "收起默认模板" : "查看内置默认提示词"}
              {showStage2Default ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
            </button>
            <button
              type="button"
              onClick={() => setStage2Custom(defaultStage2)}
              className="inline-flex items-center gap-1 font-medium text-violet-700 dark:text-violet-300 hover:underline"
            >
              <Copy className="h-3 w-3" /> 填入默认模板再改写
            </button>
            {stage2Custom.trim() && (
              <button
                type="button"
                onClick={() => setStage2Custom("")}
                className="inline-flex items-center gap-1 text-rose-600 dark:text-rose-400 hover:underline"
              >
                <RotateCcw className="h-3 w-3" /> 恢复默认
              </button>
            )}
          </div>
        </div>

        {showStage2Default && (
          <pre className="max-h-40 overflow-y-auto whitespace-pre-wrap break-words rounded-lg border border-slate-200/80 dark:border-white/10 bg-slate-50 dark:bg-black/25 p-2.5 text-[11px] leading-5 text-foreground/80 font-sans">
            {defaultStage2}
          </pre>
        )}

        <Textarea
          value={stage2Custom}
          onChange={(e) => setStage2Custom(e.target.value)}
          rows={compact ? 4 : 5}
          placeholder="留空即使用内置面试教练策略。例如可补充：「重点追问高并发架构设计与大模型成本优化，STAR 腹稿尽量简练口语化」..."
          className="text-xs leading-5 resize-y"
        />
      </div>

      {/* 4. 底部操作栏与受保护契约说明 */}
      {feedback && (
        <div
          className={`rounded-xl border px-3 py-2 text-xs flex items-center gap-2 ${
            feedback.success
              ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300"
              : "border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300"
          }`}
        >
          {feedback.success && <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />}
          <span>{feedback.text}</span>
        </div>
      )}

      <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
        <div className="inline-flex items-center gap-1.5 rounded-full border border-emerald-500/25 bg-emerald-500/[0.06] px-2.5 py-1 text-[11px] text-emerald-800 dark:text-emerald-300">
          <ShieldCheck className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400 shrink-0" />
          <span>后端受保护契约已启用</span>
          <InfoTip
            maxWidth={360}
            content={
              <div className="space-y-1.5">
                <p>
                  {contractNote ||
                    "系统会自动在末尾追加受保护的「10 维雷达图字段键 + URL 白名单防幻觉铁律 + JSON 结构契约」，放心调整研判口径，绝不会破坏雷达图与页面解析。"}
                </p>
                <p className="text-slate-300">
                  保存后立即对下一次「重评此岗」或「生成面试攻略」生效；维度权重与个人排雷词仍在「求职偏好」管理。
                </p>
              </div>
            }
          />
        </div>
        <Button
          type="button"
          size="sm"
          disabled={saving || !Object.keys(changes).length}
          onClick={handleSave}
          className="h-8 px-4 text-xs bg-violet-600 hover:bg-violet-700 text-white shrink-0"
        >
          {saving ? <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" /> : <Save className="mr-1.5 h-3.5 w-3.5" />}
          保存高级提示词设置
        </Button>
      </div>
    </div>
  )
}

/** 嵌入在「设置 → 环境配置」中的折叠卡片形态 */
export function AiAdvisorPromptSettingsCard({ defaultExpanded = false }: { defaultExpanded?: boolean }) {
  const [expanded, setExpanded] = useState(defaultExpanded)
  const [previousDefault, setPreviousDefault] = useState(defaultExpanded)

  if (defaultExpanded !== previousDefault) {
    setPreviousDefault(defaultExpanded)
    if (defaultExpanded) setExpanded(true)
  }

  return (
    <CollapsibleSection
      variant="card"
      open={expanded}
      onOpenChange={setExpanded}
      className="animate-in fade-in slide-in-from-bottom-6 duration-300"
      icon={<SlidersHorizontal className="h-4 w-4" />}
      title="AI 参谋高级设置（研判标尺与面试提示词）"
      badge={
        <span className="rounded-full bg-primary/10 text-primary px-2 py-0.5 text-[11px] font-medium">
          高级自定义
        </span>
      }
      infoTip={
        <InfoTip
          maxWidth={360}
          content="查看并自定义 Stage 1（10 维雷达打分、暗坑识别与开场白）及 Stage 2（面试攻略与 STAR 腹稿）的提示词策略；JSON 与雷达图结构由后端自动保护。"
        />
      }
      expandLabel="展开设置"
      collapseLabel="收起"
    >
      <PromptSettingsBody />
    </CollapsibleSection>
  )
}

/** 供「AI 参谋」Tab 顶栏一键唤起的独立弹窗形态（无需离开当前报告页） */
export function AiAdvisorPromptSettingsModal({
  platform = "boss",
  open,
  onClose,
  onSaved,
}: {
  platform?: PlatformId
  open: boolean
  onClose: () => void
  onSaved?: (msg: string) => void
}) {
  useEffect(() => {
    if (!open) return
    const prev = document.body.style.overflow
    document.body.style.overflow = "hidden"
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose()
    }
    document.addEventListener("keydown", onKey)
    return () => {
      document.body.style.overflow = prev
      document.removeEventListener("keydown", onKey)
    }
  }, [open, onClose])

  if (!open || typeof document === "undefined") return null

  return createPortal(
    <div
      className="fixed inset-0 z-[9990] flex items-center justify-center bg-slate-950/50 backdrop-blur-[2px] p-4"
      onClick={onClose}
    >
      <div
        className="w-full max-w-3xl max-h-[88vh] overflow-y-auto rounded-2xl border border-[#d7e0ec] dark:border-white/[0.14] bg-white dark:bg-[#171d29] shadow-2xl"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="sticky top-0 z-10 flex items-center justify-between gap-3 border-b border-slate-100 dark:border-white/10 bg-white/95 dark:bg-[#171d29]/95 backdrop-blur px-5 py-3.5">
          <div className="flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-violet-600 dark:text-violet-400" />
            <h3 className="text-sm font-bold text-foreground">AI 参谋高级设置 · 研判与面试提示词</h3>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="rounded-lg p-1 text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground"
          >
            <X className="h-4 w-4" />
          </button>
        </div>
        <div className="p-5">
          <PromptSettingsBody key={platform} platform={platform} compact onSaved={onSaved} />
        </div>
      </div>
    </div>,
    document.body
  )
}
