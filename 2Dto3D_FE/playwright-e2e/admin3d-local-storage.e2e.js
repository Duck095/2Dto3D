import { expect, request as playwrightRequest, test } from '@playwright/test';
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';

const baseURL = process.env.PLAYWRIGHT_BASE_URL || 'http://localhost:3002';
const apiUrl = process.env.ADMIN3D_E2E_API_URL || 'http://localhost:8082';
const accessFile = process.env.ADMIN3D_E2E_OWNER_ACCESS_FILE;
const evidenceDir = resolve(process.env.ADMIN3D_E2E_EVIDENCE_DIR || '.mvn-target/admin3d-storage-e2e');
const productName = 'Bông Hoa 2 11';

function ownerCredentials() {
  if (!accessFile) throw new Error('Set ADMIN3D_E2E_OWNER_ACCESS_FILE to the protected local credentials file.');
  const contents = readFileSync(accessFile, 'utf8');
  const email = contents.match(/^Email:\s*(.+)$/m)?.[1]?.trim();
  const password = contents.match(/^Password:\s*(.+)$/m)?.[1]?.trim();
  if (!email || !password) throw new Error('Protected owner credential file is missing required fields.');
  return { email, password };
}

const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');

async function login(request) {
  const response = await request.post(`${apiUrl}/api/auth/login`, { data: ownerCredentials() });
  expect(response.status(), 'ADMIN login endpoint').toBe(200);
  const payload = await response.json();
  expect(payload.role).toBe('ADMIN');
  return payload.token;
}

async function loginInBrowser(page) {
  const credentials = ownerCredentials();
  await page.goto('/login');
  const responsePromise = page.waitForResponse(response => response.request().method() === 'POST'
    && new URL(response.url()).pathname === '/api/auth/login');
  await page.getByLabel('Địa chỉ email').fill(credentials.email);
  await page.locator('input#auth-password').fill(credentials.password);
  await page.getByRole('button', { name: 'Đăng nhập' }).click();
  expect((await responsePromise).status()).toBe(200);
  await page.waitForURL(url => url.pathname.startsWith('/admin'));
}

async function findProduct(request, token) {
  const response = await request.get(`${apiUrl}/api/admin/products?page=0&size=100&q=${encodeURIComponent(productName)}`,
    { headers: { Authorization: `Bearer ${token}` } });
  expect(response.status()).toBe(200);
  const page = await response.json();
  return page.items.filter(item => item.name === productName);
}

async function previewBytes(request, token, productId) {
  const isolated = await playwrightRequest.newContext({ timeout: 30_000 });
  try {
    const response = await isolated.get(`${apiUrl}/api/admin/products/${productId}/model-preview`,
      { headers: { Authorization: `Bearer ${token}` } });
    expect(response.status(), `private GLB preview for product ${productId}`).toBe(200);
    expect(response.headers()['content-type']).toContain('model/gltf-binary');
    expect(response.headers()['cache-control']).toContain('no-store');
    return await response.body();
  } finally {
    await isolated.dispose();
  }
}

async function pickMeshFromViewer(page, targetIndex) {
  const rows = page.locator('.admin-mesh-config__row');
  const buttons = rows.locator('button.admin-mesh-config__select');
  const canvas = page.locator('.admin-mesh-config__preview canvas');
  await canvas.scrollIntoViewIfNeeded();
  const bounds = await canvas.boundingBox();
  expect(bounds?.width).toBeGreaterThan(100);
  const attempted = new Set();
  const targetProbe = targetIndex === 1 ? [[0.50, 0.425]] : [[0.50, 0.50]];
  for (const [xRatio, yRatio] of [
    ...targetProbe, [0.50, 0.50], [0.36, 0.50], [0.64, 0.50], [0.50, 0.36], [0.50, 0.64],
    [0.28, 0.42], [0.72, 0.42], [0.34, 0.68], [0.66, 0.68], [0.42, 0.28], [0.58, 0.28],
    [0.22, 0.54], [0.78, 0.54], [0.40, 0.76], [0.60, 0.76], [0.32, 0.30], [0.68, 0.30],
  ]) {
    const x = Math.round(bounds.width * xRatio);
    const y = Math.round(bounds.height * yRatio);
    const key = `${x}:${y}`;
    if (attempted.has(key)) continue;
    attempted.add(key);
    await canvas.click({ position: { x, y } });
    await page.waitForTimeout(80);
    if (await buttons.nth(targetIndex).getAttribute('aria-pressed') === 'true') return;
  }
  throw new Error(`Viewer click did not select mesh row ${targetIndex}; list selection cannot substitute for viewer picking.`);
}

test('Owner GLB is stored privately, previewed, colored, and saved on localhost:3002', async ({ page, request }) => {
  expect(baseURL).toContain('localhost:3002');
  const sourceGlbPath = process.env.ADMIN3D_E2E_OWNER_GLB;
  const imagePath = process.env.ADMIN3D_E2E_OWNER_IMAGE;
  expect(sourceGlbPath).toBeTruthy();
  expect(imagePath).toBeTruthy();
  const glb = readFileSync(sourceGlbPath);
  const image = readFileSync(imagePath);
  const sourceHash = sha256(glb);
  mkdirSync(evidenceDir, { recursive: true });
  const token = await login(request);
  const headers = { Authorization: `Bearer ${token}` };

  const oldProductPreview = await request.get(`${apiUrl}/api/admin/products/3/model-preview`, { headers });
  writeFileSync(resolve(evidenceDir, 'product-3-preview-status.json'), JSON.stringify({
    status: oldProductPreview.status(), contentType: oldProductPreview.headers()['content-type'] || '',
    bytes: (await oldProductPreview.body()).length,
  }, null, 2));

  let matches = await findProduct(request, token);
  expect(matches.length, 'must not create duplicate drafts named Bông Hoa 2 11').toBeLessThanOrEqual(1);
  let productId;
  await loginInBrowser(page);
  if (matches.length === 1) {
    productId = matches[0].id;
    const existingBytes = await previewBytes(request, token, productId);
    expect(sha256(existingBytes), 'existing matching draft must already contain the Owner GLB').toBe(sourceHash);
  } else {
    await page.goto('/admin/products');
    await expect(page.getByRole('heading', { name: 'Quản lý sản phẩm' })).toBeVisible();
    await page.getByRole('button', { name: 'Tạo bản nháp' }).first().click();
    await page.getByLabel('Tên sản phẩm').fill(productName);
    await page.getByLabel('Danh mục').fill('Admin3D');
    await page.getByLabel('Mô tả').fill('Owner GLB storage and mesh color acceptance');
    await page.getByLabel('Ảnh sản phẩm').setInputFiles(imagePath);
    await page.getByLabel('Mô hình 3D (GLB)').setInputFiles(sourceGlbPath);
    await expect(page.getByRole('heading', { name: 'GLB Inspector' })).toBeVisible();
    await expect(page.locator('.admin-glb-mesh')).toHaveCount(2);
    await page.screenshot({ path: resolve(evidenceDir, 'port-3002-before-create-local-inspector.png'), fullPage: true });

    const createResponsePromise = page.waitForResponse(response => response.request().method() === 'POST'
      && new URL(response.url()).pathname === '/api/admin/products');
    await page.getByRole('button', { name: 'Tạo bản nháp' }).last().click();
    const createResponse = await createResponsePromise;
    const createBody = await createResponse.text();
    expect(createResponse.status(), createBody).toBe(201);
    const created = JSON.parse(createBody);
    expect(created.name).toBe(productName);
    expect(created.modelImages).toHaveLength(1);
    productId = created.id;
    expect(productId).toBeGreaterThan(0);
    writeFileSync(resolve(evidenceDir, 'create-product-response.json'), JSON.stringify({
      status: createResponse.status(), id: productId, name: created.name,
      filePath3d: created.filePath3d, imageCount: created.modelImages.length,
    }, null, 2));
  }

  matches = await findProduct(request, token);
  expect(matches.map(item => item.id)).toEqual([productId]);
  const storedPreview = await previewBytes(request, token, productId);
  expect(sha256(storedPreview), 'stored and served GLB SHA-256').toBe(sourceHash);
  const detailResponse = await request.get(`${apiUrl}/api/admin/products/${productId}`, { headers });
  expect(detailResponse.status()).toBe(200);
  const detail = await detailResponse.json();
  expect(detail.filePath3d).toMatch(/^product-media\/models\//);

  const structureResponse = await request.get(`${apiUrl}/api/admin/products/${productId}/mesh-structure`, { headers });
  expect(structureResponse.status()).toBe(200);
  const structure = await structureResponse.json();
  expect(structure.productId).toBe(productId);
  expect(structure.primitiveOccurrences).toHaveLength(2);
  writeFileSync(resolve(evidenceDir, 'owner-glb-identities.json'), JSON.stringify({
    sourceSha256: sourceHash, storedAndServedSha256: sha256(storedPreview),
    sourceBytes: glb.length, servedBytes: storedPreview.length, productId,
    structureSnapshotId: structure.structureSnapshotId, mediaAssetId: structure.mediaAssetId,
    occurrences: structure.primitiveOccurrences.map(row => ({
      nodeIndex: row.nodeIndex, meshIndex: row.meshIndex, primitiveIndex: row.primitiveIndex, originalName: row.originalName,
    })),
  }, null, 2));

  const materialsResponse = await request.get(`${apiUrl}/api/materials/`, { headers });
  expect(materialsResponse.status()).toBe(200);
  const materials = await materialsResponse.json();
  const configurationResponse = await request.get(`${apiUrl}/api/admin/products/${productId}/mesh-configurations`, { headers });
  expect(configurationResponse.status()).toBe(200);
  const priorConfiguration = await configurationResponse.json();
  const material = priorConfiguration.configured
    ? materials.find(item => item.id === priorConfiguration.materialId)
    : materials.find(item => item.isAvailable === 'AVAILABLE' && item.colors?.length >= 2);
  expect(material, 'an existing available material linked to two existing colors').toBeTruthy();
  const defaultColorId = priorConfiguration.configured
    ? priorConfiguration.meshes[0].defaultSelection.colorId : material.colors[0].colorId;
  const allowedColorId = priorConfiguration.configured
    ? priorConfiguration.meshes[0].allowedSelections.find(item => item.colorId !== defaultColorId)?.colorId
    : material.colors.find(color => color.colorId !== defaultColorId)?.colorId;
  const defaultColor = material.colors.find(color => color.colorId === defaultColorId);
  const allowedColor = material.colors.find(color => color.colorId === allowedColorId);
  expect(defaultColor).toBeTruthy();
  expect(allowedColor).toBeTruthy();

  await page.goto('/admin/products');
  const row = page.locator('tr').filter({ hasText: productName });
  await expect(row).toBeVisible();
  await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
  await expect(page.getByRole('heading', { name: 'Cấu hình bộ phận & màu' })).toBeVisible();
  const meshRows = page.locator('.admin-mesh-config__row');
  await expect(meshRows).toHaveCount(2);
  const canvas = page.locator('.admin-mesh-config__preview canvas');
  await expect(canvas).toBeVisible();
  await page.screenshot({ path: resolve(evidenceDir, 'port-3002-after-create-private-model.png'), fullPage: true });

  const materialSelect = page.getByLabel('Material áp dụng cho revision này');
  await expect(materialSelect.locator(`option[value="${material.id}"]`)).toHaveCount(1);
  if (!priorConfiguration.configured) {
    await materialSelect.selectOption(String(material.id));
    await meshRows.nth(0).getByLabel('Khách được đổi màu').check();
    await meshRows.nth(0).locator('label').filter({ hasText: 'Màu mặc định' }).locator('select')
      .selectOption(String(defaultColor.colorId));
    await meshRows.nth(0).getByLabel(allowedColor.name, { exact: true }).check();
    await meshRows.nth(1).locator('label').filter({ hasText: 'Màu mặc định' }).locator('select')
      .selectOption(String(allowedColor.colorId));
  }

  await pickMeshFromViewer(page, 0);
  await expect(meshRows.nth(0).getByRole('button', { name: 'Chọn trong preview' })).toHaveAttribute('aria-pressed', 'true');
  await pickMeshFromViewer(page, 1);
  await expect(meshRows.nth(1).getByRole('button', { name: 'Chọn trong preview' })).toHaveAttribute('aria-pressed', 'true');
  await page.screenshot({ path: resolve(evidenceDir, 'port-3002-viewer-selected-second-mesh.png'), fullPage: true });

  let expectedRevision = priorConfiguration.revision;
  if (!priorConfiguration.configured) {
    const savePromise = page.waitForResponse(response => response.request().method() === 'PUT'
      && new URL(response.url()).pathname === `/api/admin/products/${productId}/mesh-configurations`);
    await page.getByRole('button', { name: 'Lưu cấu hình' }).click();
    const saveResponse = await savePromise;
    expect(saveResponse.status(), await saveResponse.text()).toBe(200);
    expectedRevision += 1;
    await expect(page.getByText(`Đã lưu và xác minh revision ${expectedRevision} từ Backend.`)).toBeVisible();
  }

  await page.reload();
  await page.goto('/admin/products');
  const reopenedRow = page.locator('tr').filter({ hasText: productName });
  await reopenedRow.getByRole('button', { name: 'Chỉnh sửa' }).click();
  await expect(page.locator('.admin-mesh-config__meta > div').filter({ hasText: 'Revision' }).locator('dd')).toHaveText(String(expectedRevision));
  await expect(page.locator('.admin-mesh-config__preview canvas')).toBeVisible();
  await expect(page.locator('.admin-mesh-config__row')).toHaveCount(2);
  await expect(page.locator('.admin-mesh-config__row').nth(0).getByLabel('Khách được đổi màu')).toBeChecked();
  await expect(page.locator('.admin-mesh-config__row').nth(0).locator('label').filter({ hasText: 'Màu mặc định' }).locator('select'))
    .toHaveValue(String(defaultColor.colorId));
  await page.screenshot({ path: resolve(evidenceDir, 'port-3002-after-save-reload.png'), fullPage: true });

  const savedResponse = await request.get(`${apiUrl}/api/admin/products/${productId}/mesh-configurations`, { headers });
  expect(savedResponse.status()).toBe(200);
  const saved = await savedResponse.json();
  expect(saved.revision).toBe(expectedRevision);
  expect(saved.meshes).toHaveLength(2);
  expect(saved.meshes[0].allowedSelections.map(item => item.colorId)).toContain(allowedColor.colorId);
  writeFileSync(resolve(evidenceDir, 'saved-configuration.json'), JSON.stringify({
    productId, revision: saved.revision, materialId: saved.materialId,
    meshes: saved.meshes.map(mesh => ({ nodeIndex: mesh.nodeIndex, meshIndex: mesh.meshIndex,
      primitiveIndex: mesh.primitiveIndex, defaultColorId: mesh.defaultSelection.colorId,
      customizable: mesh.customizable, allowedColorIds: mesh.allowedSelections.map(item => item.colorId) })),
  }, null, 2));
  writeFileSync(resolve(evidenceDir, 'restart-product-id.txt'), String(productId));
});

test('saved Owner GLB and mesh colors survive backend and frontend restart', async ({ page, request }) => {
  expect(baseURL).toContain('localhost:3002');
  const productId = Number(readFileSync(resolve(evidenceDir, 'restart-product-id.txt'), 'utf8').trim());
  const sourceGlbPath = process.env.ADMIN3D_E2E_OWNER_GLB;
  const sourceGlbHash = sha256(readFileSync(sourceGlbPath));
  mkdirSync(evidenceDir, { recursive: true });
  const token = await login(request);
  const headers = { Authorization: `Bearer ${token}` };
  const detail = await request.get(`${apiUrl}/api/admin/products/${productId}`, { headers });
  expect(detail.status()).toBe(200);
  const preview = await previewBytes(request, token, productId);
  expect(sha256(preview)).toBe(sourceGlbHash);
  const configuration = await request.get(`${apiUrl}/api/admin/products/${productId}/mesh-configurations`, { headers });
  expect(configuration.status()).toBe(200);
  expect((await configuration.json()).revision).toBe(1);

  await loginInBrowser(page);
  await page.goto('/admin/products');
  const row = page.locator('tr').filter({ hasText: productName });
  await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
  await expect(page.locator('.admin-mesh-config__meta > div').filter({ hasText: 'Revision' }).locator('dd')).toHaveText('1');
  await expect(page.locator('.admin-mesh-config__preview canvas')).toBeVisible();
  await expect(page.locator('.admin-mesh-config__row')).toHaveCount(2);
  await page.screenshot({ path: resolve(evidenceDir, 'port-3002-after-process-restart.png'), fullPage: true });
  writeFileSync(resolve(evidenceDir, 'restart-verification.json'), JSON.stringify({
    frontend: baseURL, backend: apiUrl, productId, glbSha256: sha256(preview),
    glbBytes: preview.length, configurationRevision: 1, restoredFromPersistentLocalStorage: true,
  }, null, 2));
});
