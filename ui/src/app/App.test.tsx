import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { App } from './App'
import { parseRoute } from './router'
import { catalogKey } from '../catalog/useCatalog'
import { catalog, catalogWithStores } from '../catalog/catalog.fixture'
import { findStore, storesOf, targetOf } from '../catalog/stores'
import { groupConnectors } from '../catalog/catalog'
import * as snippets from '../install/snippets'

const url = 'https://owner.github.io/repo/catalog.json'

function render(hash: string, data: unknown = catalog) {
  const cache = new QueryClient()
  cache.setQueryData(catalogKey(url), data)
  return renderToStaticMarkup(<QueryClientProvider client={cache}><App initialRoute={parseRoute(hash)} url={url} /></QueryClientProvider>)
}

describe('catalog home', () => {
  it('groups every store on the page, with its icon and a link to it', () => {
    const html = render('#/', catalogWithStores)
    expect(html).toContain('aria-label="Stores by group"')
    expect(html).toContain('>Cloud object storage<')
    expect(html).toContain('>Self-hosted object storage<')
    expect(html).toContain('href="#/store/s3/aws"')
    expect(html).toContain('href="#/store/s3/custom"')
    expect(html).toContain('href="#/store/gcs"')
    // Brand marks of Amazon S3, MinIO and Cloudflare, beside their names.
    for (const color of ['#569A31', '#C72E49', '#F38020']) expect(html).toContain(`fill="${color}"`)
    expect(html).not.toContain('role="img"')
    expect(html).toContain('10 stores · 2 connectors · Latest release 1.12.0')
  })

  it('keeps the sidebar groups closed on the home page and opens only the group of the store on screen', () => {
    const groups = (html: string) => [...html.matchAll(/<button[^>]*aria-expanded="(true|false)"[^>]*title="([^"]+ storage)"/g)]
      .map(([, expanded, title]) => [title, expanded])
    expect(groups(render('#/', catalogWithStores)))
      .toEqual([['Cloud object storage', 'false'], ['Self-hosted object storage', 'false']])
    const html = render('#/store/s3/minio', catalogWithStores)
    expect(groups(html)).toEqual([['Cloud object storage', 'false'], ['Self-hosted object storage', 'true']])
    expect(html).toMatch(/href="#\/store\/s3\/minio" aria-current="page"/)
  })

  it('announces new S3-compatible stores once they are published, linking to each', () => {
    expect(render('#/')).not.toContain('More S3-compatible stores')
    const html = render('#/', catalogWithStores)
    expect(html).toContain('More S3-compatible stores')
    expect(html).toContain('New in S3 1.11.0')
    expect(html).toContain('presets for 6 more stores')
    expect(html).toContain('href="#/store/s3/cloudflare-r2"')
    expect(html).toContain('docs/connectors/s3.md#presets')
    expect(html).toContain('aria-label="New stores"')
  })

  it('links to releases, documentation and support in the top bar', () => {
    const bar = render('#/').split('<header')[1].split('</header>')[0]
    expect(bar).toContain('href="https://support.appsthatmatter.uk"')
    for (const label of ['Releases', 'Documentation', 'Support']) expect(bar).toContain(`>${label} <svg`)
  })

  it('ends with the Apps That Matter footer, opening other sites in a new tab', () => {
    const footer = render('#/').split('<footer')[1]
    for (const href of ['https://support.appsthatmatter.uk', 'https://discord.gg/2BaYR5xCqf', 'https://www.appsthatmatter.uk/blog/',
      'https://www.appsthatmatter.uk/langbraid/']) expect(footer).toContain(`href="${href}" target="_blank" rel="noopener noreferrer"`)
    expect(footer).toContain('href="#/"')
    expect(footer).not.toContain('x.com')
  })

  it('escapes catalog text', () => {
    const html = render('#/', { format: 1, connectors: [{ id: 'x', version: '1', displayName: '<img src=x onerror=alert(1)>',
      url: 'https://e.example/x.zip', sha256: 'd'.repeat(64) }] })
    expect(html).not.toContain('<img src=x')
  })

  it('explains an empty catalog', () => {
    expect(render('#/', { format: 1, connectors: [] })).toContain('No connectors have been published yet')
  })
})

describe('store page', () => {
  it('offers the newest version that has the store, with the Koonj steps first', () => {
    const html = render('#/store/s3/minio')
    expect(html).toContain('<h1 class="text-3xl')
    expect(html).toContain('>MinIO</h1>')
    expect(html).toContain('aria-label="MinIO"')
    expect(html).toContain('href="https://github.com/o/r/releases/download/v1.10.0/s3-1.10.0.connector.zip"')
    expect(html).toContain('Download s3-1.10.0.connector.zip')
    expect(html).toMatch(/id="tab-koonj"[^>]*aria-selected="true"/)
    expect(html).toContain('KOONJ_CONNECTOR_CATALOG_URL')
    expect(html).toContain(url)
    expect(html).toContain('href="https://owner.github.io/repo/release-keys.pub"')
    expect(html).toContain('aria-current="page"')
    expect(html).toContain('Unsigned')
  })

  it('lists only the versions that offer the store', () => {
    const html = render('#/store/s3/aws', catalogWithStores)
    expect(html).toContain('Download s3-1.12.0.connector.zip')
    expect(html).toContain('Available since 1.11.0')
    expect(html).toContain('aria-label="Download S3 1.11.0"')
    expect(html).not.toContain('aria-label="Download S3 1.10.0"')
    expect(html).toContain('Other stores on the S3 connector')
  })

  it('opens the tab named in the route, filled in for the store', () => {
    const java = render('#/store/s3/minio/java')
    expect(java).toMatch(/id="tab-java"[^>]*aria-selected="true"/)
    expect(java).toContain('new ConnectionConfig(&quot;my-connection&quot;, &quot;minio&quot;')
    const verify = render('#/store/s3/minio/verify')
    expect(verify).toContain('shasum -a 256 -c -')
    expect(verify).toContain('storage-connector-bundle-1.10.0-tool.jar verify')
  })

  it('opens the default store of a connector from the earlier install links', () => {
    expect(render('#/install/s3')).toContain('>MinIO</h1>')
    expect(render('#/install', catalogWithStores)).toContain('>Amazon S3</h1>')
  })

  it('explains stores without a download and stores that are not in the catalog', () => {
    expect(render('#/store/gcs')).toContain('No download available')
    expect(render('#/store/s3/unknown')).toContain('This store is not in the catalog')
  })

  it('fills the snippets with the store target', () => {
    const target = targetOf(findStore(storesOf(groupConnectors(catalog)), 's3', 'minio'), url)!
    expect(snippets.checksum(target)).toBe(`echo "${'b'.repeat(64)}  s3-1.10.0.connector.zip" | shasum -a 256 -c -`)
    expect(snippets.mavenDependency(target)).toContain('<artifactId>storage-connector-s3</artifactId>')
    expect(snippets.loadBundle(target)).toContain('LoadedConnector.load(bundle)')
    expect(snippets.openOnClassPath({ ...target, preset: null })).toContain('new ConnectionConfig("my-connection", null,')
  })
})
