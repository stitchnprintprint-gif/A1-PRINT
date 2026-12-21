// Headless Kiri:Moto slicing for a Bambu Lab A1, 0.4 mm nozzle,
// textured PEI plate, generic PLA. Talks to the Android app through
// window.Android (or a stub when tested in a desktop browser).

import { newEngine } from '/lib/kiri/run/engine.js';

const host = window.Android || {
    ready() { console.log('ready'); },
    log(m) { console.log(m); },
    progress(m) { console.log('progress', m); },
    gcodeBegin() { window.__gcode = []; },
    gcodeChunk(s) { window.__gcode.push(s); },
    gcodeEnd(info) { window.__info = info; window.__done = true; },
    fail(m) { window.__error = m; window.__done = true; console.error(m); }
};

// Fixed PLA profile (speeds in mm/s, temps in C)
const PLA = {
    processName: 'A1 PLA 0.20',
    sliceHeight: 0.2,
    firstSliceHeight: 0.2,
    sliceShells: 2,
    sliceTopLayers: 5,
    sliceBottomLayers: 3,
    sliceFillType: 'gyroid',
    sliceFillSparse: 0.15,
    sliceFillAngle: 45,
    sliceShellOrder: 'in-out',
    sliceDetectThin: 'basic',
    outputTemp: 220,
    firstLayerNozzleTemp: 220,
    outputBedTemp: 65,
    firstLayerBedTemp: 65,
    outputFeedrate: 150,
    outputFinishrate: 100,
    outputSeekrate: 300,
    firstLayerRate: 40,
    firstLayerFillRate: 50,
    outputMaxFlowrate: 20,
    outputMinSpeed: 10,
    outputMinLayerTime: 6,
    outputFanLayer: 1,
    outputFanSpeed: 255,
    firstLayerFanSpeed: 0,
    outputRetractDist: 0.8,
    outputRetractSpeed: 30,
    outputRetractWipe: 0,
    zHopDistance: 0.4,
    outputLayerRetract: true,
    outputAvoidGaps: true,
    sliceSupportType: 'disabled',
    sliceSupportAngle: 50,
    sliceSupportDensity: 0.15,
    sliceSupportOffset: 0.4,
    sliceSupportGap: true,
    firstLayerBrim: 0,
};

let device = null;

async function init() {
    try {
        const raw = await (await fetch('/kiri/a1-device.json')).json();
        device = raw;
        host.ready();
    } catch (e) {
        host.fail('Could not load A1 printer profile: ' + e);
    }
}

function pct(v) {
    return Math.max(0, Math.min(100, Math.round(v * 100)));
}

window.startSlice = async function (optsJson) {
    const opts = JSON.parse(optsJson || '{}');
    let buffer = [];
    let bufferSize = 0;
    let doneInfo = null;
    let lastProgress = 0;

    const flush = () => {
        if (buffer.length) {
            host.gcodeChunk(buffer.join('\n') + '\n');
            buffer = [];
            bufferSize = 0;
        }
    };

    try {
        const resp = await fetch('/input/model.stl?t=' + Date.now());
        if (!resp.ok) throw new Error('model file missing');
        const stl = await resp.arrayBuffer();

        const engine = newEngine({
            workURL: '/lib/kiri/run/worker.js',
            poolURL: '/lib/kiri/run/minion.js'
        });

        engine.setListener(msg => {
            const now = Date.now();
            if (msg.slice && typeof msg.slice.update === 'number' && now - lastProgress > 250) {
                lastProgress = now;
                host.progress(`Slicing… ${pct(msg.slice.update)}%`);
            }
            if (msg.prepare && msg.prepare.update !== undefined && now - lastProgress > 250) {
                lastProgress = now;
                const u = msg.prepare.update;
                const v = typeof u === 'number' ? u : (u && typeof u.update === 'number' ? u.update : null);
                host.progress(v === null ? 'Building toolpaths…' : `Building toolpaths… ${pct(v)}%`);
            }
            if (msg.export) {
                if (typeof msg.export.segment === 'string') {
                    buffer.push(msg.export.segment);
                    bufferSize += msg.export.segment.length + 1;
                    if (bufferSize > 256 * 1024) flush();
                }
                if (msg.export.done) {
                    doneInfo = msg.export.done;
                }
            }
        });

        await engine.parse(stl);
        engine.setTopOffset(0);

        const box = engine.widget.track.box || {};
        host.log(`Model size: ${(box.w || 0).toFixed(1)} x ${(box.h || 0).toFixed(1)} x ${(box.d || 0).toFixed(1)} mm`);
        if (box.w > 250 || box.h > 250 || box.d > 250) {
            throw new Error('Model is bigger than the A1 bed (256 mm). Scale it down first.');
        }
        if (!(box.w > 0 && box.h > 0 && box.d > 0)) {
            throw new Error('Model looks empty or broken.');
        }

        const dev = JSON.parse(JSON.stringify(device));
        engine.setDevice(dev);
        engine.setProcess(Object.assign({}, PLA, {
            sliceSupportType: opts.supports ? 'automatic' : 'disabled',
            firstLayerBrim: opts.brim ? 5 : 0
        }));
        engine.setController({ threaded: false });

        host.progress('Slicing…');
        await engine.slice();
        host.progress('Building toolpaths…');
        await engine.prepare();
        host.progress('Writing gcode…');
        host.gcodeBegin();
        await engine.export();
        flush();

        const info = doneInfo || {};
        // filament length (mm) -> grams of PLA (1.75 mm, 1.24 g/cm3)
        const area = Math.PI * Math.pow(1.75 / 2, 2);
        const grams = info.distance ? (info.distance * area / 1000) * 1.24 : 0;
        host.gcodeEnd(JSON.stringify({
            time: info.time || 0,
            weight: Math.round(grams * 100) / 100,
            lines: info.lines || 0
        }));
    } catch (e) {
        host.fail('Slicing error: ' + (e && e.message ? e.message : e));
    }
};

init();
