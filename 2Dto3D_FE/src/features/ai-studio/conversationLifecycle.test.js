import test from 'node:test';
import assert from 'node:assert/strict';
import {
    classifyConversationLifecycle,
    getReferenceRevisionEligibility,
    isLatestApprovedCompleteReference,
    shouldProtectConversationExit,
} from './conversationLifecycle.js';

const savedProject = {
    projectId: 'project-1',
    workingRevision: 2,
    savedRevision: 2,
    revision: 2,
    status: 'DRAFT',
    historyVisible: true,
    activeWork: false,
};

test('empty Studio session does not become a project or dirty draft', () => {
    assert.equal(classifyConversationLifecycle({
        project: null,
        snapshot: null,
        savedSnapshot: null,
        pipeline: null,
    }), 'empty-session');
});

test('restored clean conversation stays clean while persisted working revisions remain explicit', () => {
    assert.equal(classifyConversationLifecycle({
        project: savedProject,
        snapshot: 'draft-a',
        savedSnapshot: 'draft-a',
        pipeline: { projectStatus: 'DRAFT', jobs: [] },
    }), 'clean-saved-draft');

    assert.equal(classifyConversationLifecycle({
        project: { ...savedProject, workingRevision: 3, revision: 3 },
        snapshot: 'draft-b',
        savedSnapshot: 'draft-b',
        pipeline: { projectStatus: 'DRAFT', jobs: [] },
    }), 'persisted-working-draft');
});

test('local edits, active jobs, and approved completed conversations are distinct states', () => {
    assert.equal(classifyConversationLifecycle({
        project: savedProject,
        snapshot: 'changed',
        savedSnapshot: 'draft-a',
        pipeline: { projectStatus: 'DRAFT', jobs: [] },
    }), 'local-unsaved-changes');

    assert.equal(classifyConversationLifecycle({
        project: { ...savedProject, activeWork: true },
        snapshot: 'draft-a',
        savedSnapshot: 'draft-a',
        pipeline: { projectStatus: 'MODEL_GENERATING', jobs: [{ status: 'PROCESSING' }] },
    }), 'active-pipeline-work');

    assert.equal(classifyConversationLifecycle({
        project: { ...savedProject, status: 'COMPLETED' },
        snapshot: 'draft-a',
        savedSnapshot: 'draft-a',
        pipeline: { projectStatus: 'COMPLETED', modelVersions: [{ status: 'APPROVED' }], jobs: [] },
    }), 'completed-conversation');
});

test('navigation protection ignores empty and clean saved sessions but protects unsaved or persisted working drafts', () => {
    for (const state of ['empty-session', 'clean-saved-draft', 'active-pipeline-work', 'completed-conversation']) {
        assert.equal(shouldProtectConversationExit(state), false, `${state} should not require an exit decision`);
    }
    for (const state of ['local-unsaved-changes', 'persisted-working-draft']) {
        assert.equal(shouldProtectConversationExit(state), true, `${state} should require an exit decision`);
    }
});

test('active and completed pipelines still protect local and persisted conversation changes', () => {
    const activePipeline = { projectStatus: 'MODEL_GENERATING', jobs: [{ status: 'PROCESSING' }] };
    const completedPipeline = { projectStatus: 'COMPLETED', modelVersions: [{ status: 'APPROVED' }], jobs: [] };
    for (const pipeline of [activePipeline, completedPipeline]) {
        assert.equal(classifyConversationLifecycle({
            project: savedProject, snapshot: 'changed', savedSnapshot: 'draft-a', pipeline,
        }), 'local-unsaved-changes');
        assert.equal(classifyConversationLifecycle({
            project: { ...savedProject, workingRevision: 3, savedRevision: 2 },
            snapshot: 'draft-a', savedSnapshot: 'draft-a', pipeline,
        }), 'persisted-working-draft');
    }
});

test('reference editing accepts only explicitly selected approved or changes-requested complete sets', () => {
    assert.equal(getReferenceRevisionEligibility({
        versionId: 'ref-1', status: 'APPROVED', availableViews: ['front', 'left', 'right', 'back'],
    }, 'ref-1').eligible, true);
    assert.equal(getReferenceRevisionEligibility({
        versionId: 'ref-2', status: 'CHANGES_REQUESTED', availableViews: ['front', 'left', 'right', 'back'],
    }, 'ref-2').eligible, true);
    assert.equal(getReferenceRevisionEligibility({
        versionId: 'ref-1', status: 'APPROVED', availableViews: ['front', 'left', 'right'],
    }, 'ref-1').eligible, false);
    assert.equal(getReferenceRevisionEligibility({
        versionId: 'ref-1', status: 'APPROVED', availableViews: ['front', 'left', 'right', 'back'],
    }, '').eligible, false);
    assert.equal(getReferenceRevisionEligibility({
        versionId: 'ref-3', status: 'READY_FOR_REVIEW', availableViews: ['front', 'left', 'right', 'back'],
    }, 'ref-3').eligible, false);
});

test('model generation accepts only the latest approved complete reference set', () => {
    const references = [
        { versionId: 'ref-1', status: 'APPROVED', availableViews: ['front', 'left', 'right', 'back'] },
        { versionId: 'ref-2', status: 'APPROVED', availableViews: ['front', 'left', 'right', 'back'] },
    ];
    assert.equal(isLatestApprovedCompleteReference(references, 'ref-1'), false);
    assert.equal(isLatestApprovedCompleteReference(references, 'ref-2'), true);
    assert.equal(isLatestApprovedCompleteReference([
        references[0], { ...references[1], status: 'CHANGES_REQUESTED' },
    ], 'ref-2'), false);
});
