import { useEffect, useState } from 'react'

/**
 * Hash routes, so GitHub Pages serves every page from index.html: #/ for the catalog and
 * #/store/<connector>/<preset>/<method> for a store. #/install/<connector>/<method>, the earlier install page, opens
 * the connector's default store.
 */
export const installMethods = ['koonj', 'java', 'verify'] as const
export type InstallMethod = typeof installMethods[number]
export type Route = { page: 'catalog' } | { page: 'store'; connector?: string; preset?: string; method: InstallMethod }

const methodOf = (value: string | undefined) => installMethods.find(item => item === value) ?? 'koonj'

export function parseRoute(hash: string): Route {
  const parts = hash.replace(/^#\/?/, '').split('/').map(part => {
    try { return decodeURIComponent(part) } catch { return '' }
  })
  const [page, connector, third, fourth] = parts
  if (page === 'install') return { page: 'store', connector: connector || undefined, method: methodOf(third) }
  if (page !== 'store' || !connector) return { page: 'catalog' }
  // A connector without presets has no preset part: #/store/<connector>/<method>.
  if (installMethods.some(method => method === third)) return { page: 'store', connector, method: methodOf(third) }
  return { page: 'store', connector, preset: third || undefined, method: methodOf(fourth) }
}

export const routes = {
  catalog: '#/',
  store: (connector: string, preset: string | null, method?: InstallMethod) =>
    `#/store/${encodeURIComponent(connector)}${preset ? '/' + encodeURIComponent(preset) : ''}${method && method !== 'koonj' ? '/' + method : ''}`,
  /** The install instructions of a connector's default store. */
  install: '#/install',
}

export function useRoute() {
  const [route, setRoute] = useState(() => parseRoute(typeof location === 'undefined' ? '' : location.hash))
  useEffect(() => {
    const update = () => setRoute(parseRoute(location.hash))
    addEventListener('hashchange', update)
    return () => removeEventListener('hashchange', update)
  }, [])
  return route
}
