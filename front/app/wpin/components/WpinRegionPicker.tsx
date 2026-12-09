'use client'

import { useMemo, useState } from 'react'
import { Check, ChevronRight, Globe, Search, Trash2, X } from 'lucide-react'
import { Input } from '@/components/ui/input'

export const WPIN_TARGET_REGION_LIMIT = 30

export interface WpinSubRegionNode {
  id: string
  label: string
  /** 存入 targetRegions 的整区筛选值（如「东南亚」「东非」「西亚」） */
  value: string
  countries: string[]
}

export interface WpinContinentNode {
  id: string
  label: string
  /** 存入 targetRegions 的整洲筛选值（如「亚洲」「非洲」） */
  value: string
  subRegions: WpinSubRegionNode[]
}

/**
 * 与外聘网原站「大洲 → 子区 → 国家/地区」结构对齐的三级地区目录。
 * 按整洲、整子区或具体国家和地区选择采集范围。
 */
export const WPIN_REGION_TREE: WpinContinentNode[] = [
  {
    id: 'asia',
    label: '亚洲',
    value: '亚洲',
    subRegions: [
      {
        id: 'east-asia',
        label: '东亚',
        value: '东亚',
        countries: ['中国大陆', '中国香港', '中国澳门', '中国台湾', '日本', '韩国', '朝鲜', '蒙古'],
      },
      {
        id: 'southeast-asia',
        label: '东南亚',
        value: '东南亚',
        countries: ['新加坡', '越南', '泰国', '印尼', '马来西亚', '柬埔寨', '菲律宾', '老挝', '缅甸', '文莱', '东帝汶'],
      },
      {
        id: 'south-asia',
        label: '南亚',
        value: '南亚',
        countries: ['巴基斯坦', '孟加拉', '印度', '斯里兰卡', '尼泊尔', '马尔代夫'],
      },
      {
        id: 'west-asia',
        label: '西亚（中东）',
        value: '西亚',
        countries: [
          '阿联酋', '沙特', '伊拉克', '卡塔尔', '阿曼', '科威特', '土耳其', '伊朗',
          '以色列', '约旦', '巴林', '黎巴嫩', '也门', '叙利亚', '阿塞拜疆', '格鲁吉亚', '亚美尼亚', '塞浦路斯',
        ],
      },
      {
        id: 'central-asia',
        label: '中亚',
        value: '中亚',
        countries: ['哈萨克斯坦', '乌兹别克斯坦', '吉尔吉斯斯坦', '塔吉克斯坦', '土库曼斯坦'],
      },
      {
        id: 'north-asia',
        label: '北亚',
        value: '北亚',
        countries: ['俄罗斯'],
      },
    ],
  },
  {
    id: 'africa',
    label: '非洲',
    value: '非洲',
    subRegions: [
      {
        id: 'east-africa',
        label: '东非',
        value: '东非',
        countries: [
          '肯尼亚', '坦桑尼亚', '乌干达', '埃塞俄比亚', '赞比亚', '津巴布韦', '卢旺达',
          '莫桑比克', '马达加斯加', '马拉维', '吉布提', '索马里', '南苏丹', '布隆迪', '毛里求斯',
        ],
      },
      {
        id: 'west-africa',
        label: '西非',
        value: '西非',
        countries: [
          '尼日利亚', '加纳', '科特迪瓦', '塞内加尔', '几内亚', '几内亚比绍', '贝宁', '多哥',
          '马里', '布基纳法索', '塞拉利昂', '尼日尔', '毛里塔尼亚', '利比里亚', '冈比亚',
        ],
      },
      {
        id: 'central-africa',
        label: '中非',
        value: '中非',
        countries: ['刚果(金)', '刚果(布)', '安哥拉', '喀麦隆', '乍得', '加蓬', '赤道几内亚', '中非共和国'],
      },
      {
        id: 'north-africa',
        label: '北非',
        value: '北非',
        countries: ['埃及', '摩洛哥', '阿尔及利亚', '突尼斯', '苏丹', '利比亚'],
      },
      {
        id: 'southern-africa',
        label: '南部非洲',
        value: '南部非洲',
        countries: ['南非', '纳米比亚', '博茨瓦纳'],
      },
    ],
  },
  {
    id: 'europe',
    label: '欧洲',
    value: '欧洲',
    subRegions: [
      {
        id: 'west-europe',
        label: '西欧',
        value: '西欧',
        countries: ['德国', '英国', '法国', '荷兰', '比利时', '瑞士', '奥地利', '爱尔兰', '卢森堡'],
      },
      {
        id: 'east-europe',
        label: '东欧',
        value: '东欧',
        countries: ['俄罗斯', '波兰', '塞尔维亚', '匈牙利', '捷克', '罗马尼亚', '保加利亚', '斯洛伐克', '克罗地亚', '北马其顿', '白俄罗斯', '乌克兰'],
      },
      {
        id: 'south-europe',
        label: '南欧',
        value: '南欧',
        countries: ['西班牙', '意大利', '葡萄牙', '希腊', '马耳他'],
      },
      {
        id: 'north-europe',
        label: '北欧',
        value: '北欧',
        countries: ['瑞典', '挪威', '芬兰', '丹麦', '冰岛'],
      },
    ],
  },
  {
    id: 'americas',
    label: '美洲',
    value: '美洲',
    subRegions: [
      {
        id: 'north-america',
        label: '北美洲',
        value: '北美洲',
        countries: ['美国', '加拿大', '墨西哥'],
      },
      {
        id: 'central-america',
        label: '中美洲 / 加勒比',
        value: '中美洲',
        countries: ['巴拿马', '哥斯达黎加', '古巴', '多米尼加', '牙买加'],
      },
      {
        id: 'south-america',
        label: '南美洲',
        value: '南美洲',
        countries: ['巴西', '智利', '秘鲁', '哥伦比亚', '阿根廷', '厄瓜多尔', '委内瑞拉', '玻利维亚', '乌拉圭', '巴拉圭', '圭亚那'],
      },
    ],
  },
  {
    id: 'oceania',
    label: '大洋洲',
    value: '大洋洲',
    subRegions: [
      {
        id: 'anz',
        label: '澳新',
        value: '澳新',
        countries: ['澳大利亚', '新西兰'],
      },
      {
        id: 'pacific-islands',
        label: '太平洋岛国',
        value: '太平洋岛国',
        countries: ['巴布亚新几内亚', '斐济', '所罗门群岛', '萨摩亚', '瓦努阿图'],
      },
    ],
  },
]

interface WpinRegionPickerProps {
  selectedRegions: string[]
  maxRegions?: number
  onToggleRegion: (token: string) => void
  onClearAll: () => void
}

export default function WpinRegionPicker({
  selectedRegions,
  maxRegions = WPIN_TARGET_REGION_LIMIT,
  onToggleRegion,
  onClearAll,
}: WpinRegionPickerProps) {
  const [activeContinentId, setActiveContinentId] = useState<string>('asia')
  const [activeSubRegionId, setActiveSubRegionId] = useState<string>('southeast-asia')
  const [searchQuery, setSearchQuery] = useState('')

  const selectedSet = useMemo(() => new Set(selectedRegions), [selectedRegions])
  const limitReached = selectedRegions.length >= maxRegions

  const activeContinent = useMemo(
    () => WPIN_REGION_TREE.find((c) => c.id === activeContinentId) ?? WPIN_REGION_TREE[0],
    [activeContinentId]
  )

  const activeSubRegion = useMemo(
    () =>
      activeContinent.subRegions.find((s) => s.id === activeSubRegionId) ??
      activeContinent.subRegions[0],
    [activeContinent, activeSubRegionId]
  )

  const countSelectedInSub = (sub: WpinSubRegionNode) => {
    let n = selectedSet.has(sub.value) ? 1 : 0
    for (const country of sub.countries) {
      if (selectedSet.has(country)) n++
    }
    return n
  }

  const countSelectedInContinent = (continent: WpinContinentNode) => {
    let n = selectedSet.has(continent.value) ? 1 : 0
    for (const sub of continent.subRegions) {
      n += countSelectedInSub(sub)
    }
    return n
  }

  const trimmedQuery = searchQuery.trim().toLowerCase()

  const searchResults = useMemo(() => {
    if (!trimmedQuery) return []
    const hits: Array<{ value: string; pathLabel: string; kind: '大洲' | '子区' | '国家/地区' }> = []
    const seen = new Set<string>()
    for (const c of WPIN_REGION_TREE) {
      if (c.label.toLowerCase().includes(trimmedQuery) && !seen.has(c.value)) {
        seen.add(c.value)
        hits.push({ value: c.value, pathLabel: c.label, kind: '大洲' })
      }
      for (const s of c.subRegions) {
        if ((s.label.toLowerCase().includes(trimmedQuery) || s.value.toLowerCase().includes(trimmedQuery)) && !seen.has(s.value)) {
          seen.add(s.value)
          hits.push({ value: s.value, pathLabel: `${c.label} / ${s.label}`, kind: '子区' })
        }
        for (const country of s.countries) {
          if (country.toLowerCase().includes(trimmedQuery) && !seen.has(country)) {
            seen.add(country)
            hits.push({ value: country, pathLabel: `${c.label} / ${s.label}`, kind: '国家/地区' })
          }
        }
      }
    }
    return hits.slice(0, 24)
  }, [trimmedQuery])

  const handleSelectContinent = (continent: WpinContinentNode) => {
    setActiveContinentId(continent.id)
    setActiveSubRegionId(continent.subRegions[0]?.id ?? '')
  }

  return (
    <div className="space-y-2.5">
      {/* 已选地区条 + 清空 */}
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border/70 bg-muted/25 px-3 py-2">
        <div className="flex flex-wrap items-center gap-1.5 min-w-0">
          <span className="text-[11px] font-medium text-muted-foreground shrink-0">
            已选 {selectedRegions.length} / {maxRegions}
          </span>
          {selectedRegions.length === 0 ? (
            <span className="inline-flex items-center gap-1 rounded-full border border-teal-500/30 bg-teal-500/10 px-2 py-0.5 text-[11px] font-medium text-teal-700 dark:text-teal-300">
              <Globe className="h-3 w-3" aria-hidden="true" />
              不限海外地区（采集全部国家）
            </span>
          ) : (
            selectedRegions.map((token) => (
              <span
                key={token}
                className="inline-flex items-center gap-1 rounded-full border border-primary/40 bg-primary/12 pl-2.5 pr-1.5 py-0.5 text-[11px] font-medium text-primary"
              >
                <span>{token}</span>
                <button
                  type="button"
                  onClick={() => onToggleRegion(token)}
                  aria-label={`移除地区 ${token}`}
                  className="inline-flex h-4 w-4 items-center justify-center rounded-full hover:bg-primary/20 transition-colors cursor-pointer"
                >
                  <X className="h-2.5 w-2.5" aria-hidden="true" />
                </button>
              </span>
            ))
          )}
        </div>
        {selectedRegions.length > 0 && (
          <button
            type="button"
            onClick={onClearAll}
            className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-muted-foreground hover:text-rose-600 hover:bg-rose-500/10 transition-colors shrink-0 cursor-pointer"
          >
            <Trash2 className="h-3 w-3" aria-hidden="true" />
            清空（不限）
          </button>
        )}
      </div>
      {limitReached && (
        <p id="wpin-region-limit" role="status" className="text-xs text-amber-700 dark:text-amber-300">
          当前最多启用 {maxRegions} 项地区，达到上限后可先移除已有选项。
        </p>
      )}

      {/* 快速搜索 */}
      <div className="relative">
        <Search
          className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-muted-foreground"
          aria-hidden="true"
        />
        <Input
          value={searchQuery}
          onChange={(e) => setSearchQuery(e.target.value)}
          placeholder="搜索大洲、子区或国家（如：东南亚、东非、沙特、日本）"
          aria-label="搜索海外地区"
          className="h-8 pl-8 pr-7 text-xs"
        />
        {searchQuery && (
          <button
            type="button"
            onClick={() => setSearchQuery('')}
            aria-label="清除搜索"
            className="absolute right-2 top-1/2 -translate-y-1/2 text-muted-foreground hover:text-foreground cursor-pointer"
          >
            <X className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        )}
      </div>

      {/* 搜索命中视图 或 三级联动视图 */}
      {trimmedQuery ? (
        <div className="rounded-xl border border-border/80 bg-background/85 p-2.5 max-h-56 overflow-y-auto">
          {searchResults.length === 0 ? (
            <div className="py-6 text-center text-xs text-muted-foreground">
              词表中未找到「{searchQuery.trim()}」，可直接在下方自定义框输入后保存
            </div>
          ) : (
            <div className="flex flex-wrap gap-1.5">
              {searchResults.map((hit) => {
                const active = selectedSet.has(hit.value)
                return (
                  <button
                    key={`${hit.kind}:${hit.value}`}
                    type="button"
                    aria-pressed={active}
                    disabled={limitReached && !active}
                    onClick={() => onToggleRegion(hit.value)}
                    className={`inline-flex items-center gap-1.5 rounded-lg border px-2.5 py-1.5 text-xs transition-colors cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed ${
                      active
                        ? 'border-primary bg-primary/14 text-primary font-semibold'
                        : 'border-border/80 bg-card hover:border-primary/40 text-foreground'
                    }`}
                  >
                    {active && <Check className="h-3 w-3 shrink-0" aria-hidden="true" />}
                    <span>{hit.value}</span>
                    <span className="text-[10px] text-muted-foreground font-normal">{hit.pathLabel}</span>
                  </button>
                )
              })}
            </div>
          )}
        </div>
      ) : (
        <div className="grid grid-cols-1 sm:grid-cols-[minmax(0,0.82fr)_minmax(0,1.02fr)_minmax(0,1.16fr)] rounded-xl border border-border/80 bg-background/90 overflow-hidden">
          {/* 第 1 栏：大洲 */}
          <div className="border-b sm:border-b-0 sm:border-r border-border/70 bg-muted/20">
            <div className="flex h-8 items-center px-2.5 text-[10.5px] font-semibold text-muted-foreground border-b border-border/60">
              1. 大洲
            </div>
            <div className="max-h-56 overflow-y-auto divide-y divide-border/40">
              <button
                type="button"
                onClick={onClearAll}
                className={`w-full flex items-center justify-between px-2.5 py-2 text-xs text-left transition-colors cursor-pointer ${
                  selectedRegions.length === 0
                    ? 'bg-teal-500/10 text-teal-700 dark:text-teal-300 font-semibold'
                    : 'text-muted-foreground hover:bg-muted/40 hover:text-foreground'
                }`}
              >
                <span>不限地区</span>
                {selectedRegions.length === 0 && <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />}
              </button>
              {WPIN_REGION_TREE.map((continent) => {
                const isActive = continent.id === activeContinent.id
                const count = countSelectedInContinent(continent)
                return (
                  <button
                    key={continent.id}
                    type="button"
                    onClick={() => handleSelectContinent(continent)}
                    className={`w-full flex items-center justify-between px-2.5 py-2 text-xs text-left transition-colors cursor-pointer ${
                      isActive
                        ? 'bg-primary/12 text-primary font-semibold'
                        : 'text-foreground/85 hover:bg-muted/40'
                    }`}
                  >
                    <span className="truncate">{continent.label}</span>
                    <span className="inline-flex items-center gap-1 shrink-0">
                      {count > 0 && (
                        <span className="rounded-full bg-primary/15 px-1.5 py-0.2 text-[10px] font-semibold text-primary tabular-nums">
                          {count}
                        </span>
                      )}
                      <ChevronRight className="h-3.5 w-3.5 opacity-55" aria-hidden="true" />
                    </span>
                  </button>
                )
              })}
            </div>
          </div>

          {/* 第 2 栏：子区 */}
          <div className="border-b sm:border-b-0 sm:border-r border-border/70 bg-muted/10">
            <div className="flex h-8 items-center justify-between gap-1 px-2.5 text-[10.5px] font-semibold text-muted-foreground border-b border-border/60">
              <span className="truncate">2. {activeContinent.label}子区</span>
              <button
                type="button"
                aria-pressed={selectedSet.has(activeContinent.value)}
                disabled={limitReached && !selectedSet.has(activeContinent.value)}
                onClick={() => onToggleRegion(activeContinent.value)}
                className={`shrink-0 whitespace-nowrap rounded px-1.5 py-0.5 text-[10px] font-medium transition-colors cursor-pointer disabled:opacity-50 disabled:cursor-not-allowed ${
                  selectedSet.has(activeContinent.value)
                    ? 'bg-primary text-primary-foreground'
                    : 'bg-muted hover:bg-primary/15 text-foreground/80 hover:text-primary'
                }`}
              >
                {selectedSet.has(activeContinent.value) ? `已选整${activeContinent.label}` : `选整${activeContinent.label}`}
              </button>
            </div>
            <div className="max-h-56 overflow-y-auto divide-y divide-border/40">
              {activeContinent.subRegions.map((sub) => {
                const isActive = sub.id === activeSubRegion.id
                const count = countSelectedInSub(sub)
                return (
                  <button
                    key={sub.id}
                    type="button"
                    onClick={() => setActiveSubRegionId(sub.id)}
                    className={`w-full flex items-center justify-between px-2.5 py-2 text-xs text-left transition-colors cursor-pointer ${
                      isActive
                        ? 'bg-primary/10 text-primary font-semibold'
                        : 'text-foreground/85 hover:bg-muted/40'
                    }`}
                  >
                    <span className="truncate">{sub.label}</span>
                    <span className="inline-flex items-center gap-1 shrink-0">
                      {count > 0 && (
                        <span className="rounded-full bg-primary/15 px-1.5 py-0.2 text-[10px] font-semibold text-primary tabular-nums">
                          {count}
                        </span>
                      )}
                      <ChevronRight className="h-3.5 w-3.5 opacity-55" aria-hidden="true" />
                    </span>
                  </button>
                )
              })}
            </div>
          </div>

          {/* 第 3 栏：国家 / 地区 */}
          <div className="bg-background">
            <div className="flex h-8 items-center px-2.5 text-[10.5px] font-semibold text-muted-foreground border-b border-border/60">
              <span className="truncate">3. {activeSubRegion.label}</span>
            </div>
            <div className="max-h-56 overflow-y-auto p-1.5 space-y-0.5">
              <label
                title={`选择整个${activeSubRegion.label}（不限具体国家）`}
                className="flex items-center gap-2 rounded-md px-2 py-1.5 text-xs hover:bg-muted/50 cursor-pointer border-b border-border/50 mb-1"
              >
                <input
                  type="checkbox"
                  checked={selectedSet.has(activeSubRegion.value)}
                  disabled={limitReached && !selectedSet.has(activeSubRegion.value)}
                  onChange={() => onToggleRegion(activeSubRegion.value)}
                  className="h-3.5 w-3.5 shrink-0 rounded accent-primary cursor-pointer disabled:cursor-not-allowed"
                />
                <span className={`truncate font-medium ${selectedSet.has(activeSubRegion.value) ? 'text-primary' : 'text-foreground'}`}>
                  整个{activeSubRegion.value}（不限）
                </span>
              </label>
              {activeSubRegion.countries.map((country) => {
                const checked = selectedSet.has(country)
                return (
                  <label
                    key={country}
                    className={`flex items-center gap-2 rounded-md px-2 py-1.5 text-xs transition-colors cursor-pointer ${
                      checked
                        ? 'bg-primary/10 text-primary font-medium'
                        : 'text-foreground/85 hover:bg-muted/50'
                    }`}
                  >
                    <input
                      type="checkbox"
                      checked={checked}
                      disabled={limitReached && !checked}
                      onChange={() => onToggleRegion(country)}
                      className="h-3.5 w-3.5 rounded accent-primary cursor-pointer disabled:cursor-not-allowed"
                    />
                    <span className="truncate">{country}</span>
                  </label>
                )
              })}
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
