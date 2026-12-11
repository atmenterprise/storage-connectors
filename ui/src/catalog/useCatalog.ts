import { useQuery } from '@tanstack/react-query'
import type { CatalogDTO } from './catalog'

/** catalog.json next to the page, unless VITE_CATALOG_URL points elsewhere (for development). */
export function catalogUrl(base = document.baseURI) {
  return new URL(import.meta.env.VITE_CATALOG_URL || 'catalog.json', base).href
}

export async function fetchCatalog(url: string, signal?: AbortSignal): Promise<CatalogDTO> {
  const response = await fetch(url, { cache: 'no-cache', signal })
  if (response.status === 404) throw new Error('No catalog has been published yet')
  if (!response.ok) throw new Error(`The catalog returned HTTP ${response.status}`)
  const catalog = await response.json() as CatalogDTO
  if (catalog?.format !== 1 || !Array.isArray(catalog.connectors)) throw new Error('The catalog format is not supported')
  return catalog
}

export const catalogKey = (url: string) => ['catalog', url] as const

export function useCatalog(url: string) {
  return useQuery({ queryKey: catalogKey(url), queryFn: ({ signal }) => fetchCatalog(url, signal), staleTime: 5 * 60_000, retry: 1 })
}
