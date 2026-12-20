import { describe, expect, it } from 'vitest'
import { parseRoute, routes } from './router'

describe('routes', () => {
  it('maps hashes to pages', () => {
    expect(parseRoute('')).toEqual({ page: 'catalog' })
    expect(parseRoute('#/')).toEqual({ page: 'catalog' })
    expect(parseRoute('#/unknown')).toEqual({ page: 'catalog' })
    expect(parseRoute('#/store')).toEqual({ page: 'catalog' })
    expect(parseRoute(routes.store('s3', 'minio'))).toEqual({ page: 'store', connector: 's3', preset: 'minio', method: 'koonj' })
    expect(parseRoute(routes.store('s3', 'minio', 'java'))).toEqual({ page: 'store', connector: 's3', preset: 'minio', method: 'java' })
    expect(parseRoute('#/store/s3/minio/unknown')).toMatchObject({ method: 'koonj' })
    expect(parseRoute('#/store/%E0%A4%A')).toEqual({ page: 'catalog' })
  })

  it('leaves the preset out for connectors without presets', () => {
    expect(routes.store('gcs', null)).toBe('#/store/gcs')
    expect(routes.store('gcs', null, 'verify')).toBe('#/store/gcs/verify')
    expect(parseRoute('#/store/gcs/verify')).toEqual({ page: 'store', connector: 'gcs', method: 'verify' })
  })

  it('opens a connector default store from the earlier install links', () => {
    expect(parseRoute(routes.install)).toEqual({ page: 'store', connector: undefined, method: 'koonj' })
    expect(parseRoute('#/install/azure-blob')).toEqual({ page: 'store', connector: 'azure-blob', method: 'koonj' })
    expect(parseRoute('#/install/s3/java')).toEqual({ page: 'store', connector: 's3', method: 'java' })
  })
})
