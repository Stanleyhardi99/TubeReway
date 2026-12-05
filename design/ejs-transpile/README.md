# ejs solver libs — transpiled for old TV WebViews

`assets/ejs/lib.min.js` and `core.min.js` are yt-dlp's EJS n-solver (meriyah + astring + core),
**transpiled down from modern JS** so they run on the old Android-TV System WebViews many viewers have.

Why: the upstream libs use `??`, `?.`, private fields and logical-assignment (Chromium 80+/74+/85+).
On an older WebView `(0,eval)(lib)` in the solver worker threw `SyntaxError: Unexpected token`, so
720p/SABR never started and SABR-only videos (music) did not play at all — while 360p (no solver) did.
The token mint (BotGuard) and player API already ran on those WebViews; only the ejs eval failed.

## How these files were produced
From the pristine upstream libs (keep a copy before re-transpiling — e.g. `git show <rev>:...`):

    npm i @babel/core @babel/cli @babel/preset-env
    # .babelrc.json: { "presets": [["@babel/preset-env", { "targets": { "chrome": "67" } }]] }
    babel lib.min.js -o lib.es.js ; babel core.min.js -o core.min.js
    # prepend the polyfill shim (globalThis, Object.fromEntries, String.replaceAll) to lib:
    cat shim.js lib.es.js > lib.min.js

`chrome 67` keeps async/`**` native (floor ~Chromium 55) and transpiles the newer syntax; `BigInt`
is only referenced on a BigInt-literal parse path YouTube's player never hits, so it stays lazy.

## Must validate after any re-transpile
Run the transpiled libs AND the originals through the EJS worker contract (see `assets/solver.html`)
on a real `tv-player-ias.js` and assert they solve the SAME `n`. Done 12-04: both gave
`gr8Hh4dGjBs1uw7p` → `BthUX7QPRlYG`.
