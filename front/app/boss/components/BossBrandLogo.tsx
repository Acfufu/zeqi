"use client"

/**
 * Boss直聘官方公开 Logo（本地静态托管自 static.zhipin.com/v2/web/geek/images/logo.png，离线可用）
 */
export default function BossBrandLogo({ className = "h-12 w-12" }: { className?: string }) {
  return (
    <img
      src="/logos/boss-logo.png"
      alt="BOSS直聘 Logo"
      width={48}
      height={48}
      className={`object-contain select-none ${className}`}
    />
  )
}
