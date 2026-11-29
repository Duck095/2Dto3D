package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.*;
import com.exe.morphia3d.repository.*;
import com.exe.morphia3d.service.MediaValidationService;
import org.springframework.data.domain.PageRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/** Durable worker. External provider calls execute outside database transactions. */
@Service
public class DesignPipelineWorker {
    private static final Duration DEFAULT_LEASE = Duration.ofMinutes(2);
    private final DesignPipelineJobRepository jobs;
    private final DesignProjectRepository projects;
    private final DesignConversationInputRepository inputs;
    private final DesignReferenceSetVersionRepository referenceVersions;
    private final DesignReferenceImageVersionRepository imageVersions;
    private final DesignReferenceSetViewRepository views;
    private final DesignModelVersionRepository models;
    private final DesignReferenceApprovalRepository referenceApprovals;
    private final DesignArtifactStore artifacts;
    private final ReferenceImageProvider imageProvider;
    private final MeshyModelProvider modelProvider;
    private final DesignImageValidator imageValidator;
    private final MediaValidationService mediaValidation;
    private final DesignUsageReservationService usage;
    private final TransactionTemplate transactions;
    private final DesignProviderProperties.Meshy meshyProperties;
    private final DesignProviderProperties.GptImage gptImageProperties;
    private final DesignWorkerProperties workerProperties;
    private DesignAdvancedOperationProperties advancedOperations = new DesignAdvancedOperationProperties();
    private ProviderDispatchGate providerDispatchGate = (provider, capability) -> false;
    private MeshyPostProcessingTransport postProcessingTransport = new UnavailableMeshyPostProcessingTransport();

    @Autowired
    public void setProviderDispatchGate(ProviderDispatchGate providerDispatchGate) {
        this.providerDispatchGate = Objects.requireNonNull(providerDispatchGate);
    }

    @Autowired
    public void setPostProcessingTransport(MeshyPostProcessingTransport transport) {
        this.postProcessingTransport = Objects.requireNonNull(transport);
    }

    @Autowired
    public void setAdvancedOperationProperties(DesignAdvancedOperationProperties properties) {
        this.advancedOperations = Objects.requireNonNull(properties);
    }

    @Autowired
    public DesignPipelineWorker(DesignPipelineJobRepository jobs, DesignProjectRepository projects,
            DesignConversationInputRepository inputs, DesignReferenceSetVersionRepository referenceVersions,
            DesignReferenceImageVersionRepository imageVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository models, DesignReferenceApprovalRepository referenceApprovals,
            DesignArtifactStore artifacts, ReferenceImageProvider imageProvider, MeshyModelProvider modelProvider,
            DesignImageValidator imageValidator, MediaValidationService mediaValidation,
            DesignUsageReservationService usage, PlatformTransactionManager manager, DesignProviderProperties properties,
            DesignWorkerProperties workerProperties) {
        this(jobs, projects, inputs, referenceVersions, imageVersions, views, models, referenceApprovals, artifacts,
                imageProvider, modelProvider, imageValidator, mediaValidation, usage, manager,
                properties == null ? new DesignProviderProperties().getMeshy() : properties.getMeshy(),
                properties == null ? new DesignProviderProperties().getGptImage() : properties.getGptImage(),
                workerProperties == null ? new DesignWorkerProperties() : workerProperties);
    }

    public DesignPipelineWorker(DesignPipelineJobRepository jobs, DesignProjectRepository projects,
            DesignConversationInputRepository inputs, DesignReferenceSetVersionRepository referenceVersions,
            DesignReferenceImageVersionRepository imageVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository models, DesignReferenceApprovalRepository referenceApprovals,
            DesignArtifactStore artifacts, ReferenceImageProvider imageProvider, MeshyModelProvider modelProvider,
            DesignImageValidator imageValidator, MediaValidationService mediaValidation,
            DesignUsageReservationService usage, PlatformTransactionManager manager, DesignWorkerProperties workerProperties) {
        this(jobs, projects, inputs, referenceVersions, imageVersions, views, models, referenceApprovals, artifacts,
                imageProvider, modelProvider, imageValidator, mediaValidation, usage, manager,
                new DesignProviderProperties().getMeshy(), new DesignProviderProperties().getGptImage(), workerProperties);
    }

    public DesignPipelineWorker(DesignPipelineJobRepository jobs, DesignProjectRepository projects,
            DesignConversationInputRepository inputs, DesignReferenceSetVersionRepository referenceVersions,
            DesignReferenceImageVersionRepository imageVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository models, DesignReferenceApprovalRepository referenceApprovals,
            DesignArtifactStore artifacts, ReferenceImageProvider imageProvider, MeshyModelProvider modelProvider,
            DesignImageValidator imageValidator, MediaValidationService mediaValidation,
            DesignUsageReservationService usage, PlatformTransactionManager manager) {
        this(jobs, projects, inputs, referenceVersions, imageVersions, views, models, referenceApprovals, artifacts,
                imageProvider, modelProvider, imageValidator, mediaValidation, usage, manager,
                new DesignProviderProperties().getMeshy(), new DesignProviderProperties().getGptImage(),
                new DesignWorkerProperties());
    }

    private DesignPipelineWorker(DesignPipelineJobRepository jobs, DesignProjectRepository projects,
            DesignConversationInputRepository inputs, DesignReferenceSetVersionRepository referenceVersions,
            DesignReferenceImageVersionRepository imageVersions, DesignReferenceSetViewRepository views,
            DesignModelVersionRepository models, DesignReferenceApprovalRepository referenceApprovals,
            DesignArtifactStore artifacts, ReferenceImageProvider imageProvider, MeshyModelProvider modelProvider,
            DesignImageValidator imageValidator, MediaValidationService mediaValidation,
            DesignUsageReservationService usage, PlatformTransactionManager manager, DesignProviderProperties.Meshy meshyProperties,
            DesignProviderProperties.GptImage gptImageProperties, DesignWorkerProperties workerProperties) {
        this.jobs=jobs; this.projects=projects; this.inputs=inputs; this.referenceVersions=referenceVersions;
        this.imageVersions=imageVersions; this.views=views; this.models=models; this.referenceApprovals=referenceApprovals;
        this.artifacts=artifacts; this.imageProvider=imageProvider; this.modelProvider=modelProvider;
        this.imageValidator=imageValidator; this.mediaValidation=mediaValidation; this.usage=usage;
        this.transactions=new TransactionTemplate(manager);
        this.meshyProperties = meshyProperties;
        this.gptImageProperties = gptImageProperties;
        this.workerProperties = workerProperties;
    }

    public boolean processOne() {
        UUID jobId = claim();
        if (jobId == null) return false;
        DesignPipelineJob claimedJob = jobs.findById(jobId).orElseThrow();
        int claimAttempt = claimedJob.getAttemptCount();
        try {
            DesignPipelineJob job = claimedJob;
            if (job.getProviderTaskRef() == null && ("PROVIDER_SUBMISSION_STARTED".equals(job.getSafeErrorCode())
                    || (job.getStage() == DesignStage.REFERENCE_IMAGE && job.getSafeErrorCode() != null))) {
                holdUnknown(jobId, "PROVIDER_OUTCOME_UNKNOWN", claimAttempt);
                return true;
            }
            if (job.getStage() == DesignStage.REFERENCE_IMAGE) processReferences(job, claimAttempt);
            else if (job.getStage() == DesignStage.MODEL_MESH) processModel(job);
            else processModelOperation(job, claimAttempt);
        } catch (StaleDesignJobClaimException staleClaim) {
            // A newer lease owns persistence; a stale worker must never fail or overwrite that claim.
        } catch (ProviderDispatchPausedException paused) {
            deferPaused(jobId, claimAttempt);
        } catch (ProviderUnavailableException failure) {
            if (failure.getMessage() != null && failure.getMessage().endsWith("_TRANSPORT_UNAVAILABLE")) {
                fail(jobId, "PROVIDER_UNAVAILABLE", true, claimAttempt);
            } else {
                holdUnknown(jobId, "PROVIDER_OUTCOME_UNKNOWN", claimAttempt);
            }
        } catch (DesignProviderReadRetryException retryableRead) {
            rescheduleReadRetry(jobId, retryableRead.getSafeCode());
        } catch (DesignProviderCallException providerCall) {
            if (providerCall.getDispatchState() == DesignProviderCallException.DispatchState.NOT_DISPATCHED) {
                fail(jobId, providerCall.getSafeCode(), true, claimAttempt);
            } else {
                holdUnknown(jobId, providerCall.getSafeCode(), claimAttempt);
            }
        } catch (Exception failure) {
            DesignPipelineJob current = jobs.findById(jobId).orElse(null);
            if (current != null && isPostProcessing(current)
                    && (current.getProviderTaskRef() != null || "PROVIDER_SUBMISSION_STARTED".equals(current.getSafeErrorCode()))) {
                holdUnknown(jobId, "MESHY_OPERATION_OUTCOME_UNKNOWN", claimAttempt);
                return true;
            }
            boolean provenNotSubmitted = current != null && current.getProviderTaskRef() == null
                    && !"PROVIDER_SUBMISSION_STARTED".equals(current.getSafeErrorCode());
            fail(jobId, safeCode(failure), provenNotSubmitted, claimAttempt);
        }
        return true;
    }

    private UUID claim() {
        return transactions.execute(status -> {
            Instant now = Instant.now();
            DesignPipelineJob job = null;
            for (DesignStage stage : DesignStage.values()) {
                AiProviderKey provider = providerFor(stage);
                if (!providerDispatchGate.isEnabled(provider, capabilityFor(provider))) continue;
                job = jobs.lockClaimableForStage(stage, DesignPipelineJobStatus.PENDING, now, PageRequest.of(0, 1))
                        .stream().findFirst()
                        .or(() -> jobs.lockClaimableForStage(stage, DesignPipelineJobStatus.PROCESSING, now, PageRequest.of(0, 1))
                                .stream().findFirst()).orElse(null);
                if (job != null) break;
            }
            if (job == null) return null;
            jobs.enableRevisionAwareClaim();
            boolean firstClaim = job.getStatus() == DesignPipelineJobStatus.PENDING;
            job.setStatus(DesignPipelineJobStatus.PROCESSING); job.setAttemptCount(job.getAttemptCount() + 1);
            job.setLeaseUntil(now.plus(lease(job.getStage()))); jobs.save(job);
            if (firstClaim && (job.getStage() == DesignStage.REFERENCE_IMAGE || job.getStage() == DesignStage.MODEL_MESH)
                    && !(job.getStage() == DesignStage.REFERENCE_IMAGE && job.getRequestedViewSlot() != null)) {
                DesignProject project = projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId()).orElseThrow();
                DesignProjectStateMachine machine = new DesignProjectStateMachine();
                project.setStatus(job.getStage() == DesignStage.REFERENCE_IMAGE
                        ? machine.startReferences(project.getStatus()) : machine.startModel(project.getStatus()));
                projects.save(project);
            }
            return job.getId();
        });
    }

    private AiProviderKey providerFor(DesignStage stage) {
        return stage == DesignStage.REFERENCE_IMAGE ? AiProviderKey.GPT_IMAGE : AiProviderKey.MESHY;
    }

    private boolean capabilityFor(AiProviderKey provider) {
        return provider == AiProviderKey.GPT_IMAGE ? gptImageProperties.isEnabled() : meshyProperties.isEnabled();
    }

    private boolean dispatchAllowed(AiProviderKey provider) {
        return providerDispatchGate.isEnabled(provider, capabilityFor(provider));
    }

    private void deferPaused(UUID jobId, int expectedAttempt) {
        transactions.executeWithoutResult(status -> jobs.lockByIdForUpdate(jobId).ifPresent(job -> {
            if (job.getAttemptCount() != expectedAttempt || job.getStatus() != DesignPipelineJobStatus.PROCESSING) return;
            job.setStatus(job.getProviderTaskRef() == null
                    ? DesignPipelineJobStatus.PENDING : DesignPipelineJobStatus.PROCESSING);
            job.setSafeErrorCode(null);
            job.setLeaseUntil(job.getProviderTaskRef() == null ? null : Instant.now().plus(lease(job.getStage())));
            job.setNextAttemptAt(Instant.now().plusSeconds(10));
            jobs.save(job);
            if (job.getProviderTaskRef() == null && (job.getStage() == DesignStage.MODEL_MESH
                    || job.getStage() == DesignStage.REFERENCE_IMAGE)
                    && (job.getStage() == DesignStage.MODEL_MESH
                    || (job.getStage() == DesignStage.REFERENCE_IMAGE && job.getRequestedViewSlot() == null))) {
                DesignProject project = projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId()).orElseThrow();
                DesignProjectStateMachine machine = new DesignProjectStateMachine();
                project.setStatus(job.getStage() == DesignStage.REFERENCE_IMAGE
                        ? machine.deferReferences(project.getStatus()) : machine.deferModel(project.getStatus()));
                projects.save(project);
            }
        }));
    }

    private void processReferences(DesignPipelineJob job, int claimAttempt) throws IOException {
        if (job.getRequestedViewSlot() != null) {
            // Historical single-view jobs require explicit disposition; never silently fan out their reserved cost.
            holdUnknown(job.getId(), "LEGACY_SINGLE_VIEW_JOB_HELD", claimAttempt);
            return;
        }
        DesignConversationRevision source = sourceRevision(job, job.getReferenceVersionId());
        List<ReferenceImageProvider.InputArtifact> referenceInputs = new ArrayList<>();
        for (DesignConversationInput input : inputs.findByRevisionIdAndOwnerUserIdOrderByInputOrder(source.getId(), job.getOwnerUserId())) {
            byte[] content = artifacts.read(job.getOwnerUserId(), job.getProjectId(), input.getArtifactKey());
            verifyPersistedArtifact(input.getByteSize(), input.getSha256(), content);
            referenceInputs.add(new ReferenceImageProvider.InputArtifact(input.getArtifactKey(), input.getMimeType(),
                    input.getByteSize(), input.getSha256(), content));
        }
        DesignReferenceSetVersion target = referenceVersions.findByIdAndOwnerUserId(job.getReferenceVersionId(), job.getOwnerUserId())
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        UUID sourceVersionId = target.getParentVersionId();
        List<ReferenceImageProvider.InputArtifact> sourceImages = sourceVersionId == null
                ? List.of() : readSourceReferenceSet(job, sourceVersionId, target.getReferenceSetId());
        List<String> acceptedFeedback = sourceVersionId == null ? List.of()
                : acceptedFeedbackLineage(job, sourceVersionId, target.getReferenceSetId());
        var context = new ReferenceImageProvider.DesignContext(source.getId().toString(), source.getRevisionNo(),
                source.getProductType(), source.getKeychainVariant(), source.getStyleId(), source.getInputMode(), acceptedFeedback);
        ReferenceImageProvider.Operation operation = sourceVersionId == null
                ? ReferenceImageProvider.Operation.INITIAL_GENERATION : ReferenceImageProvider.Operation.REFERENCE_SET_EDITING;
        if (!dispatchAllowed(AiProviderKey.GPT_IMAGE)) {
            throw new ProviderDispatchPausedException("GPT_IMAGE_DISPATCH_STOPPED");
        }
        List<ReferenceViewSlot> expected = ReferenceViewSlot.canonicalOrder();
        var request = new ReferenceImageProvider.ReferenceImageRequest(job.getId(), job.getIdempotencyKey(), operation,
                sourceVersionId, target.getRevisionFeedback(), context, source.getNormalizedPrompt(), source.getPromptProfileVersion(),
                List.copyOf(referenceInputs), sourceImages, expected);
        markSubmissionStarted(job.getId(), claimAttempt);
        List<ReferenceImageProvider.GeneratedReferenceImage> outputs = imageProvider.generate(request);
        if (outputs == null || outputs.size() != expected.size()
                || !outputs.stream().map(ReferenceImageProvider.GeneratedReferenceImage::slot).collect(Collectors.toSet()).equals(Set.copyOf(expected))) {
            throw new DesignProjectException("DESIGN_PROVIDER_OUTPUT_INVALID");
        }
        Map<ReferenceViewSlot, DesignArtifactDescriptor> stored = new EnumMap<>(ReferenceViewSlot.class);
        try {
            for (var output : outputs) {
                imageValidator.validate(output.content(), output.mimeType());
                stored.put(output.slot(), artifacts.put(job.getOwnerUserId(), job.getProjectId(), output.mimeType(), output.content()));
            }
        } catch (IOException | RuntimeException failure) {
            for (DesignArtifactDescriptor artifact : stored.values()) try { artifacts.delete(job.getOwnerUserId(), job.getProjectId(), artifact.artifactKey()); } catch (IOException ignored) { }
            throw failure;
        }
        // A transaction exception can have an unknown commit outcome; retain artifacts rather than risk
        // deleting keys referenced by a commit whose acknowledgement was lost.
        try {
            transactions.executeWithoutResult(status -> completeReferences(job.getId(), stored, claimAttempt));
        } catch (RuntimeException persistenceFailure) {
            Boolean committed = referenceCompletionCommitted(job.getId(), stored);
            if (Boolean.TRUE.equals(committed)) return;
            if (committed == null) {
                holdUnknown(job.getId(), "REFERENCE_COMPLETION_OUTCOME_UNKNOWN", claimAttempt);
                return;
            }
            throw persistenceFailure;
        }
    }

    private Boolean referenceCompletionCommitted(UUID jobId, Map<ReferenceViewSlot, DesignArtifactDescriptor> stored) {
        try {
            return transactions.execute(status -> {
                DesignPipelineJob job = jobs.findById(jobId).orElse(null);
                if (job == null || job.getStatus() != DesignPipelineJobStatus.COMPLETED) return false;
                DesignReferenceSetVersion version = referenceVersions.findByIdAndOwnerUserId(
                        job.getReferenceVersionId(), job.getOwnerUserId()).orElse(null);
                if (version == null || version.getStatus() != DesignVersionStatus.READY_FOR_REVIEW) return false;
                List<DesignReferenceSetView> committedViews = views.findByReferenceVersionIdAndOwnerUserId(
                        version.getId(), job.getOwnerUserId());
                if (committedViews.size() != 4) return false;
                Map<String, DesignReferenceSetView> bySlot = committedViews.stream().collect(Collectors.toMap(
                        DesignReferenceSetView::getViewSlot, row -> row));
                for (ReferenceViewSlot slot : ReferenceViewSlot.canonicalOrder()) {
                    DesignArtifactDescriptor expected = stored.get(slot);
                    DesignReferenceSetView view = bySlot.get(slot.apiValue());
                    if (expected == null || view == null) return false;
                    DesignReferenceImageVersion image = imageVersions.findByIdAndOwnerUserId(
                            view.getImageVersionId(), job.getOwnerUserId()).orElse(null);
                    if (image == null || !expected.artifactKey().equals(image.getArtifactKey())) return false;
                }
                return true;
            });
        } catch (RuntimeException unreadableOutcome) {
            return null;
        }
    }

    private List<ReferenceImageProvider.InputArtifact> readSourceReferenceSet(
            DesignPipelineJob job, UUID sourceVersionId, UUID referenceSetId) throws IOException {
        referenceVersions.findByIdAndOwnerUserId(sourceVersionId, job.getOwnerUserId())
                .filter(version -> version.getProjectId().equals(job.getProjectId())
                        && version.getReferenceSetId().equals(referenceSetId))
                .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        List<DesignReferenceSetView> rows = views.findByReferenceVersionIdAndOwnerUserId(sourceVersionId, job.getOwnerUserId());
        if (rows.size() != 4) throw new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE");
        Map<String, DesignReferenceSetView> bySlot = new HashMap<>();
        for (DesignReferenceSetView row : rows) {
            if (!row.getReferenceSetId().equals(referenceSetId) || !row.getProjectId().equals(job.getProjectId())
                    || !row.getOwnerUserId().equals(job.getOwnerUserId()) || bySlot.put(row.getViewSlot(), row) != null) {
                throw new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE");
            }
        }
        List<ReferenceImageProvider.InputArtifact> result = new ArrayList<>(4);
        for (ReferenceViewSlot slot : ReferenceViewSlot.canonicalOrder()) {
            DesignReferenceSetView row = bySlot.get(slot.apiValue());
            if (row == null) throw new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE");
            DesignReferenceImageVersion image = imageVersions.findByIdAndOwnerUserId(row.getImageVersionId(), job.getOwnerUserId())
                    .filter(value -> value.getProjectId().equals(job.getProjectId())
                            && value.getReferenceSetId().equals(referenceSetId)
                            && value.getViewSlot().equals(slot.apiValue()))
                    .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE"));
            byte[] content = artifacts.read(job.getOwnerUserId(), job.getProjectId(), image.getArtifactKey());
            verifyPersistedArtifact(image.getByteSize(), image.getSha256(), content);
            imageValidator.validate(content, image.getMimeType());
            result.add(new ReferenceImageProvider.InputArtifact(image.getArtifactKey(), image.getMimeType(),
                    image.getByteSize(), image.getSha256(), content, slot));
        }
        return List.copyOf(result);
    }

    private List<String> acceptedFeedbackLineage(DesignPipelineJob job, UUID sourceVersionId, UUID referenceSetId) {
        List<DesignReferenceSetVersion> versions = referenceVersions.findByProjectIdAndOwnerUserIdOrderByVersionNumberAsc(
                job.getProjectId(), job.getOwnerUserId());
        Map<UUID, DesignReferenceSetVersion> byId = versions.stream().collect(Collectors.toMap(
                DesignReferenceSetVersion::getId, version -> version));
        List<DesignReferenceSetVersion> path = new ArrayList<>();
        UUID current = sourceVersionId;
        while (current != null) {
            DesignReferenceSetVersion version = byId.get(current);
            if (version == null || !version.getProjectId().equals(job.getProjectId())
                    || !version.getOwnerUserId().equals(job.getOwnerUserId())
                    || !version.getReferenceSetId().equals(referenceSetId)) {
                throw new DesignProjectException("DESIGN_REFERENCE_VERSION_NOT_FOUND");
            }
            path.add(version);
            current = version.getParentVersionId();
        }
        Collections.reverse(path);
        return path.stream().filter(version -> version.getStatus() == DesignVersionStatus.APPROVED)
                .map(DesignReferenceSetVersion::getRevisionFeedback).filter(value -> value != null && !value.isBlank()).toList();
    }

    private DesignConversationRevision sourceRevision(DesignPipelineJob job, UUID referenceId) {
        return referenceVersions.findSourceRevision(referenceId, job.getProjectId(), job.getOwnerUserId())
                .filter(source -> source.getId().equals(job.getConversationRevisionId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_REVISION_CONFLICT"));
    }

    private void completeReferences(UUID jobId, Map<ReferenceViewSlot, DesignArtifactDescriptor> stored, int claimAttempt) {
        DesignPipelineJob job = jobs.lockByIdForUpdate(jobId).orElseThrow();
        requireCurrentClaim(job, claimAttempt);
        DesignReferenceSetVersion version = referenceVersions.findByIdAndOwnerUserId(job.getReferenceVersionId(), job.getOwnerUserId()).orElseThrow();
        for (var entry : stored.entrySet()) {
            ReferenceViewSlot slot = entry.getKey(); DesignArtifactDescriptor artifact = entry.getValue();
            DesignReferenceImageVersion previous = imageVersions.findTopByReferenceSetIdAndViewSlotOrderByVersionNumberDesc(
                    version.getReferenceSetId(), slot.apiValue()).orElse(null);
            DesignReferenceImageVersion image = new DesignReferenceImageVersion();
            image.setId(UUID.randomUUID()); image.setReferenceSetId(version.getReferenceSetId()); image.setOwnerUserId(job.getOwnerUserId());
            image.setProjectId(job.getProjectId());
            image.setViewSlot(slot.apiValue()); image.setVersionNumber(previous == null ? 1 : previous.getVersionNumber() + 1);
            image.setSupersedesImageVersionId(previous == null ? null : previous.getId()); image.setArtifactKey(artifact.artifactKey());
            image.setMimeType(artifact.mimeType()); image.setByteSize(artifact.byteSize()); image.setSha256(artifact.sha256());
            image.setNormalizedPrompt(version.getNormalizedPrompt()); image.setPromptProfileVersion(version.getPromptProfileVersion());
            imageVersions.save(image);
            DesignReferenceSetView view = new DesignReferenceSetView(); view.setReferenceVersionId(version.getId());
            view.setReferenceSetId(version.getReferenceSetId()); view.setProjectId(job.getProjectId());
            view.setViewSlot(slot.apiValue()); view.setImageVersionId(image.getId()); view.setOwnerUserId(job.getOwnerUserId()); views.save(view);
        }
        if (views.findByReferenceVersionIdAndOwnerUserId(version.getId(), job.getOwnerUserId()).size() != 4) {
            throw new DesignProjectException("DESIGN_REFERENCE_OUTPUT_INCOMPLETE");
        }
        version.setStatus(DesignVersionStatus.READY_FOR_REVIEW); referenceVersions.save(version);
        DesignProject project = projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId()).orElseThrow();
        project.setStatus(new DesignProjectStateMachine().finishReferences(project.getStatus())); projects.save(project);
        job.setStatus(DesignPipelineJobStatus.COMPLETED); job.setLeaseUntil(null); job.setSafeErrorCode(null); jobs.save(job);
        usage.settleReserved(jobId, null);
    }

    private void processModel(DesignPipelineJob job) throws IOException {
        DesignModelVersion model = models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId()).orElseThrow();
        if (job.getProviderTaskRef() == null) {
            DesignReferenceSetVersion referenceVersion = referenceVersions.findByIdAndOwnerUserId(job.getReferenceVersionId(), job.getOwnerUserId()).orElseThrow();
            if (referenceVersion.getStatus() != DesignVersionStatus.APPROVED
                    || referenceApprovals.findTopByReferenceVersionIdAndOwnerUserIdOrderByCreatedAtDesc(referenceVersion.getId(), job.getOwnerUserId())
                        .map(approval -> approval.getDecision() != ApprovalDecision.APPROVED).orElse(true)) {
                throw new DesignProjectException("DESIGN_REFERENCES_NOT_APPROVED");
            }
            if (!dispatchAllowed(AiProviderKey.MESHY)) {
                throw new ProviderDispatchPausedException("MESHY_DISPATCH_STOPPED");
            }
            List<DesignReferenceSetView> viewRows = views.findByReferenceVersionIdAndOwnerUserId(referenceVersion.getId(), job.getOwnerUserId());
            if (viewRows.size() != 4) throw new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE");
            List<MeshyModelProvider.ApprovedReference> approved = new ArrayList<>();
            for (ReferenceViewSlot orderedSlot : ReferenceViewSlot.canonicalOrder()) {
                DesignReferenceSetView view = viewRows.stream()
                        .filter(row -> orderedSlot.apiValue().equals(row.getViewSlot())).findFirst()
                        .orElseThrow(() -> new DesignProjectException("DESIGN_REFERENCE_SNAPSHOT_INCOMPLETE"));
                DesignReferenceImageVersion image = imageVersions.findByIdAndOwnerUserId(view.getImageVersionId(), job.getOwnerUserId()).orElseThrow();
                byte[] content = artifacts.read(job.getOwnerUserId(), job.getProjectId(), image.getArtifactKey());
                verifyPersistedArtifact(image.getByteSize(), image.getSha256(), content);
                approved.add(new MeshyModelProvider.ApprovedReference(view.getViewSlot(), image.getArtifactKey(), image.getSha256(),
                        image.getMimeType(), content));
            }
            DesignConversationRevision source = sourceRevision(job, referenceVersion.getId());
            markSubmissionStarted(job.getId(), job.getAttemptCount());
            String taskRef = modelProvider.submit(new MeshyModelProvider.ModelRequest(job.getId(), job.getIdempotencyKey(),
                    source.getNormalizedPrompt(), List.copyOf(approved), model.getRevisionFeedback()));
            persistProviderTaskReference(job.getId(), model.getId(), job.getOwnerUserId(), taskRef);
            return;
        }
        if (!dispatchAllowed(AiProviderKey.MESHY)) {
            throw new ProviderDispatchPausedException("MESHY_DISPATCH_STOPPED");
        }
        MeshyModelProvider.TaskStatus taskStatus = modelProvider.status(job.getProviderTaskRef());
        if (taskStatus == MeshyModelProvider.TaskStatus.PENDING || taskStatus == MeshyModelProvider.TaskStatus.PROCESSING) {
            transactions.executeWithoutResult(status -> jobs.findById(job.getId()).ifPresent(current -> {
                current.setLeaseUntil(Instant.now().plus(lease())); jobs.save(current);
            }));
            return;
        }
        if (taskStatus == MeshyModelProvider.TaskStatus.UNKNOWN) {
            holdUnknown(job.getId(), "MESHY_TASK_STATUS_UNKNOWN");
            return;
        }
        if (taskStatus == MeshyModelProvider.TaskStatus.FAILED) {
            failDefinitiveProvider(job.getId(), "DESIGN_MODEL_PROVIDER_FAILED");
            return;
        }
        if (!dispatchAllowed(AiProviderKey.MESHY)) {
            throw new ProviderDispatchPausedException("MESHY_DISPATCH_STOPPED");
        }
        MeshyModelProvider.GeneratedModel output = modelProvider.result(job.getProviderTaskRef());
        mediaValidation.validateGlb(output.content(), "design-model.glb", output.mimeType());
        DesignArtifactDescriptor stored = artifacts.put(job.getOwnerUserId(), job.getProjectId(), "model/gltf-binary", output.content());
        try {
            transactions.executeWithoutResult(status -> completeModel(job.getId(), stored, output));
        } catch (RuntimeException persistenceFailure) {
            Boolean committed = modelCompletionCommitted(job.getId(), stored);
            if (Boolean.TRUE.equals(committed)) return;
            if (committed == null) {
                holdUnknown(job.getId(), "MODEL_COMPLETION_OUTCOME_UNKNOWN");
                return;
            }
            // Keep the artifact even when a readback proves rollback: failure cleanup is deferred and
            // never risks deleting an artifact if the database acknowledgement was ambiguous.
            throw persistenceFailure;
        }
    }

    private void processModelOperation(DesignPipelineJob job, int claimAttempt) throws IOException {
        DesignOperationType type = DesignOperationType.valueOf(job.getStage().name());
        if (DesignOperationPolicy.isAdvancedOperation(type) && !advancedOperations.isEnabled()
                && job.getProviderTaskRef() == null) {
            if (DesignOperationPolicy.hasUnresolvedProviderSubmission(job.getProviderTaskRef(), job.getSafeErrorCode())) {
                holdOperationUnknown(job.getId(), "DESIGN_ADVANCED_OPERATION_LOCKED_OUTCOME_UNKNOWN");
            } else {
                fail(job.getId(), "DESIGN_ADVANCED_OPERATION_DISABLED", true, claimAttempt);
            }
            return;
        }
        DesignModelVersion source = models.findByIdAndOwnerUserId(job.getSourceModelVersionId(), job.getOwnerUserId())
                .filter(value -> job.getProjectId().equals(value.getProjectId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        DesignModelVersion output = models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId())
                .filter(value -> job.getProjectId().equals(value.getProjectId()))
                .orElseThrow(() -> new DesignProjectException("DESIGN_MODEL_VERSION_NOT_FOUND"));
        byte[] modelBytes = artifacts.read(job.getOwnerUserId(), job.getProjectId(), source.getArtifactKey());
        String expectedSourceSha = job.getSourceArtifactSha256() == null ? source.getSha256() : job.getSourceArtifactSha256();
        verifyPersistedArtifact(source.getByteSize(), expectedSourceSha, modelBytes);
        if (!Objects.equals(expectedSourceSha, source.getSha256())) {
            failOperation(job.getId(), "DESIGN_OPERATION_SOURCE_STALE", null);
            return;
        }
        if (type == DesignOperationType.ANALYZE_PRINTABILITY
                && !Objects.equals(source.getSha256(), source.getPrintabilityArtifactSha256())) {
            throw new DesignProjectException("DESIGN_PRINTABILITY_SOURCE_STALE");
        }
        if (job.getProviderTaskRef() == null) {
            if (!dispatchAllowed(AiProviderKey.MESHY)) throw new ProviderDispatchPausedException("MESHY_DISPATCH_STOPPED");
            String sourceTask = null;
            if (type == DesignOperationType.SPLIT) {
                String ineligible = DesignOperationPolicy.splitIneligibility(source, Instant.now());
                if (ineligible != null) throw new DesignProjectException("DESIGN_SPLIT_" + ineligible);
                Map<String, Object> options = operationOptions(job);
                DesignOperationPolicy.requireByColorInput(String.valueOf(options.getOrDefault("mode", "auto")),
                        projects.findByIdAndOwnerUserId(job.getProjectId(), job.getOwnerUserId())
                                .map(DesignProject::getInputMode).orElse(""));
                sourceTask = source.getProviderTaskRef();
            } else if (type == DesignOperationType.ANALYZE_PRINTABILITY
                    && source.getProviderTaskRef() != null && source.getProviderTaskExpiresAt() != null
                    && source.getProviderTaskExpiresAt().isAfter(Instant.now())) {
                sourceTask = source.getProviderTaskRef();
            }
            String styleImage = null;
            if (job.getOperationStyleImageArtifactKey() != null) {
                byte[] style = artifacts.read(job.getOwnerUserId(), job.getProjectId(), job.getOperationStyleImageArtifactKey());
                styleImage = "data:" + job.getOperationStyleImageMimeType() + ";base64," + Base64.getEncoder().encodeToString(style);
            }
            markSubmissionStarted(job.getId(), claimAttempt);
            String taskRef = postProcessingTransport.submit(new MeshyPostProcessingTransport.OperationRequest(type,
                    sourceTask, sourceTask == null ? modelBytes : null, job.getOperationInstructions(), styleImage, operationOptions(job)));
            persistOperationTaskReference(job.getId(), source.getId(), output.getId(), job.getOwnerUserId(), type, taskRef);
            return;
        }
        if (!dispatchAllowed(AiProviderKey.MESHY)) throw new ProviderDispatchPausedException("MESHY_DISPATCH_STOPPED");
        MeshyModelProvider.TaskStatus status = postProcessingTransport.status(type, job.getProviderTaskRef());
        if (status == MeshyModelProvider.TaskStatus.PENDING || status == MeshyModelProvider.TaskStatus.PROCESSING) {
            transactions.executeWithoutResult(tx -> jobs.findById(job.getId()).ifPresent(current -> {
                current.setLeaseUntil(Instant.now().plus(lease())); jobs.save(current);
            }));
            return;
        }
        if (status == MeshyModelProvider.TaskStatus.UNKNOWN) { holdOperationUnknown(job.getId(), "MESHY_OPERATION_STATUS_UNKNOWN"); return; }
        if (status == MeshyModelProvider.TaskStatus.FAILED) {
            Long consumed = postProcessingTransport.consumedCredits(type, job.getProviderTaskRef());
            failOperation(job.getId(), "MESHY_OPERATION_FAILED", consumed); return;
        }
        MeshyPostProcessingTransport.OperationResult result = postProcessingTransport.result(type, job.getProviderTaskRef());
        if (type == DesignOperationType.ANALYZE_PRINTABILITY) {
            completeAnalysis(job.getId(), source.getId(), expectedSourceSha, result);
            return;
        }
        mediaValidation.validateGlb(result.modelContent(), "design-operation.glb", result.mimeType());
        DesignArtifactDescriptor artifact = artifacts.put(job.getOwnerUserId(), job.getProjectId(), "model/gltf-binary", result.modelContent());
        completeOperation(job.getId(), output.getId(), artifact, result);
    }

    private Map<String, Object> operationOptions(DesignPipelineJob job) {
        try { return new com.fasterxml.jackson.databind.ObjectMapper().readValue(job.getOperationOptionsJson() == null ? "{}" : job.getOperationOptionsJson(),
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { }); }
        catch (Exception invalid) { throw new DesignProjectException("DESIGN_OPERATION_OPTIONS_INVALID"); }
    }

    private static String sniffStyleMime(String artifactKey) {
        String value = artifactKey.toLowerCase(Locale.ROOT);
        if (value.endsWith(".png") || value.contains("png")) return "image/png";
        if (value.endsWith(".webp") || value.contains("webp")) return "image/webp";
        return "image/jpeg";
    }

    private void persistOperationTaskReference(UUID jobId, UUID sourceId, UUID outputId, Integer ownerId,
                                               DesignOperationType type, String taskRef) {
        try {
            saveOperationTaskReference(jobId, outputId, ownerId, type, taskRef);
            return;
        } catch (RuntimeException acknowledgementFailure) {
            try {
                String persisted = readOperationTaskReference(jobId);
                if (taskRef.equals(persisted)) return;
                if (persisted != null) {
                    holdOperationUnknown(jobId, "MESHY_OPERATION_TASK_REFERENCE_PERSISTENCE_UNKNOWN");
                    return;
                }
            } catch (RuntimeException unreadableOutcome) {
                holdOperationUnknown(jobId, "MESHY_OPERATION_TASK_REFERENCE_PERSISTENCE_UNKNOWN");
                return;
            }
        }
        try {
            saveOperationTaskReference(jobId, outputId, ownerId, type, taskRef);
        } catch (RuntimeException retryFailure) {
            try { if (taskRef.equals(readOperationTaskReference(jobId))) return; }
            catch (RuntimeException unreadableOutcome) { /* Known provider task; never submit it again. */ }
            holdOperationUnknown(jobId, "MESHY_OPERATION_TASK_REFERENCE_PERSISTENCE_UNKNOWN");
        }
    }

    private void saveOperationTaskReference(UUID jobId, UUID outputId, Integer ownerId,
                                            DesignOperationType type, String taskRef) {
        transactions.executeWithoutResult(tx -> {
            DesignPipelineJob current = jobs.findById(jobId).orElseThrow();
            current.setProviderTaskRef(taskRef); current.setLeaseUntil(Instant.now().plus(lease())); jobs.save(current);
            DesignModelVersion target = models.findByIdAndOwnerUserId(outputId, ownerId).orElseThrow();
            if (type == DesignOperationType.ANALYZE_PRINTABILITY) target.setPrintabilityTaskRef(taskRef);
            else target.setProviderTaskRef(taskRef);
            models.save(target);
        });
    }

    private String readOperationTaskReference(UUID jobId) {
        return transactions.execute(status -> jobs.findById(jobId).map(DesignPipelineJob::getProviderTaskRef).orElse(null));
    }

    private void completeAnalysis(UUID jobId, UUID modelId, String artifactSha, MeshyPostProcessingTransport.OperationResult result) {
        transactions.executeWithoutResult(tx -> {
            DesignPipelineJob job = jobs.findById(jobId).orElseThrow();
            DesignModelVersion model = models.findByIdAndOwnerUserId(modelId, job.getOwnerUserId()).orElseThrow();
            if (!Objects.equals(artifactSha, model.getSha256())) {
                job.setStatus(DesignPipelineJobStatus.FAILED); job.setSafeErrorCode("PRINTABILITY_SOURCE_CHANGED");
                job.setLeaseUntil(null); jobs.save(job);
                return;
            } else {
                model.setPrintabilityResult(new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(parsePrintability(result.printabilityJson())));
                model.setPrintabilityArtifactSha256(artifactSha);
                model.setPrintabilityState(printabilityState(result.printabilityJson())); model.setPrintabilityErrorCode(result.safeErrorCode());
            }
            models.save(model); job.setStatus(DesignPipelineJobStatus.COMPLETED); job.setLeaseUntil(null);
            job.setSafeErrorCode(null); job.setProviderCreditsConsumed(result.consumedCredits()); jobs.save(job);
        });
    }

    private Map<String, Object> parsePrintability(String report) {
        try { return new com.fasterxml.jackson.databind.ObjectMapper().readValue(report,
                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { }); }
        catch (Exception invalid) { return Map.of("status", "unknown"); }
    }

    private String printabilityState(String report) {
        String status;
        try { status = new com.fasterxml.jackson.databind.ObjectMapper().readTree(report).path("status").asText("unknown"); }
        catch (Exception invalid) { return "UNAVAILABLE"; }
        return switch (status.toLowerCase(Locale.ROOT)) {
            case "healthy" -> "PASS";
            case "warning" -> "NEEDS_FIX";
            case "error" -> "FAIL";
            default -> "UNAVAILABLE";
        };
    }

    private void completeOperation(UUID jobId, UUID modelId, DesignArtifactDescriptor artifact,
                                   MeshyPostProcessingTransport.OperationResult result) {
        transactions.executeWithoutResult(tx -> {
            DesignPipelineJob job = jobs.findById(jobId).orElseThrow();
            DesignModelVersion model = models.findByIdAndOwnerUserId(modelId, job.getOwnerUserId()).orElseThrow();
            model.setArtifactKey(artifact.artifactKey()); model.setMimeType("model/gltf-binary");
            model.setByteSize(artifact.byteSize()); model.setSha256(artifact.sha256());
            model.setProviderTaskRef(job.getProviderTaskRef()); model.setSplitPartCount(result.partCount());
            DesignModelVersion source = models.findByIdAndOwnerUserId(job.getSourceModelVersionId(), job.getOwnerUserId()).orElseThrow();
            model.setProviderModel(result.providerModel());
            if (result.taskCreatedAt() != null) model.setProviderTaskExpiresAt(result.taskCreatedAt().plus(Duration.ofDays(3)));
            model.setFaceCount(GlbFaceCounter.count(result.modelContent()));
            model.setStatus(DesignVersionStatus.READY_FOR_REVIEW); models.save(model);
            job.setStatus(DesignPipelineJobStatus.COMPLETED); job.setLeaseUntil(null); job.setSafeErrorCode(null);
            job.setProviderCreditsConsumed(result.consumedCredits()); jobs.save(job);
            usage.settle(jobId, result.consumedCredits() == null ? -1 : result.consumedCredits(), job.getProviderTaskRef());
            enqueuePrintabilityAnalysis(job, model);
        });
    }

    private void enqueuePrintabilityAnalysis(DesignPipelineJob sourceJob, DesignModelVersion model) {
        String key = DesignModelOperationService.analysisKey(model.getId(), model.getSha256());
        if (jobs.findByOwnerUserIdAndStageAndIdempotencyKey(sourceJob.getOwnerUserId(), DesignStage.ANALYZE_PRINTABILITY, key).isPresent()) return;
        DesignPipelineJob analysis = new DesignPipelineJob(); analysis.setId(UUID.randomUUID());
        analysis.setProjectId(sourceJob.getProjectId()); analysis.setOwnerUserId(sourceJob.getOwnerUserId());
        analysis.setConversationRevisionId(sourceJob.getConversationRevisionId()); analysis.setStage(DesignStage.ANALYZE_PRINTABILITY);
        analysis.setStatus(DesignPipelineJobStatus.PENDING); analysis.setReferenceVersionId(model.getReferenceVersionId());
        analysis.setModelVersionId(model.getId()); analysis.setSourceModelVersionId(model.getId());
        analysis.setSourceArtifactSha256(model.getSha256());
        analysis.setIdempotencyKey(key); analysis.setRequestFingerprint(DesignModelOperationService.analysisFingerprint(
                model.getProjectId(), model.getId(), model.getSha256()));
        analysis.setAttemptCount(0); analysis.setNextAttemptAt(Instant.now()); analysis.setProviderCreditCost(0L);
        model.setPrintabilityState("CHECKING"); model.setPrintabilityResult(null);
        model.setPrintabilityArtifactSha256(model.getSha256()); model.setPrintabilityTaskRef(null); model.setPrintabilityErrorCode(null);
        models.save(model); jobs.save(analysis);
    }

    private void persistProviderTaskReference(UUID jobId, UUID modelVersionId, Integer ownerId, String taskRef) {
        try {
            saveProviderTaskReference(jobId, modelVersionId, ownerId, taskRef);
            return;
        } catch (RuntimeException acknowledgementFailure) {
            String persisted;
            try {
                persisted = readProviderTaskReference(jobId);
            } catch (RuntimeException unreadableOutcome) {
                holdUnknown(jobId, "MESHY_TASK_REFERENCE_PERSISTENCE_UNKNOWN");
                return;
            }
            if (taskRef.equals(persisted)) return;
            if (persisted != null) {
                holdUnknown(jobId, "MESHY_TASK_REFERENCE_PERSISTENCE_UNKNOWN");
                return;
            }
        }

        try {
            saveProviderTaskReference(jobId, modelVersionId, ownerId, taskRef);
        } catch (RuntimeException retryFailure) {
            try {
                if (taskRef.equals(readProviderTaskReference(jobId))) return;
            } catch (RuntimeException unreadableOutcome) {
                // The provider accepted this exact task; do not submit another task while persistence is uncertain.
            }
            holdUnknown(jobId, "MESHY_TASK_REFERENCE_PERSISTENCE_UNKNOWN");
        }
    }

    private void saveProviderTaskReference(UUID jobId, UUID modelVersionId, Integer ownerId, String taskRef) {
        transactions.executeWithoutResult(status -> {
            DesignPipelineJob current = jobs.findById(jobId).orElseThrow();
            DesignModelVersion currentModel = models.findByIdAndOwnerUserId(modelVersionId, ownerId).orElseThrow();
            current.setProviderTaskRef(taskRef); current.setLeaseUntil(Instant.now().plus(lease())); jobs.save(current);
            currentModel.setProviderTaskRef(taskRef); models.save(currentModel);
        });
    }

    private String readProviderTaskReference(UUID jobId) {
        return transactions.execute(status -> jobs.findById(jobId).map(DesignPipelineJob::getProviderTaskRef).orElse(null));
    }

    private Boolean modelCompletionCommitted(UUID jobId, DesignArtifactDescriptor stored) {
        try {
            return transactions.execute(status -> {
                DesignPipelineJob job = jobs.findById(jobId).orElse(null);
                if (job == null || job.getStatus() != DesignPipelineJobStatus.COMPLETED) return false;
                DesignModelVersion model = models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId()).orElse(null);
                return model != null && model.getStatus() == DesignVersionStatus.READY_FOR_REVIEW
                        && stored.artifactKey().equals(model.getArtifactKey());
            });
        } catch (RuntimeException unreadableOutcome) {
            return null;
        }
    }

    private void completeModel(UUID jobId, DesignArtifactDescriptor artifact, MeshyModelProvider.GeneratedModel generated) {
        DesignPipelineJob job = jobs.findById(jobId).orElseThrow();
        DesignModelVersion model = models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId()).orElseThrow();
        model.setArtifactKey(artifact.artifactKey()); model.setMimeType("model/gltf-binary");
        model.setByteSize(artifact.byteSize()); model.setSha256(artifact.sha256());
        model.setProviderModel(generated.providerModel());
        if (generated.taskCreatedAt() != null) model.setProviderTaskExpiresAt(generated.taskCreatedAt().plus(Duration.ofDays(3)));
        model.setFaceCount(generated.faceCount() == null ? GlbFaceCounter.count(generated.content()) : generated.faceCount());
        model.setStatus(DesignVersionStatus.READY_FOR_REVIEW); models.save(model);
        DesignProject project = projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId()).orElseThrow();
        project.setStatus(new DesignProjectStateMachine().finishModel(project.getStatus())); projects.save(project);
        job.setStatus(DesignPipelineJobStatus.COMPLETED); job.setLeaseUntil(null); job.setSafeErrorCode(null); jobs.save(job);
        usage.settleReserved(jobId, job.getProviderTaskRef());
        enqueuePrintabilityAnalysis(job, model);
    }

    private void fail(UUID jobId, String code, boolean knownZeroCost) {
        fail(jobId, code, knownZeroCost, null);
    }

    private void fail(UUID jobId, String code, boolean knownZeroCost, Integer expectedAttempt) {
        transactions.executeWithoutResult(status -> {
            DesignPipelineJob job = jobs.lockByIdForUpdate(jobId).orElseThrow();
            if (expectedAttempt != null && job.getAttemptCount() != expectedAttempt) return;
            job.setStatus(DesignPipelineJobStatus.FAILED); job.setLeaseUntil(null); job.setSafeErrorCode(code); jobs.save(job);
            if (isPostProcessing(job)) {
                failPostProcessing(job, code);
                if (job.getStage() != DesignStage.ANALYZE_PRINTABILITY) {
                    if (knownZeroCost) usage.releaseUnsubmitted(jobId);
                    else usage.settle(jobId, -1, job.getProviderTaskRef());
                }
                return;
            }
            projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId()).ifPresent(project -> {
                project.setStatus(DesignProjectStatus.FAILED); projects.save(project);
            });
            if (job.getStage() == DesignStage.REFERENCE_IMAGE) referenceVersions.findByIdAndOwnerUserId(job.getReferenceVersionId(), job.getOwnerUserId())
                    .ifPresent(version -> { version.setStatus(DesignVersionStatus.FAILED); referenceVersions.save(version); });
            if (job.getModelVersionId() != null) models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId())
                    .ifPresent(model -> { model.setStatus(DesignVersionStatus.FAILED); models.save(model); });
            if (knownZeroCost) usage.releaseZeroCost(jobId);
            else usage.settle(jobId, -1, job.getProviderTaskRef());
        });
    }

    private void holdUnknown(UUID jobId, String code) {
        holdUnknown(jobId, code, null);
    }

    private void holdUnknown(UUID jobId, String code, Integer expectedAttempt) {
        transactions.executeWithoutResult(status -> {
            DesignPipelineJob job = jobs.lockByIdForUpdate(jobId).orElseThrow();
            if (expectedAttempt != null && job.getAttemptCount() != expectedAttempt) return;
            if (job.getStatus() == DesignPipelineJobStatus.COMPLETED) return;
            job.setSafeErrorCode(code); job.setLeaseUntil(Instant.now().plus(Duration.ofDays(3650))); jobs.save(job);
            if (isPostProcessing(job)) {
                models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId()).ifPresent(model -> {
                    if (job.getStage() == DesignStage.ANALYZE_PRINTABILITY
                            && job.getSourceArtifactSha256() != null
                            && job.getSourceArtifactSha256().equals(model.getSha256())) {
                        model.setPrintabilityState("UNAVAILABLE"); model.setPrintabilityResult(null);
                        model.setPrintabilityArtifactSha256(model.getSha256()); model.setPrintabilityErrorCode(code);
                    }
                    models.save(model);
                });
                if (job.getStage() != DesignStage.ANALYZE_PRINTABILITY) usage.settle(jobId, -1, job.getProviderTaskRef());
                return;
            }
            usage.settle(jobId, -1, job.getProviderTaskRef());
        });
    }

    private void failDefinitiveProvider(UUID jobId, String code) {
        transactions.executeWithoutResult(status -> {
            DesignPipelineJob job = jobs.findById(jobId).orElseThrow();
            job.setStatus(DesignPipelineJobStatus.FAILED); job.setLeaseUntil(null); job.setSafeErrorCode(code); jobs.save(job);
            if (isPostProcessing(job)) {
                failPostProcessing(job, code);
                if (job.getStage() != DesignStage.ANALYZE_PRINTABILITY) usage.settle(jobId, -1, job.getProviderTaskRef());
                return;
            }
            projects.findLockedByIdAndOwner(job.getProjectId(), job.getOwnerUserId()).ifPresent(project -> {
                project.setStatus(DesignProjectStatus.FAILED); projects.save(project);
            });
            models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId())
                    .ifPresent(model -> { model.setStatus(DesignVersionStatus.FAILED); models.save(model); });
            usage.settleReserved(jobId, job.getProviderTaskRef());
        });
    }

    private boolean isPostProcessing(DesignPipelineJob job) {
        return job.getStage() == DesignStage.ANALYZE_PRINTABILITY || job.getStage() == DesignStage.RETEXTURE
                || job.getStage() == DesignStage.SPLIT || job.getStage() == DesignStage.REPAIR;
    }

    private void failPostProcessing(DesignPipelineJob job, String code) {
        models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId()).ifPresent(model -> {
            if (job.getStage() == DesignStage.ANALYZE_PRINTABILITY) {
                if (job.getSourceArtifactSha256() != null && job.getSourceArtifactSha256().equals(model.getSha256())) {
                    model.setPrintabilityState("UNAVAILABLE"); model.setPrintabilityResult(null);
                    model.setPrintabilityArtifactSha256(job.getSourceArtifactSha256()); model.setPrintabilityErrorCode(code);
                    models.save(model);
                }
            } else if (model.getStatus() == DesignVersionStatus.GENERATING) {
                model.setStatus(DesignVersionStatus.FAILED);
                models.save(model);
            }
        });
        if (job.getStage() == DesignStage.ANALYZE_PRINTABILITY) return;
    }

    private void holdOperationUnknown(UUID jobId, String code) {
        transactions.executeWithoutResult(tx -> {
            DesignPipelineJob job = jobs.lockByIdForUpdate(jobId).orElseThrow();
            if (job.getStatus() == DesignPipelineJobStatus.COMPLETED) return;
            job.setSafeErrorCode(code); job.setLeaseUntil(Instant.now().plus(Duration.ofDays(3650))); jobs.save(job);
            if (job.getStage() == DesignStage.ANALYZE_PRINTABILITY) {
                models.findByIdAndOwnerUserId(job.getModelVersionId(), job.getOwnerUserId()).ifPresent(model -> {
                    if (job.getSourceArtifactSha256() != null && job.getSourceArtifactSha256().equals(model.getSha256())) {
                        model.setPrintabilityState("UNAVAILABLE"); model.setPrintabilityResult(null);
                        model.setPrintabilityArtifactSha256(job.getSourceArtifactSha256()); model.setPrintabilityErrorCode(code); models.save(model);
                    }
                });
            } else {
                usage.settle(jobId, -1, job.getProviderTaskRef());
            }
        });
    }

    private void failOperation(UUID jobId, String code, Long consumedCredits) {
        transactions.executeWithoutResult(tx -> {
            DesignPipelineJob job = jobs.lockByIdForUpdate(jobId).orElseThrow();
            if (job.getStatus() == DesignPipelineJobStatus.COMPLETED) return;
            job.setStatus(DesignPipelineJobStatus.FAILED); job.setLeaseUntil(null); job.setSafeErrorCode(code); jobs.save(job);
            if (job.getStage() == DesignStage.ANALYZE_PRINTABILITY) {
                failPostProcessing(job, code);
            } else {
                job.setProviderCreditsConsumed(consumedCredits); jobs.save(job);
                usage.settle(jobId, consumedCredits == null ? -1 : consumedCredits, job.getProviderTaskRef());
                failPostProcessing(job, code);
            }
        });
    }

    private void rescheduleReadRetry(UUID jobId, String code) {
        transactions.executeWithoutResult(status -> jobs.findById(jobId).ifPresent(job -> {
            long exponent = Math.min(30, Math.max(0, job.getAttemptCount() - 2));
            long base = Math.max(1L, meshyProperties.getReadRetryBaseDelay().toSeconds());
            long max = Math.max(base, meshyProperties.getReadRetryMaxDelay().toSeconds());
            long delaySeconds = base > (max >> Math.min(30, exponent)) ? max : Math.min(max, base << exponent);
            job.setStatus(DesignPipelineJobStatus.PROCESSING);
            job.setSafeErrorCode(code);
            job.setLeaseUntil(Instant.now().plusSeconds(delaySeconds));
            jobs.save(job);
        }));
    }

    private Duration lease(DesignStage stage) {
        if (stage == DesignStage.REFERENCE_IMAGE) return workerProperties.getReferenceLease();
        return lease();
    }

    private Duration lease() { return meshyProperties.getPollInterval() == null ? DEFAULT_LEASE : meshyProperties.getPollInterval(); }

    private static void verifyPersistedArtifact(Long expectedSize, String expectedSha, byte[] content) {
        if (content == null || expectedSize == null || expectedSize != content.length || expectedSha == null
                || !expectedSha.equalsIgnoreCase(sha256(content))) {
            throw new DesignProjectException("DESIGN_ARTIFACT_INTEGRITY_FAILED");
        }
    }

    private static String sha256(byte[] content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private void markSubmissionStarted(UUID jobId) {
        transactions.executeWithoutResult(status -> jobs.findById(jobId).ifPresent(job -> {
            job.setSafeErrorCode("PROVIDER_SUBMISSION_STARTED");
            jobs.save(job);
        }));
    }

    private void markSubmissionStarted(UUID jobId, int claimAttempt) {
        transactions.executeWithoutResult(status -> {
            DesignPipelineJob job = jobs.lockByIdForUpdate(jobId).orElseThrow();
            requireCurrentClaim(job, claimAttempt);
            job.setSafeErrorCode("PROVIDER_SUBMISSION_STARTED");
            jobs.save(job);
        });
    }

    private void requireCurrentClaim(DesignPipelineJob job, int expectedAttempt) {
        if (job.getAttemptCount() != expectedAttempt || job.getStatus() != DesignPipelineJobStatus.PROCESSING) {
            throw new StaleDesignJobClaimException();
        }
    }

    private static final class StaleDesignJobClaimException extends RuntimeException { }

    private String safeCode(Exception failure) {
        if (failure instanceof DesignProjectException project) return project.getCode();
        if (failure instanceof IOException) return "ARTIFACT_STORE_ERROR";
        return "PIPELINE_JOB_FAILED";
    }
}
