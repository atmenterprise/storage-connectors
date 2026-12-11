import { useState, type ReactNode } from 'react'
import { cn } from '../../lib/utils'
import { Button, Icon, type IconName } from './primitives'

/** Page title with an optional eyebrow and actions, as in the Koonj console. */
export function PageHeader({ title, description, eyebrow, actions, className }: {
  title: ReactNode; description?: ReactNode; eyebrow?: ReactNode; actions?: ReactNode; className?: string
}) {
  return <header className={cn('mb-6 flex flex-wrap items-end justify-between gap-x-6 gap-y-4', className)}>
    <div className="min-w-0">
      {eyebrow && <div className="mb-1.5 flex items-center gap-2 text-xs font-medium text-muted-foreground">{eyebrow}</div>}
      <h1 className="text-2xl leading-tight font-semibold tracking-tight [overflow-wrap:anywhere]">{title}</h1>
      {description && <p className="mt-1.5 max-w-[68ch] text-sm leading-relaxed text-muted-foreground">{description}</p>}
    </div>
    {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
  </header>
}

/** Bordered surface with an optional header, as in the Koonj console. */
export function Card({ title, description, actions, children, className, id, flush }: {
  title?: ReactNode; description?: ReactNode; actions?: ReactNode; children?: ReactNode; className?: string
  id?: string; flush?: boolean
}) {
  const headingId = id ? id + '-title' : undefined
  return <section id={id} aria-labelledby={title ? headingId : undefined} className={cn('panel overflow-hidden', className)}>
    {(title || actions) && <div className={cn('flex flex-wrap items-start justify-between gap-3 px-5 pt-4', flush ? 'border-b border-border pb-4' : 'pb-0')}>
      <div className="min-w-0">
        {title && <h2 id={headingId} className="text-[15px] font-semibold tracking-tight">{title}</h2>}
        {description && <p className="mt-1 text-[13px] leading-relaxed text-muted-foreground">{description}</p>}
      </div>
      {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
    </div>}
    {children !== undefined && <div className={cn(!flush && 'px-5 py-4')}>{children}</div>}
  </section>
}

export function EmptyState({ icon, title, children, className }: {
  icon: IconName; title: ReactNode; children?: ReactNode; className?: string
}) {
  return <div role="status" className={cn('flex flex-col items-center gap-2 px-6 py-10 text-center', className)}>
    <span className="mb-1 grid size-10 place-items-center rounded-full border border-border bg-surface-muted text-muted-foreground"><Icon name={icon} size={17} /></span>
    <strong className="text-sm font-medium">{title}</strong>
    {children && <p className="max-w-[46ch] text-[13px] leading-relaxed text-muted-foreground">{children}</p>}
  </div>
}

/** A value with a copy button. */
export function CopyField({ value, label }: { value: string; label: string }) {
  const [copied, setCopied] = useState(false)
  return <div className="flex min-w-0 items-center gap-2 rounded-md border border-border bg-surface-muted py-1 pr-1 pl-2.5">
    <code className="min-w-0 flex-1 truncate text-[12.5px]" title={value}>{value}</code>
    <Button size="sm" variant="quiet" icon={copied ? 'check' : 'copy'} aria-label={`Copy ${label}`}
      onClick={() => void navigator.clipboard?.writeText(value).then(() => {
        setCopied(true)
        setTimeout(() => setCopied(false), 1500)
      }).catch(() => {})}>{copied ? 'Copied' : 'Copy'}</Button>
  </div>
}

/** A copyable code sample. */
export function CodeBlock({ code, label }: { code: string; label: string }) {
  const [copied, setCopied] = useState(false)
  return <div className="relative min-w-0 overflow-hidden rounded-lg border border-border bg-surface-muted">
    <div className="flex items-center justify-between border-b border-border px-3 py-1.5">
      <span className="text-xs font-medium text-muted-foreground">{label}</span>
      <Button size="sm" variant="quiet" icon={copied ? 'check' : 'copy'} aria-label={`Copy ${label}`}
        onClick={() => void navigator.clipboard?.writeText(code).then(() => {
          setCopied(true)
          setTimeout(() => setCopied(false), 1500)
        }).catch(() => {})}>{copied ? 'Copied' : 'Copy'}</Button>
    </div>
    <pre className="overflow-x-auto px-3.5 py-3 text-[12.5px] leading-relaxed"><code>{code}</code></pre>
  </div>
}

/** A row of tabs; the panels are rendered by the caller with matching ids. */
export function Tabs<T extends string>({ tabs, active, onChange, label }: {
  tabs: { id: T; label: string; icon?: IconName }[]; active: T; onChange: (id: T) => void; label: string
}) {
  return <div role="tablist" aria-label={label} className="flex gap-1 overflow-x-auto border-b border-border">
    {tabs.map(tab => <button key={tab.id} type="button" role="tab" id={`tab-${tab.id}`} aria-controls={`panel-${tab.id}`}
      aria-selected={tab.id === active} tabIndex={tab.id === active ? 0 : -1} onClick={() => onChange(tab.id)}
      onKeyDown={event => {
        const index = tabs.findIndex(item => item.id === active)
        const next = event.key === 'ArrowRight' ? index + 1 : event.key === 'ArrowLeft' ? index - 1 : null
        if (next === null) return
        const target = tabs[(next + tabs.length) % tabs.length]
        onChange(target.id)
        document.getElementById(`tab-${target.id}`)?.focus()
      }}
      className={cn('-mb-px inline-flex h-9 items-center gap-1.5 border-b-2 px-3 text-[13px] font-medium whitespace-nowrap transition-colors',
        tab.id === active ? 'border-foreground text-foreground' : 'border-transparent text-muted-foreground hover:text-foreground')}>
      {tab.icon && <Icon name={tab.icon} size={14} />}{tab.label}
    </button>)}
  </div>
}

/** A numbered step with a title and body. */
export function Step({ number, title, children }: { number: number; title: ReactNode; children: ReactNode }) {
  return <li className="grid grid-cols-[28px_1fr] gap-x-3">
    <span className="grid size-6 place-items-center rounded-full border border-border bg-surface-muted text-xs font-semibold">{number}</span>
    <div className="grid min-w-0 gap-2 pb-1">
      <h3 className="text-[14px] font-semibold">{title}</h3>
      <div className="grid min-w-0 gap-3 text-[13px] leading-relaxed text-muted-foreground">{children}</div>
    </div>
  </li>
}
