import type { ReactNode } from 'react'
import { routes } from './router'
import { Icon, buttonVariants } from '../shared/ui/primitives'
import { cn } from '../lib/utils'

/*
 * The Apps That Matter footer. Keep its links in step with SiteFooter in the website, atm/src/components/SiteChrome.tsx;
 * the Catalog column and the help band are this page's own.
 */
const site = 'https://www.appsthatmatter.uk/'
export const support = 'https://support.appsthatmatter.uk'
const discord = 'https://discord.gg/2BaYR5xCqf'
const substack = 'https://appsthatmatter.substack.com'
const repository = 'https://github.com/atmenterprise/storage-connectors'

const link = 'inline-flex w-fit items-center gap-1.5 rounded-sm py-1 text-[13px] leading-5 text-muted-foreground outline-none transition-colors hover:text-foreground hover:underline underline-offset-4 focus-visible:ring-2 focus-visible:ring-ring/60'

const columns: { id: string; title: string; links: { label: string; href: string }[] }[] = [
  { id: 'catalog', title: 'Catalog', links: [
    { label: 'All stores', href: routes.catalog },
    { label: 'Connector guides', href: `${repository}/tree/main/docs/connectors` },
    { label: 'Releases', href: `${repository}/releases` },
    { label: 'Source code', href: repository },
  ] },
  { id: 'products', title: 'Products', links: [
    { label: 'OpenMarkdown', href: `${site}openmarkdown/` },
    { label: 'Koonj', href: `${site}koonj/` },
    { label: 'LangBraid', href: `${site}langbraid/` },
    { label: 'Storage connectors', href: `${site}storage-connectors/` },
  ] },
  { id: 'explore', title: 'Explore', links: [
    { label: 'All products', href: `${site}products/` },
    { label: 'Blog', href: `${site}blog/` },
    { label: 'Release notes', href: `${site}releases/` },
    { label: 'Support', href: support },
  ] },
  { id: 'community', title: 'Community', links: [
    { label: 'Join us on Discord', href: discord },
    { label: 'Meet the community', href: `${site}#community` },
    { label: 'Read on Substack', href: substack },
    { label: 'Buy us a coffee', href: 'https://buymeacoffee.com/atmenterpr4' },
  ] },
]

/** Links to other sites open in a new tab, so the catalog stays where it was. */
const external = (href: string) => href.startsWith('#') ? {} : { target: '_blank', rel: 'noopener noreferrer' }

/** The website's marks: GitHub and LinkedIn are drawn as outlines, Discord and Substack are solid. */
const social: { label: string; href: string; solid?: boolean; mark: ReactNode }[] = [
  { label: 'Apps That Matter on GitHub', href: 'https://github.com/atmenterprise', mark: <>
      <path d="M15 22v-4a4.8 4.8 0 0 0-1-3.5c3 0 6-2 6-5.5.08-1.25-.27-2.48-1-3.5.28-1.15.28-2.35 0-3.5 0 0-1 0-3 1.5-2.64-.5-5.36-.5-8 0C6 2 5 2 5 2c-.3 1.15-.3 2.35 0 3.5A5.403 5.403 0 0 0 4 9c0 3.5 3 5.5 6 5.5-.39.49-.68 1.05-.85 1.65-.17.6-.22 1.23-.15 1.85v4" />
      <path d="M9 18c-4.51 2-5-2-7-2" /></> },
  { label: 'Connect on LinkedIn', href: 'https://www.linkedin.com/in/rishushrivastava/', mark: <>
      <path d="M16 8a6 6 0 0 1 6 6v7h-4v-7a2 2 0 0 0-2-2 2 2 0 0 0-2 2v7h-4v-7a6 6 0 0 1 6-6z" />
      <rect width="4" height="12" x="2" y="9" />
      <circle cx="4" cy="4" r="2" /></> },
  { label: 'Join the community on Discord', href: discord, solid: true, mark:
      <path d="M20.317 4.37a19.79 19.79 0 0 0-4.885-1.515.074.074 0 0 0-.079.037c-.21.375-.444.865-.608 1.25a18.27 18.27 0 0 0-5.487 0 12.64 12.64 0 0 0-.617-1.25.077.077 0 0 0-.079-.037A19.74 19.74 0 0 0 3.677 4.37a.07.07 0 0 0-.032.028C.533 9.046-.32 13.58.099 18.058a.082.082 0 0 0 .031.056 19.9 19.9 0 0 0 5.993 3.03.078.078 0 0 0 .084-.028c.462-.63.873-1.295 1.226-1.994a.076.076 0 0 0-.041-.106 13.1 13.1 0 0 1-1.872-.892.077.077 0 0 1-.008-.128c.126-.094.252-.192.372-.291a.074.074 0 0 1 .078-.01c3.928 1.793 8.18 1.793 12.061 0a.074.074 0 0 1 .079.009c.12.099.246.198.373.292a.077.077 0 0 1-.007.128 12.3 12.3 0 0 1-1.873.891.077.077 0 0 0-.041.107c.36.698.772 1.362 1.225 1.993a.076.076 0 0 0 .084.029 19.84 19.84 0 0 0 6.002-3.03.077.077 0 0 0 .032-.055c.5-5.177-.838-9.674-3.549-13.66a.061.061 0 0 0-.031-.029zM8.02 15.331c-1.183 0-2.157-1.086-2.157-2.419 0-1.333.956-2.419 2.157-2.419 1.21 0 2.176 1.095 2.157 2.42 0 1.332-.956 2.418-2.157 2.418zm7.975 0c-1.183 0-2.157-1.086-2.157-2.419 0-1.333.955-2.419 2.157-2.419 1.21 0 2.176 1.095 2.157 2.42 0 1.332-.946 2.418-2.157 2.418z" /> },
  { label: 'Apps That Matter on Substack', href: substack, solid: true, mark:
      <path d="M3 0h18v2.5H3zm0 5h18v2.5H3zm0 5h18v14l-9-5.5L3 24z" /> },
]

export function SiteFooter() {
  return <footer className="@container mt-8 border-t bg-background text-muted-foreground">
    <div className="mx-auto max-w-5xl px-4 pb-8 sm:px-6">
      <section aria-labelledby="footer-help" className="flex flex-wrap items-center gap-x-6 gap-y-4 border-b py-8">
        <div className="min-w-0 flex-1 basis-64">
          <h2 id="footer-help" className="text-[15px] font-semibold tracking-tight text-foreground">Need help with a connector?</h2>
          <p className="mt-1 text-sm">Ask our support team, or tell us about a bug or a store you are missing.</p>
        </div>
        <div className="flex flex-wrap gap-2">
          <a className={buttonVariants({ size: 'sm' })} href={support} {...external(support)}>Get support</a>
          <a className={buttonVariants({ size: 'sm', variant: 'outline' })} href={`${repository}/issues`} {...external(repository)}>
            Report an issue</a>
        </div>
      </section>

      <div className="grid grid-cols-2 gap-x-6 gap-y-10 py-10 @3xl:grid-cols-[1.6fr_repeat(4,1fr)]">
        <div className="col-span-2 @3xl:col-span-1">
          <a href={site} aria-label="Apps That Matter home" className="inline-flex rounded-md outline-none focus-visible:ring-2 focus-visible:ring-ring/60">
            <img src="./atm-logo-inline.svg" alt="" width={280} height={80} className="h-9 w-auto dark:invert" />
          </a>
          <p className="mt-3 text-[13px] leading-relaxed">Thoughtful technology.<br />For the things that matter.</p>
          <ul className="mt-5 flex flex-wrap gap-2" aria-label="Follow Apps That Matter">{social.map(item => <li key={item.label}>
            <a href={item.href} aria-label={item.label} title={item.label} {...external(item.href)}
              className="grid size-9 place-items-center rounded-full border outline-none transition-colors hover:bg-accent hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60">
              <svg aria-hidden="true" viewBox="0 0 24 24" width={16} height={16} strokeWidth={2} strokeLinecap="round" strokeLinejoin="round"
                fill={item.solid ? 'currentColor' : 'none'} stroke={item.solid ? 'none' : 'currentColor'}>{item.mark}</svg>
            </a>
          </li>)}</ul>
        </div>
        {columns.map(column => <nav key={column.id} aria-labelledby={`footer-${column.id}`}>
          <h2 id={`footer-${column.id}`} className="mb-2 text-[13px] font-semibold text-foreground">{column.title}</h2>
          <ul className="grid gap-0.5">{column.links.map(item => <li key={item.label}>
            <a className={link} href={item.href} {...external(item.href)}>{item.label}</a></li>)}</ul>
        </nav>)}
      </div>

      <div className="flex flex-wrap items-center gap-x-6 gap-y-2 border-t pt-5">
        <small className="mr-auto text-xs">© {new Date().getFullYear()} Apps That Matter. All rights reserved.</small>
        <nav className="flex flex-wrap items-center gap-x-5" aria-label="Website information">
          <a className={cn(link, 'text-xs')} href={`${site}privacy/`} {...external(site)}>Privacy</a>
          <a className={cn(link, 'text-xs')} href={`${site}disclaimer/`} {...external(site)}>Disclaimer</a>
        </nav>
        <a className={cn(link, 'text-xs')} href="#main" onClick={event => {
          event.preventDefault()
          document.getElementById('main')?.scrollTo({ top: 0 })
        }}>Back to top <Icon name="up" size={13} /></a>
      </div>
    </div>
  </footer>
}
