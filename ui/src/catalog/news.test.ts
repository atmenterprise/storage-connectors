import { describe, expect, it } from 'vitest'
import { groupConnectors } from './catalog'
import { catalog, catalogWithStores } from './catalog.fixture'
import { docsUrl, publishedNews } from './news'

describe('connector news', () => {
  it('stays hidden until a published version carries the announced presets', () => {
    expect(publishedNews(groupConnectors(catalog))).toEqual([])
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
})
