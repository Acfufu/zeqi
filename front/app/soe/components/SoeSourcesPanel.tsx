'use client'

import { useMemo, useRef, useState } from 'react'
import {
  AlertTriangle,
  CheckCircle2,
  ExternalLink,
  FileSpreadsheet,
  Globe,
  Loader2,
  MapPin,
  Plus,
  RefreshCw,
  RotateCcw,
  Search,
  Trash2,
  Upload,
  X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'
import type { SoeSourceItem, TableImportResult } from './soe-types'

interface Props {
  catalogVersion: string
  sources: SoeSourceItem[]
  onSourcesMutated: (change?: { id: string; enabled: boolean }) => Promise<void> | void
  onDataImported?: () => void
}

type TierTab =
  | 'ALL'
  | 'ENABLED'
  | 'L1_OFFICIAL_AGGREGATOR'
  | 'L4_OFFICIAL_NOTICE'
  | 'L2_ENTERPRISE_ATS'
  | 'CUSTOM'

const TIER_TABS: Array<{ key: TierTab; label: string }> = [
  { key: 'ALL', label: '全部来源' },
  { key: 'ENABLED', label: '已开启' },
  { key: 'L1_OFFICIAL_AGGREGATOR', label: '国家级聚合' },
  { key: 'L4_OFFICIAL_NOTICE', label: '省市国资委公告' },
  { key: 'L2_ENTERPRISE_ATS', label: '央企与银行官网' },
  { key: 'CUSTOM', label: '自定义源' },
]

export default function SoeSourcesPanel({
  catalogVersion,
  sources,
  onSourcesMutated,
  onDataImported,
}: Props) {
  const [activeTier, setActiveTier] = useState<TierTab>('ALL')
  const [searchText, setSearchText] = useState('')
  const [optimisticEnabled, setOptimisticEnabled] = useState<Record<string, boolean>>({})
  const [togglingIds, setTogglingIds] = useState<Record<string, boolean>>({})
  const [refreshingCatalog, setRefreshingCatalog] = useState(false)
  const [resettingId, setResettingId] = useState<string | null>(null)
  const [deletingId, setDeletingId] = useState<string | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)

  // 自定义源表单
  const [showCustomForm, setShowCustomForm] = useState(false)
  const [customEngine, setCustomEngine] = useState<'BEISEN_ZHIYE' | 'DAYEE_WECRUIT' | 'RSS_FEED'>('BEISEN_ZHIYE')
  const [customName, setCustomName] = useState('')
  const [customInput, setCustomInput] = useState('')
  const [customIndustry, setCustomIndustry] = useState('')
  const [customProvince, setCustomProvince] = useState('全国')
  const [addingCustom, setAddingCustom] = useState(false)

  // 外部 CSV / XLSX 表格导入面板
  const [showImportPanel, setShowImportPanel] = useState(false)
  const [importSourceName, setImportSourceName] = useState('')
  const [importingFile, setImportingFile] = useState(false)
  const [importResult, setImportResult] = useState<TableImportResult | null>(null)
  const fileInputRef = useRef<HTMLInputElement | null>(null)

  const isSourceEnabled = (s: SoeSourceItem) =>
    Object.prototype.hasOwnProperty.call(optimisticEnabled, s.id) ? optimisticEnabled[s.id] : s.enabled

  // 勾选即刻生效（与「参与采集」胶囊条一致，无需单独再找第二个保存按钮）
  const toggleSourceInstant = async (s: SoeSourceItem) => {
    if (togglingIds[s.id]) return
    const next = !isSourceEnabled(s)
    setOptimisticEnabled((prev) => ({ ...prev, [s.id]: next }))
    setTogglingIds((prev) => ({ ...prev, [s.id]: true }))
    try {
      const res = await fetch(`${API_BASE}/api/soe/sources/subscriptions`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ [s.id]: next }),
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data?.success) {
        await onSourcesMutated({ id: s.id, enabled: next })
        setOptimisticEnabled((prev) => {
          const copy = { ...prev }
          delete copy[s.id]
          return copy
        })
      } else {
        setOptimisticEnabled((prev) => {
          const copy = { ...prev }
          delete copy[s.id]
          return copy
        })
        setNotice({ ok: false, text: data?.message || `更新「${s.name}」订阅状态失败` })
      }
    } catch {
      setOptimisticEnabled((prev) => {
        const copy = { ...prev }
        delete copy[s.id]
        return copy
      })
      setNotice({ ok: false, text: `更新「${s.name}」失败，请检查后端连接` })
    } finally {
      setTogglingIds((prev) => {
        const copy = { ...prev }
        delete copy[s.id]
        return copy
      })
    }
  }

  const subscribedCount = useMemo(
    () => sources.filter((s) => isSourceEnabled(s)).length,
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [sources, optimisticEnabled]
  )

  const filteredSources = useMemo(() => {
    const q = searchText.trim().toLowerCase()
    const matched = sources.filter((s) => {
      if (activeTier === 'ENABLED' && !isSourceEnabled(s)) return false
      if (activeTier === 'CUSTOM' && !s.custom) return false
      if (
        activeTier !== 'ALL' &&
        activeTier !== 'ENABLED' &&
        activeTier !== 'CUSTOM' &&
        s.tier !== activeTier
      ) {
        return false
      }
      if (!q) return true
      const hay = [s.name, s.groupName, s.industry, s.province, s.officialDomain, s.description]
        .filter(Boolean)
        .join(' ')
        .toLowerCase()
      return hay.includes(q)
    })
    // 已开启的排在前面，其次随定位推荐，方便一眼核对当前生效清单
    return [...matched].sort((a, b) => {
      const ae = isSourceEnabled(a) ? 1 : 0
      const be = isSourceEnabled(b) ? 1 : 0
      if (ae !== be) return be - ae
      const ar = a.recommendedByCity ? 1 : 0
      const br = b.recommendedByCity ? 1 : 0
      if (ar !== br) return br - ar
      return 0
    })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sources, activeTier, searchText, optimisticEnabled])

  const handleResetCircuitBreaker = async (sourceId: string) => {
    try {
      setResettingId(sourceId)
      setNotice(null)
      const res = await fetch(`${API_BASE}/api/soe/sources/reset`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ sourceId }),
      })
      const data = await res.json().catch(() => ({}))
      setNotice({ ok: Boolean(res.ok && data?.success), text: data?.message || '已重置熔断状态' })
      await onSourcesMutated()
    } catch {
      setNotice({ ok: false, text: '重置失败，请检查后端连接' })
    } finally {
      setResettingId(null)
    }
  }

  const handleDeleteCustom = async (sourceId: string) => {
    try {
      setDeletingId(sourceId)
      setNotice(null)
      const res = await fetch(
        `${API_BASE}/api/soe/sources/custom?sourceId=${encodeURIComponent(sourceId)}`,
        { method: 'DELETE' }
      )
      const data = await res.json().catch(() => ({}))
      setNotice({ ok: Boolean(res.ok && data?.success), text: data?.message || '已删除自定义源' })
      await onSourcesMutated()
    } catch {
      setNotice({ ok: false, text: '删除失败，请检查后端连接' })
    } finally {
      setDeletingId(null)
    }
  }

  const handleAddCustomSource = async () => {
    if (!customName.trim() || !customInput.trim()) {
      setNotice({ ok: false, text: '请填写数据源名称与官网地址/租户名' })
      return
    }
    try {
      setAddingCustom(true)
      setNotice(null)
      const res = await fetch(`${API_BASE}/api/soe/sources/custom`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          engine: customEngine,
          name: customName.trim(),
          input: customInput.trim(),
          industry: customIndustry.trim() || '自定义',
          province: customProvince.trim() || '全国',
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data?.success) {
        setCustomName('')
        setCustomInput('')
        setCustomIndustry('')
        setShowCustomForm(false)
        setNotice({ ok: true, text: data.message || '已添加自定义官方源' })
        await onSourcesMutated()
      } else {
        setNotice({ ok: false, text: data?.message || '探测或添加自定义源失败' })
      }
    } catch {
      setNotice({ ok: false, text: '请求后端失败，请稍后重试' })
    } finally {
      setAddingCustom(false)
    }
  }

  const handleRefreshCatalog = async () => {
    try {
      setRefreshingCatalog(true)
      setNotice(null)
      const res = await fetch(`${API_BASE}/api/soe/catalog/refresh`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({}),
      })
      const data = await res.json().catch(() => ({}))
      setNotice({
        ok: Boolean(res.ok && data?.success),
        text: data?.message || (res.ok ? '官方源目录已刷新' : '刷新官方源目录失败'),
      })
      if (res.ok && data?.success) {
        await onSourcesMutated()
      }
    } catch {
      setNotice({ ok: false, text: '在线刷新官方源目录失败，请确认本机网络连接' })
    } finally {
      setRefreshingCatalog(false)
    }
  }

  const handleImportTableFile = async (file: File | null) => {
    if (!file) return
    try {
      setImportingFile(true)
      setNotice(null)
      setImportResult(null)
      const fd = new FormData()
      fd.append('file', file)
      if (importSourceName.trim()) {
        fd.append('sourceName', importSourceName.trim())
      }
      const res = await fetch(`${API_BASE}/api/soe/import/table`, {
        method: 'POST',
        body: fd,
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data?.success && data.data) {
        setImportResult(data.data as TableImportResult)
        setNotice({ ok: true, text: data.message || '外部招聘表已导入并完成评分' })
        onDataImported?.()
      } else {
        setNotice({ ok: false, text: data?.message || '导入表格失败' })
      }
    } catch {
      setNotice({ ok: false, text: '上传解析失败，请检查后端连接' })
    } finally {
      setImportingFile(false)
      if (fileInputRef.current) fileInputRef.current.value = ''
    }
  }

  const anyToggling = Object.keys(togglingIds).length > 0

  return (
    <Card>
      <CardHeader className="pb-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <CardTitle className="text-sm font-semibold flex items-center gap-2">
              <Globe className="h-4 w-4 text-primary" />
              官方数据源订阅目录
            </CardTitle>
            <span className="rounded-full border border-border/80 bg-muted/40 px-2 py-0.5 text-[11px] text-muted-foreground tabular-nums">
              已开启 {subscribedCount} / {sources.length}
            </span>
            {catalogVersion && (
              <span className="rounded-full bg-primary/10 px-2 py-0.5 text-[11px] font-medium text-primary tabular-nums">
                目录 v{catalogVersion}
              </span>
            )}
            <span className="text-[11px] text-muted-foreground hidden sm:inline">
              {anyToggling ? '同步中…' : '勾选即时生效'}
            </span>
          </div>

          <div className="flex flex-wrap items-center gap-1.5">
            <Button
              type="button"
              size="sm"
              variant="outline"
              onClick={() => {
                setShowImportPanel((v) => !v)
                setShowCustomForm(false)
              }}
              className="h-7 rounded-lg px-2.5 text-xs"
            >
              <FileSpreadsheet className="mr-1 h-3.5 w-3.5" />
              导入招聘表
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              onClick={() => {
                setShowCustomForm((v) => !v)
                setShowImportPanel(false)
              }}
              className="h-7 rounded-lg px-2.5 text-xs"
            >
              <Plus className="mr-1 h-3.5 w-3.5" />
              添加自定义源
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={refreshingCatalog}
              onClick={() => void handleRefreshCatalog()}
              className="h-7 rounded-lg px-2.5 text-xs"
            >
              {refreshingCatalog ? (
                <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />
              ) : (
                <RefreshCw className="mr-1 h-3.5 w-3.5" />
              )}
              在线刷新目录
            </Button>
          </div>
        </div>
      </CardHeader>

      <CardContent className="space-y-3.5">
        {notice && (
          <div
            role="status"
            className={`rounded-xl border px-3 py-2 text-xs flex items-center justify-between gap-2 ${
              notice.ok
                ? 'border-emerald-500/35 bg-emerald-500/10 text-emerald-800 dark:text-emerald-200'
                : 'border-rose-500/35 bg-rose-500/10 text-rose-700 dark:text-rose-200'
            }`}
          >
            <span>{notice.text}</span>
            <button type="button" onClick={() => setNotice(null)} aria-label="关闭提示" className="opacity-70 hover:opacity-100">
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        )}

        {/* 自定义官方源面板（北森 / 大易新版 / RSS） */}
        {showCustomForm && (
          <div className="rounded-xl border border-primary/30 bg-primary/[0.04] p-3.5 space-y-3">
            <div className="flex items-center justify-between">
              <div className="text-xs font-semibold text-foreground">添加自定义官方源（保存前自动实测连通性并防内网探测）</div>
              <button type="button" onClick={() => setShowCustomForm(false)} className="text-muted-foreground hover:text-foreground">
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="flex flex-wrap gap-1.5">
              {([
                { key: 'BEISEN_ZHIYE', label: '北森招聘官网 (*.zhiye.com)' },
                { key: 'DAYEE_WECRUIT', label: '大易新版 (wecruit.hotjob.cn/SU...)' },
                { key: 'RSS_FEED', label: '公开 RSS / Atom 订阅' },
              ] as const).map((opt) => (
                <button
                  key={opt.key}
                  type="button"
                  onClick={() => setCustomEngine(opt.key)}
                  className={`rounded-full border px-2.5 py-1 text-xs font-medium transition-colors ${
                    customEngine === opt.key
                      ? 'border-primary bg-primary text-primary-foreground'
                      : 'border-border bg-background text-muted-foreground hover:text-foreground'
                  }`}
                >
                  {opt.label}
                </button>
              ))}
            </div>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-2.5">
              <div className="space-y-1">
                <Label className="text-[11.5px]">单位或数据源名称</Label>
                <Input
                  value={customName}
                  onChange={(e) => setCustomName(e.target.value)}
                  placeholder="例如：中国铁建 / 某省城投集团"
                  className="h-8 text-xs"
                />
              </div>
              <div className="space-y-1">
                <Label className="text-[11.5px]">
                  {customEngine === 'BEISEN_ZHIYE'
                    ? '北森官网域名或租户前缀'
                    : customEngine === 'DAYEE_WECRUIT'
                    ? '大易新版链接或 SU 租户 ID'
                    : '公开 RSS / Atom 地址'}
                </Label>
                <Input
                  value={customInput}
                  onChange={(e) => setCustomInput(e.target.value)}
                  placeholder={
                    customEngine === 'BEISEN_ZHIYE'
                      ? '例如：https://genertec.zhiye.com 或 genertec'
                      : customEngine === 'DAYEE_WECRUIT'
                      ? '例如：https://wecruit.hotjob.cn/SU64.../pb/school.html'
                      : '例如：https://example.com/recruit/rss.xml'
                  }
                  className="h-8 text-xs"
                />
              </div>
              <div className="space-y-1">
                <Label className="text-[11.5px]">行业分类（选填）</Label>
                <Input
                  value={customIndustry}
                  onChange={(e) => setCustomIndustry(e.target.value)}
                  placeholder="例如：能源电力 / 金融 / 基建"
                  className="h-8 text-xs"
                />
              </div>
              <div className="space-y-1">
                <Label className="text-[11.5px]">所在省份（选填）</Label>
                <Input
                  value={customProvince}
                  onChange={(e) => setCustomProvince(e.target.value)}
                  placeholder="全国 或 广西"
                  className="h-8 text-xs"
                />
              </div>
            </div>
            <div className="flex justify-end gap-2">
              <Button type="button" size="sm" variant="outline" onClick={() => setShowCustomForm(false)} className="h-7 text-xs">
                取消
              </Button>
              <Button type="button" size="sm" disabled={addingCustom} onClick={() => void handleAddCustomSource()} className="h-7 text-xs">
                {addingCustom ? <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" /> : null}
                {addingCustom ? '探测连通中…' : '实测并添加'}
              </Button>
            </div>
          </div>
        )}

        {/* 外部只读表格导入面板（CSV / XLSX） */}
        {showImportPanel && (
          <div className="rounded-xl border border-primary/30 bg-primary/[0.04] p-3.5 space-y-3">
            <div className="flex items-center justify-between">
              <div className="text-xs font-semibold text-foreground">
                导入外部公开招聘表格（支持 .xlsx / .csv，本地原生解析，0-Key 自动排雷并评分）
              </div>
              <button type="button" onClick={() => setShowImportPanel(false)} className="text-muted-foreground hover:text-foreground">
                <X className="h-4 w-4" />
              </button>
            </div>
            <p className="text-[11.5px] text-muted-foreground leading-5">
              适合导入从学校就业网、国资委附件或公开汇总表下载的 Excel / CSV 文件。系统会自动识别「单位、岗位、地点、学历、专业、截止日期、链接」等列并去重入库。
            </p>
            <div className="flex flex-wrap items-end gap-2.5">
              <div className="flex-1 min-w-[200px] space-y-1">
                <Label className="text-[11.5px]">来源备注名（选填，留空则使用文件名）</Label>
                <Input
                  value={importSourceName}
                  onChange={(e) => setImportSourceName(e.target.value)}
                  placeholder="例如：2026 春招国企汇总表"
                  className="h-8 text-xs"
                />
              </div>
              <input
                ref={fileInputRef}
                type="file"
                accept=".xlsx,.csv,.tsv"
                className="hidden"
                onChange={(e) => void handleImportTableFile(e.target.files?.[0] ?? null)}
              />
              <Button
                type="button"
                size="sm"
                disabled={importingFile}
                onClick={() => fileInputRef.current?.click()}
                className="h-8 text-xs"
              >
                {importingFile ? <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" /> : <Upload className="mr-1 h-3.5 w-3.5" />}
                {importingFile ? '解析入库中…' : '选择 .xlsx / .csv 导入'}
              </Button>
            </div>
            {importResult && (
              <div className="rounded-lg border border-emerald-500/30 bg-background/80 p-2.5 text-xs space-y-1">
                <div className="font-medium text-emerald-700 dark:text-emerald-300">
                  <span className="privacy-mask">「{importResult.sourceName}」</span>导入完成：共解析 {importResult.totalRows} 行，新增 {importResult.importedNewCount} 岗，更新 {importResult.updatedExistingCount} 岗
                </div>
                {importResult.sampleTitles && importResult.sampleTitles.length > 0 && (
                  <div className="text-[11px] text-muted-foreground">
                     示例岗位：<span className="privacy-mask">{importResult.sampleTitles.join('；')}</span>
                  </div>
                )}
                {importResult.warnings && importResult.warnings.length > 0 && (
                  <div className="text-[11px] text-amber-700 dark:text-amber-300">
                    提示：{importResult.warnings.join('；')}
                  </div>
                )}
              </div>
            )}
          </div>
        )}

        {/* 分组标签与搜索框 */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-1.5">
            {TIER_TABS.map((t) => {
              const cnt =
                t.key === 'ALL'
                  ? sources.length
                  : t.key === 'ENABLED'
                  ? subscribedCount
                  : t.key === 'CUSTOM'
                  ? sources.filter((s) => s.custom).length
                  : sources.filter((s) => s.tier === t.key).length
              return (
                <button
                  key={t.key}
                  type="button"
                  onClick={() => setActiveTier(t.key)}
                  className={`rounded-full border px-2.5 py-1 text-xs font-medium transition-colors tabular-nums cursor-pointer ${
                    activeTier === t.key
                      ? 'border-primary bg-primary/12 text-primary'
                      : 'border-border/80 bg-background text-muted-foreground hover:text-foreground'
                  }`}
                >
                  {t.label} ({cnt})
                </button>
              )
            })}
          </div>
          <div className="relative w-full sm:w-56">
            <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-muted-foreground" />
            <Input
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
              placeholder="搜集团、省份或行业…"
              className="h-8 pl-8 text-xs"
            />
          </div>
        </div>

        {/* 源卡片网格（已开启优先排在最前） */}
        {filteredSources.length === 0 ? (
          <div className="rounded-xl border border-dashed border-border py-8 text-center text-xs text-muted-foreground">
            当前分组或关键词下暂无数据源
          </div>
        ) : (
          <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-2.5">
            {filteredSources.map((s) => {
              const checked = isSourceEnabled(s)
              const busy = Boolean(togglingIds[s.id])
              return (
                <div
                  key={s.id}
                  className={`rounded-xl border p-3 transition-colors flex flex-col justify-between gap-2 ${
                    checked
                      ? 'border-primary/40 bg-primary/[0.03]'
                      : 'border-border/75 bg-background/60 opacity-85'
                  }`}
                >
                  <div className="space-y-1.5">
                    <div className="flex items-start justify-between gap-2">
                      <label className="flex items-start gap-2 cursor-pointer min-w-0">
                        {busy ? (
                          <Loader2 className="mt-0.5 h-3.5 w-3.5 animate-spin text-primary shrink-0" />
                        ) : (
                          <input
                            type="checkbox"
                            checked={checked}
                            disabled={busy}
                            onChange={() => void toggleSourceInstant(s)}
                            className="mt-0.5 h-3.5 w-3.5 accent-primary cursor-pointer shrink-0"
                          />
                        )}
                        <div className="min-w-0">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span className="text-xs font-semibold text-foreground leading-snug break-words">
                              {s.name}
                            </span>
                            {s.recommendedByCity && (
                              <span className="inline-flex items-center gap-0.5 rounded-full bg-teal-500/12 px-1.5 py-0 text-[10px] font-medium text-teal-700 dark:text-teal-300 shrink-0">
                                <MapPin className="h-2.5 w-2.5" />
                                随定位推荐
                              </span>
                            )}
                          </div>
                          <div className="mt-0.5 flex flex-wrap items-center gap-1 text-[10.5px] text-muted-foreground">
                            {s.province && <span>{s.province}</span>}
                            {s.industry && <span>· {s.industry}</span>}
                            {s.officialDomain && <span className="font-mono text-[10px]">· {s.officialDomain}</span>}
                          </div>
                        </div>
                      </label>
                      <div className="flex items-center gap-1 shrink-0">
                        {s.homeUrl && (
                          <a
                            href={s.homeUrl}
                            target="_blank"
                            rel="noopener noreferrer"
                            title={`打开 ${s.name} 官网`}
                            className="inline-flex h-6 w-6 items-center justify-center rounded-md text-muted-foreground hover:bg-muted hover:text-foreground"
                          >
                            <ExternalLink className="h-3 w-3" />
                          </a>
                        )}
                        {s.custom && (
                          <button
                            type="button"
                            disabled={deletingId === s.id}
                            onClick={() => void handleDeleteCustom(s.id)}
                            title="删除自定义数据源"
                            className="inline-flex h-6 w-6 items-center justify-center rounded-md text-muted-foreground hover:bg-rose-500/10 hover:text-rose-600"
                          >
                            <Trash2 className="h-3 w-3" />
                          </button>
                        )}
                      </div>
                    </div>
                    {s.description && (
                      <p className="text-[11px] text-muted-foreground leading-4 line-clamp-2 pl-5">
                        {s.description}
                      </p>
                    )}
                  </div>

                  {/* 健康态与熔断操作行 */}
                  <div className="flex items-center justify-between gap-2 pl-5 pt-1 border-t border-border/50 text-[10.5px]">
                    {s.autoPaused ? (
                      <span className="inline-flex items-center gap-1 text-rose-600 dark:text-rose-400 font-medium truncate" title={s.lastError || undefined}>
                        <AlertTriangle className="h-3 w-3 shrink-0" />
                        连续失败已暂停
                      </span>
                    ) : s.lastSuccessAt ? (
                      <span className="inline-flex items-center gap-1 text-emerald-700 dark:text-emerald-300 tabular-nums">
                        <CheckCircle2 className="h-3 w-3 shrink-0" />
                        上次拉取 {s.lastFetchedCount} 条
                      </span>
                    ) : s.consecutiveFailures > 0 ? (
                      <span className="text-amber-700 dark:text-amber-300 truncate" title={s.lastError || undefined}>
                        近期失败 {s.consecutiveFailures} 次
                      </span>
                    ) : (
                      <span className="text-muted-foreground">待巡检 · 免登录</span>
                    )}

                    {s.autoPaused && (
                      <button
                        type="button"
                        disabled={resettingId === s.id}
                        onClick={() => void handleResetCircuitBreaker(s.id)}
                        className="inline-flex items-center gap-0.5 rounded px-1.5 py-0.5 font-medium text-primary hover:bg-primary/10 shrink-0"
                      >
                        <RotateCcw className="h-3 w-3" />
                        重试恢复
                      </button>
                    )}
                  </div>
                </div>
              )
            })}
          </div>
        )}
      </CardContent>
    </Card>
  )
}
