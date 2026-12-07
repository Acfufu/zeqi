"use client"

import { normalizePlatformId, type PlatformId } from "@/lib/platforms"

const PLATFORM_LOGO_META: Record<Exclude<PlatformId, "soe">, { src: string; alt: string }> = {
  boss: { src: "/logos/boss-logo.png", alt: "BOSS直聘 Logo" },
  liepin: { src: "/logos/liepin-logo.png", alt: "猎聘 Logo" },
  job51: { src: "/logos/51job-logo.png", alt: "51job Logo" },
  zhilian: { src: "/logos/zhilian-logo.png", alt: "智联招聘 Logo" },
}

/**
 * 招聘平台品牌标识（四大商业平台离线静态 Logo + 央国企招聘矢量徽标）
 */
export default function PlatformBrandLogo({
  platform,
  className = "h-8 w-8",
  description,
}: {
  platform: string
  className?: string
  description?: string
}) {
  const pid = normalizePlatformId(platform)
  if (pid === "soe") {
    return (
      <span
        role="img"
        aria-label={description ?? "央国企招聘"}
        title={description ?? "央国企招聘"}
        className={`inline-flex items-center justify-center rounded-md bg-gradient-to-br from-[#b45309] to-[#92400e] text-[#fffbeb] shadow-xs select-none shrink-0 ${className}`}
      >
        <svg viewBox="0 0 24 24" className="h-[72%] w-[72%]" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
          <path d="M3 20h18" />
          <path d="M5 20V10l7-5 7 5v10" />
          <path d="M9 20v-5h6v5" />
          <path d="M12 5v4" />
        </svg>
      </span>
    )
  }
  const meta = PLATFORM_LOGO_META[pid]
  return (
    <img
      src={meta.src}
      alt={description ?? meta.alt}
      title={description}
      width={48}
      height={48}
      className={`object-contain select-none ${className}`}
    />
  )
}
