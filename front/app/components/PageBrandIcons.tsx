'use client'

import type { ReactNode } from 'react'

type PageBrandIconProps = {
  size?: number
  className?: string
}

/**
 * 择栖（ZeQi）统一玉瓷底板（36×36，原生自适配 宋瓷天青 / 经典冷灰 / 深邃冷炭 三主题）
 *
 * 与侧边栏品牌徽标 BrandLogo 及全站轻透青瓷页头徽章保持同源质感：
 * - 浅色/天青：温润玉白叠 11% 主色青釉 + 极细 1px 釉边 + 顶部微光；
 * - 深邃冷炭：低眩光 18% 主色透釉 + 柔亮细框。
 */
function PorcelainIconTile({
  size = 36,
  label,
  className = '',
  children,
}: PageBrandIconProps & {
  label: string
  children: ReactNode
}) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 36 36"
      fill="none"
      xmlns="http://www.w3.org/2000/svg"
      role="img"
      aria-label={label}
      className={`shrink-0 text-primary drop-shadow-[0_1px_1.5px_rgba(25,107,103,0.08)] ${className}`}
    >
      {/* 浅色 / 宋瓷天青：素玉青釉底板 */}
      <rect
        x="0.75"
        y="0.75"
        width="34.5"
        height="34.5"
        rx="10.25"
        fill="#FFFFFF"
        fillOpacity="0.76"
        className="dark:hidden"
      />
      <rect
        x="0.75"
        y="0.75"
        width="34.5"
        height="34.5"
        rx="10.25"
        fill="currentColor"
        fillOpacity="0.11"
        stroke="currentColor"
        strokeOpacity="0.22"
        strokeWidth="1.15"
        className="dark:hidden"
      />
      <path
        d="M11 2 H25"
        stroke="#FFFFFF"
        strokeOpacity="0.85"
        strokeWidth="1"
        strokeLinecap="round"
        className="dark:hidden"
      />

      {/* 深邃冷炭：低眩光透釉底板 */}
      <rect
        x="0.75"
        y="0.75"
        width="34.5"
        height="34.5"
        rx="10.25"
        fill="currentColor"
        fillOpacity="0.18"
        stroke="currentColor"
        strokeOpacity="0.32"
        strokeWidth="1.15"
        className="hidden dark:block"
      />

      {children}
    </svg>
  )
}

/**
 * 简历中心原创徽章 ——「青笺玉卷」
 *
 * 设计意象：素玉折角简历笺 + 三行清晰排印线 + 右下角一枚朱砂微印，
 * 呼应择栖「栖」字印章与全站宋瓷克制雅致的视觉语言。
 */
export function ResumeCenterBrandIcon({ size = 36, className = '' }: PageBrandIconProps) {
  return (
    <PorcelainIconTile size={size} label="简历中心" className={className}>
      {/* 素白简历笺主体底色 */}
      <path
        d="M12.5 8 H20.2 L26 13.8 V25.5 C26 26.88 24.88 28 23.5 28 H12.5 C11.12 28 10 26.88 10 25.5 V10.5 C10 9.12 11.12 8 12.5 8 Z"
        fill="#FFFFFF"
        fillOpacity="0.88"
        className="dark:hidden"
      />
      <path
        d="M12.5 8 H20.2 L26 13.8 V25.5 C26 26.88 24.88 28 23.5 28 H12.5 C11.12 28 10 26.88 10 25.5 V10.5 C10 9.12 11.12 8 12.5 8 Z"
        fill="#0F172A"
        fillOpacity="0.58"
        className="hidden dark:block"
      />

      {/* 右上折角浅青晕染 */}
      <path
        d="M20.2 8.2 V12.3 C20.2 13.13 20.87 13.8 21.7 13.8 H25.8 Z"
        fill="currentColor"
        fillOpacity="0.22"
      />

      {/* 简历笺轮廓与折痕 */}
      <path
        d="M12.5 8 H20.2 L26 13.8 V25.5 C26 26.88 24.88 28 23.5 28 H12.5 C11.12 28 10 26.88 10 25.5 V10.5 C10 9.12 11.12 8 12.5 8 Z"
        stroke="currentColor"
        strokeWidth="1.6"
        strokeLinejoin="round"
      />
      <path
        d="M20.2 8.3 V12.3 C20.2 13.13 20.87 13.8 21.7 13.8 H25.7"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeLinecap="round"
        strokeLinejoin="round"
      />

      {/* 笺内排印短线（标题 / 正文 / 摘要层级） */}
      <path
        d="M13.4 14.4 H17.8"
        stroke="currentColor"
        strokeWidth="1.75"
        strokeLinecap="round"
      />
      <path
        d="M13.4 18.3 H22.6"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeOpacity="0.82"
        strokeLinecap="round"
      />
      <path
        d="M13.4 22.1 H18.0"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeOpacity="0.62"
        strokeLinecap="round"
      />

      {/* 择栖标志性右下角朱砂微印 */}
      <rect
        x="20.0"
        y="21.0"
        width="3.7"
        height="3.7"
        rx="0.95"
        className="fill-[#C84B37] dark:fill-[#EB6B56]"
      />
    </PorcelainIconTile>
  )
}

/**
 * 求职意向原创徽章 ——「择木定标」
 *
 * 设计意象：三道明暗分层的青瓷定标轨与玉珠滑块，首轨核心落一点朱砂定心，
 * 既与侧栏图标直觉同构，又传达「多方向择木、精准权衡」的决策秩序感。
 */
export function JobIntentBrandIcon({ size = 36, className = '' }: PageBrandIconProps) {
  return (
    <PorcelainIconTile size={size} label="求职意向" className={className}>
      {/* 第一轨：主意向定标轨（朱砂定心） */}
      <path
        d="M9 11.5 H18.8"
        stroke="currentColor"
        strokeWidth="1.75"
        strokeLinecap="round"
      />
      <path
        d="M24.2 11.5 H27"
        stroke="currentColor"
        strokeWidth="1.6"
        strokeOpacity="0.32"
        strokeLinecap="round"
      />
      <circle
        cx="21.5"
        cy="11.5"
        r="2.7"
        className="fill-white dark:fill-[#0F172A]"
        stroke="currentColor"
        strokeWidth="1.6"
      />
      <circle
        cx="21.5"
        cy="11.5"
        r="1.3"
        className="fill-[#C84B37] dark:fill-[#EB6B56]"
      />

      {/* 第二轨：薪资与筛选标尺 */}
      <path
        d="M9 18 H12.05"
        stroke="currentColor"
        strokeWidth="1.75"
        strokeLinecap="round"
      />
      <path
        d="M16.95 18 H27"
        stroke="currentColor"
        strokeWidth="1.6"
        strokeOpacity="0.32"
        strokeLinecap="round"
      />
      <circle
        cx="14.5"
        cy="18"
        r="2.45"
        className="fill-white/90 dark:fill-[#0F172A]"
      />
      <circle
        cx="14.5"
        cy="18"
        r="2.45"
        fill="currentColor"
        fillOpacity="0.2"
        stroke="currentColor"
        strokeWidth="1.6"
      />

      {/* 第三轨：权重与红线标尺 */}
      <path
        d="M9 24.5 H20.05"
        stroke="currentColor"
        strokeWidth="1.75"
        strokeLinecap="round"
      />
      <path
        d="M24.95 24.5 H27"
        stroke="currentColor"
        strokeWidth="1.6"
        strokeOpacity="0.32"
        strokeLinecap="round"
      />
      <circle
        cx="22.5"
        cy="24.5"
        r="2.45"
        className="fill-white/90 dark:fill-[#0F172A]"
      />
      <circle
        cx="22.5"
        cy="24.5"
        r="2.45"
        fill="currentColor"
        fillOpacity="0.2"
        stroke="currentColor"
        strokeWidth="1.6"
      />
    </PorcelainIconTile>
  )
}
