import { capabilities, downloadUrl, fileName } from '../catalog/catalog'
import { targetOf, type Store, type Target } from '../catalog/stores'
import { routes, type InstallMethod } from '../app/router'
import { Card, CodeBlock, CopyField, EmptyState, PageColumn, PageHeader, Step, Tabs } from '../shared/ui/layout'
import { Badge, Icon, buttonVariants } from '../shared/ui/primitives'
import { StoreIcon, StoreTile } from '../shared/ui/ConnectorIcon'
import { bytes } from '../shared/format'
import { cn } from '../lib/utils'
import * as snippets from '../install/snippets'

const methods: { id: InstallMethod; label: string; icon: 'layers' | 'code' | 'shield-check' }[] = [
  { id: 'koonj', label: 'Koonj', icon: 'layers' },
  { id: 'java', label: 'Java application', icon: 'code' },
  { id: 'verify', label: 'Verify a download', icon: 'shield-check' },
]

/**
 * One store: the newest version of its connector that offers it, ready to download, the steps to install it, every
 * version that offers it, and the other stores the same connector reaches.
 */
export function StorePage({ store, stores, catalogUrl, method, error }: {
  store: Store; stores: Store[]; catalogUrl: string; method: InstallMethod; error?: Error | null
}) {
  const { connector } = store
  const kind = connector.descriptor.capabilities?.kind
  const target = targetOf(store, catalogUrl)
  const siblings = stores.filter(other => other.connector.id === connector.id && other.key !== store.key)

  return <PageColumn>
    <PageHeader crumbs={[{ label: 'Catalog', href: routes.catalog }, { label: store.group.title, href: routes.catalog }, { label: store.name }]}
      leading={<StoreTile connectorId={connector.id} preset={store.preset} icon={store.icon} kind={kind} size={28} labelled
        className="size-14 rounded-xl" />}
      title={store.name}
      description={<>Through the <strong className="font-medium text-foreground">{connector.displayName}</strong> connector{' '}
        (<code>{connector.id}</code>){store.preset && <> with the <code>{store.preset}</code> preset</>}.</>} />

    <div className="grid gap-5">
      {error && <p role="alert" className="text-sm text-destructive">Could not refresh the catalog: {error.message}.</p>}
      <DownloadCard store={store} target={target} />

      {target && <Card flush>
        <div className="px-5 pt-1"><Tabs label="Installation method" tabs={methods} active={method}
          onChange={next => { location.hash = routes.store(connector.id, store.preset, next) }} /></div>
        <div role="tabpanel" id={`panel-${method}`} aria-labelledby={`tab-${method}`} className="px-5 py-6">
          <InstallSteps store={store} target={target} catalogUrl={catalogUrl} method={method} />
        </div>
      </Card>}

      <VersionsCard store={store} catalogUrl={catalogUrl} />

      {siblings.length > 0 && <Card title={`Other stores on the ${connector.displayName} connector`}
        description="The same bundle reaches these stores too; each preset sets its defaults.">
        <ul className="flex flex-wrap gap-2">{siblings.map(other => <li key={other.key}>
          <a href={routes.store(connector.id, other.preset)}
            className="inline-flex h-8 items-center gap-2 rounded-full border bg-background px-3 text-[13px] font-medium shadow-xs hover:bg-accent">
            <StoreIcon connectorId={connector.id} preset={other.preset} icon={other.icon} kind={kind} size={14} />{other.name}</a>
        </li>)}</ul>
      </Card>}
    </div>
  </PageColumn>
}

function DownloadCard({ store, target }: { store: Store; target: Target | null }) {
  const entry = target && store.versions.find(item => item.version === target.version)
  const newest = store.versions[0]
  if (!target || !entry) {
    return <EmptyState icon="warning" title="No download available">
      {newest ? <>Version {newest.version} is listed in the catalog without an HTTPS download.</> : <>No version offers this store yet.</>}
    </EmptyState>
  }
  return <Card>
    <div className="flex flex-wrap items-center gap-x-6 gap-y-4">
      <div className="grid min-w-0 flex-1 basis-72 gap-2">
        <p className="flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
          <span className="text-2xl font-semibold tracking-tight text-foreground">{target.version}</span>
          <Badge variant="info">Latest</Badge>
          {entry.signerKeyId ? <Badge variant="success"><Icon name="shield-check" size={12} />Signed</Badge>
            : <Badge variant="warning">Unsigned</Badge>}
          {store.isNew && <Badge variant="brand">New in this release</Badge>}
        </p>
        <p className="text-sm text-muted-foreground">
          {entry.size ? bytes(entry.size) : 'Size unknown'}
          {entry.apiVersion && <> · API {entry.apiVersion}</>}
          {store.since !== target.version && <> · Available since {store.since}</>}
        </p>
        <ul className="flex flex-wrap gap-1.5" aria-label="Capabilities">{capabilities(store.connector.descriptor).map(item =>
          <li key={item}><Badge variant="outline">{item}</Badge></li>)}</ul>
      </div>
      <div className="grid gap-2 sm:justify-items-end">
        <a className={buttonVariants({ variant: 'brand', size: 'lg' })} href={target.url} download={target.file} rel="noopener noreferrer">
          <Icon name="download" />Download {target.file}</a>
        <a className="text-[13px] text-muted-foreground underline-offset-2 hover:text-foreground hover:underline" href="#install-steps"
          onClick={event => { event.preventDefault(); document.getElementById('tab-koonj')?.scrollIntoView({ behavior: 'smooth', block: 'center' }) }}>
          How to install it</a>
      </div>
    </div>
    <div className="mt-4 grid gap-1.5 border-t pt-4">
      <span className="text-xs font-medium text-muted-foreground">SHA-256</span>
      <CopyField value={target.sha256} label="SHA-256" />
    </div>
  </Card>
}

function InstallSteps({ store, target, catalogUrl, method }: { store: Store; target: Target; catalogUrl: string; method: InstallMethod }) {
  const keysUrl = new URL('release-keys.pub', catalogUrl).href
  const choose = store.preset ? <> and choose <strong className="text-foreground">{store.name}</strong></> : null

  if (method === 'java') return <ol className="grid gap-6">
    <Step number={1} title="Either: depend on the connector">
      <p>The simplest option: the connector and its libraries join your class path. The artifacts are on Maven Central,
        so no extra repository or token is needed.</p>
      <CodeBlock label="pom.xml" code={snippets.mavenDependency(target)} />
      <CodeBlock label="Java" code={snippets.openOnClassPath(target)} />
    </Step>
    <Step number={2} title="Or: load the signed bundle at runtime">
      <p>Keeps the connector's libraries out of your class path and lets you add connectors without a rebuild.
        Download the bundle and <code>release-keys.pub</code>, then verify and load it.</p>
      <CodeBlock label="pom.xml" code={snippets.runtimeDependencies(target.version)} />
      <CodeBlock label="Shell" code={snippets.download(target)} />
      <CodeBlock label="Java" code={snippets.loadBundle(target)} />
    </Step>
  </ol>

  if (method === 'verify') return <ol className="grid gap-6">
    <Step number={1} title="Download the bundle and the release key">
      <CodeBlock label="Shell" code={snippets.download(target)} />
    </Step>
    <Step number={2} title="Check the SHA-256">
      <p>It must match the value in the catalog.</p>
      <CodeBlock label="Shell" code={snippets.checksum(target)} />
    </Step>
    <Step number={3} title="Check the signature">
      <p>The bundle tool from the same release checks the bundle's Ed25519 signature and its contents.</p>
      <CodeBlock label="Shell" code={snippets.verifySignature(target)} />
    </Step>
  </ol>

  return <ol className="grid gap-6">
    <Step number={1} title="Point Koonj at this catalog">
      <p>Set these on Koonj Server and on every transfer worker, then restart them. Koonj checks the catalog's signature,
        each download's SHA-256 and each bundle's own signature.</p>
      <dl className="grid gap-x-6 gap-y-3 sm:grid-cols-[max-content_1fr]">
        <dt className="pt-1.5"><code>KOONJ_CONNECTOR_CATALOG_URL</code></dt>
        <dd className="min-w-0"><CopyField value={catalogUrl} label="catalog URL" /></dd>
        <dt><code>KOONJ_CONNECTOR_TRUSTED_KEYS</code></dt>
        <dd>The base64 line between the BEGIN and END markers of{' '}
          <a className="inline-flex items-center gap-1 font-medium text-foreground underline underline-offset-2" href={keysUrl}>
            <Icon name="key" size={13} />release-keys.pub</a></dd>
      </dl>
    </Step>
    <Step number={2} title={`Install the ${store.connector.displayName} connector`}>
      <p>In Koonj, open <strong className="text-foreground">Administration → Connectors</strong> and choose
        <strong className="text-foreground"> Install</strong> next to {store.connector.displayName}. Without internet access,
        download the bundle above and choose <strong className="text-foreground">Upload bundle</strong> instead.</p>
    </Step>
    <Step number={3} title="Enable it and connect">
      <p>Open <strong className="text-foreground">Projects → Storage connectors</strong> and tick
        <strong className="text-foreground"> Enabled</strong>. Then add a storage connection with
        the {store.connector.displayName} connector{choose}.</p>
    </Step>
  </ol>
}

function VersionsCard({ store, catalogUrl }: { store: Store; catalogUrl: string }) {
  return <Card flush title="Versions" description={`Every published version of the ${store.connector.displayName} connector that offers ${store.name}.`}>
    <div className="overflow-x-auto">
      <table className="w-full text-[13px]">
        <caption className="sr-only">Versions offering {store.name}</caption>
        <thead className="bg-muted/50 text-left text-xs text-muted-foreground">
          <tr>
            <th scope="col" className="px-5 py-2 font-medium">Version</th>
            <th scope="col" className="px-3 py-2 font-medium">API</th>
            <th scope="col" className="px-3 py-2 font-medium">Size</th>
            <th scope="col" className="px-3 py-2 font-medium">Signer</th>
            <th scope="col" className="px-3 py-2 font-medium">SHA-256</th>
            <th scope="col" className="px-5 py-2"><span className="sr-only">Download</span></th>
          </tr>
        </thead>
        <tbody className="divide-y">{store.versions.map((entry, index) => {
          const url = downloadUrl(entry, catalogUrl)
          return <tr key={entry.version}>
            <td className="px-5 py-2.5 whitespace-nowrap">
              <span className="font-medium">{entry.version}</span>
              {index === 0 && <Badge variant="info" className="ml-2">Latest</Badge>}
            </td>
            <td className="px-3 py-2.5 text-muted-foreground">{entry.apiVersion ?? '—'}</td>
            <td className="px-3 py-2.5 whitespace-nowrap text-muted-foreground">{entry.size ? bytes(entry.size) : '—'}</td>
            <td className="px-3 py-2.5 whitespace-nowrap">{entry.signerKeyId
              ? <span className="inline-flex items-center gap-1 text-muted-foreground"><Icon name="shield-check" size={13} /><code>{entry.signerKeyId}</code></span>
              : <Badge variant="warning">Unsigned</Badge>}</td>
            <td className="px-3 py-2.5"><code className="text-muted-foreground" title={entry.sha256}>{entry.sha256.slice(0, 12)}…</code></td>
            <td className="px-5 py-2.5 text-right">{url
              ? <a className={cn(buttonVariants({ size: 'sm', variant: index === 0 ? 'default' : 'outline' }))} href={url}
                  download={fileName(url)} rel="noopener noreferrer" aria-label={`Download ${store.connector.displayName} ${entry.version}`}>
                  <Icon name="download" size={14} />Download</a>
              : <span className="text-xs text-muted-foreground">No HTTPS download</span>}</td>
          </tr>
        })}</tbody>
      </table>
    </div>
  </Card>
}
