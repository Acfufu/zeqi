"use client"

import * as React from "react"
import { cn } from "@/lib/utils"

export interface SwitchProps
  extends Omit<React.ButtonHTMLAttributes<HTMLButtonElement>, "onChange"> {
  checked: boolean
  onCheckedChange: (checked: boolean) => void
  /**
   * 尺寸规范：
   * - md（默认）：44×24px，用于卡片主开关与表单行
   * - sm：36×20px，用于紧凑工具条（如 AI 参谋顶栏）
   */
  size?: "sm" | "md"
  /**
   * 语义配色：
   * - default（默认）：跟随主题主色 --primary（宋瓷天青 #196b67 / 经典冷灰 / 深邃冷炭）
   * - caution：温和琥珀色，专用于自动批量打招呼/投递等外发动作高敏开关
   */
  tone?: "default" | "caution"
}

const Switch = React.forwardRef<HTMLButtonElement, SwitchProps>(
  (
    {
      checked,
      onCheckedChange,
      size = "md",
      tone = "default",
      disabled = false,
      className,
      onClick,
      ...props
    },
    ref
  ) => {
    const trackSize = size === "sm" ? "h-5 w-9" : "h-6 w-11"
    const thumbSize = size === "sm" ? "h-4 w-4" : "h-5 w-5"
    const thumbTranslate =
      size === "sm"
        ? checked
          ? "translate-x-4"
          : "translate-x-0"
        : checked
        ? "translate-x-5"
        : "translate-x-0"

    const activeTrack =
      tone === "caution"
        ? "bg-amber-500 hover:bg-amber-600 focus-visible:ring-amber-500/45"
        : "bg-primary hover:bg-primary/90 focus-visible:ring-ring"

    return (
      <button
        ref={ref}
        type="button"
        role="switch"
        aria-checked={checked}
        disabled={disabled}
        onClick={(e) => {
          onClick?.(e)
          if (!e.defaultPrevented && !disabled) {
            onCheckedChange(!checked)
          }
        }}
        className={cn(
          "relative inline-flex shrink-0 items-center rounded-full p-0.5 transition-colors duration-200 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-offset-2 focus-visible:ring-offset-background",
          trackSize,
          checked
            ? activeTrack
            : "bg-slate-300/90 hover:bg-slate-400/80 dark:bg-slate-600 dark:hover:bg-slate-500 focus-visible:ring-ring",
          disabled ? "cursor-not-allowed opacity-50" : "cursor-pointer",
          className
        )}
        {...props}
      >
        <span
          aria-hidden="true"
          className={cn(
            "pointer-events-none block rounded-full bg-white shadow-sm ring-0 transition-transform duration-200 ease-out",
            thumbSize,
            thumbTranslate
          )}
        />
      </button>
    )
  }
)
Switch.displayName = "Switch"

export { Switch }
