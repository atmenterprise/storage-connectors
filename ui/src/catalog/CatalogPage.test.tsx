import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { CatalogPage } from './CatalogPage'
import { catalogKey } from './useCatalog'
import { catalog } from './catalog.fixture'

const url = 'https://owner.github.io/repo/catalog.json'

function render(data: unknown) {
  const cache = new QueryClient()
  cache.setQueryData(catalogKey(url), data)
  return renderToStaticMarkup(<QueryClientProvider client={cache}><CatalogPage catalogUrl={url} /></QueryClientProvider>)
}

describe('catalog page', () => {
  it('lists every version with a direct download and links to its install instructions', () => {
    const html = render(catalog)
    expect(html.match(/href="https:\/\/[^"]+\.connector\.zip"/g)).toHaveLength(2)
    expect(html).toContain('href="https://github.com/o/r/releases/download/v1.10.0/s3-1.10.0.connector.zip"')
    expect(html).toContain('No HTTPS download')
    expect(html).not.toContain('insecure.example')
    expect(html).toContain('2 of 2 connectors · 3 bundles')
    expect(html).toContain('Unsigned')
    expect(html).toContain('aria-label="Amazon S3"')
    expect(html).toContain('href="#/install/s3"')
    expect(html).not.toContain('>How to install<')
  })

  it('escapes catalog text', () => {
    const html = render({ format: 1, connectors: [{ id: 'x', version: '1', displayName: '<img src=x onerror=alert(1)>',
      url: 'https://e.example/x.zip', sha256: 'd'.repeat(64) }] })
    expect(html).not.toContain('<img src=x')
  })

  it('explains an empty catalog', () => {
    expect(render({ format: 1, connectors: [] })).toContain('No connectors have been published yet')
  })
})
