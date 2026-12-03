"use client"

import { normalizePlatformId, type PlatformId } from "@/lib/platforms"

const PLATFORM_LOGO_META: Record<PlatformId, { src: string; alt: string }> = {
  boss: { src: "/logos/boss-logo.png", alt: "BOSS直聘 Logo" },
  liepin: { src: "/logos/liepin-logo.png", alt: "猎聘 Logo" },
  job51: { src: "/logos/51job-logo.png", alt: "51job Logo" },
  zhilian: { src: "/logos/zhilian-logo.png", alt: "智联招聘 Logo" },
}

/**
 * 四大招聘平台官方公开 Logo（本地静态托管，离线可用）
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
  const meta = PLATFORM_LOGO_META[normalizePlatformId(platform)]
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
