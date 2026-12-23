# Connector catalog page

The public page that lists every store the connectors reach, with downloads of the signed bundles from GitHub
releases. Merging a change to `ui/` into `main` deploys it to GitHub Pages, next to the newest release's `catalog.json`,
without a connector release; see [Deploying the catalog page](../catalog/README.md#deploying-the-catalog-page).

Its layout and design follow ATM Support (`atm-support`): the app shell with a collapsible left sidebar (Ctrl/⌘ + B)
and a top bar, the same design tokens (`src/app/styles.css`), buttons and badges (`src/shared/ui`) and the Geist font.
It is built with React 19, TypeScript, Vite, Tailwind CSS 4, `class-variance-authority`, `lucide-react` icons and
TanStack Query. Keep new colors in the tokens and new controls in `src/shared/ui`.

## Stores and groups

People look for the storage they use, not for a connector, so the page is organised by store: each preset of each
connector, such as MinIO on the `s3` connector, is one store. A connector without presets is one store. The home page
lists every store in groups, each with its icon. The left panel lists the groups and opens one at a time, starting with
that of the store on screen; its search lists matching stores from every group.

- `src/catalog/stores.ts` derives the stores from the catalog and places them in groups: cloud object storage,
  self-hosted object storage, file shares and disks, network protocols, documents and collaboration, big data and HPC,
  and tape and offline archive. A group without stores is hidden. A preset that is not listed there goes to a
  group by its connector, or by its connector's kind, so a new preset still appears. Place a new connector or preset
  in its group there.
- `src/shared/ui/connectorBrands.ts` holds the brand marks, from Simple Icons, keyed by `connector/preset` or by
  connector. Stores without one show the lucide icon their connector's descriptor gives the preset. Leave out marks
  that are wordmarks, which cannot be read at icon size, and marks too dark for the dark theme.

## Pages

Hash routes keep every page on `index.html`, so GitHub Pages needs no rewrites:

| Route | Page |
| --- | --- |
| `#/` | **Home**: every store in its group, with a search |
| `#/store/<connector>/<preset>/<method>` | **Store**: the download and install steps for one store, with the `koonj`, `java` or `verify` tab (`koonj` when left out). Connectors without presets leave out `<preset>`. |
| `#/install/<connector>/<method>` | The connector's default store, for links to the earlier install page |

A store page offers the newest version of the connector that has the store's preset, since a preset can be added in a
later release. It lists every version that offers the store, and the other stores of the same connector. The install
steps are for everyone who uses the bundles, not just Koonj: they cover Koonj, Java applications (a Maven dependency,
or a signed bundle loaded at runtime) and checking a download's SHA-256 and signature.

## What's new

`src/catalog/news.ts` lists what is worth announcing: new connectors (`newConnector`), and presets a connector gained,
such as the S3-compatible stores of the `s3` connector. The home page shows an announcement only once a published
version carries one of its presets, and names that version, so it never announces a release that has not happened. It
links to each new store, and the home page marks a store "New" while only the connector's newest version offers it.
Several announcements from one release share one compact notice, and those from earlier releases are folded away below
it. Add an entry there with a new connector, or when a connector gains presets.

## Brand

`public/favicon.svg` is the product mark, in the Apps That Matter family shared with Koonj and openMarkdown: a
`#ffde59` rounded square (radius 14 of 64) with a solid `#252620` glyph, here a storage cylinder with a connector plug.
`public/apple-touch-icon.png` is the same mark, full-bleed at 180 px.

## Build

Maven builds it as the `storage-connector-ui` module: `npm ci`, the Vitest suite, then `vite build` into
`target/dist`. It needs Node.js 22.12+, 24 or 26+, as Vitest does.

```bash
mvn -pl ui package          # build and test
mvn verify -Dui.skip        # build the rest of the repository without Node.js
```

## Develop

The page reads `catalog.json` next to itself. Write a local catalog into `public/` (ignored by git), then start Vite:

```bash
mvn -B -DskipTests package -Dui.skip
java -jar ../storage-connector-bundle/target/storage-connector-bundle-*-tool.jar catalog --allow-unsigned \
  --url-template 'https://github.com/atmenterprise/storage-connectors/releases/download/v{version}/{file}' \
  --out public ../connectors/*/target/*.connector.zip
npm install
npm run dev
```

Or point it at another catalog with `VITE_CATALOG_URL=https://atmenterprise.github.io/storage-connectors/catalog.json npm run dev`.
