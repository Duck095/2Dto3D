import { test, expect } from '@playwright/test';
import { createServer as createViteServer } from 'vite';
import { chromium } from 'playwright';
import { createServer } from 'node:http';
import { fileURLToPath } from 'node:url';

function minimalGlb() {
  const json = Buffer.from(JSON.stringify({ asset: { version: '2.0' }, scene: 0, scenes: [{ nodes: [] }], nodes: [] }));
  const padded = Buffer.alloc(Math.ceil(json.length / 4) * 4, 0x20);
  json.copy(padded);
  const bytes = Buffer.alloc(20 + padded.length);
  bytes.write('glTF', 0, 'ascii');
  bytes.writeUInt32LE(2, 4);
  bytes.writeUInt32LE(bytes.length, 8);
  bytes.writeUInt32LE(padded.length, 12);
  bytes.writeUInt32LE(0x4e4f534a, 16);
  padded.copy(bytes, 20);
  return bytes;
}

let vite;
let backend;
let browser;
let origin;
let backendUrl;
let fixture;

test.beforeAll(async () => {
  fixture = minimalGlb();
  backend = createServer((request, response) => {
    const allowedOrigin = request.headers.origin;
    response.setHeader('Access-Control-Allow-Origin', allowedOrigin || 'null');
    response.setHeader('Access-Control-Allow-Credentials', 'true');
    response.setHeader('Access-Control-Allow-Methods', 'GET, HEAD, OPTIONS');
    response.setHeader('Access-Control-Allow-Headers', 'Authorization, Range');
    response.setHeader('Access-Control-Expose-Headers', 'Accept-Ranges, Content-Range, Content-Length');
    if (request.method === 'OPTIONS') {
      response.writeHead(200).end();
      return;
    }
    if (request.url !== '/api/admin/products/27/model-preview') {
      response.writeHead(404).end();
      return;
    }
    if (request.headers.authorization !== 'Bearer fixture-admin') {
      response.writeHead(401, { 'Cache-Control': 'private, no-store' }).end();
      return;
    }
    const range = request.headers.range;
    if (range) {
      const match = /^bytes=(\d+)-(\d*)$/.exec(range);
      if (!match) {
        response.writeHead(400).end();
        return;
      }
      const start = Number(match[1]);
      const end = Math.min(match[2] ? Number(match[2]) : fixture.length - 1, fixture.length - 1);
      if (start >= fixture.length || end < start) {
        response.writeHead(416, { 'Content-Range': `bytes */${fixture.length}` }).end();
        return;
      }
      const slice = fixture.subarray(start, end + 1);
      response.writeHead(206, {
        'Content-Type': 'model/gltf-binary',
        'Content-Length': String(slice.length),
        'Content-Range': `bytes ${start}-${end}/${fixture.length}`,
        'Accept-Ranges': 'bytes',
        'Cache-Control': 'private, no-store',
      });
      response.end(request.method === 'HEAD' ? undefined : slice);
      return;
    }
    response.writeHead(200, {
      'Content-Type': 'model/gltf-binary',
      'Content-Length': String(fixture.length),
      'Accept-Ranges': 'bytes',
      'Cache-Control': 'private, no-store',
    });
    response.end(request.method === 'HEAD' ? undefined : fixture);
  });
  await new Promise(resolve => backend.listen(0, '127.0.0.1', resolve));
  backendUrl = `http://127.0.0.1:${backend.address().port}`;

  vite = await createViteServer({ configFile: fileURLToPath(new URL('../vite.config.js', import.meta.url)),
    server: { host: '127.0.0.1', port: 0, strictPort: false, open: false }, clearScreen: false });
  await vite.listen();
  origin = `http://127.0.0.1:${vite.httpServer.address().port}`;
  browser = await chromium.launch({ headless: true });
});

test.afterAll(async () => {
  await browser?.close();
  await vite?.close();
  await new Promise(resolve => backend?.close(resolve));
});

test('Three.js GLTFLoader reads an authenticated GLB fixture through browser CORS and Range', async () => {
  const page = await browser.newPage();
  await page.goto(origin);
  const loaded = await page.evaluate(async ({ backendUrl }) => {
    const { GLTFLoader } = await import('/node_modules/three/examples/jsm/loaders/GLTFLoader.js');
    const loader = new GLTFLoader();
    loader.setRequestHeader({ Authorization: 'Bearer fixture-admin' });
    const gltf = await loader.loadAsync(`${backendUrl}/api/admin/products/27/model-preview`);
    const range = await fetch(`${backendUrl}/api/admin/products/27/model-preview`, {
      headers: { Authorization: 'Bearer fixture-admin', Range: 'bytes=0-3' },
    });
    return {
      scenes: gltf.scenes.length,
      status: range.status,
      contentType: range.headers.get('content-type'),
      contentRange: range.headers.get('content-range'),
      bytes: (await range.arrayBuffer()).byteLength,
    };
  }, { backendUrl });

  expect(loaded).toEqual({ scenes: 1, status: 206, contentType: 'model/gltf-binary',
    contentRange: `bytes 0-3/${fixture.length}`, bytes: 4 });
  const denied = await page.evaluate(async ({ backendUrl }) => (await fetch(
    `${backendUrl}/api/admin/products/27/model-preview`, { headers: { Authorization: 'Bearer fixture-user' } })).status,
  { backendUrl });
  expect(denied).toBe(401);
  await page.close();
});
