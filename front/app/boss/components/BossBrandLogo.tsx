"use client"

import PlatformBrandLogo from "@/app/components/PlatformBrandLogo"

/**
 * Boss直聘平台标识（统一复用原创「宋瓷单字印」矢量组件）
 */
export default function BossBrandLogo({ className = "h-12 w-12" }: { className?: string }) {
  return <PlatformBrandLogo platform="boss" className={className} />
}
