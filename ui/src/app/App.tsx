import { useEffect, useState } from 'react'
import { CatalogPage } from '../catalog/CatalogPage'
import { catalogUrl } from '../catalog/useCatalog'
import { InstallPage } from '../install/InstallPage'
import { Button, Icon } from '../shared/ui/primitives'
import { cn } from '../lib/utils'
import { routes, useRoute } from './router'
import { SiteFooter } from './SiteFooter'

type Theme = 'classic' | 'dark'
const repository = 'https://github.com/atmenterprise/storage-connectors'

export function App() {
  const route = useRoute()
  const [theme, setTheme] = useState<Theme>(() => document.documentElement.dataset.theme === 'dark' ? 'dark' : 'classic')
  useEffect(() => {
    document.documentElement.dataset.theme = theme
    try { localStorage.setItem('storage-connectors-theme', theme === 'dark' ? 'dark' : 'light') } catch { /* private mode */ }
  }, [theme])
  useEffect(() => {
    document.title = route.page === 'install' ? 'Install · Storage Connector Catalog' : 'Storage Connector Catalog'
  }, [route.page])

  const url = catalogUrl()
  const tab = (href: string, active: boolean, label: string) =>
    <a href={href} aria-current={active ? 'page' : undefined}
      className={cn('-mb-px inline-flex h-14 items-center border-b-2 px-1 text-[13px] font-medium transition-colors',
        active ? 'border-foreground text-foreground' : 'border-transparent text-muted-foreground hover:text-foreground')}>{label}</a>

  return <div className="flex min-h-screen flex-col">
    <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:top-3 focus:left-3 focus:rounded-md focus:bg-surface focus:px-3 focus:py-2">Skip to content</a>
    <header className="border-b border-border bg-surface">
      <div className="mx-auto flex h-14 max-w-5xl items-center gap-6 px-5">
        <a href={routes.catalog} className="flex shrink-0 items-center gap-2.5 text-[15px] font-semibold tracking-tight">
          <img src="./favicon.svg" alt="" className="size-7" />
          <span>Storage Connector Catalog</span>
        </a>
        <nav className="flex items-center gap-5" aria-label="Pages">
          {tab(routes.catalog, route.page === 'catalog', 'Connectors')}
          {tab(routes.install(), route.page === 'install', 'Install')}
        </nav>
        <div className="ml-auto flex items-center gap-1">
          <a className="hidden h-8 items-center gap-1.5 rounded-md px-2.5 text-[13px] text-muted-foreground hover:bg-subtle hover:text-foreground sm:inline-flex"
            href={repository} rel="noopener noreferrer">GitHub <Icon name="external" size={13} /></a>
          <Button variant="quiet" size="icon" icon={theme === 'dark' ? 'sun' : 'moon'}
            aria-label={theme === 'dark' ? 'Use the light theme' : 'Use the dark theme'}
            onClick={() => setTheme(theme === 'dark' ? 'classic' : 'dark')} />
        </div>
      </div>
    </header>
    <main id="main" className="mx-auto w-full max-w-5xl flex-1 px-5 py-8">
      {route.page === 'install' ? <InstallPage catalogUrl={url} connector={route.connector} method={route.method} /> : <CatalogPage catalogUrl={url} />}
    </main>
    <SiteFooter />
  </div>
}
