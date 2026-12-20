# Connector catalog page

The public page that lists every signed connector bundle, with per-version downloads from GitHub releases. The
release workflow deploys it to GitHub Pages next to `catalog.json`.

It uses the Koonj console's stack and design system: React 19, TypeScript, Vite, Tailwind CSS 4 with the same design
tokens (`src/app/styles.css`), `class-variance-authority` primitives (`src/shared/ui`), `lucide-react` icons, TanStack
Query and the Geist font. Keep new colors in the tokens and new controls in `src/shared/ui`, as in Koonj.

## Pages

Hash routes keep every page on `index.html`, so GitHub Pages needs no rewrites:

| Route | Page |
| --- | --- |
| `#/` | **Connectors**: every connector and version, with downloads |
| `#/install/<connector>/<method>` | **Install**, for a connector, with the `koonj`, `java` or `verify` tab |

The Install page is for everyone who uses the bundles, not just Koonj: it covers Koonj, Java applications (a Maven
dependency, or a signed bundle loaded at runtime) and checking a download's SHA-256 and signature.

## What's new

`src/catalog/news.ts` lists presets worth announcing, such as the S3-compatible stores the `s3` connector gained. The
Connectors page shows an announcement only once a published version carries one of its presets, and names that
version, so it never announces a release that has not happened. Add an entry there when a connector gains presets.
Connector cards fold preset lists longer than seven and show them all while the list is filtered.

## Brand

`public/favicon.svg` is the product mark, in the Apps That Matter family shared with Koonj and openMarkdown: a
`#ffde59` rounded square (radius 14 of 64) with a solid `#252620` glyph, here a storage cylinder with a connector plug.
`public/apple-touch-icon.png` is the same mark, full-bleed at 180 px.

## Build

Maven builds it as the `storage-connector-ui` module: `npm ci`, the Vitest suite, then `vite build` into
`target/dist`. It needs Node.js 20.19 or newer.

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
