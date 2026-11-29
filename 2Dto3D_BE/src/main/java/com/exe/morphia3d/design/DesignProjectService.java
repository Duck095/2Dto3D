package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignProject;
import com.exe.morphia3d.entity.DesignConversationInput;
import com.exe.morphia3d.entity.DesignConversationRevision;
import com.exe.morphia3d.entity.DesignConversationState;
import com.exe.morphia3d.entity.DesignProjectInput;
import com.exe.morphia3d.entity.DesignReferenceSet;
import com.exe.morphia3d.repository.DesignProjectInputRepository;
import com.exe.morphia3d.repository.DesignProjectRepository;
import com.exe.morphia3d.repository.DesignReferenceSetVersionRepository;
import com.exe.morphia3d.repository.DesignReferenceSetRepository;
import com.exe.morphia3d.repository.DesignModelVersionRepository;
import com.exe.morphia3d.service.MediaValidationService;
import com.exe.morphia3d.service.ValidatedMedia;
import org.springframework.stereotype.Service;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class DesignProjectService {
    private final DesignConversationStore conversations;
    private final DesignProjectRepository projects;
    private final DesignProjectInputRepository inputs;
    private final DesignReferenceSetRepository referenceSets;
    private final DesignReferenceSetVersionRepository referenceVersions;
    private final DesignModelVersionRepository modelVersions;
    private final StyleProfileCatalog catalog;
    private final PromptNormalizationService normalizer;
    private final MediaValidationService mediaValidation;
    private final DesignArtifactStore artifacts;

    public DesignProjectService(DesignProjectRepository projects, DesignProjectInputRepository inputs,
                                DesignReferenceSetRepository referenceSets,
                                DesignReferenceSetVersionRepository referenceVersions,
                                DesignModelVersionRepository modelVersions, StyleProfileCatalog catalog,
                                PromptNormalizationService normalizer, MediaValidationService mediaValidation,
                                DesignArtifactStore artifacts, DesignConversationStore conversations) {
        this.conversations = conversations;
        this.projects = projects; this.inputs = inputs; this.referenceSets = referenceSets;
        this.referenceVersions = referenceVersions; this.modelVersions = modelVersions;
        this.catalog = catalog; this.normalizer = normalizer; this.mediaValidation = mediaValidation;
        this.artifacts = artifacts;
    }

    @Transactional
    public DesignProjectResponse create(Integer ownerId, CreateDesignProjectRequest request,
                                        List<MultipartFile> uploads, String idempotencyKey) {
        if (ownerId == null || ownerId <= 0) throw new DesignProjectException("DESIGN_AUTH_REQUIRED");
        validateKey(idempotencyKey);
        if (request == null || request.expectedRevision() != null || request.inputIds() != null)
            throw new DesignProjectException("DESIGN_INVALID_REQUEST");
        ProductType productType = ProductType.fromApiValue(request.productType());
        KeychainVariant variant = request.keychainVariant() == null || request.keychainVariant().isBlank()
                ? null : KeychainVariant.fromApiValue(request.keychainVariant());
        DesignInputMode mode = DesignInputMode.fromApiValue(request.inputMode());
        StyleProfile style = catalog.require(productType, variant, request.styleId());
        List<MultipartFile> files = uploads == null ? List.of() : List.copyOf(uploads);
        validateInputMode(mode, request.originalIdea(), files.size());
        List<ValidatedMedia> validated = files.isEmpty() ? List.of() : mediaValidation.validateImages(files);
        validateHints(request, files.size());
        List<byte[]> content = validated.stream().map(this::bytes).toList();
        String fingerprint = fingerprint(request, productType, variant, mode, style, validated, content);
        projects.lockCreationKey(ownerId, idempotencyKey);
        var existing = projects.findByOwnerUserIdAndCreateIdempotencyKey(ownerId, idempotencyKey);
        if (existing.isPresent()) {
            if (!existing.get().getRequestFingerprint().equals(fingerprint)) {
                throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            }
            return initialResponse(existing.get(), inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(existing.get().getId(), ownerId),
                    !Boolean.FALSE.equals(request.save()), hasActiveWork(existing.get()));
        }

        NormalizedPrompt normalized = normalizer.normalize(request.originalIdea(), productType, variant, style.styleId());
        UUID projectId = UUID.randomUUID();
        DesignProject project = new DesignProject();
        project.setId(projectId); project.setOwnerUserId(ownerId); project.setProductType(productType.apiValue());
        project.setKeychainVariant(variant == null ? null : variant.apiValue()); project.setStyleId(style.styleId());
        project.setInputMode(mode.apiValue()); project.setOriginalIdea(request.originalIdea());
        project.setNormalizedPrompt(normalized.normalizedText()); project.setPromptProfileVersion(normalized.profileVersion());
        project.setStatus(DesignProjectStatus.DRAFT); project.setCreateIdempotencyKey(idempotencyKey);
        project.setRequestFingerprint(fingerprint);

        List<String> storedKeys = new ArrayList<>();
        registerRollbackCleanup(project, storedKeys);
        try {
            projects.save(project);
            DesignReferenceSet set = new DesignReferenceSet();
            set.setId(UUID.randomUUID()); set.setProjectId(projectId); set.setOwnerUserId(ownerId);
            referenceSets.save(set);
            for (int i = 0; i < validated.size(); i++) {
                ValidatedMedia media = validated.get(i);
                String mime = "image/" + (media.format().equals("jpg") ? "jpeg" : media.format());
                DesignArtifactDescriptor stored = artifacts.put(ownerId, projectId, mime, content.get(i));
                storedKeys.add(stored.artifactKey());
                DesignProjectInput input = new DesignProjectInput();
                input.setId(UUID.randomUUID()); input.setProjectId(projectId); input.setOwnerUserId(ownerId);
                input.setInputOrder(i); input.setArtifactKey(stored.artifactKey()); input.setMimeType(stored.mimeType());
                input.setByteSize(stored.byteSize()); input.setSha256(stored.sha256());
                input.setClientSlot(request.clientSlots() == null ? null : request.clientSlots().get(i));
                input.setViewHint(request.viewHints() == null ? null : request.viewHints().get(i));
                inputs.save(input);
            }
            var originals = inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(projectId, ownerId);
            boolean saved = !Boolean.FALSE.equals(request.save());
            conversations.initialize(project, originals, saved);
            return initialResponse(project, originals, saved, false);
        } catch (IOException failure) {
            throw new DesignProjectException("DESIGN_ARTIFACT_STORE_UNAVAILABLE");
        }
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public DesignProjectResponse getForOwner(UUID projectId, Integer ownerId) {
        DesignProject project = projects.findByIdAndOwnerUserId(projectId, ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
        return conversations.state(project).map(state -> conversations.current(project, state,
                        inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(projectId, ownerId)))
                .orElseGet(() -> initialResponse(project, inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(projectId,ownerId),
                        true, hasActiveWork(project)));
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public DesignProjectSummaryResponse.Page history(Integer ownerId, int page, int size) {
        if (ownerId == null || ownerId <= 0) throw new DesignProjectException("DESIGN_AUTH_REQUIRED");
        if (page < 0 || size < 1 || size > 100) throw new DesignProjectException("DESIGN_INVALID_PAGINATION");
        Page<DesignProject> projectPage = projects.findByOwnerUserId(ownerId, PageRequest.of(page, size,
                Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"))));
        List<UUID> projectIds = projectPage.getContent().stream().map(DesignProject::getId).toList();
        java.util.Map<UUID, UUID> latestReferences = new java.util.HashMap<>();
        java.util.Map<UUID, DesignVersionStatus> latestReferenceStatuses = new java.util.HashMap<>();
        java.util.Map<UUID, UUID> latestModels = new java.util.HashMap<>();
        if (!projectIds.isEmpty()) {
            referenceVersions.findLatestByProjectIdsAndOwnerUserId(ownerId, projectIds)
                    .forEach(version -> {
                        latestReferences.put(version.getProjectId(), version.getId());
                        latestReferenceStatuses.put(version.getProjectId(), version.getStatus());
                    });
            modelVersions.findLatestByProjectIdsAndOwnerUserId(ownerId, projectIds)
                    .forEach(version -> latestModels.put(version.getProjectId(), version.getId()));
        }
        var drafts = projectIds.isEmpty() ? java.util.Map.<UUID,DesignConversationRevision>of() : conversations.historyDrafts(ownerId,projectIds);
        var states = projectIds.isEmpty() ? java.util.Map.<UUID,DesignConversationState>of() : conversations.historyStates(ownerId,projectIds);
        var active = projectIds.isEmpty() ? java.util.Set.<UUID>of() : java.util.Set.copyOf(projects.activeProjectIds(ownerId,projectIds));
        List<DesignProjectSummaryResponse> content = projectPage.getContent().stream().map(project -> {
            var state = states.get(project.getId());
            var draft = drafts.get(project.getId());
            boolean durableDesignArtifact = latestModels.containsKey(project.getId())
                    || (latestReferenceStatuses.containsKey(project.getId())
                    && DesignConversationStore.isDurableReferenceStatus(latestReferenceStatuses.get(project.getId())))
                    || inputs.existsByProjectIdAndOwnerUserId(project.getId(), ownerId);
            if (draft == null && DesignConversationStore.isRestorableLegacySnapshot(project, durableDesignArtifact)) {
                draft = DesignConversationStore.originalDraft(project);
            }
            return new DesignProjectSummaryResponse(project.getId(), draft == null ? null : draft.getProductType(),
                        draft == null ? null : draft.getKeychainVariant(),
                        draft == null ? null : draft.getStyleId(), draft == null ? null : draft.getInputMode(),
                        draft == null ? null : draft.getOriginalIdea(), project.getStatus().name(),
                        project.getCreatedAt(), project.getUpdatedAt(),
                        latestReferences.get(project.getId()), latestModels.get(project.getId()),
                        state == null ? Integer.valueOf(1) : state.getWorkingRevision(),
                        state == null ? Integer.valueOf(1) : state.getSavedRevision(), active.contains(project.getId()));
        }).toList();
        return new DesignProjectSummaryResponse.Page(content, projectPage.getNumber(), projectPage.getSize(),
                projectPage.getTotalElements(), projectPage.getTotalPages(), projectPage.isFirst(), projectPage.isLast());
    }

    @Transactional
    public DesignProjectResponse update(UUID projectId, Integer ownerId, CreateDesignProjectRequest request,
                                        List<MultipartFile> uploads, String key) {
        DesignProject project = locked(projectId,ownerId);
        validateKey(key);
        if (request == null || request.expectedRevision() == null || request.expectedRevision() < 1 || request.save() == null)
            throw new DesignProjectException("DESIGN_INVALID_REQUEST");
        DesignConversationState state = writableState(project);
        ProductType product = ProductType.fromApiValue(request.productType());
        KeychainVariant variant = request.keychainVariant() == null || request.keychainVariant().isBlank()
                ? null : KeychainVariant.fromApiValue(request.keychainVariant());
        StyleProfile style = catalog.require(product,variant,request.styleId());
        DesignInputMode mode = DesignInputMode.fromApiValue(request.inputMode());
        List<DraftInput> ordered = prepareInputs(project,request,mode,uploads == null ? List.of() : uploads);
        String fingerprint = updateFingerprint(request,product,variant,style,mode,ordered);
        var replay = conversations.replay(project,key);
        if (replay.isPresent()) {
            if (!fingerprint.equals(replay.get().getRequestFingerprint())) throw new DesignProjectException("DESIGN_IDEMPOTENCY_CONFLICT");
            return conversations.accepted(project,replay.get());
        }
        requireExpected(state,request.expectedRevision());
        NormalizedPrompt prompt = normalizer.normalize(request.originalIdea(),product,variant,style.styleId());
        var revision = new DesignConversationRevision();
        revision.setProductType(product.apiValue()); revision.setKeychainVariant(variant == null ? null : variant.apiValue());
        revision.setStyleId(style.styleId()); revision.setInputMode(mode.apiValue()); revision.setOriginalIdea(request.originalIdea());
        revision.setNormalizedPrompt(prompt.normalizedText()); revision.setPromptProfileVersion(prompt.profileVersion());
        revision.setIdempotencyKey(key); revision.setRequestFingerprint(fingerprint);
        var storedKeys = new ArrayList<String>();
        registerRollbackCleanup(project,storedKeys);
        for (DraftInput item : ordered) {
            if (item.upload() != null) {
                try {
                    var descriptor = artifacts.put(ownerId,projectId,item.metadata().getMimeType(),item.upload());
                    storedKeys.add(descriptor.artifactKey());
                    item.metadata().setArtifactKey(descriptor.artifactKey());
                } catch (IOException failure) {
                    throw new DesignProjectException("DESIGN_ARTIFACT_STORE_UNAVAILABLE");
                }
            }
        }
        conversations.append(state,revision,ordered.stream().map(DraftInput::metadata).toList(),request.save());
        project.setUpdatedAt(java.time.Instant.now());
        return conversations.accepted(project,revision);
    }

    @Transactional
    public DesignProjectResponse discard(UUID projectId, Integer ownerId, int expectedRevision) {
        DesignProject project = locked(projectId,ownerId);
        DesignConversationState state = writableState(project);
        requireExpected(state,expectedRevision);
        if (!java.util.Objects.equals(state.getWorkingRevision(),state.getSavedRevision())) {
            state.setWorkingRevision(state.getSavedRevision());
            state.setRevision(Math.incrementExact(state.getRevision()));
            project.setUpdatedAt(java.time.Instant.now());
        }
        return conversations.current(project, state,
                inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(projectId, ownerId));
    }

    private DesignProject locked(UUID projectId, Integer ownerId) {
        return projects.findLockedByIdAndOwner(projectId,ownerId)
                .orElseThrow(() -> new DesignProjectException("DESIGN_PROJECT_NOT_FOUND"));
    }

    private DesignConversationState writableState(DesignProject project) {
        return conversations.state(project).orElseGet(() -> conversations.initialize(project,
                inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(project.getId(),project.getOwnerUserId()),true));
    }

    private void requireExpected(DesignConversationState state, int expected) {
        if (state.getRevision() != expected) throw new DesignProjectException("DESIGN_REVISION_CONFLICT");
    }

    private record DraftInput(DesignConversationInput metadata, UUID retainedId, byte[] upload) { }

    private List<DraftInput> prepareInputs(DesignProject project, CreateDesignProjectRequest request,
                                           DesignInputMode mode, List<MultipartFile> uploads) {
        List<UUID> ids = request.inputIds() == null ? java.util.Collections.nCopies(uploads.size(),null) : request.inputIds();
        validateInputMode(mode,request.originalIdea(),ids.size());
        validateHints(request,ids.size());
        if (ids.stream().filter(java.util.Objects::isNull).count() != uploads.size())
            throw new DesignProjectException("DESIGN_INPUT_METADATA_MISMATCH");
        List<ValidatedMedia> media = uploads.isEmpty() ? List.of() : mediaValidation.validateImages(uploads);
        List<DraftInput> result = new ArrayList<>();
        int nextUpload = 0;
        for (int i = 0; i < ids.size(); i++) {
            UUID retained = ids.get(i);
            var input = new DesignConversationInput();
            input.setId(UUID.randomUUID()); input.setInputOrder(i);
            byte[] content = null;
            if (retained == null) {
                var upload = media.get(nextUpload++);
                content = bytes(upload);
                input.setMimeType("image/" + (upload.format().equals("jpg") ? "jpeg" : upload.format()));
                input.setByteSize((long) content.length); input.setSha256(sha256(content));
            } else {
                var source = conversations.requireInput(retained,project);
                input.setArtifactKey(source.getArtifactKey()); input.setMimeType(source.getMimeType());
                input.setByteSize(source.getByteSize()); input.setSha256(source.getSha256());
                input.setClientSlot(source.getClientSlot()); input.setViewHint(source.getViewHint());
            }
            if (request.clientSlots() != null) input.setClientSlot(request.clientSlots().get(i));
            if (request.viewHints() != null) input.setViewHint(request.viewHints().get(i));
            result.add(new DraftInput(input,retained,content));
        }
        return result;
    }

    private String updateFingerprint(CreateDesignProjectRequest request, ProductType product, KeychainVariant variant,
                                     StyleProfile style, DesignInputMode mode, List<DraftInput> inputs) {
        try {
            var encoded = new ByteArrayOutputStream();
            var out = new DataOutputStream(encoded);
            out.writeInt(request.expectedRevision()); out.writeBoolean(request.save());
            write(out,product.apiValue()); write(out,variant == null ? null : variant.apiValue());
            write(out,style.styleId()); write(out,mode.apiValue()); write(out,request.originalIdea());
            for (var item : inputs) {
                write(out,item.retainedId() == null ? null : item.retainedId().toString());
                write(out,item.metadata().getClientSlot()); write(out,item.metadata().getViewHint());
                write(out,item.metadata().getSha256());
            }
            out.flush();
            return sha256(encoded.toByteArray());
        } catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }

    private void registerRollbackCleanup(DesignProject project, List<String> storedKeys) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status != STATUS_ROLLED_BACK) return;
                    for (String key : storedKeys) {
                        try { artifacts.delete(project.getOwnerUserId(),project.getId(),key); }
                        catch (IOException ignored) { }
                    }
                }
            });
        }
    }

    private void validateKey(String key) {
        if (key == null || key.isBlank() || key.length() > 128)
            throw new DesignProjectException("DESIGN_INVALID_IDEMPOTENCY_KEY");
    }

    private void validateInputMode(DesignInputMode mode, String idea, int inputCount) {
        switch (mode) {
            case TEXT -> {
                if (idea == null || idea.isBlank() || inputCount != 0) throw new DesignProjectException("DESIGN_INPUT_MODE_MISMATCH");
            }
            case IMAGE -> { if (inputCount != 1) throw new DesignProjectException("DESIGN_INPUT_MODE_MISMATCH"); }
            case MULTI -> { if (inputCount < 1 || inputCount > 8) throw new DesignProjectException("DESIGN_INPUT_MODE_MISMATCH"); }
        }
        if (idea != null && idea.length() > 4000) throw new DesignProjectException("DESIGN_IDEA_TOO_LONG");
    }

    private void validateHints(CreateDesignProjectRequest request, int count) {
        if (request.clientSlots() != null && request.clientSlots().size() != count) throw new DesignProjectException("DESIGN_INPUT_METADATA_MISMATCH");
        if (request.viewHints() != null && request.viewHints().size() != count) throw new DesignProjectException("DESIGN_INPUT_METADATA_MISMATCH");
        if (request.clientSlots() != null && request.clientSlots().stream().anyMatch(value -> value == null || value.isBlank() || value.length() > 64)) {
            throw new DesignProjectException("DESIGN_INPUT_METADATA_MISMATCH");
        }
        if (request.viewHints() != null) for (String value : request.viewHints()) {
            if (value != null) {
                if (value.isBlank()) throw new DesignProjectException("DESIGN_INPUT_METADATA_MISMATCH");
                ReferenceViewSlot.fromApiValue(value);
            }
        }
    }

    private byte[] bytes(ValidatedMedia media) {
        try { return media.file().getBytes(); }
        catch (IOException exception) { throw new DesignProjectException("DESIGN_INPUT_READ_FAILED"); }
    }

    private String fingerprint(CreateDesignProjectRequest request, ProductType productType, KeychainVariant variant,
                               DesignInputMode mode, StyleProfile style, List<ValidatedMedia> validated, List<byte[]> content) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            write(out, productType.apiValue()); write(out, variant == null ? null : variant.apiValue());
            write(out, style.styleId()); write(out, mode.apiValue()); write(out, request.originalIdea());
            for (int i = 0; i < validated.size(); i++) {
                write(out, request.clientSlots() == null ? null : request.clientSlots().get(i));
                write(out, request.viewHints() == null ? null : request.viewHints().get(i));
                write(out, sha256(content.get(i)));
            }
            if (Boolean.FALSE.equals(request.save())) write(out, "technical");
            out.flush(); return sha256(bytes.toByteArray());
        } catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }

    private void write(DataOutputStream out, String value) throws IOException {
        if (value == null) { out.writeInt(-1); return; }
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes);
    }

    private String sha256(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private boolean hasActiveWork(DesignProject project) {
        return !projects.activeProjectIds(project.getOwnerUserId(), List.of(project.getId())).isEmpty();
    }

    private DesignProjectResponse initialResponse(DesignProject project, List<DesignProjectInput> projectInputs,
                                                  boolean saved, boolean activeWork) {
        List<DesignProjectResponse.InputSummary> summaries = projectInputs.stream().map(input ->
                new DesignProjectResponse.InputSummary(input.getId(), input.getInputOrder(), input.getMimeType(),
                        input.getByteSize(), input.getSha256(), input.getClientSlot(), input.getViewHint())).toList();
        return new DesignProjectResponse(project.getId(), project.getProductType(), project.getKeychainVariant(),
                project.getStyleId(), project.getInputMode(), project.getOriginalIdea(), project.getNormalizedPrompt(),
                project.getPromptProfileVersion(), project.getStatus().name(), project.getCreatedAt(), summaries, 1, saved ? 1 : null, 1,
                saved || activeWork || project.getStatus() == DesignProjectStatus.COMPLETED, activeWork);
    }
}
