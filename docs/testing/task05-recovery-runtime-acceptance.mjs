import { readFile } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';

const baseUrl = 'http://127.0.0.1:8081';
const accountsPath = 'D:/2Dto3D/.test-environment/secrets/accounts.json';
const accounts = JSON.parse(await readFile(accountsPath, 'utf8'));
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/pWQAAAAASUVORK5CYII=', 'base64');

function assert(condition, message) {
  if (!condition) throw new Error(message);
}

async function request(path, { token, method = 'GET', headers = {}, body } = {}) {
  const response = await fetch(`${baseUrl}${path}`, {
    method,
    headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body,
  });
  return response;
}

async function login(account) {
  const response = await request('/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email: account.email, password: account.password }),
  });
  assert(response.status === 200, `login failed: HTTP ${response.status}`);
  const json = await response.json();
  assert(typeof json.token === 'string' && json.token.length > 20, 'login did not return a token');
  return json.token;
}

async function createProject(token, { mode, idea, images = [] }) {
  const existingHistoryResponse = await request('/api/ai-studio/projects?page=0&size=50', { token });
  assert(existingHistoryResponse.status === 200, `history preflight failed: HTTP ${existingHistoryResponse.status}`);
  const existingHistory = await existingHistoryResponse.json();
  const existing = existingHistory.content?.find(item => item.originalIdea === idea && item.inputMode === mode);
  if (existing) {
    const restored = await request(`/api/ai-studio/projects/${existing.projectId}`, { token });
    assert(restored.status === 200, `existing project restore failed: HTTP ${restored.status}`);
    return restored.json();
  }
  const form = new FormData();
  const slots = images.map(image => image.slot);
  form.set('data', new Blob([JSON.stringify({
    productType: 'figure', styleId: 'chibi-collectible', inputMode: mode,
    originalIdea: idea, save: true,
    ...(mode === 'multi' ? { clientSlots: slots, viewHints: slots } : {}),
  })], { type: 'application/json' }), 'data.json');
  images.forEach(({ name, bytes }) => form.append('images', new Blob([bytes], { type: 'image/png' }), name));
  const response = await request('/api/ai-studio/projects', {
    token, method: 'POST', headers: { 'Idempotency-Key': `task05-recovery-${randomUUID()}` }, body: form,
  });
  if (response.status !== 200 && response.status !== 201) {
    throw new Error(`project create failed: HTTP ${response.status} ${await response.text()}`);
  }
  return response.json();
}

async function readPipeline(token, projectId) {
  const response = await request(`/api/ai-studio/projects/${projectId}/pipeline`, { token });
  assert(response.status === 200, `pipeline read failed: HTTP ${response.status}`);
  return response.json();
}

async function waitForPipeline(token, projectId, predicate, label) {
  const deadline = Date.now() + 30_000;
  let latest;
  while (Date.now() < deadline) {
    latest = await readPipeline(token, projectId);
    if (predicate(latest)) return latest;
    if (latest.jobs?.some(job => job.status === 'FAILED' || job.status === 'HELD')) {
      throw new Error(`${label} job did not complete: ${latest.jobs.map(job => `${job.stage}:${job.status}:${job.safeErrorCode}`).join(',')}`);
    }
    await new Promise(resolve => setTimeout(resolve, 300));
  }
  throw new Error(`${label} timed out: ${JSON.stringify(latest?.jobs || [])}`);
}

async function generateReferences(token, project, { sourceReferenceVersionId = null, revisionFeedback = null } = {}) {
  const idempotencyKey = `task05-reference-${randomUUID()}`;
  const response = await request(`/api/ai-studio/projects/${project.projectId}/references/generate`, {
    token, method: 'POST', headers: {
      'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey,
    }, body: JSON.stringify({ expectedRevision: project.revision, sourceReferenceVersionId, revisionFeedback }),
  });
  if (response.status !== 202) throw new Error(`reference enqueue failed: HTTP ${response.status} ${await response.text()}`);
  const queued = await response.json();
  const exactRetry = await request(`/api/ai-studio/projects/${project.projectId}/references/generate`, {
    token, method: 'POST', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey },
    body: JSON.stringify({ expectedRevision: project.revision, sourceReferenceVersionId, revisionFeedback }),
  });
  assert(exactRetry.status === 202 && (await exactRetry.json()).jobId === queued.jobId, 'reference exact retry created a duplicate job');
  const pipeline = await waitForPipeline(token, project.projectId,
    value => value.referenceVersions?.some(version => version.versionId === queued.versionId && version.status === 'READY_FOR_REVIEW'),
    'reference');
  const reference = pipeline.referenceVersions.find(version => version.versionId === queued.versionId);
  assert(reference.availableViews.length === 4, 'reference set did not contain four views');
  assert(['front', 'left', 'right', 'back'].every(slot => reference.availableViews.includes(slot)), 'reference slots were incomplete');
  return { queued, pipeline, reference };
}

const tokenA = await login(accounts.customerA);
const tokenB = await login(accounts.customerB);

// Exercise real TEXT -> four-view generation -> selected historical edit -> model -> GLB -> approval.
const textProject = await createProject(tokenA, { mode: 'text', idea: 'TEST_ONLY recovery selected-edit model with valid triangle' });
const { queued: initialReferenceCommand, reference: initialReference } = await generateReferences(tokenA, textProject);
const referenceChangeRequest = await request(`/api/ai-studio/projects/${textProject.projectId}/references/${initialReference.versionId}/approval`, {
  token: tokenA, method: 'POST', headers: {
    'Content-Type': 'application/json', 'Idempotency-Key': `task05-ref-approval-${randomUUID()}`,
  }, body: JSON.stringify({ decision: 'CHANGES_REQUESTED', feedback: 'TEST_ONLY request a selected historical revision' }),
});
assert(referenceChangeRequest.status === 200, `reference change request failed: HTTP ${referenceChangeRequest.status}`);
const { queued: editReferenceCommand, reference: editedReference } = await generateReferences(tokenA, textProject, {
  sourceReferenceVersionId: initialReference.versionId,
  revisionFeedback: 'TEST_ONLY preserve the selected approved silhouette',
});
assert(editedReference.parentVersionId === initialReference.versionId, 'historical edit did not retain selected source lineage');
const referenceApproval = await request(`/api/ai-studio/projects/${textProject.projectId}/references/${editedReference.versionId}/approval`, {
  token: tokenA, method: 'POST', headers: {
    'Content-Type': 'application/json', 'Idempotency-Key': `task05-ref-approval-${randomUUID()}`,
  }, body: JSON.stringify({ decision: 'APPROVED', feedback: '' }),
});
assert(referenceApproval.status === 200, `reference approval failed: HTTP ${referenceApproval.status}`);
const modelCommand = await request(`/api/ai-studio/projects/${textProject.projectId}/models/generate`, {
  token: tokenA, method: 'POST', headers: {
    'Content-Type': 'application/json', 'Idempotency-Key': `task05-model-${randomUUID()}`,
  }, body: JSON.stringify({ referenceVersionId: editedReference.versionId }),
});
if (modelCommand.status !== 202) throw new Error(`model enqueue failed: HTTP ${modelCommand.status} ${await modelCommand.text()}`);
const modelAccepted = await modelCommand.json();
const afterModel = await waitForPipeline(tokenA, textProject.projectId,
  value => value.modelVersions?.some(version => version.modelVersionId === modelAccepted.versionId && version.status === 'READY_FOR_REVIEW'),
  'model');
const modelVersion = afterModel.modelVersions.find(version => version.modelVersionId === modelAccepted.versionId);
const artifactResponse = await request(`/api/ai-studio/projects/${textProject.projectId}/models/${modelVersion.modelVersionId}/artifact`, { token: tokenA });
assert(artifactResponse.status === 200, `GLB artifact read failed: HTTP ${artifactResponse.status}`);
const glb = Buffer.from(await artifactResponse.arrayBuffer());
assert(glb.length > 100 && glb.readUInt32LE(0) === 0x46546c67, 'model artifact was not a geometry-bearing GLB');
const modelApproval = await request(`/api/ai-studio/projects/${textProject.projectId}/models/${modelVersion.modelVersionId}/approval`, {
  token: tokenA, method: 'POST', headers: {
    'Content-Type': 'application/json', 'Idempotency-Key': `task05-model-approval-${randomUUID()}`,
  }, body: JSON.stringify({ decision: 'APPROVED', feedback: '' }),
});
assert(modelApproval.status === 200, `model approval failed: HTTP ${modelApproval.status}`);
const completedProjectResponse = await request(`/api/ai-studio/projects/${textProject.projectId}`, { token: tokenA });
assert(completedProjectResponse.status === 200, `completed project read failed: HTTP ${completedProjectResponse.status}`);
const completedProject = await completedProjectResponse.json();
assert(completedProject.status === 'COMPLETED' && completedProject.historyVisible, 'approved model did not complete a visible project');

// Exercise exact idempotency, stale revision conflict, and discard while preserving the saved version.
const originalIdea = completedProject.originalIdea;
const updateKey = `task05-update-${randomUUID()}`;
const updatePayload = { ...completedProject, originalIdea: `${originalIdea} draft`, expectedRevision: completedProject.revision, save: false };
const updateHeaders = { 'Content-Type': 'application/json', 'Idempotency-Key': updateKey };
const update1 = await request(`/api/ai-studio/projects/${textProject.projectId}/conversation`, {
  token: tokenA, method: 'PUT', headers: updateHeaders, body: JSON.stringify(updatePayload),
});
assert(update1.status === 200, `conversation update failed: HTTP ${update1.status}`);
const updated = await update1.json();
const update2 = await request(`/api/ai-studio/projects/${textProject.projectId}/conversation`, {
  token: tokenA, method: 'PUT', headers: updateHeaders, body: JSON.stringify(updatePayload),
});
assert(update2.status === 200 && (await update2.json()).revision === updated.revision, 'exact retry created a duplicate revision');
const stale = await request(`/api/ai-studio/projects/${textProject.projectId}/conversation`, {
  token: tokenA, method: 'PUT', headers: { 'Content-Type': 'application/json', 'Idempotency-Key': `task05-stale-${randomUUID()}` },
  body: JSON.stringify({ ...updatePayload, originalIdea: `${originalIdea} stale` }),
});
assert(stale.status === 409, `stale revision should return 409, got ${stale.status}`);
const discard = await request(`/api/ai-studio/projects/${textProject.projectId}/conversation/discard`, {
  token: tokenA, method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ expectedRevision: updated.revision }),
});
assert(discard.status === 200, `discard failed: HTTP ${discard.status}`);
const discarded = await discard.json();
assert(discarded.originalIdea === originalIdea, 'discard did not restore the saved prompt');
const foreignRead = await request(`/api/ai-studio/projects/${textProject.projectId}`, { token: tokenB });
assert(foreignRead.status === 404, `owner isolation should return 404, got ${foreignRead.status}`);

// Exercise IMAGE and MULTI project save, restore, and protected input-artifact reads.
const imageProject = await createProject(tokenA, {
  mode: 'image', idea: 'TEST_ONLY recovery image input', images: [{ slot: null, name: 'source.png', bytes: png }],
});
const multiProject = await createProject(tokenA, {
  mode: 'multi', idea: 'TEST_ONLY recovery multi input',
  images: [{ slot: 'front', name: 'front.png', bytes: png }, { slot: 'left', name: 'left.png', bytes: png }],
});
for (const project of [imageProject, multiProject]) {
  const restored = await request(`/api/ai-studio/projects/${project.projectId}/conversation`, { token: tokenA });
  assert(restored.status === 200, `restore failed: HTTP ${restored.status}`);
  const restoredProject = await restored.json();
  assert(restoredProject.projectId === project.projectId && restoredProject.inputMode === project.inputMode, 'restore returned mismatched project state');
  for (const input of restoredProject.inputs) {
    const content = await request(`/api/ai-studio/projects/${project.projectId}/inputs/${input.inputId}/content`, { token: tokenA });
    assert(content.status === 200 && (await content.arrayBuffer()).byteLength === input.byteSize, 'protected input restore failed');
  }
  const foreign = await request(`/api/ai-studio/projects/${project.projectId}`, { token: tokenB });
  assert(foreign.status === 404, 'cross-owner project read was not denied');
}

const history = await request('/api/ai-studio/projects?page=0&size=20', { token: tokenA });
assert(history.status === 200, `history read failed: HTTP ${history.status}`);
const historyPage = await history.json();
assert(historyPage.content.some(item => item.projectId === textProject.projectId)
  && historyPage.content.some(item => item.projectId === imageProject.projectId)
  && historyPage.content.some(item => item.projectId === multiProject.projectId), 'saved projects were absent from history');
const legacyHistory = await request('/api/ai-studio/generations/history?page=0&size=20', { token: tokenA });
assert(legacyHistory.status === 200, `legacy history failed: HTTP ${legacyHistory.status}`);

console.log(JSON.stringify({
  result: 'PASS',
  textProjectId: textProject.projectId,
  imageProjectId: imageProject.projectId,
  multiProjectId: multiProject.projectId,
  initialReferenceJobId: initialReferenceCommand.jobId,
  editReferenceJobId: editReferenceCommand.jobId,
  referenceViews: editedReference.availableViews,
  modelVersionId: modelVersion.modelVersionId,
  glbBytes: glb.length,
  lifecycle: 'APPROVED -> DRAFT UPDATE -> IDEMPOTENT RETRY -> STALE 409 -> DISCARD',
  ownerIsolation: '404',
  inputRestore: 'IMAGE + MULTI PASS',
  legacyHistory: 200,
}));
