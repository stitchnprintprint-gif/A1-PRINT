#!/usr/bin/env bash
# Builds the Kiri:Moto slicing engine (MIT licence, github.com/GridSpace/grid-apps)
# and copies the pieces the app needs into app/src/main/assets/www.
set -euo pipefail

KIRI_COMMIT="d138275bbe9d4e4030d8cb8b2dcf66607da9295a"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${RUNNER_TEMP:-/tmp}/kiri-build"
OUT="$ROOT/app/src/main/assets/www"

rm -rf "$WORK"
mkdir -p "$WORK"
cd "$WORK"
git init -q
git remote add origin https://github.com/GridSpace/grid-apps
git fetch -q --depth 1 origin "$KIRI_COMMIT"
git checkout -q FETCH_HEAD

echo "== npm install"
npm install --ignore-scripts --no-audit --no-fund --loglevel=error

echo "== bundling libraries"
npm run webpack-ext

echo "== bundling engine"
node bin/esbuild.config.mjs prod

for f in src/pack/kiri-eng.js src/pack/kiri-work.js src/pack/kiri-pool.js; do
  test -s "$f" || { echo "missing $f"; exit 1; }
done

mkdir -p "$OUT/lib/kiri/run" "$OUT/wasm" "$OUT/lib/wasm" "$OUT/lib/kiri/wasm" "$OUT/kiri"
cp src/pack/kiri-eng.js  "$OUT/lib/kiri/run/engine.js"
cp src/pack/kiri-work.js "$OUT/lib/kiri/run/worker.js"
cp src/pack/kiri-pool.js "$OUT/lib/kiri/run/minion.js"
for w in src/wasm/*.wasm; do
  cp -L "$w" "$OUT/wasm/" || true
  cp -L "$w" "$OUT/lib/wasm/" || true
  cp -L "$w" "$OUT/lib/kiri/wasm/" || true
done

# A1 printer profile from Kiri, with the sample printers' network details removed
node -e '
const fs = require("fs");
const d = JSON.parse(fs.readFileSync("src/kiri/dev/fdm/Bambu.A1.json", "utf8"));
d.extras = { bbl: {} };
d.extruders = [ d.extruders[0] ];
fs.writeFileSync(process.argv[1], JSON.stringify(d, null, 1));
' "$OUT/kiri/a1-device.json"

cp license.md "$OUT/kiri/KIRI-LICENSE.md"
ls -la "$OUT/lib/kiri/run" "$OUT/wasm" "$OUT/kiri"
