import * as React from "react"
import { createPortal } from "react-dom"
import { ChevronDown } from "lucide-react"
import { cn } from "@/lib/utils"

type OptionItem = { value: string; label: React.ReactNode; text: string }

function extractOptionText(node: React.ReactNode): string {
  if (typeof node === "string" || typeof node === "number") return String(node)
  if (Array.isArray(node)) return node.map(extractOptionText).join("")
  if (React.isValidElement<{ children?: React.ReactNode }>(node)) {
    return extractOptionText(node.props.children)
  }
  return ""
}

export interface SelectProps {
  value?: string
  onChange?: (e: { target: { value: string } }) => void
  placeholder?: string
  className?: string
  menuClassName?: string
  id?: string
  title?: string
  'aria-label'?: string
  disabled?: boolean
  children?: React.ReactNode
}

const Select = React.forwardRef<HTMLDivElement, SelectProps>(
  ({ className, menuClassName, children, value, onChange, placeholder, disabled, id, title, 'aria-label': ariaLabel, ...props }, ref) => {
    const uid = React.useId().replace(/:/g, '')
    const listboxId = `zeqi-select-listbox-${uid}`
    const getOptionId = (index: number) => `zeqi-select-option-${uid}-${index}`

    const [open, setOpen] = React.useState(false)
    const [mounted, setMounted] = React.useState(false)
    const [activeIndex, setActiveIndex] = React.useState(-1)
    const [ownerDialogId, setOwnerDialogId] = React.useState<string | null>(null)
    const wrapperRef = React.useRef<HTMLDivElement>(null)
    const buttonRef = React.useRef<HTMLButtonElement>(null)
    const dropdownRef = React.useRef<HTMLDivElement>(null)
    const optionRefs = React.useRef<Array<HTMLLIElement | null>>([])
    const typeaheadRef = React.useRef<{ query: string; timer: number | null }>({ query: '', timer: null })
    const suppressTriggerClickUntilRef = React.useRef(0)
    const [dropdownPosition, setDropdownPosition] = React.useState<{
      top: number
      left: number
      width: number
      maxHeight: number
      placeAbove: boolean
    } | null>(null)

    React.useEffect(() => {
      setMounted(true)
      return () => {
        if (typeaheadRef.current.timer !== null) {
          window.clearTimeout(typeaheadRef.current.timer)
        }
      }
    }, [])

    const options = React.useMemo<OptionItem[]>(() => {
      return React.Children.toArray(children).flatMap((child) => {
        if (!React.isValidElement<React.ComponentProps<'option'>>(child) || child.type !== 'option') return []
        const val = String(child.props.value ?? child.props.children ?? '')
        const label = child.props.children
        return [{ value: val, label, text: extractOptionText(label).trim().toLowerCase() }]
      })
    }, [children])

    const selectedIndex = options.findIndex((o) => String(value ?? '') === String(o.value))
    const selected = selectedIndex >= 0 ? options[selectedIndex] : undefined

    // 若触发按钮开启了全局隐私遮蔽（privacy-mask / privacy-mask-strong），自动透传至 Portal 候选列表
    const inheritedPrivacyClass = React.useMemo(() => {
      if (menuClassName && /\bprivacy-mask(?:-strong)?\b/.test(menuClassName)) return ''
      if (!className) return ''
      if (/\bprivacy-mask-strong\b/.test(className)) return 'privacy-mask-strong'
      if (/\bprivacy-mask\b/.test(className)) return 'privacy-mask'
      return ''
    }, [className, menuClassName])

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

    const openMenu = React.useCallback((preferredIndex?: number) => {
      if (disabled || options.length === 0) return
      const fallbackIndex = selectedIndex >= 0 ? selectedIndex : 0
      const targetIndex =
        preferredIndex != null
          ? Math.max(0, Math.min(options.length - 1, preferredIndex))
          : fallbackIndex
      const ownerId =
        buttonRef.current?.closest('[data-confirm-dialog]')?.getAttribute('data-confirm-dialog-id') ?? null
      setOwnerDialogId(ownerId)
      updatePosition()
      setActiveIndex(targetIndex)
      setOpen(true)
    }, [disabled, options.length, selectedIndex, updatePosition])

    const closeMenu = React.useCallback((restoreFocus = false) => {
      setOpen(false)
      setActiveIndex(-1)
      if (restoreFocus) {
        requestAnimationFrame(() => buttonRef.current?.focus({ preventScroll: true }))
      }
    }, [])

    const commitOption = React.useCallback((idx: number) => {
      const opt = options[idx]
      if (!opt) return
      emitChange(String(opt.value))
      closeMenu(true)
    }, [options, closeMenu, onChange])

    const moveActiveIndex = React.useCallback((nextIndex: number) => {
      if (options.length === 0) return
      const clamped = Math.max(0, Math.min(options.length - 1, nextIndex))
      setActiveIndex(clamped)
    }, [options.length])

    const handleTypeahead = React.useCallback((char: string) => {
      if (options.length === 0) return
      const state = typeaheadRef.current
      if (state.timer !== null) window.clearTimeout(state.timer)
      state.query = (state.query + char.toLowerCase()).trim()
      state.timer = window.setTimeout(() => {
        state.query = ''
        state.timer = null
      }, 500)
      const start = activeIndex >= 0 ? (activeIndex + 1) % options.length : 0
      for (let offset = 0; offset < options.length; offset++) {
        const idx = (start + offset) % options.length
        if (options[idx].text.startsWith(state.query)) {
          setActiveIndex(idx)
          return
        }
      }
      const fuzzyIdx = options.findIndex((o) => o.text.includes(state.query))
      if (fuzzyIdx >= 0) setActiveIndex(fuzzyIdx)
    }, [activeIndex, options])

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

    // 展开后或键盘移动高亮项时，将真实焦点同步到对应 option 并确保可见
    React.useEffect(() => {
      if (!open || !dropdownPosition || activeIndex < 0) return
      const el = optionRefs.current[activeIndex]
      if (!el) return
      el.focus({ preventScroll: true })
      el.scrollIntoView({ block: 'nearest' })
    }, [open, dropdownPosition, activeIndex])

    React.useEffect(() => {
      if (!open) return
      const handleClickOutside = (event: MouseEvent) => {
        const target = event.target as Node
        const clickedButton = wrapperRef.current?.contains(target)
        const clickedDropdown = dropdownRef.current?.contains(target)

        if (!clickedButton && !clickedDropdown) {
          setOpen(false)
          setActiveIndex(-1)
        }
      }

      const handleEscape = (event: KeyboardEvent) => {
        if (event.key !== 'Escape') return
        const topDialog = Array.from(document.querySelectorAll('[data-confirm-dialog]')).at(-1)
        if (topDialog && topDialog.getAttribute('data-confirm-dialog-id') !== ownerDialogId) return
        const confirmation = document.activeElement?.closest('[data-confirm-dialog]')
        if (confirmation && !confirmation.contains(buttonRef.current)) return
        event.preventDefault()
        event.stopImmediatePropagation()
        setOpen(false)
        setActiveIndex(-1)
        buttonRef.current?.focus({ preventScroll: true })
      }

      const handleConfirmDialogOpened = (event: Event) => {
        const openedId = (event as CustomEvent<{ dialogId?: string }>).detail?.dialogId ?? null
        if (openedId !== ownerDialogId) {
          setOpen(false)
          setActiveIndex(-1)
        }
      }

      document.addEventListener('mousedown', handleClickOutside)
      window.addEventListener('keydown', handleEscape, true)
      window.addEventListener('zeqi:confirm-dialog-opened', handleConfirmDialogOpened)
      return () => {
        document.removeEventListener('mousedown', handleClickOutside)
        window.removeEventListener('keydown', handleEscape, true)
        window.removeEventListener('zeqi:confirm-dialog-opened', handleConfirmDialogOpened)
      }
    }, [open, ownerDialogId])

    const handleTriggerKeyDown = (event: React.KeyboardEvent<HTMLButtonElement>) => {
      if (disabled || options.length === 0) return
      if (event.key === 'ArrowDown') {
        event.preventDefault()
        if (!open) {
          openMenu(selectedIndex >= 0 ? selectedIndex : 0)
        } else {
          moveActiveIndex(activeIndex < 0 ? 0 : activeIndex + 1)
        }
      } else if (event.key === 'ArrowUp') {
        event.preventDefault()
        if (!open) {
          openMenu(selectedIndex >= 0 ? selectedIndex : options.length - 1)
        } else {
          moveActiveIndex(activeIndex < 0 ? options.length - 1 : activeIndex - 1)
        }
      } else if (event.key === 'Home') {
        event.preventDefault()
        openMenu(0)
      } else if (event.key === 'End') {
        event.preventDefault()
        openMenu(options.length - 1)
      }
    }

    const handleOptionKeyDown = (event: React.KeyboardEvent<HTMLLIElement>, idx: number) => {
      if (event.key === 'ArrowDown') {
        event.preventDefault()
        moveActiveIndex(idx + 1)
      } else if (event.key === 'ArrowUp') {
        event.preventDefault()
        moveActiveIndex(idx - 1)
      } else if (event.key === 'Home') {
        event.preventDefault()
        moveActiveIndex(0)
      } else if (event.key === 'End') {
        event.preventDefault()
        moveActiveIndex(options.length - 1)
      } else if (event.key === 'Enter') {
        event.preventDefault()
        event.stopPropagation()
        if (event.repeat) return
        // 阻止同一次 Enter 按键尾部的合成 click 在焦点还给触发按钮后把菜单重新撑开
        suppressTriggerClickUntilRef.current = performance.now() + 300
        commitOption(idx)
      } else if (event.key === ' ') {
        event.preventDefault()
        event.stopPropagation()
      } else if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        closeMenu(true)
      } else if (event.key === 'Tab') {
        // 先关闭弹层并将焦点还原到触发按钮，让浏览器按文档原顺序自然 Tab 到下一个控件
        setOpen(false)
        setActiveIndex(-1)
        buttonRef.current?.focus({ preventScroll: true })
      } else if (event.key.length === 1 && !event.ctrlKey && !event.metaKey && !event.altKey) {
        handleTypeahead(event.key)
      }
    }

    const handleOptionKeyUp = (event: React.KeyboardEvent<HTMLLIElement>, idx: number) => {
      if (event.key === ' ') {
        event.preventDefault()
        event.stopPropagation()
        suppressTriggerClickUntilRef.current = performance.now() + 300
        commitOption(idx)
      }
    }

    return (
      <div ref={ref} {...props}>
        <div ref={wrapperRef} className="relative">
          <button
            ref={buttonRef}
            id={id as string}
            type="button"
            role="combobox"
            aria-haspopup="listbox"
            aria-expanded={open}
            aria-controls={open ? listboxId : undefined}
            aria-activedescendant={open && activeIndex >= 0 ? getOptionId(activeIndex) : undefined}
            aria-label={ariaLabel}
            title={title}
            disabled={disabled}
            onPointerDown={() => {
              suppressTriggerClickUntilRef.current = 0
            }}
            onKeyDown={handleTriggerKeyDown}
            onClick={() => {
              if (performance.now() < suppressTriggerClickUntilRef.current) {
                suppressTriggerClickUntilRef.current = 0
                return
              }
              if (open) {
                closeMenu(false)
              } else {
                openMenu()
              }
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
                : "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500/35 focus-visible:border-blue-500/70 dark:focus-visible:border-blue-400/70",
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
              data-select-portal=""
              data-select-portal-owner={ownerDialogId ?? undefined}
              className={cn(
                "dropdown-panel p-1",
                ownerDialogId ? "!z-[10100]" : "!z-[9999]",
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
              <ul
                id={listboxId}
                role="listbox"
                aria-label={ariaLabel || title || placeholder || '选项列表'}
                className={cn("space-y-0.5", inheritedPrivacyClass, menuClassName)}
              >
                {options.map((o, idx) => {
                  const isSelected = String(value ?? '') === String(o.value)
                  const isActive = idx === activeIndex
                  return (
                    <li
                      key={String(o.value)}
                      ref={(el) => {
                        optionRefs.current[idx] = el
                      }}
                      id={getOptionId(idx)}
                      role="option"
                      aria-selected={isSelected}
                      tabIndex={isActive ? 0 : -1}
                      className={cn(
                        "group flex items-center justify-between gap-3 rounded-lg px-2.5 py-2 cursor-pointer transition-colors text-sm",
                        "focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-primary/55",
                        isSelected
                          ? "bg-blue-500/10 text-blue-700 dark:bg-blue-500/18 dark:text-blue-300 font-medium"
                          : isActive
                            ? "bg-slate-100 dark:bg-white/[0.08] text-slate-900 dark:text-white"
                            : "text-slate-700 dark:text-slate-200 hover:bg-slate-100 dark:hover:bg-white/[0.07]"
                      )}
                      onMouseEnter={() => setActiveIndex(idx)}
                      onKeyDown={(e) => handleOptionKeyDown(e, idx)}
                      onKeyUp={(e) => handleOptionKeyUp(e, idx)}
                      onClick={() => commitOption(idx)}
                    >
                      <span className="flex items-center gap-2 min-w-0">
                        <span
                          aria-hidden="true"
                          className={cn(
                            "inline-block h-1.5 w-1.5 shrink-0 rounded-full transition-colors",
                            isSelected ? "bg-blue-500 dark:bg-blue-400" : "bg-transparent"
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
