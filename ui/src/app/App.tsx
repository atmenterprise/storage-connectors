import { useEffect, useMemo } from 'react'
import { CatalogPage } from '../catalog/CatalogPage'
import { groupConnectors } from '../catalog/catalog'
import { findStore, storesOf } from '../catalog/stores'
import { catalogUrl, useCatalog } from '../catalog/useCatalog'
import { StorePage } from '../store/StorePage'
import { EmptyState, PageColumn } from '../shared/ui/layout'
import { AppShell } from './AppShell'
import { routes, useRoute, type Route } from './router'
import { SiteFooter } from './SiteFooter'

/** The catalog: the store navigation, and either the home page or one store with its download and install steps. */
export function App({ initialRoute, url = catalogUrl() }: { initialRoute?: Route; url?: string }) {
  const current = useRoute()
  const route = initialRoute ?? current
  const catalog = useCatalog(url)
  const stores = useMemo(() => storesOf(groupConnectors(catalog.data)), [catalog.data])
  // #/install without a connector, from earlier links, shows the S3 connector's default store, else the first store.
  const store = route.page === 'store'
    ? findStore(stores, route.connector ?? 's3', route.preset) ?? (route.connector ? undefined : stores[0])
    : undefined

  useEffect(() => {
    document.title = store ? `${store.name} · Storage Connector Catalog` : 'Storage Connector Catalog'
  }, [store])

  return <AppShell stores={stores} activeStore={store?.key} home={route.page === 'catalog'} loading={catalog.isPending}>
    {route.page === 'catalog' ? <CatalogPage catalog={catalog} stores={stores} />
      : store ? <StorePage store={store} stores={stores} catalogUrl={url} method={route.method} error={catalog.error} />
      : <PageColumn className="pt-10">
          {catalog.isPending ? <EmptyState icon="layers" title="Loading the catalog…" />
            : <EmptyState icon="search" title={catalog.error ? 'Could not load the catalog' : 'This store is not in the catalog'}>
                {catalog.error ? catalog.error.message + '. ' : 'It may have been renamed or not released yet. '}
                <a href={routes.catalog} className="font-medium text-foreground underline underline-offset-2">See every store</a>
              </EmptyState>}
        </PageColumn>}
    <SiteFooter />
  </AppShell>
}
