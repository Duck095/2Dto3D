package com.exe.morphia3d.design;

import com.exe.morphia3d.entity.DesignProject;
import com.exe.morphia3d.repository.DesignProjectInputRepository;
import com.exe.morphia3d.repository.DesignProjectRepository;
import com.exe.morphia3d.repository.DesignReferenceSetVersionRepository;
import com.exe.morphia3d.repository.DesignModelVersionRepository;
import com.exe.morphia3d.repository.DesignReferenceSetRepository;
import com.exe.morphia3d.repository.DesignConversationRevisionRepository;
import com.exe.morphia3d.repository.DesignConversationInputRepository;
import com.exe.morphia3d.repository.DesignConversationStateRepository;
import com.exe.morphia3d.service.MediaValidationService;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;

class DesignProjectServiceTest {
    @Test
    void createsCanonicalTextProjectAndStoresOriginalIdeaVerbatim() {
        var projects = mock(DesignProjectRepository.class);
        var inputs = mock(DesignProjectInputRepository.class);
        var sets = mock(DesignReferenceSetRepository.class);
        when(projects.findByOwnerUserIdAndCreateIdempotencyKey(17, "once")).thenReturn(Optional.empty());
        when(projects.save(any())).thenAnswer(call -> call.getArgument(0));
        when(inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(any(), any())).thenReturn(List.of());
        var service = new DesignProjectService(projects, inputs, sets, mock(DesignReferenceSetVersionRepository.class),
                mock(DesignModelVersionRepository.class), new StyleProfileCatalog(),
                new PromptNormalizationService(new StyleProfileCatalog()), mock(MediaValidationService.class),
                new UnconfiguredDesignArtifactStore(), mock(DesignConversationStore.class));
        String idea = "  Bé Mèo — xanh ngọc, resin mờ, chữ ‘Mây’  ";

        DesignProjectResponse response = service.create(17, new CreateDesignProjectRequest("keychain", "ordinary",
                "cute-mascot", "text", idea, null, null), List.of(), "once");

        assertThat(response.productType()).isEqualTo("keychain");
        assertThat(response.keychainVariant()).isEqualTo("ordinary");
        assertThat(response.originalIdea()).isEqualTo(idea);
        assertThat(response.normalizedPrompt()).contains(idea);
        assertThat(response.promptProfileVersion()).isEqualTo(StyleProfileCatalog.PROFILE_VERSION_V2);
        assertThat(response.status()).isEqualTo("DRAFT");
        verify(sets).save(any());
    }

    @Test
    void newConversationRevisionUsesDefaultV2ProfileAndPersistsIt() {
        var projects = mock(DesignProjectRepository.class);
        var inputs = mock(DesignProjectInputRepository.class);
        var sets = mock(DesignReferenceSetRepository.class);
        var revisions = mock(DesignConversationRevisionRepository.class);
        var conversationInputs = mock(DesignConversationInputRepository.class);
        var states = mock(DesignConversationStateRepository.class);
        var conversations = new DesignConversationStore(revisions, conversationInputs, states, projects,
                mock(DesignReferenceSetVersionRepository.class), mock(DesignModelVersionRepository.class));
        var catalog = new StyleProfileCatalog();
        var service = new DesignProjectService(projects, inputs, sets, mock(DesignReferenceSetVersionRepository.class),
                mock(DesignModelVersionRepository.class), catalog, new PromptNormalizationService(catalog),
                mock(MediaValidationService.class), new UnconfiguredDesignArtifactStore(), conversations);
        var projectId = java.util.UUID.randomUUID();
        var project = new DesignProject();
        project.setId(projectId); project.setOwnerUserId(17); project.setProductType("figure");
        project.setInputMode("text"); project.setStatus(DesignProjectStatus.DRAFT);
        var state = new com.exe.morphia3d.entity.DesignConversationState();
        state.setProjectId(projectId); state.setOwnerUserId(17); state.setRevision(1);
        state.setWorkingRevision(1); state.setSavedRevision(1);
        when(projects.findLockedByIdAndOwner(projectId, 17)).thenReturn(Optional.of(project));
        when(projects.activeProjectIds(eq(17), any())).thenReturn(List.of());
        when(states.findByProjectIdAndOwnerUserId(projectId, 17)).thenReturn(Optional.of(state));
        when(revisions.findByProjectIdAndOwnerUserIdAndIdempotencyKey(projectId, 17, "revision-2"))
                .thenReturn(Optional.empty());
        when(revisions.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationInputs.saveAll(any())).thenAnswer(call -> call.getArgument(0));
        when(states.save(any())).thenAnswer(call -> call.getArgument(0));
        when(conversationInputs.findByRevisionIdAndOwnerUserIdOrderByInputOrder(any(), eq(17))).thenReturn(List.of());

        DesignProjectResponse response = service.update(projectId, 17,
                new CreateDesignProjectRequest("figure", null, "chibi-collectible", "text",
                        "A seated fox; preserve its pose.", null, null, true, 1, null), List.of(), "revision-2");

        assertThat(response.promptProfileVersion()).isEqualTo(StyleProfileCatalog.PROFILE_VERSION_V2);
        assertThat(response.normalizedPrompt()).contains("PROPORTIONS", "GEOMETRY", "A seated fox; preserve its pose.");
        var savedRevision = org.mockito.ArgumentCaptor.forClass(com.exe.morphia3d.entity.DesignConversationRevision.class);
        verify(revisions).saveAndFlush(savedRevision.capture());
        assertThat(savedRevision.getValue().getPromptProfileVersion()).isEqualTo(StyleProfileCatalog.PROFILE_VERSION_V2);
        assertThat(savedRevision.getValue().getOriginalIdea()).isEqualTo("A seated fox; preserve its pose.");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {
            org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK,
            org.springframework.transaction.support.TransactionSynchronization.STATUS_UNKNOWN,
            org.springframework.transaction.support.TransactionSynchronization.STATUS_COMMITTED })
    void removesNewlyStoredArtifactOnlyOnConfirmedRollback(int outcome) throws Exception {
        var projects = mock(DesignProjectRepository.class);
        var inputs = mock(DesignProjectInputRepository.class);
        var sets = mock(DesignReferenceSetRepository.class);
        var media = mock(MediaValidationService.class);
        var artifacts = mock(DesignArtifactStore.class);
        var catalog = new StyleProfileCatalog();
        var service = new DesignProjectService(projects,inputs,sets,mock(DesignReferenceSetVersionRepository.class),
                mock(DesignModelVersionRepository.class),catalog,new PromptNormalizationService(catalog),media,artifacts,
                mock(DesignConversationStore.class));
        var upload = new org.springframework.mock.web.MockMultipartFile("images","file.png","image/png", new byte[]{1,2,3});
        when(media.validateImages(List.of(upload))).thenReturn(List.of(new com.exe.morphia3d.service.ValidatedMedia(upload,
                com.exe.morphia3d.enums.MediaKind.IMAGE,"png",3,1,1)));
        when(artifacts.put(any(),any(),any(),any())).thenReturn(new DesignArtifactDescriptor("new-key","image/png",3,"a".repeat(64)));
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            var created = service.create(17,new CreateDesignProjectRequest("figure",null,"chibi-collectible","image",
                    "fixture",null,null),List.of(upload),"one");
            var callbacks = org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            assertThat(callbacks).hasSize(1);
            callbacks.forEach(callback -> callback.afterCompletion(outcome));
            int expectedDeletes = outcome == org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK ? 1 : 0;
            verify(artifacts,org.mockito.Mockito.times(expectedDeletes)).delete(17,created.projectId(),"new-key");
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void rejectsTextModeWithFilesBeforeStorageAndDetectsIdempotencyConflicts() {
        var projects = mock(DesignProjectRepository.class);
        var inputs = mock(DesignProjectInputRepository.class);
        var sets = mock(DesignReferenceSetRepository.class);
        var media = mock(MediaValidationService.class);
        var artifacts = mock(DesignArtifactStore.class);
        var service = new DesignProjectService(projects, inputs, sets, mock(DesignReferenceSetVersionRepository.class),
                mock(DesignModelVersionRepository.class), new StyleProfileCatalog(),
                new PromptNormalizationService(new StyleProfileCatalog()), media, artifacts, mock(DesignConversationStore.class));

        assertThatThrownBy(() -> service.create(17, new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "idea", null, null), List.of(mock(org.springframework.web.multipart.MultipartFile.class)), "key"))
                .isInstanceOf(DesignProjectException.class);
        verify(projects, never()).save(any());
        verify(media, never()).validateImages(any());

        DesignProject prior = new DesignProject(); prior.setRequestFingerprint("0".repeat(64));
        when(projects.findByOwnerUserIdAndCreateIdempotencyKey(17, "same")).thenReturn(Optional.of(prior));
        assertThatThrownBy(() -> service.create(17, new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "different idea", null, null), List.of(), "same"))
                .isInstanceOf(DesignProjectException.class)
                .hasMessage("DESIGN_IDEMPOTENCY_CONFLICT");
    }
}
