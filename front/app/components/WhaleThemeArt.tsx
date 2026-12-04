'use client'

import { useCallback, useEffect, useId, useRef, useState, useSyncExternalStore } from 'react'
import { useTheme } from 'next-themes'
import { X } from 'lucide-react'

const WHALE_RICE_STORAGE_KEY = 'zeqi_whale_rice_count_v1'
const WHALE_RICE_UPDATED_EVENT = 'zeqi:whale-rice-updated'
const WHALE_RICE_FEAST_EVENT = 'zeqi:whale-rice-feast'

const emptySubscribe = () => () => {}

const WHALE_FEED_LINES = [
  '这碗大白饭先炫为敬，马上帮你盯好岗~',
  'Token 吃饱了，干活筛选更有劲！',
  '摸鱼两分钟，绝不漏掉 S 级好岗',
  '再添半碗大白饭，心仪 Offer 稳稳到手',
  '热乎乎的大白饭配好薪资，今天运势拉满',
  '炫完这碗就去巡航，替你把雷区全排空',
  '蓝鲸女仆能量补给完毕，全速帮你择善木！',
]

function readStoredRiceCount(): number {
  if (typeof window === 'undefined') return 0
  try {
    const raw = window.localStorage.getItem(WHALE_RICE_STORAGE_KEY)
    const parsed = Number.parseInt(raw || '0', 10)
    return Number.isFinite(parsed) && parsed >= 0 ? parsed : 0
  } catch {
    return 0
  }
}

function writeStoredRiceCount(next: number) {
  if (typeof window === 'undefined') return
  try {
    window.localStorage.setItem(WHALE_RICE_STORAGE_KEY, String(next))
  } catch {}
  window.dispatchEvent(new CustomEvent(WHALE_RICE_UPDATED_EVENT, { detail: { count: next } }))
}

export function triggerWhaleRiceFeast(message?: string) {
  if (typeof window === 'undefined') return
  window.dispatchEvent(
    new CustomEvent(WHALE_RICE_FEAST_EVENT, {
      detail: {
        message:
          message ||
          '特大份冒尖大白饭已送达！大肥鱼吃饱喝足，祝你心仪 Offer 拿到手软~',
      },
    })
  )
}

export function useWhaleRiceCounter() {
  const [count, setCount] = useState<number>(0)

  useEffect(() => {
    setCount(readStoredRiceCount())
    const onUpdated = (e: Event) => {
      const detail = (e as CustomEvent<{ count?: number }>).detail
      if (typeof detail?.count === 'number') {
        setCount(detail.count)
      } else {
        setCount(readStoredRiceCount())
      }
    }
    const onStorage = (e: StorageEvent) => {
      if (e.key === WHALE_RICE_STORAGE_KEY) {
        setCount(readStoredRiceCount())
      }
    }
    window.addEventListener(WHALE_RICE_UPDATED_EVENT, onUpdated)
    window.addEventListener('storage', onStorage)
    return () => {
      window.removeEventListener(WHALE_RICE_UPDATED_EVENT, onUpdated)
      window.removeEventListener('storage', onStorage)
    }
  }, [])

  const feedRice = useCallback((bowls = 1) => {
    const current = readStoredRiceCount()
    const next = current + Math.max(1, bowls)
    writeStoredRiceCount(next)
    setCount(next)

    if (next === 10) {
      triggerWhaleRiceFeast('成就解锁「十碗干饭王」！大肥鱼算力拉满，好岗雷达全功率运转中~')
    } else if (next > 10 && next % 10 === 0) {
      triggerWhaleRiceFeast(`累计已投喂 ${next} 碗大白饭！大肥鱼饱得直吐泡泡，快挑几个 S 级好岗消化一下~`)
    }

    const line = WHALE_FEED_LINES[(next - 1) % WHALE_FEED_LINES.length]
    return { next, line }
  }, [])

  const rankLabel =
    count >= 20
      ? '满级大饭桶'
      : count >= 10
      ? '干饭王认证'
      : count >= 3
      ? '熟客加饭中'
      : count >= 1
      ? '已开饭'
      : '待投喂'

  return { count, feedRice, rankLabel }
}

/**
 * 还原大肥鱼白色围裙上的深蓝喷水小鲸鱼刺绣图标
 */
export function ApronWhaleIcon({ className = 'h-4 w-4' }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 28 24"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-hidden="true"
      className={className}
    >
      {/* 喷水小水花 */}
      <path
        d="M12.2 7.2C12.2 5.2 10.6 3.7 8.8 4.1M12.4 7.2C12.5 4.8 14.4 3.4 16.2 4.1M12.3 7.2V3.2"
        stroke="#6FB8E3"
        strokeWidth="1.5"
        strokeLinecap="round"
      />
      {/* 圆滚滚大肥鱼本体 + 上翘小鲸尾 */}
      <path
        d="M4.2 15.2C4.2 10.8 7.8 8 12.6 8C16.7 8 19.3 10.2 20.5 13.1C21.3 14.9 22.8 14.7 23.6 13.3C24 12.6 24.7 11.4 25.8 11.3C25.9 12.7 25.3 14.2 24.4 15.1C25.4 15.5 26.3 16.3 26.4 17.4C25.1 17.5 23.7 16.9 22.8 16.1C20.9 18.8 17.4 20.2 12.6 20.2C7.4 20.2 4.2 18.2 4.2 15.2Z"
        fill="currentColor"
      />
      {/* 浅色圆肚皮 */}
      <path
        d="M5.4 16.3C7.2 17.4 10.2 17.7 13.8 17.3C12.4 19 9.1 19.5 6.8 18.4C5.9 17.9 5.4 17.1 5.4 16.3Z"
        fill="#E4F0FB"
        fillOpacity="0.92"
      />
      {/* 灵动小眼睛 */}
      <circle cx="9.2" cy="13.4" r="1.05" fill="#F8FBFF" />
    </svg>
  )
}

/**
 * 热腾腾冒尖大白饭青花瓷碗（含木筷与微热气）
 */
export function SteamingRiceBowlIcon({ className = 'h-4 w-4' }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 28 28"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-hidden="true"
      className={className}
    >
      {/* 袅袅热气 */}
      <path
        className="whale-steam-wisp"
        d="M10.5 6.8C9.8 5.4 11.2 4.2 10.6 2.8M14.2 6.2C13.6 4.7 15 3.6 14.4 2.2M17.8 6.9C17.2 5.6 18.5 4.4 17.9 3.1"
        stroke="#7DB8E2"
        strokeWidth="1.35"
        strokeLinecap="round"
      />
      {/* 冒尖蓬松大白饭 */}
      <path
        d="M5.4 14.8C5.9 10.6 9.5 8.1 14 8.1C18.5 8.1 22.1 10.6 22.6 14.8H5.4Z"
        fill="#FFFFFF"
        stroke="#4B6C9E"
        strokeWidth="1.3"
        strokeLinejoin="round"
      />
      {/* 饭粒小高光 */}
      <circle cx="11.2" cy="11.6" r="0.85" fill="#DCE9F8" />
      <circle cx="15.2" cy="10.8" r="0.85" fill="#DCE9F8" />
      <circle cx="17.8" cy="12.5" r="0.85" fill="#DCE9F8" />
      {/* 一双木筷 */}
      <path d="M4.2 13.7L23.8 15.6" stroke="#C59852" strokeWidth="1.5" strokeLinecap="round" />
      <path d="M4.5 15.2L23.5 16.9" stroke="#AD7E3B" strokeWidth="1.35" strokeLinecap="round" />
      {/* 藏蓝描边青花瓷碗 */}
      <path
        d="M5.2 15.6H22.8C22.4 20.1 19 22.8 14 22.8C9 22.8 5.6 20.1 5.2 15.6Z"
        fill="#F4F8FE"
        stroke="#27335A"
        strokeWidth="1.45"
        strokeLinejoin="round"
      />
      {/* 碗身蓝鲸青花暗纹与圈足 */}
      <path d="M8.6 18.6C10.8 19.6 17.2 19.6 19.4 18.6" stroke="#3B6BB8" strokeWidth="1.3" strokeLinecap="round" />
      <path d="M10.4 22.8H17.6L17 24.8H11L10.4 22.8Z" fill="#27335A" />
    </svg>
  )
}

/**
 * 首页顶部横幅轻盈海浪 + 跃起小鲸鱼 + 漂浮大白饭彩蛋矢量底画
 */
export function WhaleBannerArt({ className = '' }: { className?: string }) {
  const uid = useId().replace(/:/g, '')
  const waveGradA = `whale-wave-a-${uid}`
  const waveGradB = `whale-wave-b-${uid}`
  return (
    <svg
      viewBox="0 0 360 88"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-hidden="true"
      className={className}
    >
      <defs>
        <linearGradient id={waveGradA} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0%" stopColor="#83BDE6" stopOpacity="0.28" />
          <stop offset="100%" stopColor="#3262AE" stopOpacity="0.16" />
        </linearGradient>
        <linearGradient id={waveGradB} x1="0" y1="0" x2="1" y2="0">
          <stop offset="0%" stopColor="#5D9AD4" stopOpacity="0.06" />
          <stop offset="55%" stopColor="#4B84C7" stopOpacity="0.22" />
          <stop offset="100%" stopColor="#232949" stopOpacity="0.18" />
        </linearGradient>
      </defs>

      {/* 远景柔和浪花 */}
      <path
        d="M16 74C64 56 106 66 154 52C206 37 248 54 300 38C324 31 344 33 360 40V88H16V74Z"
        fill={`url(#${waveGradA})`}
      />
      <path
        d="M42 82C98 63 142 74 198 58C246 44 294 60 360 48V88H42V82Z"
        fill={`url(#${waveGradB})`}
      />
      {/* 鎏金微弧浪线 */}
      <path
        d="M68 72C122 57 166 65 216 50C258 37 302 48 344 38"
        stroke="#C5A059"
        strokeOpacity="0.45"
        strokeWidth="1.2"
        strokeLinecap="round"
        strokeDasharray="3 5"
      />

      {/* 跃出水面的小鲸鱼剪影 */}
      <g transform="translate(226 15)">
        <path
          d="M18 12C18 7.5 14.5 5 11.8 5.5M18.4 12C18.6 7.4 22.3 4.8 25 5.8M18.2 12V4.5"
          stroke="#6AB5E2"
          strokeWidth="1.6"
          strokeLinecap="round"
        />
        <path
          d="M4 25C4 17.5 10.3 12.5 18.6 12.5C25.5 12.5 30 16.2 32.1 21.1C33.5 24.2 36.1 23.9 37.5 21.4C38.3 20.1 39.5 18.1 41.3 18C41.5 20.5 40.5 23 38.9 24.6C40.7 25.2 42.1 26.6 42.3 28.5C40.1 28.7 37.7 27.6 36.1 26.3C32.8 30.8 26.8 33.4 18.6 33.4C9.5 33.4 4 30 4 25Z"
          fill="#263159"
          fillOpacity="0.86"
        />
        <path
          d="M6.2 26.8C9.4 28.7 14.5 29.2 20.8 28.5C18.4 31.4 12.6 32.3 8.6 30.4C7 29.6 6.2 28.2 6.2 26.8Z"
          fill="#E4F1FC"
          fillOpacity="0.92"
        />
        <circle cx="12.6" cy="21.9" r="1.45" fill="#F8FBFF" />
        {/* 浅蓝蝴蝶结小点缀 */}
        <path d="M22.5 15.5L26 13.7V17.3L22.5 15.5Z" fill="#77BFE8" />
        <path d="M22.5 15.5L19.4 13.9V17.1L22.5 15.5Z" fill="#77BFE8" />
        <circle cx="22.5" cy="15.5" r="1.1" fill="#E8F5FF" />
      </g>

      {/* 浪尖旁悄悄漂着一碗冒热气的小大白饭（低调彩蛋） */}
      <g transform="translate(154 31) scale(0.92)">
        <path
          d="M10.5 7C9.9 5.6 11.2 4.5 10.6 3.1M14.2 6.4C13.6 5 15 3.9 14.4 2.5"
          stroke="#7CB8E2"
          strokeWidth="1.25"
          strokeLinecap="round"
        />
        <path
          d="M5.6 15C6.1 11 9.5 8.6 14 8.6C18.5 8.6 21.9 11 22.4 15H5.6Z"
          fill="#FFFFFF"
          stroke="#496C9E"
          strokeWidth="1.25"
        />
        <path d="M4.6 14.2L23.4 15.9" stroke="#C59852" strokeWidth="1.4" strokeLinecap="round" />
        <path
          d="M5.5 15.8H22.5C22.1 20 18.8 22.4 14 22.4C9.2 22.4 5.9 20 5.5 15.8Z"
          fill="#F5F9FF"
          stroke="#27335A"
          strokeWidth="1.35"
        />
        <path d="M8.8 18.7C11 19.6 17 19.6 19.2 18.7" stroke="#3A69B5" strokeWidth="1.2" strokeLinecap="round" />
      </g>

      {/* 气泡与香槟金星芒 */}
      <circle cx="198" cy="24" r="3.5" stroke="#76B7E3" strokeWidth="1.2" fill="#FFFFFF" fillOpacity="0.65" />
      <circle cx="210" cy="16" r="2" fill="#8CC5EB" fillOpacity="0.65" />
      <circle cx="294" cy="24" r="3" stroke="#76B7E3" strokeWidth="1.1" fill="#FFFFFF" fillOpacity="0.6" />
      <path
        d="M277 14L278.4 17.6L282 19L278.4 20.4L277 24L275.6 20.4L272 19L275.6 17.6L277 14Z"
        fill="#C8A560"
        fillOpacity="0.72"
      />
      <path
        d="M140 24L141 26.6L143.6 27.6L141 28.6L140 31.2L139 28.6L136.4 27.6L139 26.6L140 24Z"
        fill="#C8A560"
        fillOpacity="0.6"
      />
    </svg>
  )
}

const RAIN_DROPS = [
  { left: '6%', delay: '0s', duration: '2.9s', drift: '14px', rot: '14deg', kind: 'rice' as const },
  { left: '14%', delay: '0.35s', duration: '3.2s', drift: '-18px', rot: '-16deg', kind: 'whale' as const },
  { left: '23%', delay: '0.15s', duration: '2.8s', drift: '20px', rot: '12deg', kind: 'rice' as const },
  { left: '33%', delay: '0.5s', duration: '3.3s', drift: '-12px', rot: '-10deg', kind: 'rice' as const },
  { left: '44%', delay: '0.22s', duration: '3.0s', drift: '16px', rot: '18deg', kind: 'whale' as const },
  { left: '54%', delay: '0.42s', duration: '2.95s', drift: '-20px', rot: '-14deg', kind: 'rice' as const },
  { left: '64%', delay: '0.1s', duration: '3.15s', drift: '12px', rot: '15deg', kind: 'rice' as const },
  { left: '74%', delay: '0.48s', duration: '2.85s', drift: '-16px', rot: '-18deg', kind: 'whale' as const },
  { left: '84%', delay: '0.26s', duration: '3.25s', drift: '18px', rot: '12deg', kind: 'rice' as const },
  { left: '92%', delay: '0.08s', duration: '3.05s', drift: '-14px', rot: '-12deg', kind: 'rice' as const },
]

/**
 * 全局大白饭隐藏彩蛋层：
 * - 仅在激活「大肥鱼」皮肤时挂载监听，其他皮肤 0 监听、0 DOM 开销；
 * - 支持在页面空白处键入 `dabaifan` 或触发里程碑/隐藏按钮时弹出温柔的大白饭庆祝条与轻盈飘落动画；
 * - 自动遵守 prefers-reduced-motion（减弱动效模式下仅展示静态祝贺气泡）。
 */
export function WhaleEasterEggLayer() {
  const { theme } = useTheme()
  const mounted = useSyncExternalStore(emptySubscribe, () => true, () => false)
  const isWhale = mounted && theme === 'whale'

  const [feastId, setFeastId] = useState(0)
  const [toastMsg, setToastMsg] = useState<string | null>(null)
  const bufferRef = useRef('')
  const hideTimerRef = useRef<number | null>(null)

  const launchFeast = useCallback((message: string) => {
    setFeastId((prev) => prev + 1)
    setToastMsg(message)
    if (hideTimerRef.current) window.clearTimeout(hideTimerRef.current)
    hideTimerRef.current = window.setTimeout(() => {
      setToastMsg(null)
    }, 3900)
  }, [])

  useEffect(() => {
    if (!isWhale) {
      setToastMsg(null)
      return
    }

    const onFeastEvent = (e: Event) => {
      const msg =
        (e as CustomEvent<{ message?: string }>).detail?.message ||
        '特大份冒尖大白饭已送达！大肥鱼祝你 Offer 拿到手软~'
      launchFeast(msg)
    }

    const onKeyDown = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey || e.altKey || e.isComposing) return
      const target = e.target as HTMLElement | null
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT' ||
          target.isContentEditable)
      ) {
        return
      }
      if (e.key.length !== 1 || !/[a-zA-Z]/.test(e.key)) return

      const nextBuf = (bufferRef.current + e.key.toLowerCase()).slice(-12)
      bufferRef.current = nextBuf
      if (nextBuf.endsWith('dabaifan') || nextBuf.endsWith('baifan')) {
        bufferRef.current = ''
        const next = readStoredRiceCount() + 3
        writeStoredRiceCount(next)
        launchFeast(
          `隐藏暗号触发！大肥鱼一口炫掉 3 碗冒尖大白饭（累计 ${next} 碗），满血帮你盯 S 级好岗~`
        )
      }
    }

    window.addEventListener(WHALE_RICE_FEAST_EVENT, onFeastEvent)
    window.addEventListener('keydown', onKeyDown)
    return () => {
      window.removeEventListener(WHALE_RICE_FEAST_EVENT, onFeastEvent)
      window.removeEventListener('keydown', onKeyDown)
      if (hideTimerRef.current) window.clearTimeout(hideTimerRef.current)
    }
  }, [isWhale, launchFeast])

  if (!isWhale || !toastMsg) return null

  return (
    <>
      {/* 轻盈非阻塞大白饭小雨（减弱动效环境下由 CSS 隐藏） */}
      <div
        key={`rain-${feastId}`}
        aria-hidden="true"
        className="pointer-events-none fixed inset-0 z-[90] overflow-hidden motion-reduce:hidden"
      >
        {RAIN_DROPS.map((drop, idx) => (
          <span
            key={idx}
            className="whale-rain-drop absolute top-0"
            style={
              {
                left: drop.left,
                '--whale-fall-delay': drop.delay,
                '--whale-fall-duration': drop.duration,
                '--whale-fall-drift': drop.drift,
                '--whale-fall-rot': drop.rot,
              } as React.CSSProperties
            }
          >
            {drop.kind === 'rice' ? (
              <SteamingRiceBowlIcon className="h-7 w-7 drop-shadow-sm" />
            ) : (
              <ApronWhaleIcon className="h-6 w-6 text-[#2d4f94]/85 drop-shadow-sm" />
            )}
          </span>
        ))}
      </div>

      {/* 底部轻巧藏蓝鎏金彩蛋提示条 */}
      <div
        role="status"
        aria-live="polite"
        className="fixed bottom-5 right-5 z-[95] flex max-w-sm items-center gap-2.5 rounded-2xl border border-[#c5a059]/60 bg-[#232949]/95 px-3.5 py-2.5 text-xs text-[#f3f7ff] shadow-[0_14px_34px_rgba(20,27,56,0.34)] backdrop-blur-md animate-in fade-in slide-in-from-bottom-3 duration-200"
      >
        <span className="inline-flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-white/10 border border-[#c5a059]/40 overflow-hidden p-0.5">
          <img
            src="/whale-eat.webp"
            alt=""
            draggable={false}
            aria-hidden="true"
            className="h-full w-full object-contain"
          />
        </span>
        <div className="min-w-0 flex-1 leading-5">
          <div className="font-semibold text-[#f7e4ba]">大肥鱼 · 大白饭送达</div>
          <div className="text-[11.5px] text-[#dbe8fb]">{toastMsg}</div>
        </div>
        <button
          type="button"
          onClick={() => setToastMsg(null)}
          aria-label="关闭大白饭提示"
          className="rounded-lg p-1 text-[#9fb8de] hover:bg-white/10 hover:text-white transition-colors"
        >
          <X className="h-3.5 w-3.5" />
        </button>
      </div>
    </>
  )
}
