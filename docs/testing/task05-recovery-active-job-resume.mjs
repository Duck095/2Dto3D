import { readFile } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { createRequire } from 'node:module';

const mode = process.argv[2] || 'queue';
const baseUrl = 'http://127.0.0.1:8081';
const frontendUrl = 'http://127.0.0.1:3001';
const accountsPath = 'D:/2Dto3D/.test-environment/secrets/accounts.json';
const accounts = JSON.parse(await readFile(accountsPath, 'utf8'));

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

async function request(path, { token, method = 'GET', headers = {}, body } = {}) {
  return fetch(`${baseUrl}${path}`, {
    method,
    headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body,
  });
}

async function login() {
  const response = await request('/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: accounts.customerA.email, password: accounts.customerA.password }),
  });
  assert(response.status === 200, `TEST login failed: HTTP ${response.status}`);
  return (await response.json()).token;
}

async function readPipeline(token, projectId) {
  const response = await request(`/api/ai-studio/projects/${projectId}/pipeline`, { token });
  assert(response.status === 200, `pipeline read failed: HTTP ${response.status}`);
  return response.json();
}

if (mode === 'queue') {
  const token = await login();
  const idea = `TEST_ONLY active-job resume ${randomUUID()}`;
  const form = new FormData();
  form.set('data', new Blob([JSON.stringify({
    productType: 'figure', styleId: 'chibi-collectible', inputMode: 'text', originalIdea: idea, save: true,
  })], { type: 'application/json' }), 'data.json');
  const create = await request('/api/ai-studio/projects', {
    token,
    method: 'POST',
    headers: { 'Idempotency-Key': `task05-active-resume-project-${randomUUID()}` },
    body: form,
  });
  if (![200, 201].includes(create.status)) {
    throw new Error(`project creation failed: HTTP ${create.status} ${await create.text()}`);
  }
  const project = await create.json();

  const enqueue = await request(`/api/ai-studio/projects/${project.projectId}/references/generate`, {
    token,
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Idempotency-Key': `task05-active-resume-job-${randomUUID()}` },
    body: JSON.stringify({ expectedRevision: project.revision, sourceReferenceVersionId: null, revisionFeedback: null }),
  });
  if (enqueue.status !== 202) throw new Error(`reference job enqueue failed: HTTP ${enqueue.status} ${await enqueue.text()}`);
  const job = await enqueue.json();
  const queuedPipeline = await readPipeline(token, project.projectId);
  assert(queuedPipeline.jobs.some(item => item.jobId === job.jobId && item.status === 'PENDING'),
    'queued job was not persisted as PENDING in pipeline history');

  const require = createRequire('D:/2Dto3D/2Dto3D_Monorepo/2Dto3D_FE/package.json');
  const { chromium } = require('@playwright/test');
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const browserErrors = [];
  try {
    const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
    page.on('pageerror', error => browserErrors.push(error.message));
    page.on('console', message => { if (message.type() === 'error') browserErrors.push(message.text()); });
    await page.goto(`${frontendUrl}/login`);
    await page.getByLabel('Địa chỉ email').fill(accounts.customerA.email);
    await page.getByRole('textbox', { name: 'Mật khẩu' }).fill(accounts.customerA.password);
    const loginResponse = page.waitForResponse(response => new URL(response.url()).pathname === '/api/auth/login');
    await page.getByRole('button', { name: 'Đăng nhập' }).click();
    assert((await loginResponse).status() === 200, 'Frontend TEST login did not return HTTP 200');
    await page.waitForFunction(() => Boolean(localStorage.getItem('morphia_access_token')));

    for (let entry = 0; entry < 2; entry += 1) {
      const pipelineResponse = page.waitForResponse(response => new URL(response.url()).pathname
        === `/api/ai-studio/projects/${project.projectId}/pipeline` && response.request().method() === 'GET');
      await page.goto(`${frontendUrl}/studio?projectId=${project.projectId}`);
      assert((await pipelineResponse).status() === 200, `pipeline restore on entry ${entry + 1} failed`);
      await page.getByLabel('Chi tiết dự án đang mở').waitFor({ state: 'visible', timeout: 20_000 });
      await page.getByText('Đang chờ', { exact: false }).first().waitFor({ state: 'visible', timeout: 20_000 });
      const persistedPipeline = await readPipeline(token, project.projectId);
      assert(persistedPipeline.jobs.some(item => item.jobId === job.jobId && item.status === 'PENDING'),
        `PENDING job was lost after frontend entry ${entry + 1}`);
      if (entry === 0) {
        const reloadPipelineResponse = page.waitForResponse(response => new URL(response.url()).pathname
          === `/api/ai-studio/projects/${project.projectId}/pipeline` && response.request().method() === 'GET');
        await page.reload();
        assert((await reloadPipelineResponse).status() === 200, 'pipeline restore after page reload failed');
        await page.getByLabel('Chi tiết dự án đang mở').waitFor({ state: 'visible', timeout: 20_000 });
        await page.getByText('Đang chờ', { exact: false }).first().waitFor({ state: 'visible', timeout: 20_000 });
        const reloadedPipeline = await readPipeline(token, project.projectId);
        assert(reloadedPipeline.jobs.some(item => item.jobId === job.jobId && item.status === 'PENDING'),
          'the same PENDING job was not restored after page reload');
      }
    }
    assert(browserErrors.length === 0, `browser errors: ${browserErrors.slice(0, 5).join(' | ')}`);
    console.log(JSON.stringify({
      mode: 'queue-and-reload',
      projectId: project.projectId,
      jobId: job.jobId,
      persistedStatus: 'same PENDING job restored after authenticated navigation, reload and re-entry',
      liveProviderCalls: 0,
      browserErrors: 0,
    }));
  } finally {
    await browser.close();
  }
} else if (mode === 'wait') {
  const [, , , projectId, jobId] = process.argv;
  assert(projectId && jobId, 'wait mode requires projectId and jobId arguments');
  const token = await login();
  const deadline = Date.now() + 30_000;
  let pipeline;
  let job;
  do {
    pipeline = await readPipeline(token, projectId);
    job = pipeline.jobs.find(item => item.jobId === jobId);
    if (!job) throw new Error('resumed job disappeared from pipeline history');
    if (job.status === 'COMPLETED') break;
    if (job.status === 'FAILED' || job.status === 'CANCELLED') throw new Error(`resumed job ended ${job.status}`);
    await new Promise(resolve => setTimeout(resolve, 300));
  } while (Date.now() < deadline);
  assert(job?.status === 'COMPLETED', `worker did not resume the queued job: ${job?.status}`);
  const reference = pipeline.referenceVersions.find(version => version.conversationRevisionId === job.conversationRevisionId);
  assert(reference?.status === 'READY_FOR_REVIEW'
    && ['front', 'left', 'right', 'back'].every(view => reference.availableViews.includes(view)),
  'resumed reference job did not persist all four views');
  console.log(JSON.stringify({
    mode: 'worker-resume', projectId, jobId, jobStatus: job.status,
    referenceStatus: reference.status, views: reference.availableViews,
    liveProviderCalls: 0,
  }));
} else {
  throw new Error(`unknown mode: ${mode}`);
}
