import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';

const frontendRoot = 'D:/2Dto3D/2Dto3D_Monorepo/2Dto3D_FE';
const require = createRequire(`${frontendRoot}/package.json`);
const { chromium } = require('@playwright/test');
const accounts = JSON.parse(await readFile('D:/2Dto3D/.test-environment/secrets/accounts.json', 'utf8'));
const baseUrl = 'http://127.0.0.1:3001';
const idea = 'TEST_ONLY recovery selected-edit model with valid triangle';
const screenshots = 'D:/2Dto3D/.test-environment/logs';
const browserErrors = [];

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

async function waitVisible(locator, message, timeout = 30_000) {
  try {
    await locator.waitFor({ state: 'visible', timeout });
  } catch {
    throw new Error(message);
  }
}

async function openMobileIdeasPanel(page) {
  const openButton = page.getByRole('button', { name: 'Mở bảng ý tưởng' });
  if (await openButton.isVisible().catch(() => false)) await openButton.click();
}

const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  page.on('pageerror', error => browserErrors.push(error.message));
  page.on('console', message => { if (message.type() === 'error') browserErrors.push(message.text()); });

  await page.goto(`${baseUrl}/login`);
  await page.getByLabel('Địa chỉ email').fill(accounts.customerA.email);
  await page.getByRole('textbox', { name: 'Mật khẩu' }).fill(accounts.customerA.password);
  const loginResponse = page.waitForResponse(response => new URL(response.url()).pathname === '/api/auth/login');
  await page.getByRole('button', { name: 'Đăng nhập' }).click();
  assert((await loginResponse).status() === 200, 'authenticated TEST login did not return HTTP 200');
  await page.waitForFunction(() => Boolean(localStorage.getItem('morphia_access_token')));

  const project = await page.evaluate(async expectedIdea => {
    const token = localStorage.getItem('morphia_access_token');
    const response = await fetch('/api/ai-studio/projects?page=0&size=50', {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!response.ok) throw new Error(`project history lookup returned HTTP ${response.status}`);
    const history = await response.json();
    const project = history.content?.find(item => item.originalIdea?.startsWith(expectedIdea) && item.inputMode === 'text');
    return project ? { projectId: project.projectId, originalIdea: project.originalIdea } : null;
  }, idea);
  assert(project?.projectId, 'TEST selected-edit model project was missing from authenticated history');
  const projectId = project.projectId;
  const savedIdeaBeforeLifecycle = project.originalIdea;

  const historyResponse = page.waitForResponse(response => new URL(response.url()).pathname === '/api/ai-studio/projects'
    && response.request().method() === 'GET');
  await page.goto(`${baseUrl}/studio?projectId=${projectId}`);
  await waitVisible(page.getByLabel('Chi tiết dự án đang mở'), 'restored project details did not render');
  assert((await historyResponse).status() === 200, 'authenticated project history did not return HTTP 200');
  await waitVisible(page.getByText('Artifact GLB đã parse, có mesh hình học hợp lệ và tải thành công trong Viewer.'),
    'real TEST Frontend did not validate and load the GLB in its viewer');
  await waitVisible(page.getByRole('button', { name: new RegExp(idea) }), 'saved project was missing from history');
  const desktopPanels = await page.evaluate(() => ['.ai-studio__input-panel', '.ai-studio__history-panel'].map(selector => {
    const panel = document.querySelector(selector);
    if (!panel) return null;
    const before = panel.scrollTop;
    panel.scrollTop = panel.scrollHeight;
    const result = {
      selector,
      scrollHeight: panel.scrollHeight,
      clientHeight: panel.clientHeight,
      overflowY: getComputedStyle(panel).overflowY,
      reachesBottom: panel.scrollTop + panel.clientHeight >= panel.scrollHeight - 1,
    };
    panel.scrollTop = before;
    return result;
  }));
  assert(desktopPanels.length === 2 && desktopPanels.every(panel => panel
    && panel.scrollHeight > panel.clientHeight && ['auto', 'scroll'].includes(panel.overflowY) && panel.reachesBottom),
  `desktop panel content is not scroll-reachable: ${JSON.stringify(desktopPanels)}`);
  await page.screenshot({ path: `${screenshots}/task05-recovery-desktop-authenticated.png`, fullPage: true });

  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`${baseUrl}/studio?projectId=${projectId}`);
  await waitVisible(page.getByLabel('Chi tiết dự án đang mở'), 'mobile project details did not render');
  await waitVisible(page.getByText('Artifact GLB đã parse, có mesh hình học hợp lệ và tải thành công trong Viewer.'),
    'mobile viewer did not validate and load the GLB');
  await page.screenshot({ path: `${screenshots}/task05-recovery-mobile-authenticated.png`, fullPage: true });

  // Continue and discard an unsaved edit through the actual route blocker.
  await openMobileIdeasPanel(page);
  const prompt = page.locator('textarea[placeholder^="Describe the 3D model"]');
  await prompt.fill(`${idea} discard draft`);
  await page.getByRole('link', { name: /về trang chủ/ }).click();
  const exitDialog = page.getByRole('dialog', { name: 'Rời cuộc trò chuyện?' });
  await waitVisible(exitDialog, 'unsaved edit did not open the exit dialog');
  await exitDialog.getByRole('button', { name: 'Tiếp tục thiết kế' }).click();
  assert(page.url().includes('/studio?projectId='), 'Continue did not keep the project open');
  await prompt.fill(`${idea} discard draft`);
  await page.getByRole('link', { name: /về trang chủ/ }).click();
  await waitVisible(page.getByRole('dialog', { name: 'Rời cuộc trò chuyện?' }), 'second unsaved edit did not open the exit dialog');
  await page.getByRole('dialog', { name: 'Rời cuộc trò chuyện?' }).getByRole('button', { name: 'Không lưu và thoát' }).click();
  await page.waitForURL(url => url.pathname === '/');
  const afterDiscard = await page.evaluate(async projectId => {
    const token = localStorage.getItem('morphia_access_token');
    const response = await fetch(`/api/ai-studio/projects/${projectId}`, { headers: { Authorization: `Bearer ${token}` } });
    return { status: response.status, project: response.ok ? await response.json() : null };
  }, projectId);
  assert(afterDiscard.status === 200 && afterDiscard.project.originalIdea === savedIdeaBeforeLifecycle,
    'Discard persisted the local unsaved prompt');

  // Save and exit must confirm persistence before navigation.
  await page.goto(`${baseUrl}/studio?projectId=${projectId}`);
  await waitVisible(page.getByLabel('Chi tiết dự án đang mở'), 'project did not reopen after discard');
  await openMobileIdeasPanel(page);
  const savedExitIdea = `${idea} saved exit ${Date.now()}`;
  await page.locator('textarea[placeholder^="Describe the 3D model"]').fill(savedExitIdea);
  await page.getByRole('link', { name: /về trang chủ/ }).click();
  await waitVisible(page.getByRole('dialog', { name: 'Rời cuộc trò chuyện?' }), 'save exit did not open the exit dialog');
  await page.getByRole('dialog', { name: 'Rời cuộc trò chuyện?' }).getByRole('button', { name: 'Lưu và thoát', exact: true }).click();
  await page.waitForURL(url => url.pathname === '/');
  const afterSave = await page.evaluate(async projectId => {
    const token = localStorage.getItem('morphia_access_token');
    const response = await fetch(`/api/ai-studio/projects/${projectId}`, { headers: { Authorization: `Bearer ${token}` } });
    return { status: response.status, project: response.ok ? await response.json() : null };
  }, projectId);
  assert(afterSave.status === 200 && afterSave.project.originalIdea === savedExitIdea,
    'Save and exit navigated before confirmed persistence');
  assert(browserErrors.length === 0, `browser errors: ${browserErrors.slice(0, 5).join(' | ')}`);

  console.log(JSON.stringify({
    result: 'PASS',
    authenticatedProjectHistory: 200,
    viewer: 'valid geometry-bearing GLB loaded',
    desktopPanelScrolling: 'input + history both reached their content bottoms',
    exitLifecycle: 'CONTINUE + DISCARD + SAVE_AND_EXIT',
    screenshotDesktop: `${screenshots}/task05-recovery-desktop-authenticated.png`,
    screenshotMobile: `${screenshots}/task05-recovery-mobile-authenticated.png`,
    browserErrors: 0,
  }));
  await context.close();
} finally {
  await browser.close();
}
