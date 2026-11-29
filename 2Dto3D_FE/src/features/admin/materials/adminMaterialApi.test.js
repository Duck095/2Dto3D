import assert from 'node:assert/strict';
import test from 'node:test';
import { createAdminMaterialApi } from './adminMaterialApi.js';

test('independent color catalog uses GET /colors/ and validates the color list contract', async () => {
  const calls = [];
  const colors = [{ colorId: 8, name: 'Ocean Blue', hexCode: '#12A4EF' }];
  const api = createAdminMaterialApi({ async get(path, options) { calls.push(['get', path, options]); return colors; } });

  assert.deepEqual(await api.listAdminColors({ signal: 'abort-signal' }), colors);
  assert.deepEqual(calls, [['get', '/colors/', { signal: 'abort-signal' }]]);
});

test('catalog reload returns independent colors alongside material associations', async () => {
  const calls = [];
  const colors = [{ colorId: 8, name: 'Ocean Blue', hexCode: '#12A4EF' }];
  const materials = [{ id: 4, name: 'PLA', type: 'FILAMENT', isAvailable: 'AVAILABLE', colors }];
  const api = createAdminMaterialApi({
    async get(path) {
      calls.push(path);
      return path === '/colors/' ? colors : materials;
    },
  });

  assert.deepEqual(await api.listAdminCatalog(), { colors, materials });
  assert.deepEqual(calls, ['/colors/', '/materials/']);
});

test('admin catalog reuses existing color and material create/update routes', async () => {
  const calls = [];
  const api = createAdminMaterialApi({
    async get(path) { calls.push(['get', path]); return []; },
    async post(path, value) { calls.push(['post', path, value]); },
    async put(path, value) { calls.push(['put', path, value]); },
  });
  await api.createAdminColor({ name: 'Ocean Blue', hexCode: '#12A4EF' });
  await api.createAdminMaterial({ name: 'PLA', colors: [{ colorId: 11, quantity: 0 }] });
  await api.updateAdminMaterial(4, { name: 'PLA+', colors: [{ colorId: 11, quantity: 0 }] });

  assert.deepEqual(calls, [
    ['post', '/colors/create', { name: 'Ocean Blue', hexCode: '#12A4EF' }],
    ['post', '/materials/create', { name: 'PLA', colors: [{ colorId: 11, quantity: 0 }] }],
    ['put', '/materials/4', { name: 'PLA+', colors: [{ colorId: 11, quantity: 0 }] }],
  ]);
});
