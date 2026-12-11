import { defineConfig } from 'vite'
import tailwindcss from '@tailwindcss/vite'

const vendorChunks: [RegExp, string][] = [
  [/[\\/]node_modules[\\/](react|react-dom|scheduler)[\\/]/, 'react'],
  [/[\\/]node_modules[\\/]lucide-react[\\/]/, 'ui'],
  [/[\\/]node_modules[\\/]@tanstack[\\/]/, 'tanstack'],
]

export default defineConfig({
  // Relative asset paths, so the page works under GitHub Pages' /<repository>/ path and from any folder.
  base: './',
  plugins: [tailwindcss()],
  build: {
    rollupOptions: {
      // Libraries ship React Server Components' "use client" markers, which a client-only bundle ignores.
      onwarn(warning, warn) {
        if (warning.code !== 'MODULE_LEVEL_DIRECTIVE') warn(warning)
      },
      output: {
        manualChunks: id => vendorChunks.find(([pattern]) => pattern.test(id))?.[1],
      },
    },
  },
})
