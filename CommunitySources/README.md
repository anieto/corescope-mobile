# Community source icons

The version 2 registry uses `icon` as its optional static PNG fallback. Keep it
when adding variants so older installs still display a logo. A source may also
supply `iconVariants.light` and `iconVariants.dark` (PNG), and
`iconAnimation.light` and `iconAnimation.dark` objects with optional `webp`
and `gif` paths. MeshTexas is the example in `sources-v2.json`.

The app uses its active theme. For that theme it tries WebP, GIF, then the theme
PNG, followed by `icon` and the built-in generic symbol. Motion disabled,
backgrounded, or offscreen icons use static artwork. Android API 26–27 also
uses static artwork. If iOS Image I/O cannot decode animated WebP, GIF is tried.
Invalid optional values are ignored separately.

Put files in `icons/` using lowercase ASCII letters, digits, and hyphens. Each
field accepts only its matching extension. Paths may not contain a URL,
subdirectories, traversal, queries, or fragments. Icon requests never follow
redirects. Use a new filename whenever the contents change.

Keep files at or below 512 KiB. Static PNGs may be up to 1024 × 1024.
Animations may be up to 256 × 256, 120 frames, and 8 MiB of estimated
uncompressed RGBA canvas data over all frames. For a 99-frame animation,
128 × 128 fits. Apps also bound their caches and cap decoded display sizes.

Bundled v2 registries live in the iOS resources and Android main assets.
For new offline variants, copy the published asset bytes to
`shared/analyzer-sources/icons/` and update both bundled registry entries.
The same folder is packaged by both apps. The original bundled PNGs remain
available as fallbacks.
