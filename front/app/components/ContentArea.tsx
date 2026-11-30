"use client"
import { usePathname } from 'next/navigation'
import { ReactNode, useMemo } from 'react'
import { motion } from 'framer-motion'

export default function ContentArea({
  children,
  sidebarCollapsed = false,
}: {
  children: ReactNode
  sidebarCollapsed?: boolean
}) {
  const pathname = usePathname()

  const accentClass = useMemo(() => {
    switch (pathname) {
      case '/boss':
        return 'accent-teal'
      case '/liepin':
        return 'accent-orange'
      case '/51job':
        return 'accent-amber'
      case '/zhilian':
        return 'accent-sky'
      default:
        return ''
    }
  }, [pathname])

  return (
    <main
      className={`flex-1 ${
        sidebarCollapsed ? 'ml-[72px]' : 'ml-60'
      } transition-[margin-left] duration-200 ease-out bg-background content-bg ${accentClass} min-h-screen min-w-0`}
    >
      <motion.div
        key={pathname}
        initial={{ opacity: 0, y: 12 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.25, ease: "easeOut" }}
        className="container py-7"
      >
        {children}
      </motion.div>
    </main>
  )
}
