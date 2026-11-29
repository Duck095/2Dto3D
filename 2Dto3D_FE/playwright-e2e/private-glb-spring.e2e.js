import { test, expect } from '@playwright/test';
import { createServer as createViteServer } from 'vite';
import { chromium } from 'playwright';
import { fileURLToPath } from 'node:url';

let vite;
let browser;
const origin = 'http://localhost:5173';
const backendUrl = process.env.GLB_BACKEND_URL;
const adminToken = process.env.GLB_ADMIN_JWT;
const userToken = process.env.GLB_USER_JWT;
const productId = process.env.GLB_PRODUCT_ID;

test.beforeAll(async () => {
  if (!backendUrl || !adminToken || !userToken || !productId) {
    throw new Error('Spring GLB integration test requires backend fixture settings');
  }
  vite = await createViteServer({
    configFile: fileURLToPath(new URL('../vite.config.js', import.meta.url)),
    server: { host: 'localhost', port: 5173, strictPort: true, open: false },
    clearScreen: false,
  });
  await vite.listen();
  browser = await chromium.launch({ headless: true });
});

test.afterAll(async () => {
  await browser?.close();
  await vite?.close();
});

test('Spring serves a private draft GLB to Three.js in an authorized browser only', async () => {
  const page = await browser.newPage();
  await page.goto(origin);
  const result = await page.evaluate(async ({ backendUrl, adminToken, userToken, productId }) => {
    const previewUrl = `${backendUrl}/api/admin/products/${productId}/model-preview`;
    const { GLTFLoader } = await import('/node_modules/three/examples/jsm/loaders/GLTFLoader.js');
    const loader = new GLTFLoader();
    loader.setRequestHeader({ Authorization: `Bearer ${adminToken}` });
    const gltf = await loader.loadAsync(previewUrl);
    const range = await fetch(previewUrl, {
      headers: { Authorization: `Bearer ${adminToken}`, Range: 'bytes=0-3' },
    });
    const user = await fetch(previewUrl, { headers: { Authorization: `Bearer ${userToken}` } });
    const anonymous = await fetch(previewUrl);
    return {
      scenes: gltf.scenes.length,
      adminStatus: 200,
      rangeStatus: range.status,
      contentType: range.headers.get('content-type'),
      contentRange: range.headers.get('content-range'),
      exposedRange: range.headers.get('content-range'),
      rangeBytes: (await range.arrayBuffer()).byteLength,
      userStatus: user.status,
      anonymousStatus: anonymous.status,
      cacheControl: range.headers.get('cache-control'),
    };
  }, { backendUrl, adminToken, userToken, productId });

  expect(result.scenes).toBe(1);
  expect(result.adminStatus).toBe(200);
  expect(result.rangeStatus).toBe(206);
  expect(result.contentType).toBe('model/gltf-binary');
  expect(result.contentRange).toMatch(/^bytes 0-3\/\d+$/);
  expect(result.rangeBytes).toBe(4);
  expect(result.userStatus).toBe(403);
  expect(result.anonymousStatus).toBe(401);
  expect(result.cacheControl).toContain('no-store');
  await page.close();
});
