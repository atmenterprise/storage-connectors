import { describe, expect, it } from 'vitest'
import { parseRoute, routes } from './router'

describe('routes', () => {
  it('maps hashes to pages', () => {
    expect(parseRoute('')).toEqual({ page: 'catalog' })
    expect(parseRoute('#/')).toEqual({ page: 'catalog' })
    expect(parseRoute('#/unknown')).toEqual({ page: 'catalog' })
    expect(parseRoute('#/install')).toEqual({ page: 'install', connector: undefined, method: 'koonj' })
    expect(parseRoute(routes.install('azure-blob'))).toEqual({ page: 'install', connector: 'azure-blob', method: 'koonj' })
    expect(parseRoute(routes.install('s3', 'java'))).toEqual({ page: 'install', connector: 's3', method: 'java' })
    expect(parseRoute('#/install/s3/unknown')).toMatchObject({ method: 'koonj' })
    expect(parseRoute('#/install/%E0%A4%A')).toMatchObject({ page: 'install', connector: undefined })
  })
})
