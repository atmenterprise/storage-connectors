import { describe, expect, it } from 'vitest'
import { compareVersions, downloadUrl, groupConnectors, matches } from './catalog'
import { catalog } from './catalog.fixture'

describe('catalog', () => {
  it('orders versions by semantic-version rules', () => {
    expect(['1.0.0', '1.0.0-rc.10', '1.10.0', '1.0.0-rc.9', '1.9.0'].sort(compareVersions))
      .toEqual(['1.0.0-rc.9', '1.0.0-rc.10', '1.0.0', '1.9.0', '1.10.0'])
    expect(compareVersions('1.0.0+a', '1.0.0+b')).toBe(0)
  })

  it('groups versions per connector, newest first', () => {
    const groups = groupConnectors(catalog)
    expect(groups.map(group => group.id)).toEqual(['gcs', 's3'])
    expect(groups[1].versions.map(entry => entry.version)).toEqual(['1.10.0', '1.9.0'])
    expect(matches(groups[1], 'minio')).toBe(true)
    expect(matches(groups[1], 'azure')).toBe(false)
  })

  it('links only to HTTPS downloads, resolved against the catalog', () => {
    const base = 'https://owner.github.io/repo/catalog.json'
    expect(downloadUrl(catalog.connectors[0], base)).toBe('https://owner.github.io/repo/s3-1.9.0.connector.zip')
    expect(downloadUrl(catalog.connectors[2], base)).toBeNull()
    expect(downloadUrl({ url: 'javascript:alert(1)' }, base)).toBeNull()
    expect(downloadUrl({ url: 'https://user:secret@evil.example/x.zip' }, base)).toBeNull()
  })
})
