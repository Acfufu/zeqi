"use client"
import { ReactNode } from 'react'
import { motion } from 'framer-motion'
import { InfoTip } from '@/components/ui/tooltip'
import { WhaleBannerArt } from '@/app/components/WhaleThemeArt'

export default function PageHeader({
  icon,
  title,
  subtitle,
  infoTip,
  badge,
  iconClass = 'text-primary',
  accentBgClass = 'bg-primary/10 dark:bg-primary/20',
  rawIcon = false,
  compact = false,
  celadonArt,
  actions,
}: {
  icon: ReactNode
  title: string
  subtitle?: string
  infoTip?: ReactNode
  badge?: ReactNode
  iconClass?: string
  accentBgClass?: string
  rawIcon?: boolean
  compact?: boolean
  celadonArt?: 'perch' | 'bamboo'
  actions?: ReactNode
}) {
  return (
    <motion.div
      initial={{ opacity: 0, y: -12 }}
      animate={{ opacity: 1, y: 0 }}
      transition={{ duration: 0.35, ease: "easeOut" }}
      className={compact ? "mb-3" : "mb-8"}
    >
      <div
        className={`celadon-corners relative flex flex-wrap items-center gap-3.5 rounded-2xl bg-white dark:bg-[#171d29] border border-[#d7e0ec] dark:border-white/[0.11] shadow-[0_1px_2px_rgba(15,23,42,0.06),0_4px_12px_rgba(15,23,42,0.03)] dark:shadow-[0_2px_8px_rgba(0,0,0,0.35)] ${
          compact ? "px-5 py-3.5" : "p-5 gap-4"
        }`}
      >
        {celadonArt === 'perch' && (
          <div className="celadon-only pointer-events-none select-none absolute inset-0 overflow-hidden rounded-2xl" aria-hidden="true">
            <img
              src="/celadon-perch.png"
              alt=""
              className="hidden lg:block absolute right-[308px] bottom-0 h-[82px] w-auto object-contain object-bottom opacity-85 [mask-image:linear-gradient(to_right,black_0%,black_78%,transparent_100%)]"
            />
          </div>
        )}
        {celadonArt === 'bamboo' && (
          <div className="celadon-only pointer-events-none select-none absolute inset-0 overflow-hidden rounded-2xl" aria-hidden="true">
            <img
              src="/celadon-bamboo.png"
              alt=""
              className="hidden md:block absolute right-0 -top-1 h-[96px] w-auto object-contain object-right opacity-50 [mask-image:linear-gradient(to_right,transparent_0%,black_30%,black_100%)]"
            />
          </div>
        )}
        <div className="whale-only pointer-events-none select-none absolute inset-0 overflow-hidden rounded-2xl" aria-hidden="true">
          <WhaleBannerArt className="hidden md:block absolute right-6 bottom-0 h-[76px] w-auto max-w-[260px] opacity-65 [mask-image:linear-gradient(to_right,transparent_0%,black_25%,black_90%,transparent_100%)]" />
        </div>
        {rawIcon ? (
          <div className="relative z-10 shrink-0">{icon}</div>
        ) : (
          <motion.div
            initial={{ scale: 0.9 }}
            animate={{ scale: 1 }}
            transition={{ duration: 0.2 }}
            className={`relative z-10 ${compact ? "p-2.5" : "p-3.5"} rounded-xl ${accentBgClass} shrink-0`}
          >
            <span className={`${iconClass} text-2xl`}>{icon}</span>
          </motion.div>
        )}
        <div className="relative z-10 flex-1 min-w-[220px]">
          <div className="flex flex-wrap items-center gap-2">
            <h1 className={`${compact ? "text-xl" : "text-2xl"} font-bold tracking-tight text-slate-900 dark:text-slate-100`}>
              {title}
            </h1>
            {infoTip && <InfoTip content={infoTip} maxWidth={360} />}
            {badge}
          </div>
          {subtitle && (
            <p className="text-slate-500 dark:text-slate-400 mt-1 text-sm">
              {subtitle}
            </p>
          )}
        </div>
        {actions && (
          <div className="relative z-10 ml-auto flex flex-wrap items-center gap-2 max-w-full">
            {actions}
          </div>
        )}
      </div>
    </motion.div>
  )
}