import { compareVersions, type ConnectorGroup } from './catalog'
import { repository } from '../install/snippets'

/**
 * A change worth announcing on the catalog page: a new connector, or presets a connector gained. It is shown only once
 * a published version of the connector carries at least one of the presets, so the page never announces what cannot be
 * downloaded yet.
 */
export interface ConnectorNews {
  id: string
  connector: string
  title: string
  /** Whether the connector itself is new, rather than having gained the presets. */
  newConnector?: boolean
  presets: string[]
  /** Path of the guide in the repository, with an optional anchor. */
  docs: string
  /** What the presets do, when there is more to say than that they set defaults. */
  detail?: string
}

export const connectorNews: ConnectorNews[] = [
  {
    id: 'sftp',
    connector: 'sftp',
    title: 'SFTP servers',
    newConnector: true,
    presets: ['sftp'],
    docs: 'docs/connectors/sftp.md',
  },
  {
    id: 'webdav',
    connector: 'webdav',
    title: 'WebDAV, Nextcloud and ownCloud',
    newConnector: true,
    presets: ['webdav', 'nextcloud', 'owncloud'],
    docs: 'docs/connectors/webdav.md',
  },
  {
    id: 'ftp',
    connector: 'ftp',
    title: 'FTP and FTPS servers',
    newConnector: true,
    presets: ['ftps', 'ftps-implicit', 'ftp'],
    docs: 'docs/connectors/ftp.md',
  },
  {
    id: 'smb-client',
    connector: 'smb-client',
    title: 'SMB shares without a mount',
    newConnector: true,
    presets: ['smb-client'],
    docs: 'docs/connectors/smb-client.md',
  },
  {
    id: 'dropbox',
    connector: 'dropbox',
    title: 'Dropbox',
    newConnector: true,
    presets: ['personal', 'business'],
    docs: 'docs/connectors/dropbox.md',
  },
  {
    id: 'box',
    connector: 'box',
    title: 'Box',
    newConnector: true,
    presets: ['box'],
    docs: 'docs/connectors/box.md',
  },
  {
    id: 'egnyte',
    connector: 'egnyte',
    title: 'Egnyte',
    newConnector: true,
    presets: ['egnyte'],
    docs: 'docs/connectors/egnyte.md',
  },
  {
    id: 'ltfs',
    connector: 'ltfs',
    title: 'LTFS tape',
    newConnector: true,
    presets: ['ltfs'],
    docs: 'docs/connectors/ltfs.md',
  },
  {
    id: 'mounted-file-systems',
    connector: 'local',
    title: 'Cloud, parallel and clustered file systems',
    presets: ['efs', 'fsx-lustre', 'fsx-ontap', 'lustre', 'spectrum-scale', 'beegfs', 'cephfs', 'glusterfs'],
    docs: 'docs/connectors/local.md',
  },
  {
    id: 'amazon-fsx-shares',
    connector: 'smb',
    title: 'Amazon FSx shares',
    presets: ['fsx-windows', 'fsx-ontap'],
    docs: 'docs/connectors/smb.md',
  },
  {
    id: 'ezmeral',
    connector: 'hdfs',
    title: 'HPE Ezmeral Data Fabric',
    presets: ['ezmeral'],
    docs: 'docs/connectors/hdfs.md',
  },
  {
    id: 's3-compatible-stores',
    connector: 's3',
    title: 'More S3-compatible stores',
    presets: ['gcs', 'cloudflare-r2', 'backblaze-b2', 'wasabi', 'digitalocean-spaces', 'oracle', 'ibm-cos', 'ceph',
      'storagegrid', 'dell-ecs', 'hitachi-hcp', 'cloudian', 'huawei-obs', 'alibaba-oss', 'tencent-cos'],
    docs: 'docs/connectors/s3.md#presets',
    detail: "Each preset sets the store's defaults, storage classes and restores.",
  },
]

export interface PublishedNews {
  news: ConnectorNews
  group: ConnectorGroup
  /** The first published version with any of the presets, passing over pre-releases once a release has them. */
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
    const versions = carrying.map(entry => entry.version).sort(compareVersions)
    const since = versions.find(version => !version.split('+')[0].includes('-')) ?? versions[0]
    const names = announced(group.descriptor.presets).map(preset => preset.displayName || preset.id)
    return names.length ? [{ news, group, since, names }] : []
  })
}

/** Announcements by the version that published them, newest first, so that one release is one notice. */
export function newsByRelease(news: PublishedNews[]): { version: string; items: PublishedNews[] }[] {
  return [...new Set(news.map(item => item.since))].sort((a, b) => compareVersions(b, a))
    .map(version => ({ version, items: news.filter(item => item.since === version) }))
}

export function docsUrl(news: ConnectorNews) {
  return `https://github.com/${repository}/blob/main/${news.docs}`
}
