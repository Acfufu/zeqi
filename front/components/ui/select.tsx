import * as React from "react"
import { createPortal } from "react-dom"
import { ChevronDown } from "lucide-react"
import { cn } from "@/lib/utils"

type OptionItem = { value: string; label: React.ReactNode }

export interface SelectProps {
  value?: string
  onChange?: (e: { target: { value: string } }) => void
  placeholder?: string
  className?: string
  id?: string
  title?: string
  'aria-label'?: string
  disabled?: boolean
  children?: React.ReactNode
}

const Select = React.forwardRef<HTMLDivElement, SelectProps>(
  ({ className, children, value, onChange, placeholder, disabled, id, title, 'aria-label': ariaLabel, ...props }, ref) => {
    const [open, setOpen] = React.useState(false)
    const [mounted, setMounted] = React.useState(false)
    const wrapperRef = React.useRef<HTMLDivElement>(null)
    const buttonRef = React.useRef<HTMLButtonElement>(null)
    const dropdownRef = React.useRef<HTMLDivElement>(null)
    const [dropdownPosition, setDropdownPosition] = React.useState<{
      top: number
      left: number
      width: number
      maxHeight: number
      placeAbove: boolean
    } | null>(null)

    React.useEffect(() => {
      setMounted(true)
    }, [])

    const options = React.useMemo<OptionItem[]>(() => {
      return React.Children.toArray(children).flatMap((child) => {
        if (!React.isValidElement<React.ComponentProps<'option'>>(child) || child.type !== 'option') return []
        return [{ value: String(child.props.value ?? child.props.children), label: child.props.children }]
      })
    }, [children])

    const selected = options.find((o) => String(value ?? '') === String(o.value))

    const emitChange = (val: string) => onChange?.({ target: { value: val } })

    const updatePosition = React.useCallback(() => {
      if (buttonRef.current) {
        const rect = buttonRef.current.getBoundingClientRect()
        const viewportPadding = 12
        const gap = 6
        const maxMenuHeight = 240
        const spaceAbove = rect.top - gap - viewportPadding
        const spaceBelow = window.innerHeight - rect.bottom - gap - viewportPadding
        const placeAbove = spaceBelow < maxMenuHeight && spaceAbove > spaceBelow
        const safeLeft = Math.max(viewportPadding, Math.min(window.innerWidth - Math.max(rect.width, 160) - viewportPadding, rect.left))
        setDropdownPosition({
          top: placeAbove ? rect.top - gap : rect.bottom + gap,
          left: safeLeft,
          width: rect.width,
          maxHeight: Math.max(0, Math.min(maxMenuHeight, placeAbove ? spaceAbove : spaceBelow)),
          placeAbove,
        })
      }
    }, [])

    React.useLayoutEffect(() => {
      if (!open) {
        setDropdownPosition(null)
        return
      }
      updatePosition()
      const handleUpdate = () => updatePosition()
      window.addEventListener('scroll', handleUpdate, true)
      window.addEventListener('resize', handleUpdate)
      return () => {
        window.removeEventListener('scroll', handleUpdate, true)
        window.removeEventListener('resize', handleUpdate)
      }
    }, [open, updatePosition])

    React.useEffect(() => {
      if (!open) return
      const handleClickOutside = (event: MouseEvent) => {
        const target = event.target as Node
        const clickedButton = wrapperRef.current?.contains(target)
        const clickedDropdown = dropdownRef.current?.contains(target)

        if (!clickedButton && !clickedDropdown) {
          setOpen(false)
        }
      }

      const handleEscape = (event: KeyboardEvent) => {
        if (event.key !== 'Escape') return
        const confirmation = document.activeElement?.closest('[data-confirm-dialog]')
        if (confirmation && !confirmation.contains(buttonRef.current)) return
        event.preventDefault()
        event.stopImmediatePropagation()
        setOpen(false)
        buttonRef.current?.focus({ preventScroll: true })
      }

      document.addEventListener('mousedown', handleClickOutside)
      window.addEventListener('keydown', handleEscape, true)
      return () => {
        document.removeEventListener('mousedown', handleClickOutside)
        window.removeEventListener('keydown', handleEscape, true)
      }
    }, [open])

    return (
      <div ref={ref} {...props}>
        <div ref={wrapperRef} className="relative">
          <button
            ref={buttonRef}
            id={id as string}
            type="button"
            aria-label={ariaLabel}
            title={title}
            disabled={disabled}
            onClick={() => {
              if (!open) updatePosition()
              setOpen((v) => !v)
            }}
            className={cn(
              "relative flex h-10 w-full items-center justify-between gap-1.5 rounded-xl px-3.5 pr-8 text-sm text-left",
              "border border-[#cbd5e1] dark:border-white/[0.16]",
              "bg-[#f8fafc] focus:bg-white dark:bg-[#0d111a] text-foreground",
              "shadow-[0_1px_2px_rgba(15,23,42,0.03)] dark:shadow-none",
              "transition-colors duration-150",
              "hover:border-slate-400/80 dark:hover:border-white/25",
              disabled
                ? "cursor-not-allowed opacity-55 bg-slate-50 dark:bg-white/[0.03]"
                : "focus:outline-none focus:ring-2 focus:ring-blue-500/25 focus:border-blue-500/70 dark:focus:border-blue-400/70",
              className
            )}
          >
            <span className="truncate leading-none">{selected ? selected.label : (placeholder ?? '')}</span>
            <ChevronDown
              aria-hidden="true"
              className={cn(
                "pointer-events-none absolute right-2 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-slate-400 dark:text-slate-500 transition-transform duration-150",
                open && "rotate-180"
              )}
            />
          </button>

          {open && mounted && dropdownPosition && createPortal(
            <div
              ref={dropdownRef}
              className={cn(
                "dropdown-panel !z-[9999] p-1",
                dropdownPosition.placeAbove ? "origin-bottom-left" : "origin-top-left"
              )}
              style={{
                top: `${dropdownPosition.top}px`,
                left: `${dropdownPosition.left}px`,
                minWidth: `${dropdownPosition.width}px`,
                width: 'max-content',
                maxWidth: 'min(360px, calc(100vw - 24px))',
                maxHeight: dropdownPosition.maxHeight,
                transform: dropdownPosition.placeAbove ? 'translateY(-100%)' : undefined,
              }}
            >
              <ul className="space-y-0.5">
                {options.map((o) => {
                  const active = String(value ?? '') === String(o.value)
                  return (
                    <li
                      key={String(o.value)}
                      className={cn(
                        "group flex items-center justify-between gap-3 rounded-lg px-2.5 py-2 cursor-pointer transition-colors text-sm",
                        active
                          ? "bg-blue-500/10 text-blue-700 dark:bg-blue-500/18 dark:text-blue-300 font-medium"
                          : "text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-white/[0.07]"
                      )}
                      onClick={() => {
                        emitChange(String(o.value))
                        setOpen(false)
                      }}
                    >
                      <span className="flex items-center gap-2 min-w-0">
                        <span
                          className={cn(
                            "inline-block h-1.5 w-1.5 shrink-0 rounded-full transition-colors",
                            active ? "bg-blue-500 dark:bg-blue-400" : "bg-transparent"
                          )}
                        />
                        <span className="whitespace-nowrap">{o.label}</span>
                      </span>
                    </li>
                  )
                })}
              </ul>
            </div>,
            document.body
          )}
        </div>
      </div>
    )
  }
)
Select.displayName = "Select"

export { Select }
