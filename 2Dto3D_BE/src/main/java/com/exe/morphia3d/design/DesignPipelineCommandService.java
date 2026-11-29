package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.*;
import com.exe.morphia3d.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class DesignPipelineCommandService {
    private static final Logger LOG = LoggerFactory.getLogger(DesignPipelineCommandService.class);
    public record CommandAccepted(UUID jobId, UUID versionId, String projectStatus) { }
    public record ApprovalResult(UUID approvalId, String projectStatus, String versionStatus) { }
    public record CancellationResult(UUID jobId, UUID projectId, String jobStatus, String projectStatus,
                                     String versionStatus) { }

    private final DesignProjectRepository projects;
    private final DesignReferenceSetRepository referenceSets;
    private final DesignReferenceSetVersionRepository referenceVersions;
    private final DesignReferenceSetViewRepository referenceViews;
    private final DesignModelVersionRepository modelVersions;
    private final DesignReferenceApprovalRepository referenceApprovals;
    private final DesignModelApprovalRepository modelApprovals;
    private final DesignPipelineJobRepository jobs;
    private final DesignUsageReservationService usage;
    private final DesignUsageLimits usageLimits;
    private final DesignConversationStateRepository conversationStates;
    private final DesignConversationRevisionRepository conversationRevisions;
    private final DesignProjectStateMachine stateMachine = new DesignProjectStateMachine();

    @Transactional
    public CancellationResult cancelPendingJob(UUID jobId, Integer administratorId) {
        DesignPipelineJob job = jobs.lockByIdForUpdate(jobId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_JOB_NOT_FOUND"));
        if (job.getStatus() == DesignPipelineJobStatus.CANCELLED
                && "ADMIN_CANCELLED_BEFORE_SUBMISSION".equals(job.getSafeErrorCode())) {
            return new CancellationResult(job.getId(), job.getProjectId(), job.getStatus().name(),
                    DesignProjectStatus.FAILED.name(), DesignVersionStatus.FAILED.name());
        }
        if (job.getStage() == DesignStage.MODEL_MESH) {
            return cancelPendingModelJob(job, administratorId);
        }
        if (job.getStage() != DesignStage.REFERENCE_IMAGE || job.getStatus() != DesignPipelineJobStatus.PENDING
                || job.getAttemptCount() == null || job.getAttemptCount() != 0
                || (job.getProviderTaskRef() != null && !job.getProviderTaskRef().isBlank())) {
            throw new DesignProjectException("DESIGN_JOB_CANCELLATION_NOT_ALLOWED");
        }

        DesignProject project = projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId())
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        DesignReferenceSetVersion version = referenceVersions
                .findLockedByIdAndOwnerUserId(job.getReferenceVersionId(), job.getOwnerUserId())
                .filter(value -> job.getProjectId().equals(value.getProjectId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        List<DesignPipelineJob> projectJobs = jobs.findByProjectIdAndOwnerUserIdOrderByCreatedAtAsc(
                job.getProjectId(), job.getOwnerUserId());
        boolean anotherActiveJob = projectJobs.stream().anyMatch(other -> !other.getId().equals(jobId)
                && (other.getStatus() == DesignPipelineJobStatus.PENDING
                || other.getStatus() == DesignPipelineJobStatus.PROCESSING));
        if (project.getStatus() != DesignProjectStatus.REFERENCES_QUEUED
                || version.getStatus() != DesignVersionStatus.GENERATING || anotherActiveJob) {
            throw new DesignProjectException("DESIGN_JOB_CANCELLATION_NOT_ALLOWED");
        }

        job.setStatus(DesignPipelineJobStatus.CANCELLED);
        job.setSafeErrorCode("ADMIN_CANCELLED_BEFORE_SUBMISSION");
        job.setLeaseUntil(null);
        version.setStatus(DesignVersionStatus.FAILED);
        project.setStatus(stateMachine.cancelPendingReferences(project.getStatus()));
        markProjectActivity(project);
        usage.releaseUnsubmitted(jobId);
        jobs.save(job);
        referenceVersions.save(version);
        projects.save(project);
        LOG.info("AI Studio pending reference job {} cancelled by administrator {}", jobId, administratorId);
        return new CancellationResult(jobId, project.getId(), job.getStatus().name(), project.getStatus().name(),
                version.getStatus().name());
    }

    private CancellationResult cancelPendingModelJob(DesignPipelineJob job, Integer administratorId) {
        if (job.getStatus() != DesignPipelineJobStatus.PENDING || job.getAttemptCount() == null
                || job.getAttemptCount() != 0 || (job.getProviderTaskRef() != null && !job.getProviderTaskRef().isBlank())) {
            throw new DesignProjectException("DESIGN_JOB_CANCELLATION_NOT_ALLOWED");
        }
        DesignProject project = projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId())
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        DesignModelVersion model = modelVersions.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId())
                .filter(value -> job.getProjectId().equals(value.getProjectId())
                        && job.getReferenceVersionId().equals(value.getReferenceVersionId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        List<DesignPipelineJob> projectJobs = jobs.findByProjectIdAndOwnerUserIdOrderByCreatedAtAsc(
                job.getProjectId(), job.getOwnerUserId());
        boolean anotherActiveJob = projectJobs.stream().anyMatch(other -> !other.getId().equals(job.getId())
                && (other.getStatus() == DesignPipelineJobStatus.PENDING
                || other.getStatus() == DesignPipelineJobStatus.PROCESSING));
        if (project.getStatus() != DesignProjectStatus.MODEL_QUEUED
                || model.getStatus() != DesignVersionStatus.GENERATING || anotherActiveJob) {
            throw new DesignProjectException("DESIGN_JOB_CANCELLATION_NOT_ALLOWED");
        }

        job.setStatus(DesignPipelineJobStatus.CANCELLED);
        job.setSafeErrorCode("ADMIN_CANCELLED_BEFORE_SUBMISSION");
        job.setLeaseUntil(null);
        model.setStatus(DesignVersionStatus.FAILED);
        project.setStatus(stateMachine.fail(project.getStatus()));
        markProjectActivity(project);
        usage.releaseUnsubmitted(job.getId());
        jobs.save(job);
        modelVersions.save(model);
        projects.save(project);
        LOG.info("AI Studio pending model job {} cancelled by administrator {} before provider submission", job.getId(), administratorId);
        return new CancellationResult(job.getId(), project.getId(), job.getStatus().name(), project.getStatus().name(),
                model.getStatus().name());
    }

    public DesignPipelineCommandService(DesignProjectRepository projects,
            DesignReferenceSetRepository referenceSets, DesignReferenceSetVersionRepository referenceVersions,
            DesignReferenceSetViewRepository referenceViews, DesignModelVersionRepository modelVersions,
            DesignReferenceApprovalRepository referenceApprovals, DesignModelApprovalRepository modelApprovals,
            DesignPipelineJobRepository jobs, DesignUsageReservationService usage, DesignUsageLimits usageLimits,
            DesignConversationStateRepository conversationStates, DesignConversationRevisionRepository conversationRevisions) {
        this.conversationStates = conversationStates;
        this.conversationRevisions = conversationRevisions;
        this.projects = projects; this.referenceSets = referenceSets;
        this.referenceVersions = referenceVersions; this.referenceViews = referenceViews;
        this.modelVersions = modelVersions; this.referenceApprovals = referenceApprovals;
        this.modelApprovals = modelApprovals; this.jobs = jobs; this.usage = usage; this.usageLimits = usageLimits;
    }

    @Transactional
    public CommandAccepted enqueueReferences(Integer ownerId, UUID projectId, String idempotencyKey,
                                               String requestedSlot, String revisionFeedback, Integer expectedRevision) {
        return enqueueReferences(ownerId, projectId, idempotencyKey, requestedSlot, null, revisionFeedback, expectedRevision);
    }

    @Transactional
    public CommandAccepted enqueueReferences(Integer ownerId, UUID projectId, String idempotencyKey,
                                               String requestedSlot, UUID sourceReferenceVersionId,
                                               String revisionFeedback, Integer expectedRevision) {
        requireKey(idempotencyKey);
        if (requestedSlot != null && !requestedSlot.isBlank()) {
            // Legacy one-view requests are not expanded into four billable outputs.
            throw new DesignProjectException("DESIGN_SINGLE_VIEW_UNSUPPORTED");
        }
        if (sourceReferenceVersionId != null && (revisionFeedback == null || revisionFeedback.isBlank())) {
            throw new DesignProjectException("DESIGN_REVISION_FEEDBACK_REQUIRED");
        }
        DesignProject project = ownedLocked(projectId, ownerId);
        String token = expectedRevision == null ? null : expectedRevision.toString();
        var priorJob = jobs.findByOwnerUserIdAndStageAndIdempotencyKey(ownerId, DesignStage.REFERENCE_IMAGE, idempotencyKey);
        if (priorJob.isPresent()) {
            var job = priorJob.get();
            if (!projectId.equals(job.getProjectId()) || job.getConversationRevisionId() == null) {
                throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            }
            String replayFingerprint = fingerprint(projectId.toString(), job.getConversationRevisionId().toString(),
                    token, sourceReferenceVersionId == null ? "INITIAL_GENERATION" : "REFERENCE_SET_EDITING",
                    sourceReferenceVersionId == null ? null : sourceReferenceVersionId.toString(), revisionFeedback);
            if (!job.getRequestFingerprint().equals(replayFingerprint)) {
                boolean priorPinnedInitialReplay = sourceReferenceVersionId == null && job.getRequestedViewSlot() == null
                        && job.getRequestFingerprint().equals(fingerprint(projectId.toString(), job.getConversationRevisionId().toString(),
                                token, "all", revisionFeedback));
                boolean preV26InitialReplay = sourceReferenceVersionId == null && expectedRevision == null && job.getRequestedViewSlot() == null
                        && referenceVersions.findSourceRevision(job.getReferenceVersionId(), projectId, ownerId)
                            .filter(source -> source.getRevisionNo() == 1)
                            .map(source -> fingerprint(projectId.toString(), source.getNormalizedPrompt(), "all", revisionFeedback))
                            .filter(job.getRequestFingerprint()::equals).isPresent();
                if (!priorPinnedInitialReplay && !preV26InitialReplay) throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            }
            return new CommandAccepted(job.getId(), job.getReferenceVersionId(), project.getStatus().name());
        }

        DesignReferenceSet set = referenceSets.findByProjectIdAndOwnerUserId(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        DesignReferenceSetVersion previous = referenceVersions.findTopByReferenceSetIdAndOwnerUserIdOrderByVersionNumberDesc(set.getId(), ownerId).orElse(null);
        UUID parentVersionId = null;
        DesignConversationRevision source;
        if (sourceReferenceVersionId == null) {
            if (revisionFeedback != null && !revisionFeedback.isBlank()) {
                throw new DesignProjectException("DESIGN_REFERENCE_SOURCE_REQUIRED");
            }
            var state = conversationState(projectId, ownerId);
            if (state.getWorkingRevision() == null || (expectedRevision != null && !expectedRevision.equals(state.getRevision()))) {
                throw new DesignProjectException("DESIGN_REVISION_CONFLICT");
            }
            if (project.getStatus() != DesignProjectStatus.DRAFT
                    && !(project.getStatus() == DesignProjectStatus.FAILED
                    && (previous == null || previous.getStatus() == DesignVersionStatus.FAILED))) {
                throw new DesignProjectException("DESIGN_REFERENCE_SOURCE_REQUIRED");
            }
            source = conversationRevisions.findByProjectIdAndOwnerUserIdAndRevisionNo(projectId, ownerId, state.getWorkingRevision())
                    .orElseThrow(() -> new DesignProjectException("DESIGN_REVISION_CONFLICT"));
        } else {
            if (expectedRevision != null && !expectedRevision.equals(conversationState(projectId, ownerId).getRevision())) {
                throw new DesignProjectException("DESIGN_REVISION_CONFLICT");
            }
            DesignReferenceSetVersion selected = referenceVersions.findByIdAndOwnerUserId(sourceReferenceVersionId, ownerId)
                    .filter(value -> projectId.equals(value.getProjectId()) && set.getId().equals(value.getReferenceSetId()))
                    .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
            if (project.getStatus() != DesignProjectStatus.REFERENCES_REVIEW
                    && project.getStatus() != DesignProjectStatus.REFERENCES_APPROVED
                    && project.getStatus() != DesignProjectStatus.COMPLETED
                    && project.getStatus() != DesignProjectStatus.FAILED) {
                throw new DesignProjectException("DESIGN_REFERENCE_REVISION_NOT_ALLOWED");
            }
            if (selected.getStatus() != DesignVersionStatus.APPROVED
                    && selected.getStatus() != DesignVersionStatus.CHANGES_REQUESTED) {
                throw new DesignProjectException("DESIGN_REFERENCE_SOURCE_NOT_ELIGIBLE");
            }
            List<DesignReferenceSetView> sourceViews = referenceViews.findByReferenceVersionIdAndOwnerUserId(selected.getId(), ownerId);
            if (!isCompleteFourViewSet(sourceViews, set.getId(), projectId, ownerId)) {
                throw new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE");
            }
            source = referenceVersions.findSourceRevision(selected.getId(), projectId, ownerId)
                    .orElseThrow(() -> new DesignProjectException("DESIGN_REVISION_CONFLICT"));
            parentVersionId = selected.getId();
        }
        String fingerprint = fingerprint(projectId.toString(), source.getId().toString(), token,
                sourceReferenceVersionId == null ? "INITIAL_GENERATION" : "REFERENCE_SET_EDITING",
                sourceReferenceVersionId == null ? null : sourceReferenceVersionId.toString(), revisionFeedback);

        DesignProjectStatus nextProjectStatus = stateMachine.enqueueReferences(project.getStatus());
        UUID versionId = UUID.randomUUID();
        DesignReferenceSetVersion version = new DesignReferenceSetVersion();
        version.setId(versionId); version.setReferenceSetId(set.getId()); version.setOwnerUserId(ownerId);
        version.setProjectId(projectId); version.setConversationRevisionId(source.getId());
        version.setVersionNumber(previous == null ? 1 : previous.getVersionNumber() + 1);
        version.setParentVersionId(parentVersionId);
        version.setStatus(DesignVersionStatus.GENERATING); version.setNormalizedPrompt(source.getNormalizedPrompt());
        version.setPromptProfileVersion(source.getPromptProfileVersion()); version.setRevisionFeedback(revisionFeedback);
        referenceVersions.save(version);
        DesignPipelineJob job = newJob(project, ownerId, DesignStage.REFERENCE_IMAGE, versionId, null, null, idempotencyKey, fingerprint);
        job.setConversationRevisionId(source.getId());
        jobs.save(job);
        usage.reserve(job.getId(), ownerId, usageUnit(DesignStage.REFERENCE_IMAGE));
        project.setStatus(nextProjectStatus); projects.save(project);
        return new CommandAccepted(job.getId(), versionId, project.getStatus().name());
    }

    private boolean isCompleteFourViewSet(List<DesignReferenceSetView> rows, UUID setId, UUID projectId, Integer ownerId) {
        if (rows == null || rows.size() != ReferenceViewSlot.canonicalOrder().size()) return false;
        java.util.Set<String> expected = ReferenceViewSlot.canonicalOrder().stream().map(ReferenceViewSlot::apiValue)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> actual = rows.stream().filter(row -> setId.equals(row.getReferenceSetId())
                        && projectId.equals(row.getProjectId()) && ownerId.equals(row.getOwnerUserId()))
                .map(DesignReferenceSetView::getViewSlot).collect(java.util.stream.Collectors.toSet());
        return actual.equals(expected);
    }

    @Transactional
    public ApprovalResult approveReferences(Integer ownerId, UUID projectId, UUID versionId,
                                             ApprovalDecision decision, String feedback, String idempotencyKey) {
        requireKey(idempotencyKey);
        DesignProject project = ownedLocked(projectId, ownerId);
        DesignReferenceSetVersion version = referenceVersions.findByIdAndOwnerUserId(versionId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        if (!referenceSets.findByProjectIdAndOwnerUserId(projectId, ownerId).map(set -> set.getId().equals(version.getReferenceSetId())).orElse(false)) {
            throw new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND");
        }
        String fingerprint = fingerprint(versionId.toString(), decision.name(), feedback);
        var prior = referenceApprovals.findByOwnerUserIdAndIdempotencyKey(ownerId, idempotencyKey);
        if (prior.isPresent()) {
            if (!prior.get().getRequestFingerprint().equals(fingerprint)) throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            return new ApprovalResult(prior.get().getId(), project.getStatus().name(), version.getStatus().name());
        }
        if (project.getStatus() != DesignProjectStatus.REFERENCES_REVIEW || version.getStatus() != DesignVersionStatus.READY_FOR_REVIEW
                || referenceViews.findByReferenceVersionIdAndOwnerUserId(versionId, ownerId).size() != 4) {
            throw new DesignProjectException("DESIGN_APPROVAL_NOT_ALLOWED");
        }
        DesignReferenceApproval approval = new DesignReferenceApproval();
        approval.setId(UUID.randomUUID()); approval.setReferenceVersionId(versionId); approval.setOwnerUserId(ownerId);
        approval.setDecision(decision); approval.setFeedback(feedback); approval.setIdempotencyKey(idempotencyKey);
        approval.setRequestFingerprint(fingerprint); referenceApprovals.save(approval);
        version.setStatus(decision == ApprovalDecision.APPROVED ? DesignVersionStatus.APPROVED : DesignVersionStatus.CHANGES_REQUESTED);
        referenceVersions.save(version);
        if (decision == ApprovalDecision.APPROVED) project.setStatus(stateMachine.approveReferences(project.getStatus()));
        markProjectActivity(project);
        projects.save(project);
        return new ApprovalResult(approval.getId(), project.getStatus().name(), version.getStatus().name());
    }

    @Transactional
    public CommandAccepted enqueueModel(Integer ownerId, UUID projectId, UUID approvedReferenceVersionId,
                                         String idempotencyKey, String revisionFeedback) {
        requireKey(idempotencyKey);
        DesignProject project = ownedLocked(projectId, ownerId);
        DesignReferenceSetVersion refs = referenceVersions.findByIdAndOwnerUserId(approvedReferenceVersionId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        if (!referenceSets.findByProjectIdAndOwnerUserId(projectId, ownerId).map(set -> set.getId().equals(refs.getReferenceSetId())).orElse(false)) {
            throw new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND");
        }
        String fingerprint = fingerprint(projectId.toString(), refs.getId().toString(), revisionFeedback);
        var prior = jobs.findByOwnerUserIdAndStageAndIdempotencyKey(ownerId, DesignStage.MODEL_MESH, idempotencyKey);
        if (prior.isPresent()) {
            if (!prior.get().getRequestFingerprint().equals(fingerprint)) throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            return new CommandAccepted(prior.get().getId(), prior.get().getModelVersionId(), project.getStatus().name());
        }

        DesignReferenceSetVersion latestReference = referenceVersions
                .findTopByReferenceSetIdAndOwnerUserIdOrderByVersionNumberDesc(refs.getReferenceSetId(), ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        if (!latestReference.getId().equals(refs.getId())) {
            throw new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_LATEST");
        }

        if (refs.getStatus() != DesignVersionStatus.APPROVED
                || referenceViews.findByReferenceVersionIdAndOwnerUserId(refs.getId(), ownerId).size() != 4
                || referenceApprovals.findTopByReferenceVersionIdAndOwnerUserIdOrderByCreatedAtDesc(refs.getId(), ownerId)
                    .map(approval -> approval.getDecision() != ApprovalDecision.APPROVED).orElse(true)) {
            throw new DesignProjectException("DESIGN_REFERENCES_NOT_APPROVED");
        }
        DesignModelVersion previous = modelVersions.findTopByProjectIdOrderByVersionNumberDesc(projectId).orElse(null);
        if ((project.getStatus() == DesignProjectStatus.MODEL_REVIEW || project.getStatus() == DesignProjectStatus.FAILED)
                && (previous == null || previous.getStatus() != DesignVersionStatus.CHANGES_REQUESTED)) {
            if (project.getStatus() != DesignProjectStatus.FAILED || previous == null
                    || previous.getStatus() != DesignVersionStatus.FAILED) {
                throw new DesignProjectException("DESIGN_MODEL_REVISION_NOT_ALLOWED");
            }
        }

        project.setStatus(stateMachine.enqueueModel(project.getStatus()));
        DesignModelVersion model = new DesignModelVersion();
        model.setId(UUID.randomUUID()); model.setProjectId(projectId); model.setOwnerUserId(ownerId);
        model.setReferenceVersionId(refs.getId()); model.setVersionNumber(previous == null ? 1 : previous.getVersionNumber() + 1);
        model.setSupersedesModelVersionId(previous == null ? null : previous.getId());
        model.setRevisionFeedback(revisionFeedback); model.setStatus(DesignVersionStatus.GENERATING);
        modelVersions.save(model);
        DesignPipelineJob job = newJob(project, ownerId, DesignStage.MODEL_MESH, refs.getId(), model.getId(), null, idempotencyKey, fingerprint);
        if (refs.getConversationRevisionId() == null) throw new DesignProjectException("DESIGN_REVISION_CONFLICT");
        job.setConversationRevisionId(refs.getConversationRevisionId());
        jobs.save(job); usage.reserve(job.getId(), ownerId, usageUnit(DesignStage.MODEL_MESH)); projects.save(project);
        return new CommandAccepted(job.getId(), model.getId(), project.getStatus().name());
    }

    @Transactional
    public ApprovalResult approveModel(Integer ownerId, UUID projectId, UUID modelVersionId,
                                        ApprovalDecision decision, String feedback, String idempotencyKey) {
        requireKey(idempotencyKey);
        DesignProject project = ownedLocked(projectId, ownerId);
        DesignModelVersion model = modelVersions.findByIdAndOwnerUserId(modelVersionId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        if (!model.getProjectId().equals(projectId)) throw new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND");
        String fingerprint = fingerprint(modelVersionId.toString(), decision.name(), feedback);
        var prior = modelApprovals.findByOwnerUserIdAndIdempotencyKey(ownerId, idempotencyKey);
        if (prior.isPresent()) {
            if (!prior.get().getRequestFingerprint().equals(fingerprint)) throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            return new ApprovalResult(prior.get().getId(), project.getStatus().name(), model.getStatus().name());
        }
        boolean postProcessingVersion = model.getOperationType() != null && !"MODEL_MESH".equals(model.getOperationType());
        if ((!postProcessingVersion && project.getStatus() != DesignProjectStatus.MODEL_REVIEW)
                || model.getStatus() != DesignVersionStatus.READY_FOR_REVIEW || model.getArtifactKey() == null) {
            throw new DesignProjectException("DESIGN_APPROVAL_NOT_ALLOWED");
        }
        DesignModelApproval approval = new DesignModelApproval(); approval.setId(UUID.randomUUID());
        approval.setModelVersionId(modelVersionId); approval.setOwnerUserId(ownerId); approval.setDecision(decision);
        approval.setFeedback(feedback); approval.setIdempotencyKey(idempotencyKey); approval.setRequestFingerprint(fingerprint);
        modelApprovals.save(approval);
        model.setStatus(decision == ApprovalDecision.APPROVED ? DesignVersionStatus.APPROVED : DesignVersionStatus.CHANGES_REQUESTED);
        modelVersions.save(model);
        if (decision == ApprovalDecision.APPROVED && !postProcessingVersion) {
            var source = referenceVersions.findSourceRevision(model.getReferenceVersionId(), projectId, ownerId)
                    .orElseThrow(() -> new DesignProjectException("DESIGN_REVISION_CONFLICT"));
            var state = conversationState(projectId, ownerId);
            int accepted = source.getRevisionNo();
            if (state.getSavedRevision() == null || state.getSavedRevision() < accepted) {
                if (state.getWorkingRevision() == null || state.getWorkingRevision() < accepted) {
                    state.setWorkingRevision(accepted);
                }
                state.setSavedRevision(accepted);
                state.setRevision(Math.incrementExact(state.getRevision()));
            }
            project.setStatus(stateMachine.approveModel(project.getStatus()));
        }
        markProjectActivity(project);
        projects.save(project);
        return new ApprovalResult(approval.getId(), project.getStatus().name(), model.getStatus().name());
    }

    private DesignPipelineJob newJob(DesignProject project, Integer ownerId, DesignStage stage, UUID refVersion,
                                     UUID modelVersion, ReferenceViewSlot slot, String key, String fingerprint) {
        DesignPipelineJob job = new DesignPipelineJob(); job.setId(UUID.randomUUID()); job.setProjectId(project.getId());
        job.setOwnerUserId(ownerId); job.setStage(stage); job.setStatus(DesignPipelineJobStatus.PENDING);
        job.setReferenceVersionId(refVersion); job.setModelVersionId(modelVersion);
        job.setRequestedViewSlot(slot == null ? null : slot.apiValue()); job.setIdempotencyKey(key);
        job.setRequestFingerprint(fingerprint); job.setAttemptCount(0); job.setNextAttemptAt(Instant.now());
        return job;
    }

    private DesignConversationState conversationState(UUID projectId, Integer ownerId) {
        return conversationStates.findByProjectIdAndOwnerUserId(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_REVISION_CONFLICT"));
    }

    private DesignProject ownedLocked(UUID projectId, Integer ownerId) {
        return projects.findLockedByIdAndOwner(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
    }

    private long usageUnit(DesignStage stage) {
        return stage == DesignStage.REFERENCE_IMAGE ? usageLimits.getReferenceJobUnits() : usageLimits.getModelJobUnits();
    }

    private void requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > 128) throw new DesignProjectException("DESIGN_INVALID_IDEMPOTENCY_KEY");
    }

    private void markProjectActivity(DesignProject project) {
        project.setUpdatedAt(Instant.now());
    }

    private String fingerprint(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                if (value == null) digest.update(new byte[]{-1,-1,-1,-1});
                else {
                    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                    digest.update(new byte[]{(byte)(bytes.length >>> 24), (byte)(bytes.length >>> 16), (byte)(bytes.length >>> 8), (byte)bytes.length});
                    digest.update(bytes);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
