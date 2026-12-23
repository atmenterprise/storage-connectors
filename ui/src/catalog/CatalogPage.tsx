import { useState } from 'react'
import { compareVersions } from './catalog'
import { groupStores, matchesStore, type Store } from './stores'
import { docsUrl, newsByRelease, publishedNews, type PublishedNews } from './news'
import type { useCatalog } from './useCatalog'
import { routes } from '../app/router'
import { EmptyState, PageColumn } from '../shared/ui/layout'
import { Badge, Button, Icon, buttonVariants } from '../shared/ui/primitives'
import { StoreIcon, StoreTile } from '../shared/ui/ConnectorIcon'
import { date } from '../shared/format'
import { cn } from '../lib/utils'

const steps = [
  { icon: 'search', title: 'Pick your store', text: 'Every store a connector reaches, from cloud buckets to file shares.' },
  { icon: 'download', title: 'Get the bundle', text: 'Download the newest signed version, or add it from Maven Central.' },
  { icon: 'shield-check', title: 'Install it safely', text: 'Koonj checks the signature and SHA-256 before loading it.' },
] as const

/** The catalog's home: every store, in the groups of the sidebar, each leading to its download and install steps. */
export function CatalogPage({ catalog, stores }: { catalog: ReturnType<typeof useCatalog>; stores: Store[] }) {
  const [search, setSearch] = useState('')
  const shown = stores.filter(store => matchesStore(store, search))
  const groups = groupStores(shown)
  const connectors = new Set(stores.map(store => store.connector.id))
  const latest = stores.map(store => store.connector.versions[0]?.version).filter(Boolean).sort(compareVersions).at(-1)
  const [newest, ...earlier] = newsByRelease(
    publishedNews([...new Map(stores.map(store => [store.connector.id, store.connector])).values()]))

  return <>
    <section className="relative overflow-hidden bg-rail px-4 pt-12 pb-14 text-rail-foreground sm:pt-16 sm:pb-16">
      <div aria-hidden="true" className="pointer-events-none absolute -top-24 -right-24 size-96 rounded-full bg-brand/10 blur-3xl" />
      <div className="relative mx-auto max-w-2xl text-center">
        <span className="inline-flex items-center gap-2 rounded-full border border-white/10 bg-white/5 px-3 py-1 text-xs text-rail-muted">
          <img src="./favicon.svg" alt="" className="size-4 rounded-sm" /> Signed, versioned connector bundles
        </span>
        <h1 className="mt-5 text-3xl font-semibold tracking-tight text-balance sm:text-5xl">Connect to any storage</h1>
        <p className="mt-3 text-rail-muted">Choose the store you use to download its connector and see how to install it in Koonj or your own Java application.</p>
        <form role="search" onSubmit={event => event.preventDefault()}
          className="mx-auto mt-8 flex max-w-xl items-center gap-2 rounded-2xl bg-white p-2 text-left shadow-2xl ring-1 ring-black/5 focus-within:ring-4 focus-within:ring-brand/50">
          <Icon name="search" size={18} className="ml-2 text-neutral-500" />
          <label htmlFor="store-search" className="sr-only">Find a store</label>
          <input id="store-search" type="search" value={search} onChange={event => setSearch(event.target.value)} autoComplete="off"
            placeholder="Find a store, such as MinIO, Azure or SharePoint"
            className="h-10 min-w-0 flex-1 bg-transparent px-1 text-[15px] text-neutral-900 outline-none placeholder:text-neutral-500" />
        </form>
        {catalog.data && stores.length > 0 && <p role="status" className="mt-4 text-xs text-rail-muted">
          {search ? `${shown.length} of ${stores.length} stores` : `${stores.length} stores`} · {connectors.size} connectors
          {latest && <> · Latest release {latest}</>}
          {catalog.data.generatedAt && <> · Updated {date(catalog.data.generatedAt)}</>}
        </p>}
      </div>
    </section>

    <PageColumn className="pt-10">
      <ol className="grid gap-4 sm:grid-cols-3">
        {steps.map(({ icon, title, text }, index) => <li key={title} className="flex gap-3">
          <span className="grid size-9 shrink-0 place-items-center rounded-full bg-brand text-sm font-semibold text-brand-foreground">{index + 1}</span>
          <span className="grid gap-0.5">
            <span className="flex items-center gap-1.5 font-semibold"><Icon name={icon} className="text-muted-foreground" /> {title}</span>
            <span className="text-sm text-muted-foreground">{text}</span>
          </span>
        </li>)}
      </ol>

      <div className="mt-10 grid gap-10">
        {!search && newest && <div className="grid gap-3">
          <ReleaseNotice {...newest} stores={stores} />
          {earlier.length > 0 && <details>
            <summary className="w-fit cursor-pointer rounded-sm text-sm text-muted-foreground outline-none hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60">
              Earlier announcements</summary>
            <div className="mt-3 grid gap-3">{earlier.map(release =>
              <ReleaseNotice key={release.version} {...release} stores={stores} />)}</div>
          </details>}
        </div>}

        {catalog.isPending ? <EmptyState icon="layers" title="Loading the catalog…" />
          : catalog.error ? <EmptyState icon="warning" title="Could not load the catalog">
              {catalog.error.message}. <Button size="sm" variant="ghost" onClick={() => void catalog.refetch()}>Try again</Button>
            </EmptyState>
          : !stores.length ? <EmptyState icon="layers" title="No connectors have been published yet" />
          : !groups.length ? <EmptyState icon="search" title="No stores match your search">
              Try a provider or product name, or <button type="button" className="font-medium text-foreground underline underline-offset-2"
                onClick={() => setSearch('')}>show every store</button>.
            </EmptyState>
          : groups.map(({ group, stores: items }) => <section key={group.id} aria-labelledby={`group-${group.id}`}>
              <div className="mb-3 flex items-end justify-between gap-3">
                <div>
                  <h2 id={`group-${group.id}`} className="flex items-center gap-2 text-lg font-semibold tracking-tight">
                    <Icon name={group.icon} className="text-muted-foreground" />{group.title}</h2>
                  <p className="mt-0.5 text-sm text-muted-foreground">{group.description}</p>
                </div>
                <span className="text-xs text-muted-foreground tabular-nums">{items.length} {items.length === 1 ? 'store' : 'stores'}</span>
              </div>
              <ul className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">{items.map(store => <li key={store.key}><StoreCard store={store} /></li>)}</ul>
            </section>)}
      </div>
    </PageColumn>
  </>
}

function StoreCard({ store }: { store: Store }) {
  const latest = store.versions[0]
  return <a href={routes.store(store.connector.id, store.preset)}
    className="group flex h-full items-center gap-3 rounded-xl border bg-card p-4 shadow-xs outline-none transition-colors hover:border-primary/30 hover:bg-accent/40 focus-visible:ring-[3px] focus-visible:ring-ring/50">
    <StoreTile connectorId={store.connector.id} preset={store.preset} icon={store.icon}
      kind={store.connector.descriptor.capabilities?.kind} size={20} className="size-10" />
    <span className="grid min-w-0 flex-1 gap-0.5">
      <span className="flex min-w-0 items-center gap-2">
        <span className="min-w-0 truncate font-medium" title={store.name}>{store.name}</span>
        {store.isNew && <Badge variant="brand" className="px-1.5 py-0 text-[10px]">New</Badge>}
      </span>
      <span className="truncate text-[13px] text-muted-foreground">
        {store.connector.displayName}{latest && <> · {latest.version}</>}</span>
    </span>
    <Icon name="chevron-right" className="text-muted-foreground transition-transform group-hover:translate-x-0.5" />
  </a>
}

/** The announcements of one release: a notice for a single one, one compact notice for several. */
function ReleaseNotice({ version, items, stores }: { version: string; items: PublishedNews[]; stores: Store[] }) {
  if (items.length === 1) return <NewsNotice item={items[0]} stores={stores} />
  const id = `news-${version}`
  const kinds = [
    { title: 'New connectors', items: items.filter(item => item.news.newConnector) },
    { title: 'More stores on existing connectors', items: items.filter(item => !item.news.newConnector) },
  ].filter(kind => kind.items.length > 0)
  return <section aria-labelledby={id} className="rounded-xl border border-brand/50 bg-brand/10 px-5 py-4">
    <div className="flex items-center gap-3">
      <span className="grid size-9 shrink-0 place-items-center rounded-full bg-brand text-brand-foreground"><Icon name="sparkles" /></span>
      <h2 id={id} className="font-semibold tracking-tight">New in {version}</h2>
    </div>
    <div className="mt-3 grid gap-4 sm:pl-12">{kinds.map(({ title, items }) => <div key={title}>
      <h3 className="text-sm font-medium">{title}</h3>
      <AnnouncedStores items={items} stores={stores} label={title} className="mt-2" />
      <p className="mt-2 flex flex-wrap gap-x-3 gap-y-1 text-[13px] text-muted-foreground">Guides:{items.map(({ news, group }) =>
        <a key={news.id} href={docsUrl(news)} target="_blank" rel="noopener noreferrer"
          className="rounded-sm underline underline-offset-2 outline-none hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60">
          {group.displayName}</a>)}</p>
    </div>)}</div>
  </section>
}

/** Announces a new connector or presets one gained, from the version that first published them, linking to each store. */
function NewsNotice({ item, stores }: { item: PublishedNews; stores: Store[] }) {
  const { news, group, since, names } = item
  const count = `${names.length === 1 ? 'a preset' : 'presets'} for ${names.length}`
  return <section aria-labelledby={`news-${news.id}`} className="rounded-xl border border-brand/50 bg-brand/10 px-5 py-4">
    <div className="flex flex-wrap items-start gap-x-4 gap-y-3">
      <span className="grid size-9 shrink-0 place-items-center rounded-full bg-brand text-brand-foreground"><Icon name="sparkles" /></span>
      <div className="min-w-0 flex-1 basis-72">
        <h2 id={`news-${news.id}`} className="flex flex-wrap items-center gap-2 font-semibold tracking-tight">
          {news.title} <Badge variant="outline">New in {group.displayName} {since}</Badge></h2>
        <p className="mt-1 text-sm text-muted-foreground">
          {news.newConnector
            ? <>The <code>{group.id}</code> connector is new{names.length > 1 && <>, with {count} stores</>}.</>
            : <>The <code>{group.id}</code> connector has {count} more {names.length === 1 ? 'store' : 'stores'}.</>}
          {' '}{news.detail ?? (names.length > 1 && "Each preset sets the store's defaults.")}</p>
      </div>
      <a className={cn(buttonVariants({ size: 'sm', variant: 'ghost' }))} href={docsUrl(news)} target="_blank"
        rel="noopener noreferrer"><Icon name="external" size={14} />Read the guide</a>
    </div>
    <AnnouncedStores items={[item]} stores={stores} label="New stores" className="mt-3 sm:pl-13" />
  </section>
}

/** Links to the stores of some announcements. */
function AnnouncedStores({ items, stores, label, className }: {
  items: PublishedNews[]; stores: Store[]; label: string; className?: string
}) {
  const announced = items.flatMap(({ news, group }) =>
    stores.filter(store => store.connector.id === group.id && store.preset && news.presets.includes(store.preset)))
  return <ul className={cn('flex flex-wrap gap-2', className)} aria-label={label}>{announced.map(store => <li key={store.key}>
    <a href={routes.store(store.connector.id, store.preset)}
      className="inline-flex h-8 items-center gap-2 rounded-full border bg-background px-3 text-[13px] font-medium shadow-xs hover:bg-accent">
      <StoreIcon connectorId={store.connector.id} preset={store.preset} icon={store.icon}
        kind={store.connector.descriptor.capabilities?.kind} size={14} />{store.name}</a>
  </li>)}</ul>
}
