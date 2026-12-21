// Loads the slicer page in headless Chrome the same way the app serves it,
// slices a 20 mm test cube and checks that sensible A1 gcode comes out.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import puppeteer from 'puppeteer-core';

const www = path.resolve(process.argv[2]);
const chrome = process.argv[3];

function cubeStl(size = 20) {
    const s = size / 2, h = size;
    const v = (x, y, z) => [x * s, y * s, z * h];
    const quads = [
        [v(-1,-1,0), v(1,-1,0), v(1,1,0), v(-1,1,0), [0,0,-1], true],
        [v(-1,-1,1), v(1,-1,1), v(1,1,1), v(-1,1,1), [0,0,1], false],
        [v(-1,-1,0), v(1,-1,0), v(1,-1,1), v(-1,-1,1), [0,-1,0], false],
        [v(1,1,0), v(-1,1,0), v(-1,1,1), v(1,1,1), [0,1,0], false],
        [v(-1,1,0), v(-1,-1,0), v(-1,-1,1), v(-1,1,1), [-1,0,0], false],
        [v(1,-1,0), v(1,1,0), v(1,1,1), v(1,-1,1), [1,0,0], false],
    ];
    const tris = [];
    for (const [a, b, c, d, n, flip] of quads) {
        if (flip) { tris.push([n, a, c, b], [n, a, d, c]); }
        else { tris.push([n, a, b, c], [n, a, c, d]); }
    }
    const buf = Buffer.alloc(84 + tris.length * 50);
    buf.writeUInt32LE(tris.length, 80);
    let o = 84;
    for (const t of tris) {
        for (const p of t) for (const c of p) { buf.writeFloatLE(c, o); o += 4; }
        o += 2;
    }
    return buf;
}

const stl = cubeStl();
const types = { html: 'text/html', js: 'text/javascript', json: 'application/json', wasm: 'application/wasm' };

const server = http.createServer((req, res) => {
    const p = decodeURIComponent(req.url.split('?')[0]);
    const headers = {
        'Cross-Origin-Opener-Policy': 'same-origin',
        'Cross-Origin-Embedder-Policy': 'require-corp',
        'Cross-Origin-Resource-Policy': 'same-origin',
    };
    if (p === '/input/model.stl') {
        res.writeHead(200, { ...headers, 'Content-Type': 'application/octet-stream' });
        return res.end(stl);
    }
    const file = path.join(www, p);
    if (!file.startsWith(www) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
        console.log('404', p);
        res.writeHead(404, headers);
        return res.end('not found');
    }
    res.writeHead(200, { ...headers, 'Content-Type': types[p.split('.').pop()] || 'application/octet-stream' });
    res.end(fs.readFileSync(file));
}).listen(8765);

const browser = await puppeteer.launch({ executablePath: chrome, headless: true, args: ['--no-sandbox'] });
let ok = false;
try {
    const page = await browser.newPage();
    page.on('console', m => console.log('[page]', m.text()));
    page.on('pageerror', e => console.log('[page error]', e.message));
    await page.goto('http://localhost:8765/kiri/slicer.html');
    await page.waitForFunction(() => typeof window.startSlice === 'function', { timeout: 30000 });
    await new Promise(r => setTimeout(r, 1000));
    await page.evaluate(() => window.startSlice(JSON.stringify({ supports: false, brim: false, name: 'cube.stl' })));
    await page.waitForFunction(() => window.__done === true, { timeout: 180000 });
    const result = await page.evaluate(() => ({
        error: window.__error || null,
        info: window.__info || null,
        gcode: (window.__gcode || []).join('')
    }));
    if (result.error) throw new Error(result.error);
    const g = result.gcode;
    const moves = (g.match(/^G1 .*E/mg) || []).length;
    console.log('info', result.info);
    console.log('gcode bytes', g.length, 'extrusion moves', moves);
    console.log(g.split('\n').filter(l => /^G1 .*E/.test(l)).slice(0, 5).join('\n'));
    fs.writeFileSync('smoke-cube.gcode', g);
    if (g.length < 20000 || moves < 500) throw new Error('gcode looks too small');
    if (!/M140 S65/.test(g) && !/M190 S65/.test(g)) throw new Error('bed temperature missing');
    ok = true;
    console.log('SMOKE TEST PASSED');
} finally {
    await browser.close();
    server.close();
}
process.exit(ok ? 0 : 1);
