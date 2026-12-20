import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react'
import { groupStores, matchesStore, type Store } from '../catalog/stores'
import { StoreIcon } from '../shared/ui/ConnectorIcon'
import { Icon, type IconName } from '../shared/ui/primitives'
import { cn } from '../lib/utils'
import { routes } from './router'

export const repository = 'https://github.com/atmenterprise/storage-connectors'

const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform)
const shortcutLabel = isMac ? '⌘B' : 'Ctrl+B'

/** Whether the sidebar is collapsed to icons, remembered per browser as in ATM Support. Ctrl/⌘ + B toggles it. */
function useSidebarCollapsed() {
  const [collapsed, setCollapsed] = useState(() => {
    try { return localStorage.getItem('storage-connectors-sidebar') === 'collapsed' } catch { return false }
  })
  const toggle = useCallback(() => setCollapsed(previous => {
    try { localStorage.setItem('storage-connectors-sidebar', previous ? 'expanded' : 'collapsed') } catch { /* private mode */ }
    return !previous
  }), [])
  useEffect(() => {
    function onKey(event: KeyboardEvent) {
      if (event.key.toLowerCase() !== 'b' || !(event.metaKey || event.ctrlKey) || event.altKey || event.shiftKey) return
      if ((event.target as Element | null)?.closest?.('input, textarea, select, [contenteditable="true"]')) return
      event.preventDefault()
      toggle()
    }
    addEventListener('keydown', onKey)
    return () => removeEventListener('keydown', onKey)
  }, [toggle])
  return [collapsed, toggle] as const
}

function useDarkTheme() {
  const [dark, setDark] = useState(() => typeof document !== 'undefined' && document.documentElement.classList.contains('dark'))
  const toggle = () => {
    const next = !dark
    document.documentElement.classList.toggle('dark', next)
    try { localStorage.setItem('storage-connectors-theme', next ? 'dark' : 'light') } catch { /* private mode */ }
    setDark(next)
  }
  return [dark, toggle] as const
}

const navItemClass = 'group flex h-8 w-full min-w-0 items-center gap-2.5 rounded-md px-2 text-[13px] font-medium whitespace-nowrap text-muted-foreground outline-none transition-colors hover:bg-sidebar-accent hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60 aria-[current=page]:bg-sidebar-accent aria-[current=page]:text-foreground'

function NavItem({ href, label, title, active, collapsed, children, badge }: {
  href: string; label: string; title?: string; active: boolean; collapsed: boolean; children: ReactNode; badge?: ReactNode
}) {
  return <a href={href} aria-current={active ? 'page' : undefined} aria-label={collapsed ? label : undefined}
    title={collapsed ? label : title} className={cn(navItemClass, collapsed && 'justify-center px-0')}>
    <span className="grid size-4 shrink-0 place-items-center opacity-90 group-aria-[current=page]:opacity-100">{children}</span>
    {!collapsed && <span className="min-w-0 flex-1 truncate">{label}</span>}
    {!collapsed && badge}
  </a>
}

function ActionItem({ label, icon, collapsed, onClick, href }: {
  label: string; icon: IconName; collapsed: boolean; onClick?: () => void; href?: string
}) {
  const content = <>
    <Icon name={icon} className="opacity-80" />
    {!collapsed && <span className="truncate">{label}</span>}
    {!collapsed && href && <Icon name="external" size={12} className="ml-auto opacity-60" />}
  </>
  const className = cn(navItemClass, collapsed && 'justify-center px-0')
  return href
    ? <a href={href} rel="noopener noreferrer" target="_blank" title={collapsed ? label : undefined} aria-label={collapsed ? label : undefined} className={className}>{content}</a>
    : <button type="button" onClick={onClick} title={collapsed ? label : undefined} aria-label={collapsed ? label : undefined} className={className}>{content}</button>
}

export interface ShellProps {
  stores: Store[]
  /** The key of the store on screen, if any. */
  activeStore?: string
  home: boolean
  loading: boolean
  children: ReactNode
}

/**
 * The left panel: every store, grouped as on the catalog page, each with its brand mark or icon. Collapsed, it shows
 * the icons alone, with their names as tooltips.
 */
function Sidebar({ stores, activeStore, home, loading, collapsed, onToggle, drawer, onClose }: Omit<ShellProps, 'children'> & {
  collapsed: boolean; onToggle?: () => void; drawer?: boolean; onClose?: () => void
}) {
  const [filter, setFilter] = useState('')
  const [dark, toggleTheme] = useDarkTheme()
  const groups = groupStores(stores.filter(store => matchesStore(store, filter)))
  const toggleLabel = collapsed ? 'Expand sidebar' : 'Collapse sidebar'

  return <aside aria-label="Stores" className={cn('flex shrink-0 flex-col border-r bg-sidebar transition-[width] duration-200',
    drawer ? 'h-full w-72 shadow-xl' : cn('max-md:hidden', collapsed ? 'w-[60px]' : 'w-64'))}>
    <div className={cn('group/brand relative flex h-14 shrink-0 items-center gap-1 px-3', collapsed && 'justify-center px-0')}>
      <a href={routes.catalog} aria-label="Storage connector catalog home" className={cn(
        'flex min-w-0 flex-1 items-center gap-2.5 rounded-md p-1 outline-none transition-opacity focus-visible:ring-2 focus-visible:ring-ring/60',
        collapsed && 'flex-none group-hover/brand:opacity-0 group-has-[button:focus-visible]/brand:opacity-0')}>
        <img src="./favicon.svg" alt="" className="size-7 shrink-0 rounded-md" />
        {!collapsed && <span className="grid min-w-0 leading-tight">
          <strong className="text-[15px] font-semibold tracking-tight">Storage Connectors</strong>
          <small className="truncate text-[11px] text-muted-foreground">Apps That Matter</small>
        </span>}
      </a>
      {drawer
        ? <button type="button" onClick={onClose} aria-label="Close menu" className="grid size-8 shrink-0 place-items-center rounded-md text-muted-foreground outline-none hover:bg-sidebar-accent hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60">
            <Icon name="x" /></button>
        : <button type="button" onClick={onToggle} aria-label={toggleLabel} aria-expanded={!collapsed} aria-controls="store-navigation"
            title={`${toggleLabel} (${shortcutLabel})`} className={cn(
              'grid size-8 shrink-0 place-items-center rounded-md text-muted-foreground outline-none transition-colors hover:bg-sidebar-accent hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60',
              collapsed && 'absolute inset-0 m-auto opacity-0 group-hover/brand:opacity-100 focus-visible:opacity-100')}>
            <Icon name="panel" /></button>}
    </div>

    {!collapsed && <div className="px-3 pb-1">
      <label className="relative block">
        <span className="sr-only">Find a store</span>
        <Icon name="search" size={14} className="pointer-events-none absolute top-1/2 left-2.5 -translate-y-1/2 text-muted-foreground" />
        <input type="search" value={filter} onChange={event => setFilter(event.target.value)} autoComplete="off" placeholder="Find a store"
          className="h-8 w-full rounded-md border bg-background pr-2 pl-8 text-[13px] outline-none placeholder:text-muted-foreground focus-visible:border-ring focus-visible:ring-[3px] focus-visible:ring-ring/50" />
      </label>
    </div>}

    <nav id="store-navigation" aria-label="Stores by group" className="min-h-0 flex-1 overflow-y-auto px-3 py-2">
      <NavItem href={routes.catalog} label="All stores" active={home} collapsed={collapsed}><Icon name="grid" /></NavItem>
      {loading && !collapsed && <p className="px-2 py-3 text-[13px] text-muted-foreground">Loading the catalog…</p>}
      {!loading && filter && !groups.length && <p className="px-2 py-3 text-[13px] text-muted-foreground">No stores match “{filter}”.</p>}
      {groups.map(({ group, stores: items }) => <section key={group.id} aria-labelledby={`nav-${group.id}`} className="mt-3">
        {collapsed ? <hr className="mx-1 mb-2 border-border" />
          : <h2 id={`nav-${group.id}`} className="mb-1 flex items-center justify-between px-2 text-[11px] font-medium text-muted-foreground">
              {group.title}<span className="tabular-nums opacity-70">{items.length}</span></h2>}
        <ul className="grid grid-cols-[minmax(0,1fr)] gap-0.5" aria-label={collapsed ? group.title : undefined}>{items.map(store => <li key={store.key}>
          <NavItem href={routes.store(store.connector.id, store.preset)} label={store.name} active={store.key === activeStore}
            title={`${store.name} · ${store.connector.displayName} connector`} collapsed={collapsed}
            badge={store.isNew && <span className="shrink-0 rounded-full bg-brand px-1.5 text-[10px] leading-4 font-semibold text-brand-foreground">New</span>}>
            <StoreIcon connectorId={store.connector.id} preset={store.preset} icon={store.icon}
              kind={store.connector.descriptor.capabilities?.kind} size={16} />
          </NavItem>
        </li>)}</ul>
      </section>)}
    </nav>

    <div className="grid shrink-0 gap-0.5 border-t p-2">
      <ActionItem label={dark ? 'Light theme' : 'Dark theme'} icon={dark ? 'sun' : 'moon'} collapsed={collapsed} onClick={toggleTheme} />
      <ActionItem label="Source on GitHub" icon="code" collapsed={collapsed} href={repository} />
    </div>
  </aside>
}

/** The app frame of ATM Support (atm-support/src/components/layout/app-shell.jsx): sidebar, top bar and a scrolling main. */
export function AppShell({ children, ...props }: ShellProps) {
  const [collapsed, toggle] = useSidebarCollapsed()
  const [drawer, setDrawer] = useState(false)
  const main = useRef<HTMLElement>(null)
  // A new page or store starts at its top; switching install tabs keeps the scroll position.
  const page = props.home ? 'home' : props.activeStore
  useEffect(() => { main.current?.scrollTo?.(0, 0); setDrawer(false) }, [page])

  return <div className="flex h-svh overflow-hidden">
    <a href="#main" onClick={event => { event.preventDefault(); main.current?.focus() }}
      className="sr-only focus:not-sr-only focus:absolute focus:top-3 focus:left-3 focus:z-50 focus:rounded-md focus:bg-background focus:px-3 focus:py-2">
      Skip to content</a>
    <Sidebar {...props} collapsed={collapsed} onToggle={toggle} />
    {drawer && <div className="fixed inset-0 z-30 flex md:hidden" role="dialog" aria-modal="true" aria-label="Stores">
      <Sidebar {...props} collapsed={false} drawer onClose={() => setDrawer(false)} />
      <button type="button" aria-label="Close menu" className="flex-1 bg-black/40" onClick={() => setDrawer(false)} />
    </div>}
    <div className="flex min-w-0 flex-1 flex-col">
      <header className="sticky top-0 z-10 flex h-12 shrink-0 items-center gap-3 border-b bg-background px-4">
        <button type="button" onClick={() => setDrawer(true)} aria-label="Open the store menu"
          className="grid size-8 place-items-center rounded-md text-muted-foreground hover:bg-accent hover:text-foreground md:hidden">
          <Icon name="menu" /></button>
        <a href={routes.catalog} className="flex items-center gap-2 md:hidden">
          <img src="./favicon.svg" alt="" className="size-7 rounded-md" />
          <span className="text-sm font-semibold">Storage Connectors</span>
        </a>
        <nav aria-label="Links" className="ml-auto flex items-center gap-1">
          <a href={`${repository}/releases`} rel="noopener noreferrer" target="_blank"
            className="hidden h-8 items-center gap-1.5 rounded-md px-2.5 text-[13px] text-muted-foreground hover:bg-accent hover:text-foreground sm:inline-flex">
            Releases <Icon name="external" size={12} /></a>
          <a href={`${repository}#readme`} rel="noopener noreferrer" target="_blank"
            className="hidden h-8 items-center gap-1.5 rounded-md px-2.5 text-[13px] text-muted-foreground hover:bg-accent hover:text-foreground sm:inline-flex">
            Documentation <Icon name="external" size={12} /></a>
        </nav>
      </header>
      <main id="main" ref={main} tabIndex={-1} className="min-h-0 flex-1 overflow-y-auto outline-none">{children}</main>
    </div>
  </div>
}
