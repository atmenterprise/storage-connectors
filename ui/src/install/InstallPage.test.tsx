import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { InstallPage, targetOf } from './InstallPage'
import { catalogKey } from '../catalog/useCatalog'
import { catalog } from '../catalog/catalog.fixture'
import { groupConnectors } from '../catalog/catalog'
import * as snippets from './snippets'

const url = 'https://owner.github.io/repo/catalog.json'

function render(connector?: string, data: unknown = catalog) {
  const cache = new QueryClient()
  cache.setQueryData(catalogKey(url), data)
  return renderToStaticMarkup(<QueryClientProvider client={cache}><InstallPage catalogUrl={url} connector={connector} /></QueryClientProvider>)
}

describe('install page', () => {
  it('fills the instructions with the newest downloadable version of the chosen connector', () => {
    const target = targetOf(groupConnectors(catalog).find(group => group.id === 's3'), url)!
    expect(target).toMatchObject({ id: 's3', version: '1.10.0', file: 's3-1.10.0.connector.zip', sha256: 'b'.repeat(64) })
    expect(snippets.checksum(target)).toBe(`echo "${'b'.repeat(64)}  s3-1.10.0.connector.zip" | shasum -a 256 -c -`)
    expect(snippets.mavenDependency(target)).toContain('<artifactId>storage-connector-s3</artifactId>')
    expect(snippets.loadBundle(target)).toContain('LoadedConnector.load(bundle)')
    // A connector without an HTTPS download has nothing to install.
    expect(targetOf(groupConnectors(catalog).find(group => group.id === 'gcs'), url)).toBeNull()
  })

  it('shows the Koonj steps first, with the catalog URL and release key', () => {
    const html = render('s3')
    expect(html).toContain('aria-selected="true"')
    expect(html).toContain('KOONJ_CONNECTOR_CATALOG_URL')
    expect(html).toContain(url)
    expect(html).toContain('href="https://owner.github.io/repo/release-keys.pub"')
    expect(html).toContain('Download s3-1.10.0.connector.zip')
    expect(html).toMatch(/<option value="s3" selected="">/)
  })

  it('opens the tab named in the route', () => {
    const cache = new QueryClient()
    cache.setQueryData(catalogKey(url), catalog)
    const html = renderToStaticMarkup(<QueryClientProvider client={cache}><InstallPage catalogUrl={url} connector="s3" method="verify" /></QueryClientProvider>)
    expect(html).toMatch(/id="tab-verify"[^>]*aria-selected="true"/)
    expect(html).toContain('shasum -a 256 -c -')
    expect(html).toContain('storage-connector-bundle-1.10.0-tool.jar verify')
  })

  it('uses placeholders before anything is published', () => {
    const html = render(undefined, { format: 1, connectors: [] })
    expect(html).toContain('No connectors published yet')
    expect(html).not.toContain('Download s3')
  })
})
