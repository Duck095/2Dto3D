package com.exe.morphia3d.repository;

import com.exe.morphia3d.design.DesignPipelineJobStatus;
import com.exe.morphia3d.design.DesignProjectStatus;
import com.exe.morphia3d.design.DesignStage;
import com.exe.morphia3d.entity.DesignConversationState;
import com.exe.morphia3d.entity.DesignPipelineJob;
import com.exe.morphia3d.entity.DesignProject;
import com.exe.morphia3d.entity.DesignReferenceSet;
import com.exe.morphia3d.entity.DesignReferenceSetVersion;
import com.exe.morphia3d.design.DesignVersionStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class DesignProjectHistoryVisibilityPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("design_project_history_test")
            .withUsername("design_project_history_test")
            .withPassword("design_project_history_test_only");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @Autowired
    private DesignProjectRepository projects;

    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void includesOwnerProjectWithCompletedReferenceJobAndUnsavedConversationRevision() {
        UUID projectId = UUID.randomUUID();
        UUID referenceVersionId = UUID.randomUUID();

        DesignProject project = new DesignProject();
        project.setId(projectId);
        project.setOwnerUserId(1);
        project.setProductType("figure");
        project.setStyleId("chibi-collectible");
        project.setInputMode("text");
        project.setOriginalIdea("TEST reference review project");
        project.setNormalizedPrompt("TEST reference review project");
        project.setPromptProfileVersion("v2");
        project.setStatus(DesignProjectStatus.REFERENCES_REVIEW);
        project.setCreateIdempotencyKey("history-visibility-test");
        project.setRequestFingerprint("a".repeat(64));
        entityManager.persist(project);

        UUID referenceSetId = UUID.randomUUID();
        DesignReferenceSet referenceSet = new DesignReferenceSet();
        referenceSet.setId(referenceSetId);
        referenceSet.setProjectId(projectId);
        referenceSet.setOwnerUserId(1);
        entityManager.persist(referenceSet);

        DesignReferenceSetVersion referenceVersion = new DesignReferenceSetVersion();
        referenceVersion.setId(referenceVersionId);
        referenceVersion.setReferenceSetId(referenceSetId);
        referenceVersion.setProjectId(projectId);
        referenceVersion.setConversationRevisionId(UUID.randomUUID());
        referenceVersion.setOwnerUserId(1);
        referenceVersion.setVersionNumber(1);
        referenceVersion.setStatus(DesignVersionStatus.READY_FOR_REVIEW);
        referenceVersion.setNormalizedPrompt("TEST reference review project");
        referenceVersion.setPromptProfileVersion("v2");
        entityManager.persist(referenceVersion);

        DesignConversationState conversation = new DesignConversationState();
        conversation.setProjectId(projectId);
        conversation.setOwnerUserId(1);
        conversation.setRevision(1);
        conversation.setWorkingRevision(1);
        conversation.setSavedRevision(null);
        entityManager.persist(conversation);

        DesignPipelineJob referenceJob = new DesignPipelineJob();
        referenceJob.setId(UUID.randomUUID());
        referenceJob.setProjectId(projectId);
        referenceJob.setConversationRevisionId(UUID.randomUUID());
        referenceJob.setOwnerUserId(1);
        referenceJob.setStage(DesignStage.REFERENCE_IMAGE);
        referenceJob.setStatus(DesignPipelineJobStatus.COMPLETED);
        referenceJob.setReferenceVersionId(referenceVersionId);
        referenceJob.setIdempotencyKey("history-visibility-reference-job");
        referenceJob.setRequestFingerprint("b".repeat(64));
        referenceJob.setAttemptCount(1);
        entityManager.persist(referenceJob);
        entityManager.flush();

        Page<DesignProject> history = projects.findByOwnerUserId(1, PageRequest.of(0, 20,
                Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"))));

        assertThat(history.getContent()).extracting(DesignProject::getId).contains(projectId);
    }
}
