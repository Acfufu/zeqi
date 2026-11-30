'use client'

import { useId } from 'react'

/**
 * 择栖 (ZeQi) 原创东方韵味徽标 ——「墨羽栖枝」
 *
 * 设计意象：
 * - 青碧→靛蓝渐变栖鸟收翼落于书法舒展斜枝，枝梢萌发新叶，右上角一点朱砂印泥平衡留白；
 * - 呼应品牌 Slogan「良禽择善木而栖」，原生适配浅色冷灰与深色冷炭双主题（无水合闪烁）。
 */
export default function BrandLogo({
  size = 36,
  className = '',
}: {
  size?: number
  className?: string
}) {
  const uid = useId().replace(/:/g, '')
  const lightBgId = `zeqi-bg-l-${uid}`
  const darkBgId = `zeqi-bg-d-${uid}`
  const birdGradId = `zeqi-bird-${uid}`

  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 64 64"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      aria-label="择栖 ZeQi Logo"
      className={`shrink-0 ${className}`}
    >
      <defs>
        <linearGradient id={lightBgId} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0%" stopColor="#EFFBF8" />
          <stop offset="100%" stopColor="#E6F2FE" />
        </linearGradient>
        <linearGradient id={darkBgId} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0%" stopColor="#0E262E" />
          <stop offset="100%" stopColor="#121D32" />
        </linearGradient>
        <linearGradient id={birdGradId} x1="0.15" y1="0.85" x2="0.85" y2="0.15">
          <stop offset="0%" stopColor="#1D4ED8" />
          <stop offset="55%" stopColor="#0D9488" />
          <stop offset="100%" stopColor="#2DD4BF" />
        </linearGradient>
      </defs>

      {/* 浅色冷灰底板 */}
      <rect
        x="2"
        y="2"
        width="60"
        height="60"
        rx="16"
        fill={`url(#${lightBgId})`}
        stroke="#0D9488"
        strokeOpacity="0.24"
        strokeWidth="1.5"
        className="dark:hidden"
      />
      {/* 深色冷炭底板 */}
      <rect
        x="2"
        y="2"
        width="60"
        height="60"
        rx="16"
        fill={`url(#${darkBgId})`}
        stroke="#2DD4BF"
        strokeOpacity="0.32"
        strokeWidth="1.5"
        className="hidden dark:block"
      />

      {/* 一点朱砂朝阳（传统印泥点睛） */}
      <circle cx="48.5" cy="16.5" r="3.4" fill="#E05A47" />

      {/* 书法舒展斜枝（浅/深双色自适配） */}
      <path
        d="M11 47.6 Q29 44.2 51.8 35.8 Q53 35.3 52.4 34.4 Q51.7 33.7 50.4 34.2 Q28.8 41.6 11.2 44.7 Q10 45 10.2 46.3 Q10.3 47.5 11 47.6 Z"
        className="fill-[#0F766E] dark:fill-[#5EEAD4]"
        opacity="0.88"
      />

      {/* 枝头新芽青叶 */}
      <path
        d="M44.5 36.2 C46.5 31.4 50.2 28.4 54.4 27.6 C53.4 31.8 50.2 35.2 44.5 36.2 Z"
        fill="#14B8A6"
      />

      {/* 栖枝青鸟主体 */}
      <path
        d="M44.2 19.8 C41.4 18.8 39.2 17.5 37.2 16.5 C34.2 15.1 30.2 16.4 28.2 19.6 C24.6 25.2 21.4 31.2 13.8 39.6 C20.6 38.6 25.8 38.2 30.8 40 C37.2 39.2 41.4 33.4 40.9 25.8 C40.8 23.6 41.6 21.6 44.2 19.8 Z"
        fill={`url(#${birdGradId})`}
      />

      {/* 翼羽留白高光 */}
      <path
        d="M34.2 22.8 C29.4 26.8 25.8 31.6 20 36.5 C26.4 34.6 31.8 31.8 35.2 26.8 C36 25.4 35.4 23.1 34.2 22.8 Z"
        className="fill-white/50 dark:fill-teal-100/35"
      />

      {/* 灵动点睛 */}
      <circle
        cx="38.2"
        cy="20.4"
        r="1.15"
        className="fill-white dark:fill-[#0E262E]"
      />
    </svg>
  )
}
