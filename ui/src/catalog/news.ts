import { compareVersions, type ConnectorGroup } from './catalog'
import { repository } from '../install/snippets'

/**
 * A change worth announcing on the catalog page: presets a connector gained. It is shown only once a published version
 * of the connector carries at least one of them, so the page never announces what cannot be downloaded yet.
 */
export interface ConnectorNews {
  id: string
  connector: string
  title: string
  presets: string[]
  /** Path of the guide in the repository, with an optional anchor. */
  docs: string
}

export const connectorNews: ConnectorNews[] = [
  {
    id: 's3-compatible-stores',
    connector: 's3',
    title: 'More S3-compatible stores',
    presets: ['gcs', 'cloudflare-r2', 'backblaze-b2', 'wasabi', 'digitalocean-spaces', 'oracle', 'ibm-cos', 'ceph',
      'storagegrid', 'dell-ecs', 'hitachi-hcp', 'cloudian', 'huawei-obs', 'alibaba-oss', 'tencent-cos'],
    docs: 'docs/connectors/s3.md#presets',
  },
]

export interface PublishedNews {
  news: ConnectorNews
  group: ConnectorGroup
  /** The first published version with any of the presets. */
  since: string
  /** Display names of the announced presets in the newest version, in its order. */
  names: string[]
}

/** The announcements whose presets have been published, with the version that introduced them. */
export function publishedNews(groups: ConnectorGroup[], items = connectorNews): PublishedNews[] {
  return items.flatMap(news => {
    const group = groups.find(candidate => candidate.id === news.connector)
    if (!group) return []
    const announced = <T extends { id: string }>(presets: T[] | undefined) => (presets ?? []).filter(preset => news.presets.includes(preset.id))
    const carrying = group.versions.filter(entry => announced(entry.descriptor?.presets).length > 0)
    if (!carrying.length) return []
    const since = carrying.map(entry => entry.version).sort(compareVersions)[0]
    const names = announced(group.descriptor.presets).map(preset => preset.displayName || preset.id)
    return names.length ? [{ news, group, since, names }] : []
  })
}

export function docsUrl(news: ConnectorNews) {
  return `https://github.com/${repository}/blob/main/${news.docs}`
}
