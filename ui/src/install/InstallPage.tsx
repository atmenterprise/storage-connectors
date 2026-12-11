import { downloadUrl, fileName, groupConnectors, type ConnectorGroup } from '../catalog/catalog'
import { useCatalog } from '../catalog/useCatalog'
import { routes, type InstallMethod } from '../app/router'
import { Card, CodeBlock, CopyField, PageHeader, Step, Tabs } from '../shared/ui/layout'
import { Icon, buttonVariants } from '../shared/ui/primitives'
import { cn } from '../lib/utils'
import * as snippets from './snippets'

const methods: { id: InstallMethod; label: string; icon: 'layers' | 'code' | 'shield' }[] = [
  { id: 'koonj', label: 'Koonj', icon: 'layers' },
  { id: 'java', label: 'Java application', icon: 'code' },
  { id: 'verify', label: 'Verify a download', icon: 'shield' },
]

/** The newest version of a connector with an HTTPS download, as copy-ready values. */
export function targetOf(group: ConnectorGroup | undefined, catalogUrl: string): snippets.Target | null {
  for (const entry of group?.versions ?? []) {
    const url = downloadUrl(entry, catalogUrl)
    if (url) return { id: entry.id, version: entry.version, url, file: fileName(url), sha256: entry.sha256 }
  }
  return null
}

const placeholder: snippets.Target = {
  id: 's3', version: '<version>', file: 's3-<version>.connector.zip', sha256: '<sha256 from the catalog>',
  url: `https://github.com/${snippets.repository}/releases/download/v<version>/s3-<version>.connector.zip`,
}

export function InstallPage({ catalogUrl, connector, method = 'koonj' }: { catalogUrl: string; connector?: string; method?: InstallMethod }) {
  const catalog = useCatalog(catalogUrl)
  const groups = groupConnectors(catalog.data)
  const selected = groups.find(group => group.id === connector) ?? groups.find(group => group.id === 's3') ?? groups[0]
  const target = targetOf(selected, catalogUrl) ?? placeholder
  const keysUrl = new URL('release-keys.pub', catalogUrl).href

  return <>
    <PageHeader eyebrow="Install" title="How to install a connector"
      description="Every bundle is signed and listed with its SHA-256. Install it in Koonj, use it from your own Java application, or check a download by hand." />

    <div className="grid gap-5">
      <Card title="Connector" description="The instructions below use the newest published version of this connector.">
        <div className="flex flex-wrap items-center gap-3">
          <label className="grid gap-1 text-[13px]">
            <span className="sr-only">Connector</span>
            <select value={selected?.id ?? ''} disabled={!groups.length} aria-label="Connector"
              onChange={event => { location.hash = routes.install(event.target.value, method) }}>
              {!groups.length && <option value="">{catalog.isPending ? 'Loading the catalog…' : 'No connectors published yet'}</option>}
              {groups.map(group => <option key={group.id} value={group.id}>{group.displayName}</option>)}
            </select>
          </label>
          {target !== placeholder && <>
            <span className="text-[13px] text-muted-foreground">Version <strong className="font-medium text-foreground">{target.version}</strong></span>
            <a className={cn(buttonVariants({ size: 'sm', variant: 'primary' }), 'ml-auto')} href={target.url}
              download={target.file} rel="noopener noreferrer"><Icon name="download" size={14} />Download {target.file}</a>
          </>}
        </div>
        {catalog.error && <p role="alert" className="mt-3 text-[13px] text-error">Could not load the catalog: {catalog.error.message}. The examples show placeholders.</p>}
      </Card>

      <div className="panel overflow-hidden">
        <div className="px-5 pt-2"><Tabs label="Installation method" tabs={methods} active={method}
          onChange={next => { location.hash = routes.install(selected?.id ?? 's3', next) }} /></div>
        <div role="tabpanel" id={`panel-${method}`} aria-labelledby={`tab-${method}`} className="px-5 py-5">
          {method === 'koonj' && <ol className="grid gap-6">
            <Step number={1} title="Point Koonj at this catalog">
              <p>Set these on Koonj Server and on every transfer worker, then restart them. Koonj checks the catalog's
                signature, each download's SHA-256 and each bundle's own signature.</p>
              <dl className="grid gap-x-6 gap-y-3 sm:grid-cols-[max-content_1fr]">
                <dt className="pt-1.5"><code>KOONJ_CONNECTOR_CATALOG_URL</code></dt>
                <dd className="min-w-0"><CopyField value={catalogUrl} label="catalog URL" /></dd>
                <dt><code>KOONJ_CONNECTOR_TRUSTED_KEYS</code></dt>
                <dd>The base64 line between the BEGIN and END markers of{' '}
                  <a className="inline-flex items-center gap-1 font-medium text-foreground underline underline-offset-2" href={keysUrl}>
                    <Icon name="key" size={13} />release-keys.pub</a></dd>
              </dl>
            </Step>
            <Step number={2} title="Install the connector">
              <p>In Koonj, open <strong className="text-foreground">Administration → Connectors</strong> and choose
                <strong className="text-foreground"> Install</strong> next to {selected?.displayName ?? 'the connector'}. Without
                internet access, download the bundle above and choose <strong className="text-foreground">Upload bundle</strong> instead.</p>
            </Step>
            <Step number={3} title="Enable it in each project">
              <p>Open <strong className="text-foreground">Projects → Storage connectors</strong> and tick
                <strong className="text-foreground"> Enabled</strong>. The connector then appears in the storage connection form.</p>
            </Step>
          </ol>}

          {method === 'java' && <ol className="grid gap-6">
            <Step number={1} title="Add the GitHub Packages repository">
              <p>The Maven artifacts are published to GitHub Packages, which needs a token with the <code>read:packages</code> scope
                even for public packages.</p>
              <CodeBlock label="pom.xml and settings.xml" code={snippets.mavenRepository()} />
            </Step>
            <Step number={2} title="Either: depend on the connector">
              <p>The simplest option: the connector and its libraries join your class path.</p>
              <CodeBlock label="pom.xml" code={snippets.mavenDependency(target)} />
              <CodeBlock label="Java" code={snippets.openOnClassPath(target)} />
            </Step>
            <Step number={3} title="Or: load the signed bundle at runtime">
              <p>Keeps the connector's libraries out of your class path and lets you add connectors without a rebuild.
                Download the bundle and <code>release-keys.pub</code>, then verify and load it.</p>
              <CodeBlock label="pom.xml" code={snippets.runtimeDependencies(target.version)} />
              <CodeBlock label="Shell" code={snippets.download(target)} />
              <CodeBlock label="Java" code={snippets.loadBundle(target)} />
            </Step>
          </ol>}

          {method === 'verify' && <ol className="grid gap-6">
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
          </ol>}
        </div>
      </div>
    </div>
  </>
}
