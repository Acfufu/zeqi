import { Trash2 } from 'lucide-react'

export default function DeleteTrackAction({ disabled, onClick }: { disabled?: boolean; onClick: () => void }) {
  return (
    <button
      type="button"
      disabled={disabled}
      onClick={onClick}
      className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs text-rose-600 transition-colors hover:bg-rose-50 focus-visible:bg-rose-50 focus-visible:outline-2 focus-visible:outline-rose-500 disabled:pointer-events-none disabled:opacity-50 dark:text-rose-400 dark:hover:bg-rose-950/30 dark:focus-visible:bg-rose-950/30"
    >
      <Trash2 aria-hidden="true" className="h-3.5 w-3.5 shrink-0" />
      删除此求职岗位
    </button>
  )
}
