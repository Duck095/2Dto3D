const FOUR_VIEW_SET = ['front', 'left', 'right', 'back'];

export function buildAIStudioDraftSnapshot({
    inputMode,
    productType,
    keychainVariant,
    styleId,
    originalIdea,
    inputSha256s = [],
} = {}) {
    if (!['text', 'image', 'multi'].includes(inputMode)) return null;
    const idea = typeof originalIdea === 'string' ? originalIdea.trim() : '';
    const hashes = Array.isArray(inputSha256s)
        ? inputSha256s.map((entry) => typeof entry === 'string' ? entry : `${entry?.slotId || ''}:${entry?.sha256 || ''}`)
        : [];
    const hasIdea = Boolean(idea);
    const hasInputs = hashes.length > 0;
    if (!productType && !hasIdea && !hasInputs) return null;
    return JSON.stringify({
        inputMode,
        productType: productType || null,
        keychainVariant: productType === 'keychain' ? (keychainVariant || 'ordinary') : null,
        styleId: styleId || null,
        originalIdea: idea,
        inputSha256s: hashes,
    });
}

export function buildPersistedAIStudioDraftSnapshot(project) {
    if (!project || typeof project !== 'object') return null;
    return buildAIStudioDraftSnapshot({
        inputMode: project.inputMode,
        productType: project.productType,
        keychainVariant: project.keychainVariant,
        styleId: project.styleId,
        originalIdea: project.originalIdea,
        inputSha256s: Array.isArray(project.inputs)
            ? project.inputs.map((input) => project.inputMode === 'multi'
                ? `${input?.clientSlot || ''}:${input?.sha256 || ''}`
                : (input?.sha256 || ''))
            : [],
    });
}

export function classifyConversationLifecycle({ project, snapshot, savedSnapshot, pipeline } = {}) {
    if (!project) return snapshot ? 'local-unsaved-changes' : 'empty-session';

    if (snapshot && savedSnapshot && snapshot !== savedSnapshot) return 'local-unsaved-changes';

    const workingRevision = Number(project.workingRevision ?? project.revision);
    const savedRevision = Number(project.savedRevision);
    if (Number.isFinite(workingRevision) && Number.isFinite(savedRevision) && workingRevision !== savedRevision) {
        return 'persisted-working-draft';
    }

    if (project.status === 'COMPLETED'
        && pipeline?.projectStatus === 'COMPLETED'
        && pipeline.modelVersions?.some((version) => version.status === 'APPROVED')) {
        return 'completed-conversation';
    }

    const activeJob = Array.isArray(pipeline?.jobs)
        && pipeline.jobs.some((job) => ['PENDING', 'PROCESSING'].includes(job.status));
    if (project.activeWork === true || activeJob) return 'active-pipeline-work';

    return 'clean-saved-draft';
}

export function shouldProtectConversationExit(lifecycleState) {
    return lifecycleState === 'local-unsaved-changes' || lifecycleState === 'persisted-working-draft';
}

export function getReferenceRevisionEligibility(referenceVersion, selectedVersionId) {
    const views = Array.isArray(referenceVersion?.availableViews) ? referenceVersion.availableViews : [];
    const hasCompleteFourViewSet = views.length === FOUR_VIEW_SET.length
        && FOUR_VIEW_SET.every((view) => views.includes(view));
    const selected = Boolean(selectedVersionId)
        && referenceVersion?.versionId === selectedVersionId;
    const eligibleStatus = ['APPROVED', 'CHANGES_REQUESTED'].includes(referenceVersion?.status);
    return {
        eligible: selected && eligibleStatus && hasCompleteFourViewSet,
        selected,
        eligibleStatus,
        hasCompleteFourViewSet,
    };
}

export function isLatestApprovedCompleteReference(referenceVersions, selectedVersionId) {
    if (!Array.isArray(referenceVersions) || referenceVersions.length === 0 || !selectedVersionId) return false;
    const latestReference = referenceVersions.at(-1);
    return latestReference?.versionId === selectedVersionId
        && latestReference.status === 'APPROVED'
        && getReferenceRevisionEligibility(latestReference, selectedVersionId).hasCompleteFourViewSet;
}

export function buildReferenceRevisionCommand({ sourceReferenceVersionId, revisionFeedback, expectedRevision } = {}) {
    if (!sourceReferenceVersionId || typeof revisionFeedback !== 'string' || !revisionFeedback.trim()
        || !Number.isInteger(expectedRevision) || expectedRevision < 1) return null;
    return {
        sourceReferenceVersionId,
        revisionFeedback: revisionFeedback.trim(),
        expectedRevision,
    };
}
