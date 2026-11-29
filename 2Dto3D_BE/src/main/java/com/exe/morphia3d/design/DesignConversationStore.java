package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.*;
import com.exe.morphia3d.repository.*;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class DesignConversationStore {
    private final DesignConversationRevisionRepository revisions;
    private final DesignConversationInputRepository inputs;
    private final DesignConversationStateRepository states;
    private final DesignProjectRepository projects;
    private final DesignReferenceSetVersionRepository referenceVersions;
    private final DesignModelVersionRepository modelVersions;

    public DesignConversationStore(DesignConversationRevisionRepository revisions, DesignConversationInputRepository inputs,
            DesignConversationStateRepository states, DesignProjectRepository projects,
            DesignReferenceSetVersionRepository referenceVersions, DesignModelVersionRepository modelVersions) {
        this.revisions = revisions;
        this.inputs = inputs;
        this.states = states;
        this.projects = projects;
        this.referenceVersions = referenceVersions;
        this.modelVersions = modelVersions;
    }

    DesignConversationState initialize(DesignProject project, List<DesignProjectInput> originals, boolean save) {
        var state = new DesignConversationState();
        state.setProjectId(project.getId());
        state.setOwnerUserId(project.getOwnerUserId());
        state.setRevision(0);
        append(state, originalDraft(project), originals.stream().map(this::originalInput).toList(), save);
        return state;
    }

    static DesignConversationRevision originalDraft(DesignProject project) {
        var revision = new DesignConversationRevision();
        revision.setProductType(project.getProductType()); revision.setKeychainVariant(project.getKeychainVariant());
        revision.setStyleId(project.getStyleId()); revision.setInputMode(project.getInputMode());
        revision.setOriginalIdea(project.getOriginalIdea()); revision.setNormalizedPrompt(project.getNormalizedPrompt());
        revision.setPromptProfileVersion(project.getPromptProfileVersion()); revision.setRequestFingerprint(project.getRequestFingerprint());
        return revision;
    }

    DesignConversationInput originalInput(DesignProjectInput source) {
        var input = new DesignConversationInput();
        input.setId(source.getId()); input.setInputOrder(source.getInputOrder());
        input.setArtifactKey(source.getArtifactKey()); input.setMimeType(source.getMimeType());
        input.setByteSize(source.getByteSize()); input.setSha256(source.getSha256());
        input.setClientSlot(source.getClientSlot()); input.setViewHint(source.getViewHint());
        return input;
    }

    void append(DesignConversationState state, DesignConversationRevision revision,
                List<DesignConversationInput> orderedInputs, boolean save) {
        int number = Math.incrementExact(state.getRevision());
        revision.setId(UUID.randomUUID()); revision.setProjectId(state.getProjectId());
        revision.setOwnerUserId(state.getOwnerUserId()); revision.setRevisionNo(number);
        revision.setSavedRevisionAfter(save ? Integer.valueOf(number) : state.getSavedRevision());
        revisions.saveAndFlush(revision);
        for (var input : orderedInputs) {
            input.setProjectId(state.getProjectId()); input.setOwnerUserId(state.getOwnerUserId());
            input.setRevisionId(revision.getId());
        }
        inputs.saveAll(orderedInputs);
        state.setRevision(number); state.setWorkingRevision(number); state.setSavedRevision(revision.getSavedRevisionAfter());
        states.save(state);
    }

    Optional<DesignConversationState> state(DesignProject project) {
        return states.findByProjectIdAndOwnerUserId(project.getId(),project.getOwnerUserId());
    }

    Optional<DesignConversationRevision> replay(DesignProject project, String key) {
        return revisions.findByProjectIdAndOwnerUserIdAndIdempotencyKey(project.getId(),project.getOwnerUserId(),key);
    }

    DesignConversationInput requireInput(UUID id, DesignProject project) {
        return inputs.findByIdAndProjectIdAndOwnerUserId(id,project.getId(),project.getOwnerUserId())
                .orElseThrow(() -> new DesignProjectException("DESIGN_ARTIFACT_NOT_FOUND"));
    }

    Map<UUID, DesignConversationRevision> historyDrafts(Integer ownerId, List<UUID> ids) {
        return revisions.historyDrafts(ownerId,ids).stream().collect(Collectors.toMap(DesignConversationRevision::getProjectId, Function.identity()));
    }

    Map<UUID, DesignConversationState> historyStates(Integer ownerId, List<UUID> ids) {
        return states.findByOwnerUserIdAndProjectIdIn(ownerId,ids).stream().collect(Collectors.toMap(DesignConversationState::getProjectId, Function.identity()));
    }

    DesignProjectResponse current(DesignProject project, DesignConversationState state,
                                  List<DesignProjectInput> persistedProjectInputs) {
        Integer working = state.getWorkingRevision();
        Integer saved = state.getSavedRevision();
        Integer visibleRevision = working != null ? working : saved;
        var draft = visibleRevision == null ? null : revisions.findByProjectIdAndOwnerUserIdAndRevisionNo(
                project.getId(), project.getOwnerUserId(), visibleRevision).orElse(null);

        // Older projects with durable acceptance history can predate conversation revision
        // pointers. Restore their immutable project snapshot on reads; queued work after a
        // discarded draft must not make that discarded prompt visible again.
        boolean durableDesignArtifact = !persistedProjectInputs.isEmpty()
                || modelVersions.findTopByProjectIdAndOwnerUserIdOrderByVersionNumberDesc(
                        project.getId(), project.getOwnerUserId()).isPresent()
                || referenceVersions.findByProjectIdAndOwnerUserIdOrderByVersionNumberAsc(
                        project.getId(), project.getOwnerUserId()).stream()
                        .anyMatch(version -> isDurableReferenceStatus(version.getStatus()));
        if (draft == null && isRestorableLegacySnapshot(project, durableDesignArtifact)) {
            draft = originalDraft(project);
        }
        return response(project, draft, working, saved, state.getRevision(), persistedProjectInputs);
    }

    static boolean isRestorableLegacySnapshot(DesignProject project, boolean durableDesignArtifact) {
        return durableDesignArtifact && project.getStatus() != null && EnumSet.of(DesignProjectStatus.REFERENCES_REVIEW,
                DesignProjectStatus.REFERENCES_APPROVED, DesignProjectStatus.MODEL_REVIEW,
                DesignProjectStatus.COMPLETED, DesignProjectStatus.FAILED).contains(project.getStatus());
    }

    static boolean isDurableReferenceStatus(DesignVersionStatus status) {
        return status == DesignVersionStatus.READY_FOR_REVIEW || status == DesignVersionStatus.APPROVED
                || status == DesignVersionStatus.CHANGES_REQUESTED;
    }

    DesignProjectResponse accepted(DesignProject project, DesignConversationRevision draft) {
        return response(project,draft,draft.getRevisionNo(),draft.getSavedRevisionAfter(),draft.getRevisionNo(),List.of());
    }

    private DesignProjectResponse response(DesignProject project, DesignConversationRevision draft,
                                           Integer working, Integer saved, int token,
                                           List<DesignProjectInput> persistedProjectInputs) {
        boolean active = !projects.activeProjectIds(project.getOwnerUserId(),List.of(project.getId())).isEmpty();
        var summaries = draft == null ? List.<DesignProjectResponse.InputSummary>of()
                : draft.getId() == null ? persistedProjectInputs.stream()
                .map(i -> new DesignProjectResponse.InputSummary(i.getId(), i.getInputOrder(), i.getMimeType(),
                        i.getByteSize(), i.getSha256(), i.getClientSlot(), i.getViewHint())).toList()
                : inputs.findByRevisionIdAndOwnerUserIdOrderByInputOrder(draft.getId(),project.getOwnerUserId()).stream()
                .map(i -> new DesignProjectResponse.InputSummary(i.getId(),i.getInputOrder(),i.getMimeType(),
                        i.getByteSize(),i.getSha256(),i.getClientSlot(),i.getViewHint())).toList();
        return new DesignProjectResponse(project.getId(),draft == null ? null : draft.getProductType(),
                draft == null ? null : draft.getKeychainVariant(),draft == null ? null : draft.getStyleId(),
                draft == null ? null : draft.getInputMode(),draft == null ? null : draft.getOriginalIdea(),
                draft == null ? null : draft.getNormalizedPrompt(),draft == null ? null : draft.getPromptProfileVersion(),
                project.getStatus().name(),project.getCreatedAt(),summaries,working,saved,token,
                saved != null || active || project.getStatus() == DesignProjectStatus.COMPLETED,active);
    }
}

