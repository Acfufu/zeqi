import * as React from "react"

import { cn } from "@/lib/utils"

const Input = React.forwardRef<HTMLInputElement, React.ComponentProps<"input">>(
  ({ className, type, ...props }, ref) => {
    return (
      <input
        type={type}
        className={cn(
          "flex h-10 w-full rounded-xl px-3.5 py-2 text-sm",
          "border border-[#cbd5e1] dark:border-white/[0.16]",
          "bg-[#f8fafc] focus-visible:bg-white dark:bg-[#0d111a] text-foreground",
          "shadow-[0_1px_2px_rgba(15,23,42,0.03)] dark:shadow-none",
          "transition-colors duration-150",
          "hover:border-slate-400/80 dark:hover:border-white/25",
          "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500/25 focus-visible:border-blue-500/70 dark:focus-visible:border-blue-400/70",
          "file:border-0 file:bg-transparent file:text-sm file:font-medium file:text-foreground",
          "placeholder:text-slate-400 dark:placeholder:text-slate-500",
          "disabled:cursor-not-allowed disabled:opacity-55 disabled:bg-slate-50 dark:disabled:bg-white/[0.03]",
          className
        )}
        ref={ref}
        {...props}
      />
    )
  }
)
Input.displayName = "Input"

export { Input }
