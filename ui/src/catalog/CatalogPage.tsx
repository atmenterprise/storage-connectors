import { useState } from 'react'
import { groupConnectors, matches } from './catalog'
import { useCatalog } from './useCatalog'
import { ConnectorCard } from './ConnectorCard'
import { docsUrl, publishedNews, type PublishedNews } from './news'
import { EmptyState, PageHeader } from '../shared/ui/layout'
import { Badge, Button, Icon, buttonVariants } from '../shared/ui/primitives'
import { date } from '../shared/format'

export function CatalogPage({ catalogUrl }: { catalogUrl: string }) {
  const catalog = useCatalog(catalogUrl)
  const [search, setSearch] = useState('')
  const groups = groupConnectors(catalog.data)
  const shown = groups.filter(group => matches(group, search))
  const bundles = shown.reduce((count, group) => count + group.versions.length, 0)
  const news = publishedNews(groups)

  return <>
    <PageHeader title="Connectors"
      description="Signed, versioned storage connector bundles. Every version lists its size, checksum and signer, and downloads come straight from its published release."
      actions={catalog.data?.generatedAt && <span className="text-[13px] text-muted-foreground">Updated {date(catalog.data.generatedAt)}</span>} />

    <div className="grid gap-5">
      {news.map(item => <NewsNotice key={item.news.id} item={item} onShow={() => setSearch(item.group.id)} />)}

      <div className="flex flex-wrap items-center justify-between gap-3">
        <label className="relative flex w-full max-w-sm items-center">
          <span className="sr-only">Filter connectors</span>
          <Icon name="search" size={15} className="pointer-events-none absolute left-2.5 text-muted-foreground" />
          <input type="search" value={search} onChange={event => setSearch(event.target.value)} autoComplete="off"
            placeholder="Filter by name, preset or capability" className="h-8 w-full pr-3 pl-8" />
        </label>
        <p role="status" className="text-[13px] text-muted-foreground">
          {catalog.data && groups.length > 0 && `${shown.length} of ${groups.length} connectors · ${bundles} bundles`}
        </p>
      </div>

      {catalog.isPending ? <div className="panel"><EmptyState icon="layers" title="Loading the catalog…" /></div>
        : catalog.error ? <div className="panel"><EmptyState icon="warning" title="Could not load the catalog">
            {catalog.error.message}. <Button size="sm" variant="quiet" onClick={() => void catalog.refetch()}>Try again</Button>
          </EmptyState></div>
        : !groups.length ? <div className="panel"><EmptyState icon="layers" title="No connectors have been published yet" /></div>
        : !shown.length ? <div className="panel"><EmptyState icon="search" title="No connectors match your filter" /></div>
        : shown.map(group => <ConnectorCard key={group.id} group={group} catalogUrl={catalogUrl}
            expandPresets={search.trim().length > 0} />)}
    </div>
  </>
}

/** Announces presets a connector gained, from the version that first published them. */
function NewsNotice({ item, onShow }: { item: PublishedNews; onShow: () => void }) {
  const { news, group, since, names } = item
  return <section aria-labelledby={`news-${news.id}`} className="panel flex flex-wrap items-start gap-x-4 gap-y-3 px-5 py-4">
    <span className="grid size-8 shrink-0 place-items-center rounded-lg border border-tone-blue-border bg-tone-blue-bg text-tone-blue-fg">
      <Icon name="cloud" size={16} /></span>
    <div className="min-w-0 flex-1 basis-80">
      <h2 id={`news-${news.id}`} className="flex flex-wrap items-center gap-2 text-[15px] font-semibold tracking-tight">
        {news.title} <Badge tone="blue">New in {group.displayName} {since}</Badge></h2>
      <p className="mt-1 text-[13px] leading-relaxed text-muted-foreground">
        The <code>{group.id}</code> connector has presets for {names.length} more {names.length === 1 ? 'store' : 'stores'}:{' '}
        {names.join(', ')}. Each preset sets the store's defaults, storage classes and restores.</p>
    </div>
    <div className="flex flex-wrap items-center gap-2">
      <Button size="sm" variant="quiet" icon="search" onClick={onShow}>Show {group.displayName}</Button>
      <a className={buttonVariants({ size: 'sm', variant: 'quiet' })} href={docsUrl(news)} target="_blank"
        rel="noopener noreferrer"><Icon name="external" size={14} />Read the guide</a>
    </div>
  </section>
}
