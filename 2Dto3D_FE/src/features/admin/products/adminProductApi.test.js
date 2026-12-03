import assert from 'node:assert/strict';
import test from 'node:test';
import { createAdminProductDraft, createAdminProductImageApi, createAdminProductMediaApi, createAdminProductMeshApi, createAdminProductPrintAssetApi, getAdminMeshLoadErrorMessage } from './adminProductApi.js';

const structure = {
  productId: 17, mediaAssetId: 23, structureSnapshotId: '123e4567-e89b-42d3-a456-426614174000', parserVersion: 'v1', defaultSceneIndex: 0,
  scenes: [{ sceneIndex: 0, name: 'Scene', rootNodeIndices: [0] }],
  nodes: [{ nodeIndex: 0, nodeName: 'Body', meshIndex: 4, childNodeIndices: [], sceneIndices: [0] }],
  meshes: [{ meshIndex: 4, meshName: 'Body', primitives: [{ primitiveIndex: 0, materialIndex: null, attributeNames: ['POSITION'], textureIndices: [] }] }],
  primitiveOccurrences: [{ nodeIndex: 0, meshIndex: 4, primitiveIndex: 0, originalName: 'Body', materialIndex: null }],
  materials: [], textures: [], images: [],
};
const configuration = { productId: 17, mediaAssetId: 23, structureSnapshotId: structure.structureSnapshotId, revision: 0, configured: false, materialId: null, meshes: [] };

test('draft creation uses the multipart contract and waits beyond the per-asset storage timeout', async () => {
  const calls = [];
  const response = { id: 17, sourceType: 'DESIGNER_MODEL', name: 'Draft', status: 'PENDING' };
  const client = { post: async (...args) => { calls.push(args); return response; } };
  const image = new File(['image'], 'preview.png', { type: 'image/png' });
  const model = new File(['glb'], 'model.glb', { type: 'model/gltf-binary' });

  assert.equal(await createAdminProductDraft({ name: 'Draft' }, [image], model, client), response);

  assert.equal(calls[0][0], '/admin/products');
  assert.equal(calls[0][1].get('data').type, 'application/json');
  assert.equal(calls[0][1].getAll('images')[0].name, 'preview.png');
  assert.equal(calls[0][1].get('model').name, 'model.glb');
  assert.equal(calls[0][2].headers['Content-Type'], undefined);
  assert.equal(calls[0][2].timeout, 1_200_000);
});

test('admin preview adapter returns only the authenticated backend preview route', async () => {
  const calls = [];
  const api = createAdminProductMediaApi({ get: async (...args) => { calls.push(args); } });
  const controller = new AbortController();
  assert.deepEqual(await api.getAdminProductPreviewMedia(17, { signal: controller.signal }),
    { productId: 17, model3dUrl: '/api/admin/products/17/model-preview' });
  assert.deepEqual(calls, []);
  await assert.rejects(() => api.getAdminProductPreviewMedia('bad-id'), /product id hợp lệ/i);
});

test('admin image adapter fetches only the authenticated local image route as an image blob', async () => {
  const calls = [];
  const blob = new Blob(['image bytes'], { type: 'image/webp' });
  const client = { get: async (...args) => { calls.push(args); return blob; } };
  const controller = new AbortController();
  const api = createAdminProductImageApi(client);

  assert.equal(await api.getAdminProductImage('/api/admin/products/media/images/27', { signal: controller.signal }), blob);
  assert.deepEqual(calls, [['/admin/products/media/images/27', { responseType: 'blob', signal: controller.signal }]]);
  await assert.rejects(() => api.getAdminProductImage('https://example.test/image.webp'), /đường dẫn ảnh Admin/i);
});

test('admin image adapter rejects non-image content returned by the authenticated endpoint', async () => {
  const api = createAdminProductImageApi({
    get: async () => new Blob(['not an image'], { type: 'application/octet-stream' }),
  });

  await assert.rejects(() => api.getAdminProductImage('/api/admin/products/media/images/27'), /Content-Type ảnh/i);
});

test('mesh API uses injected shared client, exact paths, signals, and contract validation', async () => {
  const calls = [];
  const client = {
    get: async (...args) => { calls.push(['get', ...args]); return args[0].endsWith('mesh-structure') ? structure : configuration; },
    put: async (...args) => { calls.push(['put', ...args]); return { ...configuration, revision: 1 }; },
  };
  const api = createAdminProductMeshApi(client);
  const controller = new AbortController();
  const receivedStructure = await api.getStructure(17, { signal: controller.signal });
  assert.equal(receivedStructure, structure);
  assert.equal(await api.getConfiguration(17, structure, { signal: controller.signal }), configuration);
  const body = { mediaAssetId: 23, structureSnapshotId: structure.structureSnapshotId, expectedRevision: 0, materialId: 5, meshes: [] };
  assert.equal((await api.putConfiguration(17, body, structure, { signal: controller.signal })).revision, 1);
  assert.deepEqual(calls.map(([method, path]) => [method, path]), [
    ['get', '/admin/products/17/mesh-structure'],
    ['get', '/admin/products/17/mesh-configurations'],
    ['put', '/admin/products/17/mesh-configurations'],
  ]);
  assert.equal(calls[0][2].signal, controller.signal);
  assert.equal(calls[2][2], body);
  assert.equal(calls[2][3].signal, controller.signal);
});

test('mesh API rejects malformed GET and PUT responses instead of presenting them as saved', async () => {
  const api = createAdminProductMeshApi({
    get: async () => ({ ...configuration, productId: 99 }),
    put: async () => ({ ...configuration, revision: -1 }),
  });
  await assert.rejects(api.getConfiguration(17, structure), /hợp đồng/i);
  await assert.rejects(api.putConfiguration(17, {}, structure), /hợp đồng/i);
});

test('mesh editor resources preserve configuration and material failures separately', async () => {
  const configurationFailure = Object.assign(new Error('conflict'), { response: { status: 409 } });
  const materialFailure = Object.assign(new Error('offline'), { code: 'ECONNRESET' });
  const api = createAdminProductMeshApi({
    get: async path => {
      if (path.endsWith('mesh-structure')) return structure;
      if (path.endsWith('mesh-configurations')) throw configurationFailure;
      throw materialFailure;
    },
  });

  const result = await api.loadEditorResources(17);

  assert.deepEqual(result.structure, { status: 'ready', value: structure });
  assert.deepEqual(result.configuration, { status: 'error', error: configurationFailure });
  assert.deepEqual(result.materials, { status: 'error', error: materialFailure });
});

test('mesh editor reports structure failure as its own stage and does not request dependent data', async () => {
  const failure = Object.assign(new Error('forbidden'), { response: { status: 403 } });
  const calls = [];
  const api = createAdminProductMeshApi({ get: async path => { calls.push(path); throw failure; } });

  const result = await api.loadEditorResources(17);

  assert.deepEqual(result.structure, { status: 'error', error: failure });
  assert.deepEqual(result.configuration, { status: 'blocked' });
  assert.deepEqual(result.materials, { status: 'blocked' });
  assert.deepEqual(calls, ['/admin/products/17/mesh-structure']);
});

test('mesh load errors identify the failing resource and preserve authorization guidance', () => {
  assert.match(getAdminMeshLoadErrorMessage('structure', { response: { status: 403 } }), /quyền tải cấu trúc mesh/i);
  assert.match(getAdminMeshLoadErrorMessage('configuration', { response: { status: 409 } }), /cấu hình.*thay đổi/i);
  assert.match(getAdminMeshLoadErrorMessage('materials', Object.assign(new Error('offline'), { code: 'ECONNRESET' })), /mạng.*danh mục vật liệu/i);
  assert.match(getAdminMeshLoadErrorMessage('configuration', new Error('Backend trả về cấu hình mesh không đúng hợp đồng.')), /hợp đồng/i);
  assert.match(getAdminMeshLoadErrorMessage('preview', { response: { status: 403 } }), /quyền tải GLB riêng tư/i);
});

test('print asset API posts multipart file and returns metadata without a storage URL', async () => {
  const calls = [];
  const response = { mediaAssetId: 8, fileName: 'part.3mf', byteCount: 128, status: 'ATTACHED', uploadedAt: '2026-11-23T08:00:00Z' };
  const api = createAdminProductPrintAssetApi({
    post: async (...args) => { calls.push(['post', ...args]); return response; },
    get: async (...args) => { calls.push(['get', ...args]); return [response]; },
  });
  const controller = new AbortController();
  const file = new File(['3mf'], 'part.3mf');
  assert.deepEqual(await api.upload(17, file), response);
  assert.equal(calls[0][1], '/admin/products/17/print-assets');
  assert.equal(calls[0][2].get('file').name, file.name);
  assert.equal(await calls[0][2].get('file').text(), '3mf');
  assert.equal(calls[0][3].headers['Content-Type'], undefined);
  assert.deepEqual(await api.list(17, { signal: controller.signal }), [response]);
  assert.deepEqual(calls[1], ['get', '/admin/products/17/print-assets', { signal: controller.signal }]);
});

test('print asset API rejects unsafe metadata and malformed upload responses', async () => {
  const api = createAdminProductPrintAssetApi({
    post: async () => ({ mediaAssetId: 8, fileName: 'part.3mf', byteCount: 128, status: 'ATTACHED', uploadedAt: '2026-11-23T08:00:00Z', downloadUrl: 'https://secret' }),
    get: async () => [{ mediaAssetId: 8, fileName: 'part.3mf', byteCount: 128, status: 'ATTACHED', uploadedAt: '2026-11-23T08:00:00Z', storagePath: 'secret' }],
  });
  await assert.rejects(api.upload(17, new File(['x'], 'part.3mf')), /hợp đồng/i);
  await assert.rejects(api.list(17), /hợp đồng/i);
});
