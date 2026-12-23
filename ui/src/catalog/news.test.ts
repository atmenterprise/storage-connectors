import { describe, expect, it } from 'vitest'
import { groupConnectors } from './catalog'
import { catalog, catalogBeforeFileStores, catalogWithFileStores, catalogWithStores } from './catalog.fixture'
import { connectorNews, docsUrl, newsByRelease, publishedNews } from './news'

describe('connector news', () => {
  it('stays hidden until a published version carries the announced presets', () => {
    expect(publishedNews(groupConnectors(catalog))).toEqual([])
    expect(publishedNews(groupConnectors(catalogBeforeFileStores))).toEqual([])
    expect(publishedNews([])).toEqual([])
  })

  it('names the first version with the presets and their display names', () => {
    const [item, ...rest] = publishedNews(groupConnectors(catalogWithStores))
    expect(rest).toEqual([])
    expect(item.since).toBe('1.11.0')
    expect(item.group.id).toBe('s3')
    expect(item.names).toEqual(['Cloudflare R2', 'Wasabi', 'Ceph RGW / Red Hat ODF', 'Oracle Cloud Object Storage',
      'IBM Cloud Object Storage', 'Tencent Cloud COS'])
    expect(docsUrl(item.news)).toMatch(/^https:\/\/github\.com\/.+\/blob\/main\/docs\/connectors\/s3\.md#presets$/)
  })

  it('announces only presets and connectors that a published version offers', () => {
    const news = publishedNews(groupConnectors(catalogWithFileStores))
    expect(news.map(item => item.news.id)).toEqual(connectorNews.map(item => item.id).filter(id => id !== 's3-compatible-stores'))
    // Every announced preset exists, so none is misspelt.
    for (const { news: { presets }, names } of news) expect(names).toHaveLength(presets.length)
    expect(news.filter(item => item.news.newConnector).map(item => item.group.versions.length)).toEqual(Array(8).fill(1))
  })

  it('names the release rather than its pre-release, once it is published', () => {
    const release = catalogWithFileStores.connectors.filter(entry => entry.id === 'sftp')
    const candidate = release.map(entry => ({ ...entry, version: '1.13.0-rc.1' }))
    const since = (connectors: typeof release) => publishedNews(groupConnectors({ format: 1, connectors })).map(item => item.since)
    expect(since(candidate)).toEqual(['1.13.0-rc.1'])
    expect(since([...candidate, ...release])).toEqual(['1.13.0'])
  })

  it('gathers announcements by release, the newest first', () => {
    const both = { format: 1, connectors: [...catalogWithStores.connectors, ...catalogWithFileStores.connectors] }
    expect(newsByRelease(publishedNews(groupConnectors(both))).map(({ version, items }) => [version, items.length]))
      .toEqual([['1.13.0', 11], ['1.11.0', 1]])
    expect(newsByRelease([])).toEqual([])
  })
})
