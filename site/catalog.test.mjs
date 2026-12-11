// Run with: node --test site/catalog.test.mjs
import test from 'node:test'
import assert from 'node:assert/strict'
import { compareVersions, downloadUrl, groupConnectors, matches, renderConnector } from './catalog.mjs'

const descriptor = { presets: [{ id: 'minio', displayName: 'MinIO' }], capabilities: { kind: 'OBJECT', archiveTarget: true } }
const catalog = { format: 1, connectors: [
  { id: 's3', version: '1.9.0', displayName: 'S3', url: 's3-1.9.0.connector.zip', sha256: 'a'.repeat(64), size: 10, descriptor },
  { id: 's3', version: '1.10.0', displayName: 'S3', url: 'https://github.com/o/r/releases/download/v1.10.0/s3-1.10.0.connector.zip', sha256: 'b'.repeat(64), size: 10, signerKeyId: 'k1', descriptor },
  { id: 'gcs', version: '1.0.0', displayName: 'GCS', url: 'http://insecure.example/gcs.zip', sha256: 'c'.repeat(64), size: 10, descriptor: {} },
] }

test('orders versions by semantic-version rules', () => {
  assert.deepEqual(['1.0.0', '1.0.0-rc.10', '1.10.0', '1.0.0-rc.9', '1.9.0'].sort(compareVersions),
    ['1.0.0-rc.9', '1.0.0-rc.10', '1.0.0', '1.9.0', '1.10.0'])
  assert.equal(compareVersions('1.0.0+a', '1.0.0+b'), 0)
})

test('groups versions per connector, newest first', () => {
  const groups = groupConnectors(catalog)
  assert.deepEqual(groups.map(g => g.id), ['gcs', 's3'])
  assert.deepEqual(groups[1].versions.map(v => v.version), ['1.10.0', '1.9.0'])
  assert.ok(matches(groups[1], 'minio'))
  assert.ok(!matches(groups[1], 'azure'))
})

test('links only to HTTPS downloads, resolved against the catalog', () => {
  const base = 'https://owner.github.io/repo/catalog.json'
  assert.equal(downloadUrl(catalog.connectors[0], base), 'https://owner.github.io/repo/s3-1.9.0.connector.zip')
  assert.equal(downloadUrl(catalog.connectors[2], base), null)
  assert.equal(downloadUrl({ url: 'javascript:alert(1)' }, base), null)
  const html = renderConnector(groupConnectors(catalog)[0], base)
  assert.match(html, /No HTTPS download/)
  assert.doesNotMatch(html, /insecure\.example/)
})

test('escapes catalog text', () => {
  const html = renderConnector({ id: 'x', displayName: '<img src=x onerror=alert(1)>', descriptor: {},
    versions: [{ version: '1"><script>', sha256: 'd'.repeat(64), url: 'https://e.example/x.zip' }] }, 'https://e.example/')
  assert.doesNotMatch(html, /<img|<script/)
})
