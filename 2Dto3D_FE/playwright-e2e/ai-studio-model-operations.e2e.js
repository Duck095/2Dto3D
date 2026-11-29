import { expect, test } from '@playwright/test';
import { createHash } from 'node:crypto';

const PROJECT_ID = 'a1111111-1111-4111-8111-111111111111';
const REFERENCE_ID = 'b2222222-2222-4222-8222-222222222222';
const MODEL_V1 = 'c3333333-3333-4333-8333-333333333333';
const MODEL_V2 = 'd4444444-4444-4444-8444-444444444444';
const OPERATION_ID = 'e5555555-5555-4555-8555-555555555555';
const STAMP = '2026-11-28T10:00:00Z';

function makeGlb() {
  const positions = new Float32Array([0, 0, 0, 1, 0, 0, 0, 1, 0]);
  const binary = new Uint8Array(positions.buffer);
  const json = JSON.stringify({
    asset: { version: '2.0' }, scene: 0, scenes: [{ nodes: [0] }], nodes: [{ mesh: 0 }],
    meshes: [{ primitives: [{ attributes: { POSITION: 0 } }] }], buffers: [{ byteLength: binary.byteLength }],
    bufferViews: [{ buffer: 0, byteOffset: 0, byteLength: binary.byteLength, target: 34962 }],
    accessors: [{ bufferView: 0, componentType: 5126, count: 3, type: 'VEC3', min: [0, 0, 0], max: [1, 1, 0] }],
  });
  const jsonBytes = new TextEncoder().encode(json);
  const jsonLength = Math.ceil(jsonBytes.length / 4) * 4;
  const binLength = Math.ceil(binary.byteLength / 4) * 4;
  const result = new ArrayBuffer(28 + jsonLength + binLength);
  const view = new DataView(result);
  view.setUint32(0, 0x46546c67, true);
  view.setUint32(4, 2, true);
  view.setUint32(8, result.byteLength, true);
  view.setUint32(12, jsonLength, true);
  view.setUint32(16, 0x4e4f534a, true);
  new Uint8Array(result, 20, jsonBytes.length).set(jsonBytes);
  new Uint8Array(result, 20 + jsonBytes.length, jsonLength - jsonBytes.length).fill(0x20);
  view.setUint32(20 + jsonLength, binLength, true);
  view.setUint32(24 + jsonLength, 0x004e4942, true);
  new Uint8Array(result, 28 + jsonLength, binary.byteLength).set(binary);
  return Buffer.from(result);
}

function makeSplitGlb() {
  const body = new Float32Array([-0.9, 0, 0, -0.3, 0, 0, -0.6, 0.7, 0]);
  const tail = new Float32Array([0.3, 0, 0, 0.9, 0, 0, 0.6, 0.7, 0]);
  const binary = new Uint8Array(body.byteLength + tail.byteLength);
  binary.set(new Uint8Array(body.buffer), 0);
  binary.set(new Uint8Array(tail.buffer), body.byteLength);
  const json = JSON.stringify({
    asset: { version: '2.0' }, scene: 0, scenes: [{ nodes: [0, 1] }],
    nodes: [{ name: 'Mesh_Body', mesh: 0 }, { name: 'Mesh_Tail', mesh: 1 }],
    meshes: [
      { name: 'Mesh_Body', primitives: [{ attributes: { POSITION: 0 } }] },
      { name: 'Mesh_Tail', primitives: [{ attributes: { POSITION: 1 } }] },
    ],
    buffers: [{ byteLength: binary.byteLength }],
    bufferViews: [
      { buffer: 0, byteOffset: 0, byteLength: body.byteLength, target: 34962 },
      { buffer: 0, byteOffset: body.byteLength, byteLength: tail.byteLength, target: 34962 },
    ],
    accessors: [
      { bufferView: 0, componentType: 5126, count: 3, type: 'VEC3', min: [-0.9, 0, 0], max: [-0.3, 0.7, 0] },
      { bufferView: 1, componentType: 5126, count: 3, type: 'VEC3', min: [0.3, 0, 0], max: [0.9, 0.7, 0] },
    ],
  });
  const jsonBytes = new TextEncoder().encode(json);
  const jsonLength = Math.ceil(jsonBytes.length / 4) * 4;
  const binLength = Math.ceil(binary.byteLength / 4) * 4;
  const result = new ArrayBuffer(28 + jsonLength + binLength);
  const view = new DataView(result);
  view.setUint32(0, 0x46546c67, true);
  view.setUint32(4, 2, true);
  view.setUint32(8, result.byteLength, true);
  view.setUint32(12, jsonLength, true);
  view.setUint32(16, 0x4e4f534a, true);
  new Uint8Array(result, 20, jsonBytes.length).set(jsonBytes);
  new Uint8Array(result, 20 + jsonBytes.length, jsonLength - jsonBytes.length).fill(0x20);
  view.setUint32(20 + jsonLength, binLength, true);
  view.setUint32(24 + jsonLength, 0x004e4942, true);
  new Uint8Array(result, 28 + jsonLength, binary.byteLength).set(binary);
  return Buffer.from(result);
}

const modelArtifact = makeGlb();
const modelSha256 = createHash('sha256').update(modelArtifact).digest('hex');

async function installSession(page) {
  await page.addInitScript(() => {
    if (sessionStorage.getItem('model-operations-session') === 'true') return;
    sessionStorage.setItem('model-operations-session', 'true');
    const token = `e30.${btoa(JSON.stringify({ exp: 4102444800 }))}.MODEL_OPS_OWNER`;
    localStorage.setItem('morphia_access_token', token);
    localStorage.setItem('morphia_user', JSON.stringify({ id: 'model-ops-owner', email: 'owner@example.invalid', token }));
  });
}

function makePipeline({ finalized = false } = {}) {
  return {
    projectId: PROJECT_ID,
    projectStatus: 'COMPLETED',
    inputMode: 'TEXT',
    referenceProviderAvailable: true,
    modelProviderAvailable: true,
    referenceVersions: [{ versionId: REFERENCE_ID, versionNumber: 1, status: 'APPROVED', availableViews: ['front', 'left', 'right', 'back'], parentVersionId: null, createdAt: STAMP }],
    modelVersions: [{
      modelVersionId: MODEL_V1,
      versionNumber: 1,
      referenceVersionId: REFERENCE_ID,
      status: 'APPROVED',
      supersedesModelVersionId: null,
      artifactAvailable: true,
      sha256: modelSha256,
      providerTaskReference: 'meshy-source-task-v1',
      splitEligible: true,
      providerTaskExpiresAt: '2026-12-01T10:00:00Z',
      faceCount: 1,
      printability: {
        state: 'PASS',
        report: { status: 'healthy', issue_count: 0, metrics: { is_watertight: true, holes: 0, non_manifold_edges: 0, degenerate_faces: 0 } },
        artifactSha256: modelSha256,
        providerTaskReference: 'meshy-analysis-task-v1',
        safeErrorCode: null,
      },
      createdAt: STAMP,
    }],
    operations: [],
    finalDesign: finalized ? {
      modelVersionId: MODEL_V1,
      printabilityState: 'PASS',
      artifactSha256: modelSha256,
      finalizedAt: STAMP,
    } : null,
    jobs: [{ jobId: 'f6666666-6666-4666-8666-666666666666', stage: 'MODEL_MESH', status: 'COMPLETED', safeErrorCode: null, attemptCount: 1, createdAt: STAMP, updatedAt: STAMP }],
  };
}

async function installModelOperationsApi(page, { initialFinalized = false, initialPipeline, artifactMap } = {}) {
  const calls = [];
  let pipeline = initialPipeline || makePipeline({ finalized: initialFinalized });
  const artifacts = artifactMap || new Map([[MODEL_V1, modelArtifact]]);
  const project = {
    projectId: PROJECT_ID,
    productType: 'figure',
    keychainVariant: null,
    styleId: 'chibi-collectible',
    inputMode: 'text',
    originalIdea: 'A small chibi fox',
    status: 'COMPLETED',
    revision: 1,
    workingRevision: 1,
    savedRevision: 1,
    historyVisible: true,
    activeWork: false,
    inputs: [],
  };

  await page.route('**/*', async route => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (!path.startsWith('/api/')) return route.continue();
    let body = null;
    try { body = request.postDataJSON(); } catch { /* Non-JSON content is not part of this flow. */ }
    calls.push({ method: request.method(), path, body, idempotencyKey: request.headers()['idempotency-key'] || '' });

    if (path === '/api/v1/me') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ id: 'model-ops-owner', email: 'owner@example.invalid', role: 'USER', contexts: ['CUSTOMER'] }) });
    }
    if (path === '/api/ai-studio/generations/history') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ content: [], totalElements: 0 }) });
    }
    if (path === '/api/ai-studio/projects' && request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ content: [{ ...project, updatedAt: STAMP }], page: 0, size: 20, totalElements: 1, totalPages: 1, first: true, last: true }) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}` && request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(project) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}/pipeline` && request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(pipeline) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}/timeline` && request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ projectId: PROJECT_ID, events: [] }) });
    }
    const artifactMatch = path.match(new RegExp(`^/api/ai-studio/projects/${PROJECT_ID}/models/([^/]+)/artifact$`));
    if (artifactMatch && request.method() === 'GET' && artifacts.has(artifactMatch[1])) {
      return route.fulfill({ status: 200, contentType: 'model/gltf-binary', body: artifacts.get(artifactMatch[1]) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}/models/${MODEL_V1}/print-readiness` && request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
        projectId: PROJECT_ID, modelVersionId: MODEL_V1, projectStatus: 'COMPLETED', modelStatus: 'APPROVED',
        artifactAvailable: true, artifactSha256: modelSha256, printReadiness: 'NOT_READY', reasonCode: 'MEASUREMENT_UNAVAILABLE',
      }) });
    }
    if (path === '/api/colors/' && request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify([{ colorId: 1, name: 'Amber', hexCode: '#cc7722' }]) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}/models/${MODEL_V1}/approval` && request.method() === 'POST') {
      pipeline = { ...pipeline, modelVersions: pipeline.modelVersions.map(model => model.modelVersionId === MODEL_V1 ? { ...model, status: body.decision } : model) };
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ approvalId: 'a7777777-7777-4777-8777-777777777777', projectStatus: 'COMPLETED', versionStatus: body.decision }) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}/models/${MODEL_V1}/operations` && request.method() === 'POST') {
      pipeline = {
        ...pipeline,
        operations: [...pipeline.operations, {
          operationId: OPERATION_ID,
          operationType: body.operationType,
          sourceModelVersionId: MODEL_V1,
          outputModelVersionId: MODEL_V2,
          status: 'PENDING',
          providerTaskReference: null,
          safeErrorCode: null,
          creditsReserved: 10,
          creditsConsumed: 0,
          reservationStatus: 'RESERVED',
          createdAt: STAMP,
          updatedAt: STAMP,
        }],
        modelVersions: [...pipeline.modelVersions, {
          modelVersionId: MODEL_V2,
          versionNumber: 2,
          referenceVersionId: REFERENCE_ID,
          status: 'GENERATING',
          supersedesModelVersionId: MODEL_V1,
          artifactAvailable: false,
          sha256: null,
          printability: null,
          createdAt: STAMP,
        }],
      };
      return route.fulfill({ status: 202, contentType: 'application/json', body: JSON.stringify({ operationId: OPERATION_ID, operationType: body.operationType, status: 'PENDING', sourceModelVersionId: MODEL_V1, outputModelVersionId: MODEL_V2 }) });
    }
    if (path === `/api/ai-studio/projects/${PROJECT_ID}/final-design` && request.method() === 'POST') {
      pipeline = { ...pipeline, finalDesign: { modelVersionId: body.modelVersionId, printabilityState: 'PASS', artifactSha256: modelSha256, finalizedAt: STAMP } };
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(pipeline.finalDesign) });
    }
    return route.fulfill({ status: 404, contentType: 'application/json', body: JSON.stringify({ code: 'TEST_ONLY_NOT_FOUND' }) });
  });

  return { calls, getPipeline: () => pipeline };
}

test('retexture stays inert until confirmation, sends one owner command, and retains source lineage on reload', async ({ page }) => {
  await installSession(page);
  const api = await installModelOperationsApi(page);
  await page.setViewportSize({ width: 1440, height: 950 });
  await page.goto(`/studio?projectId=${PROJECT_ID}`);

  await expect(page.getByRole('heading', { name: 'Design Pipeline' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Phối màu / texture' })).toBeEnabled();
  await expect(page.locator('.ai-studio__stage-content canvas')).toBeVisible();
  await page.getByRole('button', { name: 'Phối màu / texture' }).click();
  await expect(page.getByText('Màu gợi ý từ bảng màu cửa hàng (chỉ hướng dẫn texture):')).toBeVisible();
  await expect(page.getByRole('button', { name: /Amber/ })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Xác nhận và gửi một lần' })).toHaveCount(0);
  expect(api.calls.filter(call => call.method === 'POST' && call.path.endsWith('/operations'))).toHaveLength(0);

  await page.getByLabel('Mô tả phong cách hoặc màu').fill('Use a warm cream texture on the cheeks.');
  await page.getByRole('button', { name: 'Tiếp tục để xác nhận chi phí' }).click();
  await expect(page.getByRole('group', { name: 'Xác nhận thao tác có phí' })).toBeVisible();
  expect(api.calls.filter(call => call.method === 'POST' && call.path.endsWith('/operations'))).toHaveLength(0);

  await page.getByRole('button', { name: 'Xác nhận và gửi một lần' }).click();
  await expect(page.getByText(/Backend đã xếp thao tác hậu xử lý/)).toBeVisible();
  const operationCalls = api.calls.filter(call => call.method === 'POST' && call.path.endsWith(`/models/${MODEL_V1}/operations`));
  expect(operationCalls).toHaveLength(1);
  expect(operationCalls[0].body).toMatchObject({
    operationType: 'RETEXTURE',
    instructions: 'Use a warm cream texture on the cheeks.',
    confirmedPaidOperation: true,
    options: {},
  });
  expect(operationCalls[0].body.idempotencyKey).toBeTruthy();
  expect(operationCalls[0].idempotencyKey).toBe(operationCalls[0].body.idempotencyKey);
  expect(api.calls.some(call => call.method === 'POST' && /references\/generate|models\/generate|generations/.test(call.path))).toBe(false);

  await expect(page.getByLabel('Phiên bản model').getByRole('option', { name: /Version 1/ })).toBeAttached();
  await expect(page.getByLabel('Phiên bản model').getByRole('option', { name: /Version 2/ })).toBeAttached();
  await page.reload();
  await expect(page.getByLabel('Phiên bản model').getByRole('option', { name: /Version 1/ })).toBeAttached();
  await expect(page.getByLabel('Phiên bản model').getByRole('option', { name: /Version 2/ })).toBeAttached();
  await expect(page.getByText(/RETEXTURE/)).toBeVisible();
  await page.getByLabel('Phiên bản model').selectOption(MODEL_V1);
  await expect(page.locator('.ai-studio__stage-content canvas')).toBeVisible();
  expect(api.getPipeline().modelVersions.find(model => model.modelVersionId === MODEL_V1)?.sha256).toBe(modelSha256);
  expect(api.getPipeline().modelVersions.find(model => model.modelVersionId === MODEL_V2)?.supersedesModelVersionId).toBe(MODEL_V1);
  expect(api.calls.filter(call => call.method === 'POST' && call.path.endsWith(`/models/${MODEL_V1}/operations`))).toHaveLength(1);
});

test('split output preview switches assembled model to one named part and back', async ({ page }) => {
  const splitArtifact = makeSplitGlb();
  const splitHash = createHash('sha256').update(splitArtifact).digest('hex');
  const pipeline = makePipeline();
  pipeline.inputMode = 'MULTI';
  pipeline.modelVersions = [{
    ...pipeline.modelVersions[0],
    modelVersionId: MODEL_V2,
    versionNumber: 2,
    status: 'APPROVED',
    supersedesModelVersionId: MODEL_V1,
    sha256: splitHash,
    splitEligible: true,
    printability: {
      state: 'PASS', report: { status: 'healthy', issue_count: 0 }, artifactSha256: splitHash,
      providerTaskReference: 'meshy-analysis-task-split-v2', safeErrorCode: null,
    },
  }];
  pipeline.operations = [{
    operationId: OPERATION_ID,
    operationType: 'SPLIT',
    sourceModelVersionId: MODEL_V1,
    outputModelVersionId: MODEL_V2,
    status: 'COMPLETED',
    providerTaskReference: 'meshy-split-task-v1',
    safeErrorCode: null,
    creditsReserved: 30,
    creditsConsumed: 30,
    reservationStatus: 'SETTLED',
    createdAt: STAMP,
    updatedAt: STAMP,
  }];
  // The completed operation has no parts manifest; choices must come from the GLB node names.
  expect(pipeline.modelVersions[0]).not.toHaveProperty('parts');
  await installSession(page);
  await installModelOperationsApi(page, {
    initialPipeline: pipeline,
    artifactMap: new Map([[MODEL_V1, modelArtifact], [MODEL_V2, splitArtifact]]),
  });
  await page.setViewportSize({ width: 1440, height: 950 });
  await page.goto(`/studio?projectId=${PROJECT_ID}`);

  const previewMode = page.getByRole('combobox', { name: 'Chế độ xem phần đã tách' });
  await expect(previewMode).toBeVisible();
  await expect(previewMode.locator('option')).toHaveText(['Lắp ráp', 'Mesh_Body', 'Mesh_Tail']);
  const canvas = page.locator('.ai-studio__stage-content canvas');
  await expect(canvas).toBeVisible();
  await expect.poll(async () => await canvas.screenshot()).not.toHaveLength(0);
  const assembledBefore = await canvas.screenshot();

  await previewMode.selectOption('Mesh_Body');
  await expect(previewMode).toHaveValue('Mesh_Body');
  const bodyOnly = await canvas.screenshot();
  expect(bodyOnly.equals(assembledBefore)).toBe(false);

  await previewMode.selectOption('');
  await expect(previewMode).toHaveValue('');
  const assembledAgain = await canvas.screenshot();
  expect(assembledAgain.equals(bodyOnly)).toBe(false);

  await previewMode.selectOption('Mesh_Tail');
  await expect(previewMode).toHaveValue('Mesh_Tail');
  const tailOnly = await canvas.screenshot();
  expect(tailOnly.equals(bodyOnly)).toBe(false);
  expect(tailOnly.equals(assembledAgain)).toBe(false);
  await previewMode.selectOption('');
  await expect(previewMode).toHaveValue('');
  const finalAssembled = await canvas.screenshot();
  expect(finalAssembled.equals(tailOnly)).toBe(false);
});

test('final design selection is persisted against the exact approved artifact and restores from History', async ({ page }) => {
  await installSession(page);
  const api = await installModelOperationsApi(page);
  await page.setViewportSize({ width: 1440, height: 950 });
  await page.goto(`/studio?projectId=${PROJECT_ID}`);

  await expect(page.getByRole('button', { name: 'Chọn làm thiết kế cuối…' })).toBeVisible();
  await page.getByRole('button', { name: 'Chọn làm thiết kế cuối…' }).click();
  await expect(page.getByRole('group', { name: 'Xác nhận thiết kế cuối' })).toBeVisible();
  await page.getByRole('button', { name: 'Xác nhận và lưu thiết kế cuối' }).click();

  const finalCalls = api.calls.filter(call => call.method === 'POST' && call.path === `/api/ai-studio/projects/${PROJECT_ID}/final-design`);
  expect(finalCalls).toHaveLength(1);
  expect(finalCalls[0].body).toMatchObject({ modelVersionId: MODEL_V1 });
  expect(finalCalls[0].body.idempotencyKey).toBeTruthy();
  expect(finalCalls[0].idempotencyKey).toBe(finalCalls[0].body.idempotencyKey);
  await expect(page.getByText(new RegExp(`Thiết kế cuối đã lưu: Version 1 · PASS · SHA-256 ${modelSha256}`))).toBeVisible();

  await page.reload();
  await expect(page.getByText(new RegExp(`Thiết kế cuối đã lưu: Version 1 · PASS · SHA-256 ${modelSha256}`))).toBeVisible();
  expect(api.getPipeline().finalDesign).toMatchObject({ modelVersionId: MODEL_V1, printabilityState: 'PASS', artifactSha256: modelSha256 });
  expect(api.calls.some(call => call.method === 'POST' && /orders|payments|checkout|production/i.test(call.path))).toBe(false);
});
