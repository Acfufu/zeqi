"use client"

import { useEffect, useRef, useState } from "react"
import { Building2, ExternalLink, Loader2, PencilLine, Save, Trash2 } from "lucide-react"
import { InfoTip, Tooltip } from "@/components/ui/tooltip"
import { ConfirmDialog } from "@/components/ui/confirm-dialog"
import { API_BASE } from "@/lib/api"
import type { CompanySnapshot, EvidenceItem } from "./AiDeepReportPanel"

function extractBrandCore(companyName: string): string {
  const trimmed = companyName.trim()
  const cleaned = trimmed.replace(/(?:有限责任公司|股份有限公司|集团有限公司|有限公司|集团)$/, "").trim()
  return cleaned.length >= 2 ? cleaned : trimmed
}

function topicMeta(topic?: string | null): { label: string; cls: string } {
  switch ((topic || "").toUpperCase()) {
    case "COMMUNITY":
    case "RISK_REPUTATION":
      return { label: "社区口碑", cls: "bg-amber-500/15 text-amber-800 dark:text-amber-300" }
    case "COMPANY_PROFILE":
      return { label: "工商与融资", cls: "bg-indigo-500/15 text-indigo-700 dark:text-indigo-300" }
    case "INDUSTRY_OUTLOOK":
      return { label: "行业趋势", cls: "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300" }
    default:
      return { label: "公开来源", cls: "bg-sky-500/15 text-sky-700 dark:text-sky-300" }
  }
}

function buildQuickCheckLinks(companyName: string) {
  const q = encodeURIComponent(extractBrandCore(companyName))
  const qRisk = encodeURIComponent(`${extractBrandCore(companyName)} 避雷 评价`)
  return [
    { label: "知乎", href: `https://www.zhihu.com/search?type=content&q=${qRisk}` },
    { label: "小红书", href: `https://www.xiaohongshu.com/search_result?keyword=${qRisk}` },
    { label: "脉脉", href: `https://maimai.cn/web/search_center?type=feed&query=${q}` },
    { label: "企查查", href: `https://www.qcc.com/web/search?key=${q}` },
  ]
}

function formatShortTime(ts?: string | null) {
  if (!ts) return ""
  return ts.replace("T", " ").slice(0, 16)
}

export type SavedCompanyNotes = {
  userNotes: string
  updatedAt: string | null
  staleReportsMarked: number
  message: string
}

export default function CompanyResearchSection({
  companyName,
  industry,
  location,
  snapshot,
  evidences = [],
  userNotes,
  userNotesUpdatedAt,
  compact = false,
  onNotesSaved,
}: {
  companyName?: string | null
  industry?: string | null
  location?: string | null
  snapshot?: CompanySnapshot | null
  evidences?: EvidenceItem[]
  userNotes?: string | null
  userNotesUpdatedAt?: string | null
  compact?: boolean
  onNotesSaved?: (payload: SavedCompanyNotes) => void
}) {
  const effectiveCompany = (companyName || snapshot?.companyName || "").trim()
  const effectiveNotes = ((userNotes !== undefined ? userNotes : snapshot?.userNotes) ?? "").trim()
  const effectiveNotesAt = userNotesUpdatedAt !== undefined ? userNotesUpdatedAt : snapshot?.userNotesUpdatedAt
  const scopeKey = JSON.stringify([effectiveCompany, industry ?? "", location ?? ""])

  const [editing, setEditing] = useState(false)
  const [draft, setDraft] = useState(effectiveNotes)
  const [saving, setSaving] = useState(false)
  const [confirmClearOpen, setConfirmClearOpen] = useState(false)
  const [errorText, setErrorText] = useState<string | null>(null)
  const activeScopeRef = useRef(scopeKey)
  activeScopeRef.current = scopeKey
  const editingRef = useRef(editing)
  editingRef.current = editing
  const previousNotesRef = useRef(effectiveNotes)

  useEffect(() => {
    setDraft(effectiveNotes)
    setEditing(false)
    setSaving(false)
    setErrorText(null)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [scopeKey])

  useEffect(() => {
    const previous = previousNotesRef.current
    previousNotesRef.current = effectiveNotes
    setDraft((current) => !editingRef.current || current.trim() === previous ? effectiveNotes : current)
  }, [effectiveNotes])

  if (!effectiveCompany && !snapshot) return null

  const verifiedEvidences = evidences.filter((ev) => ev.url && ev.verified)
  const quickLinks = effectiveCompany ? buildQuickCheckLinks(effectiveCompany) : []

  const handleSaveNotes = async (nextNotes: string) => {
    if (!effectiveCompany || saving) return
    const targetScope = scopeKey
    try {
      setSaving(true)
      setErrorText(null)
      const res = await fetch(`${API_BASE}/api/scoring/company-research/notes`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          companyName: effectiveCompany,
          industry: industry ?? "",
          cityHint: location ?? "",
          userNotes: nextNotes,
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (activeScopeRef.current !== targetScope) return
      if (!res.ok || !data.success) {
        setErrorText(data.message || "保存人工背调备注失败")
        return
      }
      const savedText = typeof data.userNotes === "string" ? data.userNotes : nextNotes.trim()
      setDraft(savedText)
      setEditing(false)
      onNotesSaved?.({
        userNotes: savedText,
        updatedAt: data.updatedAt ?? null,
        staleReportsMarked: Number(data.staleReportsMarked ?? 0),
        message: data.message || "已保存人工背调备注",
      })
    } catch {
      if (activeScopeRef.current === targetScope) {
        setErrorText("保存人工背调备注失败，请检查后端连接")
      }
    } finally {
      if (activeScopeRef.current === targetScope) {
        setSaving(false)
      }
    }
  }

  return (
    <div
      className={
        compact
          ? "rounded-xl border border-slate-200/85 dark:border-white/10 p-3.5 space-y-2.5 text-xs"
          : "rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/75 dark:bg-white/[0.03] p-3 space-y-2 text-xs"
      }
    >
      {/* 标题与缓存版本 */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="font-semibold text-foreground flex items-center gap-1.5">
          {compact && <Building2 className="h-3.5 w-3.5 text-indigo-500 shrink-0" />}
          <span>{compact ? "公司背调快照" : "公司背调摘要"}</span>
          {snapshot?.legalEntityName && (
            <span className="font-normal text-muted-foreground">（{snapshot.legalEntityName}）</span>
          )}
        </span>
        {snapshot?.cacheVersion != null && snapshot.cacheVersion > 0 && (
          <span className="text-[10.5px] text-muted-foreground tabular-nums">
            缓存 v{snapshot.cacheVersion}
            {compact && snapshot.expiresAt ? ` · 有效期至 ${snapshot.expiresAt.slice(0, 10)}` : ""}
          </span>
        )}
      </div>

      {/* 背调正文摘要 */}
      {snapshot && (
        <div className="space-y-1 text-[11.5px] leading-5 text-foreground/85">
          {snapshot.businessSummary && (
            <p>
              {compact && <strong className="text-foreground">主营与定位：</strong>}
              {snapshot.businessSummary}
            </p>
          )}
          {compact && snapshot.fundingAndScale && (
            <p>
              <strong className="text-foreground">资金与规模：</strong>
              {snapshot.fundingAndScale}
            </p>
          )}
          {snapshot.reputationSummary && (
            <p className={compact ? "" : "text-muted-foreground"}>
              {compact && <strong className="text-foreground">舆情与风评：</strong>}
              {snapshot.reputationSummary}
            </p>
          )}
        </div>
      )}

      {/* 已验证公开来源链接（按社区口碑 / 工商融资 / 行业趋势打标） */}
      {verifiedEvidences.length > 0 && (
        <div className="pt-1.5 border-t border-slate-200/60 dark:border-white/10 space-y-1.5">
          {compact && (
            <div className="text-[11px] font-semibold text-muted-foreground flex items-center gap-1.5">
              <span>公开查证来源</span>
              <InfoTip content="仅保留经服务端白名单校验的真实网页来源，防止模型编造链接。" />
            </div>
          )}
          {compact ? (
            <div className="space-y-1.5">
              {verifiedEvidences.map((ev, idx) => {
                const tag = topicMeta(ev.queryTopic)
                return (
                  <div
                    key={idx}
                    className="rounded-lg bg-slate-50/90 dark:bg-white/5 px-2.5 py-2 text-[11.5px] space-y-0.5"
                  >
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex flex-wrap items-center gap-1.5 min-w-0">
                        <span className={`rounded px-1.5 py-0.2 text-[10px] font-medium shrink-0 ${tag.cls}`}>
                          {tag.label}
                        </span>
                        <a
                          href={ev.url!}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="font-medium text-blue-600 dark:text-blue-400 hover:underline inline-flex items-center gap-1 break-all"
                        >
                          {ev.title || ev.url}
                          <ExternalLink className="h-3 w-3 shrink-0" />
                        </a>
                      </div>
                      {ev.publishedDate && (
                        <span className="text-[10.5px] text-muted-foreground tabular-nums shrink-0">
                          {ev.publishedDate}
                        </span>
                      )}
                    </div>
                    {ev.snippet && <div className="text-muted-foreground leading-5 line-clamp-2">{ev.snippet}</div>}
                  </div>
                )
              })}
            </div>
          ) : (
            <div className="flex flex-wrap gap-1.5">
              {verifiedEvidences.slice(0, 6).map((ev, i) => {
                const tag = topicMeta(ev.queryTopic)
                return (
                  <Tooltip
                    key={i}
                    maxWidth={340}
                    content={
                      <div className="space-y-1">
                        <div className="font-semibold text-white">
                          [{tag.label}] {ev.title || ev.sourceName || ev.url}
                        </div>
                        {ev.publishedDate && <div className="text-[10.5px] text-slate-400">{ev.publishedDate}</div>}
                        {ev.snippet && <div className="text-[11px] text-slate-200 line-clamp-3">{ev.snippet}</div>}
                      </div>
                    }
                  >
                    <a
                      href={ev.url!}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="inline-flex items-center gap-1 rounded-md border border-slate-200/80 dark:border-white/10 bg-white dark:bg-[#171d29] px-2 py-0.5 text-[10.5px] font-medium text-blue-700 dark:text-blue-300 hover:underline max-w-full"
                    >
                      <span className={`rounded px-1 py-0 text-[9.5px] font-medium shrink-0 ${tag.cls}`}>
                        {tag.label}
                      </span>
                      <span className="truncate max-w-[220px]">{ev.title || ev.sourceName || ev.url}</span>
                      <ExternalLink className="h-2.5 w-2.5 shrink-0" />
                    </a>
                  </Tooltip>
                )
              })}
            </div>
          )}
        </div>
      )}

      {/* 快捷外链核查条（直达封闭社区 / 工商公开搜索） */}
      {quickLinks.length > 0 && (
        <div className="pt-1.5 border-t border-slate-200/60 dark:border-white/10 flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-1.5 text-[10.5px] text-muted-foreground">
            <span>一键核查：</span>
            {quickLinks.map((lnk) => (
              <a
                key={lnk.label}
                href={lnk.href}
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-0.5 rounded-md border border-slate-200/80 dark:border-white/10 bg-white/90 dark:bg-white/[0.04] px-1.5 py-0.5 text-[10.5px] font-medium text-foreground/85 hover:border-violet-400/60 hover:text-violet-700 dark:hover:text-violet-300 transition-colors"
              >
                {lnk.label}
                <ExternalLink className="h-2.5 w-2.5 opacity-70" />
              </a>
            ))}
          </div>
          {!editing && (
            <button
              type="button"
              onClick={() => setEditing(true)}
              className="inline-flex items-center gap-1 text-[11px] font-medium text-violet-700 dark:text-violet-300 hover:underline shrink-0"
            >
              <PencilLine className="h-3 w-3" />
              {effectiveNotes ? "编辑人工备注" : "补充人工背调"}
            </button>
          )}
        </div>
      )}

      {/* 人工背调备注展示 / 编辑区（高可信度一手信息，刷新缓存绝不覆盖） */}
      {!editing && effectiveNotes && (
        <div className="rounded-lg border border-violet-500/25 bg-violet-500/[0.06] px-2.5 py-2 space-y-1">
          <div className="flex items-center justify-between gap-2 text-[10.5px]">
            <span className="inline-flex items-center gap-1 font-semibold text-violet-800 dark:text-violet-300">
              <span>人工核实备注</span>
              <InfoTip content="一手人工核实信息优先级最高，刷新联网缓存不会覆盖；下次重评与生成面试攻略时自动参考。" />
            </span>
            {effectiveNotesAt && (
              <span className="text-muted-foreground tabular-nums">{formatShortTime(effectiveNotesAt)}</span>
            )}
          </div>
          <p className="text-[11.5px] leading-5 text-foreground/90 whitespace-pre-wrap privacy-mask-strong">{effectiveNotes}</p>
        </div>
      )}

      {editing && (
        <div className="rounded-lg border border-violet-500/30 bg-white dark:bg-[#171d29] p-2.5 space-y-2">
          <div className="flex items-center justify-between gap-2 text-[11px]">
            <span className="inline-flex items-center gap-1 font-semibold text-foreground">
              <span>人工背调备注</span>
              <InfoTip content="刷新联网缓存不会覆盖人工备注；保存后自动关联该公司所有同城同行业岗位。" />
            </span>
            <span className="text-[10.5px] text-muted-foreground tabular-nums">{draft.trim().length}/1500</span>
          </div>
          <textarea
            value={draft}
            disabled={saving}
            onChange={(e) => setDraft(e.target.value)}
            maxLength={1500}
            rows={3}
            placeholder="记录你在小红书 / 脉脉 / 内推打听到的真实信息，例如：大小周情况、试用期薪资、团队预算或面试体验..."
            className="w-full rounded-lg border border-slate-200 dark:border-white/15 bg-slate-50/60 dark:bg-black/20 px-2.5 py-1.5 text-[11.5px] leading-5 text-foreground focus:outline-none focus:ring-2 focus:ring-violet-500/40 resize-y privacy-mask-strong"
          />
          {errorText && <div className="text-[11px] text-rose-600 dark:text-rose-400">{errorText}</div>}
          <div className="flex flex-wrap items-center justify-between gap-2">
            {effectiveNotes ? (
              <button
                type="button"
                disabled={saving}
                onClick={() => setConfirmClearOpen(true)}
                className="inline-flex items-center gap-1 text-[11px] text-rose-600 dark:text-rose-400 hover:underline disabled:opacity-50"
              >
                <Trash2 className="h-3 w-3" /> 清空备注
              </button>
            ) : (
              <span />
            )}
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                disabled={saving}
                onClick={() => {
                  setDraft(effectiveNotes)
                  setEditing(false)
                  setErrorText(null)
                }}
                className="rounded-md border border-slate-200 dark:border-white/15 px-2.5 py-1 text-[11px] text-muted-foreground hover:text-foreground"
              >
                取消
              </button>
              <button
                type="button"
                disabled={saving || draft.trim() === effectiveNotes}
                onClick={() => void handleSaveNotes(draft)}
                className="inline-flex items-center gap-1 rounded-md bg-violet-600 hover:bg-violet-700 text-white px-2.5 py-1 text-[11px] font-medium disabled:opacity-50"
              >
                {saving ? <Loader2 className="h-3 w-3 animate-spin" /> : <Save className="h-3 w-3" />}
                保存备注
              </button>
            </div>
          </div>
        </div>
      )}

      <ConfirmDialog
        open={confirmClearOpen}
        onClose={() => setConfirmClearOpen(false)}
        onConfirm={async () => {
          await handleSaveNotes("")
          setConfirmClearOpen(false)
        }}
        tone="danger"
        title="清空人工背调备注？"
        subtitle={effectiveCompany || undefined}
        description="永久清空该公司的人工笔记，不影响公开联网背调缓存。"
        confirmLabel="确认清空"
        loading={saving}
        loadingLabel="清空中..."
      />
    </div>
  )
}
