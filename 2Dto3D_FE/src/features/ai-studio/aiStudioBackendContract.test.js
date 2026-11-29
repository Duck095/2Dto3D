import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { normalizeDesignProjectHistoryPage } from './projectHistoryPresentation.js';
import { resolveDesignProject } from './projectPresentation.js';
import { normalizeProjectPipeline } from './pipelinePresentation.js';
import { normalizeProjectTimeline } from './projectWorkflowPresentation.js';

const contractPath = fileURLToPath(new URL('../../../../2Dto3D_BE/src/test/resources/contracts/ai-studio-v30-responses.json', import.meta.url));
const responses = JSON.parse(readFileSync(contractPath, 'utf8'));

test('Front-end normalizers accept actual Backend-shaped serialized V30 legacy responses', () => {
    const projectId = '4149c998-6112-4907-9bfe-a422abd849ef';

    const history = normalizeDesignProjectHistoryPage(responses.history, 0, 20);
    assert.ok(history, 'history page');
    assert.equal(history.content[0].inputMode, 'image');
    assert.equal(history.content[0].workingRevision, 1);

    const detail = resolveDesignProject(responses.projectDetail, 'f0000000-0000-4000-8000-000000000010');
    assert.ok(detail, 'legacy TEXT detail with null revision pointers');
    assert.equal(detail.inputMode, 'text');
    assert.equal(detail.workingRevision, null);
    assert.equal(detail.savedRevision, null);
    assert.equal(detail.revision, 2);

    const pipeline = normalizeProjectPipeline(responses.pipeline, projectId);
    assert.ok(pipeline, 'pipeline with nullable printability, credits and source model');
    assert.equal(pipeline.inputMode, 'IMAGE');
    assert.equal(pipeline.modelVersions[0].printability.artifactSha256, null);
    assert.equal(pipeline.modelVersions[0].partCount, null);
    assert.equal(pipeline.operations[0].operationType, 'MODEL_MESH');
    assert.equal(pipeline.operations[0].sourceModelVersionId, null);
    assert.equal(pipeline.operations[0].creditsConsumed, null);
    assert.equal(pipeline.finalDesign, null);

    const timeline = normalizeProjectTimeline(responses.timeline, projectId);
    assert.ok(timeline, 'timeline with nullable legacy event metadata');
    assert.equal(timeline.events[0].status, 'COMPLETED');
});
