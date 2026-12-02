# Melodix website

The landing page for Melodix. Plain HTML, CSS and JavaScript modules: no framework, no build step, no dependencies. It follows the same structure as the MooDeX site.

```
site/
  index.html        all page content and copy, plus the SVG icon sprite
  css/site.css      theme tokens (top of file), then one block per section
  js/main.js        entry point: registers scenes, wires up the UI
  js/engine.js      the single requestAnimationFrame loop + scroll helpers (shared with MooDeX)
  js/audio.js       the page's own music: a generative Web Audio synth, EQ, High Quality mode, effects
  js/viz.js         canvas drawing: the eight visualizer styles and the hero's sound horizon
  js/player.js      the play bar, the shared analysis frame, ambient colour, keyboard shortcuts
  js/scenes.js      hero, one-search (pinned), karaoke, cover shapes, coverflow, nav chrome, cursor glow
  js/studio.js      the live audio suite: visualizer tabs, 10-band EQ + presets, HQ mode, effects
  js/ui.js          theme, accent colour, menu, FAQ, reveals, pointer effects, release info, easter egg
  img/              generated images (do not edit by hand, see below)
  vercel.json       headers and clean URLs
```

## Run it locally

```sh
python -m http.server 8000 --directory site
```

Then open <http://localhost:8000>. Opening `index.html` from disk will not work, because browsers block ES modules on `file://`.

## Deploy to Vercel

Create a Vercel project with `site/` as its root directory and no build command. Push to deploy, or run `cd site && vercel --prod`.

## The music on the page

The page has no audio files. `js/audio.js` builds three short tracks live with Web Audio (pads, bass, plucks, drums), and runs them through a chain shaped like the app's: 10-band EQ, then High Quality mode (bass depth, vocal clarity, high-end air, saturation), reverb, a limiter, and an analyser that feeds every canvas. Nothing plays until the visitor presses play.

- **Tracks** are the `TRACKS` list: tempo, chords (MIDI notes), patterns, and the three ambient colours the page fades to.
- **EQ presets** are `PRESETS` in `js/studio.js`.
- **Shortcuts** (Space, Ctrl+arrows, M, L, /) are in `initKeys` in `js/player.js`, and the OS media keys work through the Media Session API.

## Change text

All copy lives in `index.html`, in page order. Filled in at runtime:

- **Version, sizes and download links** come from the GitHub API (`initRelease` in `js/ui.js`): the Windows installer (`[data-download]`, `[data-size]`) and the Android APK, arm64-v8a or else universal (`[data-android]`, `[data-apk-size]`). The values in the HTML are only fallbacks. On an Android phone the Android button becomes the main one.
- **The changelog** is static. Add the newest release at the top of `<ol class="log">` and drop the oldest.
- **Lyrics** are the `<li>` items in `#ka-lines`; `data-tr` holds the Spanish line shown by *Translate*.

## Swap screenshots

Source art is the README art in `github/readme/` (`HomePage.png`, `MusicCover.png`, `WrappedSection.png`, `About.png`, `logo.png`). Replace a file, keeping its name, then from the repo root:

```sh
python scripts/site-images.py
```

It writes WebP at 640 / 1080 / 1800 px (all fitted to one aspect ratio), the logo marks, `favicon.png`, `apple-touch-icon.png` and the 1200 × 630 `og.jpg`.

## How the motion works

- **One loop.** `engine.js` runs one `requestAnimationFrame` loop that sleeps when nothing moves. Each scene runs only while its section is near the viewport. Canvases draw only while visible, and the analysis is read once per frame and shared.
- **Compositor first.** Scroll scenes write `transform` and `opacity`. The cover-shape morph writes `clip-path` on one small element.
- **Native scroll.** The *One search* section is `position: sticky` inside a tall section; scroll is never hijacked.
- **Ambient colour.** `--amb-1..3` are registered custom properties, so they glide when the track (or accent) changes. The accent is one hue, `--h`, that every accent token derives from.
- **Reduced motion.** With `prefers-reduced-motion`, nothing is pinned or animated and every scene shows its final state.

Easter egg: type `melodix` anywhere on the page.
