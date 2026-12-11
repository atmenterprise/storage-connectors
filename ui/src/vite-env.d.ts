/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** Catalog to show, for development; defaults to catalog.json next to the page. */
  readonly VITE_CATALOG_URL?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
