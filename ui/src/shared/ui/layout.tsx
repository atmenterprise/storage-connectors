import { Fragment, useState, type ReactNode } from 'react'
import { cn } from '../../lib/utils'
import { Button, Icon, type IconName } from './primitives'

export interface Crumb { label: string; href?: string }

/** A page title with breadcrumbs, as in ATM Support (atm-support/src/components/layout/page-header.jsx). */
export function PageHeader({ crumbs = [], title, description, leading, actions }: {
  crumbs?: Crumb[]; title: ReactNode; description?: ReactNode; leading?: ReactNode; actions?: ReactNode
}) {
  return <div className="flex flex-col gap-4 py-8 sm:flex-row sm:items-end sm:justify-between sm:py-10">
    <div className="min-w-0">
      {crumbs.length > 0 && <nav aria-label="Breadcrumb" className="mb-4 text-sm text-muted-foreground">
        {crumbs.map((crumb, index) => <Fragment key={crumb.label}>
          {index > 0 && <span className="mx-1.5 text-border" aria-hidden="true">/</span>}
          {crumb.href ? <a href={crumb.href} className="hover:text-foreground">{crumb.label}</a>
            : <span className="text-foreground" aria-current="page">{crumb.label}</span>}
        </Fragment>)}
      </nav>}
      <div className="flex items-center gap-4">
        {leading}
        <div className="min-w-0">
          <h1 className="text-3xl font-semibold tracking-tight text-balance [overflow-wrap:anywhere] sm:text-4xl">{title}</h1>
          {description && <p className="mt-2 text-muted-foreground">{description}</p>}
        </div>
      </div>
    </div>
    {actions && <div className="flex shrink-0 flex-wrap gap-2">{actions}</div>}
  </div>
}

/** A centred, padded column, as in ATM Support. */
export function PageColumn({ children, className }: { children: ReactNode; className?: string }) {
  return <div className={cn('mx-auto w-full max-w-5xl px-4 pb-16 sm:px-6', className)}>{children}</div>
}

/** A bordered surface with an optional header. */
export function Card({ title, description, actions, children, className, id, flush }: {
  title?: ReactNode; description?: ReactNode; actions?: ReactNode; children?: ReactNode; className?: string
  id?: string; flush?: boolean
}) {
  const headingId = id ? id + '-title' : undefined
  return <section id={id} aria-labelledby={title ? headingId : undefined}
    className={cn('min-w-0 overflow-hidden rounded-xl border bg-card text-card-foreground shadow-xs', className)}>
    {(title || actions) && <div className={cn('flex flex-wrap items-start justify-between gap-3 px-5 pt-5', flush ? 'border-b pb-4' : 'pb-0')}>
      <div className="min-w-0">
        {title && <h2 id={headingId} className="text-[15px] font-semibold tracking-tight">{title}</h2>}
        {description && <p className="mt-1 text-sm text-muted-foreground">{description}</p>}
      </div>
      {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
    </div>}
    {children !== undefined && <div className={cn(!flush && 'px-5 py-4')}>{children}</div>}
  </section>
}

export function EmptyState({ icon, title, children, className }: {
  icon: IconName; title: ReactNode; children?: ReactNode; className?: string
}) {
  return <div role="status" className={cn('grid justify-items-center gap-2 rounded-xl border bg-card px-6 py-12 text-center', className)}>
    <span className="mb-1 grid size-10 place-items-center rounded-full bg-muted text-muted-foreground"><Icon name={icon} size={18} /></span>
    <strong className="text-sm font-medium">{title}</strong>
    {children && <div className="max-w-[46ch] text-sm text-muted-foreground">{children}</div>}
  </div>
}

function useCopy(value: string) {
  const [copied, setCopied] = useState(false)
  const copy = () => void navigator.clipboard?.writeText(value).then(() => {
    setCopied(true)
    setTimeout(() => setCopied(false), 1500)
  }).catch(() => {})
  return [copied, copy] as const
}

/** A value with a copy button. */
export function CopyField({ value, label }: { value: string; label: string }) {
  const [copied, copy] = useCopy(value)
  return <div className="flex min-w-0 items-center gap-2 rounded-md border bg-muted/50 py-1 pr-1 pl-2.5">
    <code className="min-w-0 flex-1 truncate text-[12.5px]" title={value}>{value}</code>
    <Button size="sm" variant="ghost" icon={copied ? 'check' : 'copy'} aria-label={`Copy ${label}`} onClick={copy}>
      {copied ? 'Copied' : 'Copy'}</Button>
  </div>
}

/** A copyable code sample. */
export function CodeBlock({ code, label }: { code: string; label: string }) {
  const [copied, copy] = useCopy(code)
  return <div className="relative min-w-0 overflow-hidden rounded-lg border bg-muted/60">
    <div className="flex items-center justify-between border-b px-3 py-1">
      <span className="text-xs font-medium text-muted-foreground">{label}</span>
      <Button size="sm" variant="ghost" icon={copied ? 'check' : 'copy'} aria-label={`Copy ${label}`} onClick={copy}>
        {copied ? 'Copied' : 'Copy'}</Button>
    </div>
    <pre className="overflow-x-auto px-4 py-3 text-[12.5px] leading-6"><code>{code}</code></pre>
  </div>
}

/** A row of tabs; the panels are rendered by the caller with matching ids. */
export function Tabs<T extends string>({ tabs, active, onChange, label }: {
  tabs: { id: T; label: string; icon?: IconName }[]; active: T; onChange: (id: T) => void; label: string
}) {
  return <div role="tablist" aria-label={label} className="flex gap-1 overflow-x-auto border-b">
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
      className={cn('-mb-px inline-flex h-10 items-center gap-1.5 border-b-2 px-3 text-[13px] font-medium whitespace-nowrap outline-none transition-colors focus-visible:ring-2 focus-visible:ring-ring/60',
        tab.id === active ? 'border-foreground text-foreground' : 'border-transparent text-muted-foreground hover:text-foreground')}>
      {tab.icon && <Icon name={tab.icon} size={14} />}{tab.label}
    </button>)}
  </div>
}

/** A numbered step, with the brand-yellow number of the ATM Support home page. */
export function Step({ number, title, children }: { number: number; title: ReactNode; children: ReactNode }) {
  return <li className="grid grid-cols-[32px_1fr] gap-x-3">
    <span className="grid size-7 place-items-center rounded-full bg-brand text-xs font-semibold text-brand-foreground">{number}</span>
    <div className="grid min-w-0 gap-2 pb-1">
      <h3 className="pt-0.5 text-[15px] font-semibold">{title}</h3>
      <div className="grid min-w-0 gap-3 text-sm leading-relaxed text-muted-foreground">{children}</div>
    </div>
  </li>
}
