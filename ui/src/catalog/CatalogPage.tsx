import { useState } from 'react'
import { groupConnectors, matches } from './catalog'
import { useCatalog } from './useCatalog'
import { ConnectorCard } from './ConnectorCard'
import { EmptyState, PageHeader } from '../shared/ui/layout'
import { Button, Icon } from '../shared/ui/primitives'
import { date } from '../shared/format'

export function CatalogPage({ catalogUrl }: { catalogUrl: string }) {
  const catalog = useCatalog(catalogUrl)
  const [search, setSearch] = useState('')
  const groups = groupConnectors(catalog.data)
  const shown = groups.filter(group => matches(group, search))
  const bundles = shown.reduce((count, group) => count + group.versions.length, 0)

  return <>
    <PageHeader title="Connectors"
      description="Signed, versioned storage connector bundles. Every version lists its size, checksum and signer, and downloads come straight from its published release."
      actions={catalog.data?.generatedAt && <span className="text-[13px] text-muted-foreground">Updated {date(catalog.data.generatedAt)}</span>} />

    <div className="grid gap-5">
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
        : shown.map(group => <ConnectorCard key={group.id} group={group} catalogUrl={catalogUrl} />)}
    </div>
  </>
}
