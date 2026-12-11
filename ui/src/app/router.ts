import { useEffect, useState } from 'react'

/** Hash routes, so GitHub Pages serves every page from index.html: #/ and #/install/<connector>/<method>. */
export const installMethods = ['koonj', 'java', 'verify'] as const
export type InstallMethod = typeof installMethods[number]
export type Route = { page: 'catalog' } | { page: 'install'; connector?: string; method: InstallMethod }

export function parseRoute(hash: string): Route {
  const [page, connector, method] = hash.replace(/^#\/?/, '').split('/').map(part => {
    try { return decodeURIComponent(part) } catch { return '' }
  })
  if (page !== 'install') return { page: 'catalog' }
  return { page: 'install', connector: connector || undefined,
    method: installMethods.find(item => item === method) ?? 'koonj' }
}

export const routes = {
  catalog: '#/',
  install: (connector?: string, method?: InstallMethod) => !connector ? '#/install'
    : `#/install/${encodeURIComponent(connector)}${method && method !== 'koonj' ? '/' + method : ''}`,
}

export function useRoute() {
  const [route, setRoute] = useState(() => parseRoute(location.hash))
  useEffect(() => {
    const update = () => {
      const next = parseRoute(location.hash)
      setRoute(current => {
        // Switching install tabs or connectors keeps the scroll position; changing page starts at the top.
        if (current.page !== next.page) window.scrollTo({ top: 0 })
        return next
      })
    }
    addEventListener('hashchange', update)
    return () => removeEventListener('hashchange', update)
  }, [])
  return route
}
