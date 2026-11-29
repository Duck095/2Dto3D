package com.exe.morphia3d.repository;

import com.exe.morphia3d.design.*;
import com.exe.morphia3d.entity.DesignPipelineJob;
import com.exe.morphia3d.entity.DesignReferenceImageVersion;
import com.exe.morphia3d.entity.DesignReferenceSetView;
import com.exe.morphia3d.service.MediaUploadProperties;
import com.exe.morphia3d.service.MediaValidationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=none", "spring.flyway.enabled=false"})
@EnableConfigurationProperties({DesignProviderProperties.class, DesignAdvancedOperationProperties.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@Import({DesignPipelineCommandService.class, DesignUsageReservationService.class, DesignUsageLimits.class,
        DesignImageValidator.class, MediaUploadProperties.class, DesignProjectService.class, DesignConversationStore.class,
        StyleProfileCatalog.class, PromptNormalizationService.class, MediaValidationService.class, UnconfiguredDesignArtifactStore.class,
        DesignPipelineStatusService.class, DesignModelOperationService.class, AiProviderOperationalStateService.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DesignPipelineReferenceWorkerPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("design_reference_worker_test")
            .withUsername("design_reference_worker_test")
            .withPassword("design_reference_worker_test_only");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry properties) {
        POSTGRES.start();
        DesignPipelineTestDatabaseSetup.migratePostgres16(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.flyway.enabled", () -> "false");
    }

    @Autowired private DesignPipelineCommandService commands;
    @Autowired private DesignProjectService conversations;
    @Autowired private DesignPipelineStatusService pipeline;
    @Autowired private DesignUsageLimits limits;
    @Autowired private DesignUsageReservationService usage;
    @Autowired private DesignImageValidator imageValidator;
    @Autowired private DesignPipelineJobRepository jobs;
    @Autowired private DesignProjectRepository projects;
    @Autowired private DesignReferenceSetVersionRepository referenceVersions;
    @Autowired private DesignConversationInputRepository inputs;
    @Autowired private DesignReferenceImageVersionRepository imageVersions;
    @Autowired private DesignReferenceSetViewRepository views;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void configureSmallTestQuota() {
        jdbc.update("DELETE FROM design_usage_reservations");
        jdbc.update("DELETE FROM design_pipeline_jobs");
        jdbc.update("DELETE FROM design_reference_approvals");
        jdbc.update("DELETE FROM design_model_approvals");
        jdbc.update("DELETE FROM design_reference_set_views");
        jdbc.update("DELETE FROM design_reference_image_versions");
        jdbc.update("DELETE FROM design_model_versions");
        jdbc.update("DELETE FROM design_reference_set_versions");
        jdbc.update("DELETE FROM design_reference_sets");
        jdbc.update("DELETE FROM design_conversation_states");
        jdbc.update("DELETE FROM design_conversation_inputs");
        jdbc.update("DELETE FROM design_conversation_revisions");
        jdbc.update("DELETE FROM design_projects");
        jdbc.update("DELETE FROM design_usage_budget_windows");
        jdbc.update("DELETE FROM users WHERE email LIKE 'reference-worker-%@example.invalid'");
        limits.setPerJobUnits(20);
        limits.setPerOwnerDailyUnits(100);
        limits.setGlobalDailyUnits(1_000);
        limits.setReferenceJobUnits(20);
        limits.setModelJobUnits(20);
    }

    @Test
    void pipelineStatusReportsProviderUnavailabilityWithoutClaimingOrReleasingTheQueuedJob() throws Exception {
        Seed seed = enqueueReferenceJob("provider-availability-status");

        DesignPipelineStatusResponse status = pipeline.getForOwner(seed.projectId(), seed.ownerId());

        assertThat(status.referenceProviderAvailable()).isFalse();
        assertThat(status.modelProviderAvailable()).isFalse();
        assertThat(status.jobs()).singleElement().satisfies(job -> {
            assertThat(job.status()).isEqualTo("PENDING");
            assertThat(job.attemptCount()).isZero();
        });
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?",
                String.class, seed.jobId())).isEqualTo("RESERVED");
    }

    @Test
    void pendingJobCreatesFourValidatedArtifactsAndCompletesExactlyOnce(@TempDir Path tempDir) throws Exception {
        Seed seed = enqueueReferenceJob("worker-success");
        TEST_ONLY_FakeReferenceImageProvider provider = new TEST_ONLY_FakeReferenceImageProvider();
        TEST_ONLY_FilesystemDesignArtifactStore artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        DesignPipelineWorker worker = worker(provider, artifacts);

        assertThat(worker.processOne()).isTrue();

        DesignPipelineJob completed = jobs.findById(seed.jobId()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(completed.getAttemptCount()).isEqualTo(1);
        assertThat(projects.findById(seed.projectId()).orElseThrow().getStatus()).isEqualTo(DesignProjectStatus.REFERENCES_REVIEW);
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.READY_FOR_REVIEW);
        assertThat(provider.invocationCount()).isEqualTo(1);
        assertThat(provider.lastRequestedSlots()).containsExactly(ReferenceViewSlot.FRONT, ReferenceViewSlot.LEFT,
                ReferenceViewSlot.RIGHT, ReferenceViewSlot.BACK);

        List<DesignReferenceSetView> savedViews = views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId());
        assertThat(savedViews).hasSize(4);
        assertThat(savedViews).extracting(DesignReferenceSetView::getViewSlot)
                .containsExactlyInAnyOrder("front", "left", "right", "back");
        assertThat(imageVersions.count()).isEqualTo(4);
        for (DesignReferenceSetView view : savedViews) {
            var image = imageVersions.findByIdAndOwnerUserId(view.getImageVersionId(), seed.ownerId()).orElseThrow();
            byte[] content = artifacts.read(seed.ownerId(), seed.projectId(), image.getArtifactKey());
            imageValidator.validate(content, image.getMimeType());
            assertThat(Files.exists(tempDir.resolve("owners").resolve(Integer.toString(seed.ownerId())).resolve("projects")
                    .resolve(seed.projectId().toString()).resolve(image.getArtifactKey().substring(image.getArtifactKey().lastIndexOf(':') + 1) + ".artifact"))).isTrue();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class, seed.jobId()))
                .isEqualTo("SETTLED");
        assertThat(jdbc.queryForObject("SELECT settled_units FROM design_usage_reservations WHERE job_id=?", Long.class, seed.jobId()))
                .isEqualTo(20L);
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT settled_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isEqualTo(20L);

        assertThat(worker.processOne()).isFalse();
        assertThat(provider.invocationCount()).isEqualTo(1);
        DesignPipelineJob completedAgain = jobs.findById(seed.jobId()).orElseThrow();
        assertThat(completedAgain.getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(imageVersions.count()).isEqualTo(4);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).hasSize(4);
        assertThat(regularFileCount(tempDir)).isEqualTo(4);
    }

    @Test
    void textV2InitialReferenceUsesIndependentViewsAndSettlesOneJobReservation(@TempDir Path tempDir) throws Exception {
        Seed seed = enqueueReferenceJob("front-master-v2");
        jdbc.update("UPDATE design_projects SET prompt_profile_version='v2' WHERE project_id=?", seed.projectId());
        jdbc.update("UPDATE design_conversation_revisions SET prompt_profile_version='v2' WHERE project_id=?", seed.projectId());
        var captured = new java.util.concurrent.atomic.AtomicReference<ReferenceImageProvider.ReferenceImageRequest>();
        TEST_ONLY_FakeReferenceImageProvider fake = new TEST_ONLY_FakeReferenceImageProvider();
        ReferenceImageProvider provider = request -> {
            captured.set(request);
            return fake.generate(request);
        };
        TEST_ONLY_FilesystemDesignArtifactStore artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);

        assertThat(worker(provider, artifacts).processOne()).isTrue();

        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().operation()).isEqualTo(ReferenceImageProvider.Operation.INITIAL_GENERATION);
        assertThat(captured.get().generationStrategy()).isEqualTo(ReferenceImageProvider.GenerationStrategy.INDEPENDENT_VIEWS);
        assertThat(captured.get().profileVersion()).isEqualTo("v2");
        assertThat(captured.get().designContext().inputMode()).isEqualTo("text");
        assertThat(captured.get().inputs()).isEmpty();
        assertThat(captured.get().sourceReferenceImages()).isEmpty();
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(imageVersions.count()).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM design_usage_reservations WHERE job_id=?",
                Integer.class, seed.jobId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?",
                String.class, seed.jobId())).isEqualTo("SETTLED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM design_conversation_revisions WHERE project_id=?",
                Integer.class, seed.projectId())).isEqualTo(1);
    }

    @Test
    void initialImageModeJobUsesTheGeneralReferenceQueueAndProducesCanonicalViews(@TempDir Path tempDir) throws Exception {
        TEST_ONLY_FilesystemDesignArtifactStore artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        Seed seed = enqueueReferenceJob("initial-image", artifacts, "image");
        TEST_ONLY_FakeReferenceImageProvider provider = new TEST_ONLY_FakeReferenceImageProvider();
        DesignPipelineWorker worker = worker(provider, artifacts);

        assertThat(worker.processOne()).isTrue();

        DesignPipelineJob completed = jobs.findById(seed.jobId()).orElseThrow();
        assertThat(completed.getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(provider.invocationCount()).isEqualTo(1);
        assertThat(provider.lastRequestedSlots()).containsExactly(ReferenceViewSlot.FRONT, ReferenceViewSlot.LEFT,
                ReferenceViewSlot.RIGHT, ReferenceViewSlot.BACK);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).hasSize(4);
        assertThat(jdbc.queryForObject("SELECT input_mode FROM design_conversation_revisions WHERE project_id=?",
                String.class, seed.projectId())).isEqualTo("image");
        assertThat(completed.getConversationRevisionId()).isNotNull();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM design_pipeline_jobs j JOIN design_conversation_revisions r
                  ON r.revision_id=j.conversation_revision_id AND r.project_id=j.project_id
                 AND r.owner_user_id=j.owner_user_id
                 WHERE j.job_id=? AND j.owner_user_id=? AND r.revision_no=1
                """, Integer.class, seed.jobId(), seed.ownerId())).isOne();
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId())).isPresent();
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId() + 100_000)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class,
                seed.jobId())).isEqualTo("SETTLED");
        assertThat(jdbc.queryForObject("SELECT settled_units FROM design_usage_reservations WHERE job_id=?", Long.class,
                seed.jobId())).isEqualTo(20L);
    }

    @Test
    void providerStoppedAfterClaimDefersWithoutSubmittingOrReleasingReservation(@TempDir Path tempDir) throws Exception {
        Seed seed = enqueueReferenceJob("provider-stopped-after-claim");
        TEST_ONLY_FakeReferenceImageProvider provider = new TEST_ONLY_FakeReferenceImageProvider();
        DesignPipelineWorker worker = worker(provider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir));
        AtomicBoolean dispatchEnabled = new AtomicBoolean(false);
        AtomicInteger gateChecks = new AtomicInteger();
        worker.setProviderDispatchGate((providerKey, capability) -> gateChecks.getAndIncrement() == 0 || dispatchEnabled.get());

        assertThat(worker.processOne()).isTrue();

        DesignPipelineJob deferred = jobs.findById(seed.jobId()).orElseThrow();
        assertThat(deferred.getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        assertThat(deferred.getSafeErrorCode()).isNull();
        assertThat(deferred.getLeaseUntil()).isNull();
        assertThat(deferred.getNextAttemptAt()).isAfter(Instant.now());
        assertThat(jdbc.queryForObject("SELECT status FROM design_projects WHERE project_id=?", String.class,
                seed.projectId())).isEqualTo("REFERENCES_QUEUED");
        assertThat(provider.invocationCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class,
                seed.jobId())).isEqualTo("RESERVED");
        assertThat(jdbc.queryForObject("SELECT settled_units FROM design_usage_reservations WHERE job_id=?", Long.class,
                seed.jobId())).isNull();

        dispatchEnabled.set(true);
        jdbc.update("UPDATE design_pipeline_jobs SET next_attempt_at=now() - interval '1 minute' WHERE job_id=?", seed.jobId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_pipeline_jobs WHERE job_id=? AND status='PENDING' AND next_attempt_at<=CURRENT_TIMESTAMP AND lease_until IS NULL",
                Integer.class, seed.jobId())).isOne();
        assertThat(worker.processOne()).as("gate checks=%s", gateChecks.get()).isTrue();
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(provider.invocationCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class,
                seed.jobId())).isEqualTo("SETTLED");
    }

    @Test
    void disabledReferenceProviderQueueHeadDoesNotBlockEnabledMeshyStage(@TempDir Path tempDir) throws Exception {
        Seed referenceJob = enqueueReferenceJob("disabled-gpt-queue-head");
        UUID modelVersionId = UUID.randomUUID();
        UUID modelJobId = UUID.randomUUID();
        jdbc.update("UPDATE design_projects SET status='MODEL_QUEUED' WHERE project_id=?", referenceJob.projectId());
        jdbc.update("""
                INSERT INTO design_model_versions(model_version_id,project_id,owner_user_id,reference_version_id,
                    version_number,status,revision_feedback)
                VALUES (?,?,?,?,1,'GENERATING','test queue selection')
                """, modelVersionId, referenceJob.projectId(), referenceJob.ownerId(), referenceJob.versionId());
        UUID revisionId = jobs.findById(referenceJob.jobId()).orElseThrow().getConversationRevisionId();
        jdbc.update("""
                INSERT INTO design_pipeline_jobs(job_id,project_id,owner_user_id,stage,status,reference_version_id,
                    model_version_id,conversation_revision_id,idempotency_key,request_fingerprint)
                VALUES (?,?,?,'MODEL_MESH','PENDING',?,?,?,?,?)
                """, modelJobId, referenceJob.projectId(), referenceJob.ownerId(), referenceJob.versionId(),
                modelVersionId, revisionId, "mesh-queue-selection", "b".repeat(64));
        jdbc.update("UPDATE design_pipeline_jobs SET safe_error_code='PROVIDER_SUBMISSION_STARTED' WHERE job_id=?", modelJobId);
        usage.reserve(modelJobId, referenceJob.ownerId(), 20);

        TEST_ONLY_FakeReferenceImageProvider provider = new TEST_ONLY_FakeReferenceImageProvider();
        DesignPipelineWorker worker = worker(provider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir));
        worker.setProviderDispatchGate((providerKey, capability) -> providerKey == AiProviderKey.MESHY);

        assertThat(worker.processOne()).isTrue();

        DesignPipelineJob selectedMeshyJob = jobs.findById(modelJobId).orElseThrow();
        assertThat(selectedMeshyJob.getAttemptCount()).isEqualTo(1);
        assertThat(selectedMeshyJob.getSafeErrorCode()).isEqualTo("PROVIDER_OUTCOME_UNKNOWN");
        assertThat(jobs.findById(referenceJob.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        assertThat(jobs.findById(referenceJob.jobId()).orElseThrow().getAttemptCount()).isZero();
        assertThat(provider.invocationCount()).isZero();
    }

    @Test
    void separateWorkersObserveSharedProviderStopWithoutStaleProcessState(@TempDir Path tempDir) throws Exception {
        Seed first = enqueueReferenceJob("shared-provider-state-first");
        Seed second = enqueueReferenceJob("shared-provider-state-second");
        jdbc.update("UPDATE ai_provider_operational_state SET dispatch_enabled=TRUE, emergency_stopped=FALSE "
                + "WHERE provider_key='GPT_IMAGE'");
        TEST_ONLY_FakeReferenceImageProvider firstProvider = new TEST_ONLY_FakeReferenceImageProvider();
        TEST_ONLY_FakeReferenceImageProvider secondProvider = new TEST_ONLY_FakeReferenceImageProvider();
        DesignProviderProperties enabled = enabledGptSettings();
        DesignWorkerProperties standard = new DesignWorkerProperties();
        DesignPipelineWorker firstWorker = worker(firstProvider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir),
                transactionManager, enabled, standard);
        DesignPipelineWorker secondWorker = worker(secondProvider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir),
                transactionManager, enabled, standard);
        firstWorker.setProviderDispatchGate(new AiProviderOperationalStateService(jdbc));
        secondWorker.setProviderDispatchGate(new AiProviderOperationalStateService(jdbc));

        assertThat(firstWorker.processOne()).isTrue();
        jdbc.update("UPDATE ai_provider_operational_state SET dispatch_enabled=FALSE, emergency_stopped=TRUE "
                + "WHERE provider_key='GPT_IMAGE'");
        assertThat(secondWorker.processOne()).isFalse();

        assertThat(jobs.findById(first.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(jobs.findById(second.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        assertThat(firstProvider.invocationCount()).isEqualTo(1);
        assertThat(secondProvider.invocationCount()).isZero();
    }

    @Test
    void ordinaryReferenceQueueProcessesTextWithoutJobSpecificAuthorization(@TempDir Path tempDir) throws Exception {
        Seed first = enqueueReferenceJob("ordinary-text-first");
        Seed second = enqueueReferenceJob("ordinary-text-second");
        var provider = new TEST_ONLY_FakeReferenceImageProvider();
        DesignProviderProperties providerSettings = enabledGptSettings();
        DesignPipelineWorker ordinary = worker(provider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir),
                transactionManager, providerSettings, new DesignWorkerProperties());

        assertThat(ordinary.processOne()).isTrue();
        assertThat(jobs.findById(first.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(jobs.findById(second.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        assertThat(provider.invocationCount()).isEqualTo(1);
        assertThat(ordinary.processOne()).isTrue();
        assertThat(jobs.findById(second.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(provider.invocationCount()).isEqualTo(2);
    }

    @Test
    void unknownSubmissionRemainsNonRedispatchableAfterLeaseExpiry(@TempDir Path tempDir) throws Exception {
        Seed authorized = enqueueReferenceJob("live-unknown-restart");
        AtomicInteger calls = new AtomicInteger();
        ReferenceImageProvider provider = request -> {
            calls.incrementAndGet();
            throw new DesignProviderCallException("GPT_IMAGE_OUTCOME_UNKNOWN",
                    DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
        };
        var dispatch = new DesignWorkerProperties();
        var artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);

        assertThat(worker(provider, artifacts, transactionManager, enabledGptSettings(), dispatch).processOne()).isTrue();
        DesignPipelineJob unknown = jobs.findById(authorized.jobId()).orElseThrow();
        assertThat(unknown.getSafeErrorCode()).isEqualTo("GPT_IMAGE_OUTCOME_UNKNOWN");
        assertThat(jdbc.update("UPDATE design_pipeline_jobs SET lease_until=? WHERE job_id=?",
                Timestamp.from(Instant.now().minusSeconds(1)), authorized.jobId())).isEqualTo(1);

        assertThat(worker(provider, artifacts, transactionManager, enabledGptSettings(), dispatch).processOne()).isTrue();
        DesignPipelineJob recovered = jobs.findById(authorized.jobId()).orElseThrow();
        assertThat(recovered.getSafeErrorCode()).isEqualTo("PROVIDER_OUTCOME_UNKNOWN");
        assertThat(recovered.getAttemptCount()).isEqualTo(2);
        assertThat(calls).hasValue(1);
    }

    @Test
    void expiredClaimCannotBeOverwrittenByStaleWorker(@TempDir Path tempDir) throws Exception {
        Seed authorized = enqueueReferenceJob("live-stale-claim");
        var fake = new TEST_ONLY_FakeReferenceImageProvider();
        CountDownLatch providerEntered = new CountDownLatch(1);
        CountDownLatch releaseProvider = new CountDownLatch(1);
        ReferenceImageProvider delayed = request -> {
            providerEntered.countDown();
            try {
                if (!releaseProvider.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test provider wait timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("test provider interrupted", interrupted);
            }
            return fake.generate(request);
        };
        var dispatch = new DesignWorkerProperties();
        var artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        DesignPipelineWorker first = worker(delayed, artifacts, transactionManager, enabledGptSettings(), dispatch);
        DesignPipelineWorker recovery = worker(delayed, artifacts, transactionManager, enabledGptSettings(), dispatch);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> firstRun = executor.submit(first::processOne);
            assertThat(providerEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(jdbc.update("UPDATE design_pipeline_jobs SET lease_until=? WHERE job_id=?",
                    Timestamp.from(Instant.now().minusSeconds(1)), authorized.jobId())).isEqualTo(1);

            assertThat(recovery.processOne()).isTrue();
            releaseProvider.countDown();
            assertThat(firstRun.get(10, TimeUnit.SECONDS)).isTrue();

            DesignPipelineJob current = jobs.findById(authorized.jobId()).orElseThrow();
            assertThat(current.getAttemptCount()).isEqualTo(2);
            assertThat(current.getSafeErrorCode()).isEqualTo("PROVIDER_OUTCOME_UNKNOWN");
            assertThat(current.getStatus()).isEqualTo(DesignPipelineJobStatus.PROCESSING);
            assertThat(views.findByReferenceVersionIdAndOwnerUserId(authorized.versionId(), authorized.ownerId())).isEmpty();
            assertThat(fake.invocationCount()).isEqualTo(1);
        } finally {
            releaseProvider.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void incompleteProviderOutputNeverBecomesReadyForReview(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("incomplete-provider-output");
        var fake = new TEST_ONLY_FakeReferenceImageProvider();
        ReferenceImageProvider provider = request -> fake.generate(request).subList(0, 3);

        assertThat(worker(provider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir)).processOne()).isTrue();

        assertThat(fake.invocationCount()).isEqualTo(1);
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.FAILED);
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getSafeErrorCode()).isEqualTo("DESIGN_PROVIDER_OUTPUT_INVALID");
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.FAILED);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).isEmpty();
        assertThat(regularFileCount(tempDir)).isZero();
    }

    @Test
    void lostReferenceCompletionCommitAcknowledgementReadsBackCommittedFourViewSet(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("reference-commit-ack-lost");
        var fake = new TEST_ONLY_FakeReferenceImageProvider();
        var manager = new TEST_ONLY_CommitAcknowledgementFailureTransactionManager(transactionManager, 3);

        assertThat(worker(fake, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir), manager).processOne()).isTrue();

        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.READY_FOR_REVIEW);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).hasSize(4);
        assertThat(regularFileCount(tempDir)).isEqualTo(4);
    }

    @Test
    void queuedReferencesUseTheAcceptedPromptAndOrderedInputsAfterAnotherEditAndDiscard(@TempDir Path tempDir) throws Exception {
        var artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        var seed = enqueueReferenceJob("pinned", artifacts);
        UUID source = jdbc.queryForObject("SELECT revision_id FROM design_conversation_revisions WHERE project_id=? AND revision_no=1",
                UUID.class, seed.projectId());
        var later = conversations.update(seed.projectId(), seed.ownerId(), new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "newer prompt", null, null, false, 1, null), List.of(), "later-draft");
        var discarded = conversations.discard(seed.projectId(), seed.ownerId(), later.revision());
        assertThat(discarded.workingRevision()).isNull();
        assertThat(discarded.activeWork()).isTrue();
        assertThat(discarded.historyVisible()).isTrue();
        assertThat(conversations.history(seed.ownerId(), 0, 10).content())
                .extracting(DesignProjectSummaryResponse::projectId).containsExactly(seed.projectId());
        assertThat(pipeline.getForOwner(seed.projectId(), seed.ownerId()).jobs())
                .singleElement().satisfies(j -> assertThat(j.conversationRevisionId()).isEqualTo(source));
        assertThatThrownBy(() ->
                commands.enqueueReferences(seed.ownerId(), seed.projectId(), "stale", null, null, 1))
                .isInstanceOfSatisfying(DesignProjectException.class, e -> assertThat(e.getCode()).isEqualTo("DESIGN_REVISION_CONFLICT"));
        assertThatThrownBy(() ->
                commands.enqueueReferences(seed.ownerId(), seed.projectId(), "reference-pinned", null, null, discarded.revision()))
                .isInstanceOfSatisfying(DesignProjectException.class, e -> assertThat(e.getCode()).isEqualTo("DESIGN_IDEMPOTENCY_CONFLICT"));
        var replay = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "reference-pinned", null, null, 1);
        assertThat(replay.jobId()).isEqualTo(seed.jobId());
        assertThat(jobs.count()).isOne();
        var provider = new TEST_ONLY_FakeReferenceImageProvider();
        assertThat(worker(request -> {
            assertThat(request.normalizedPrompt()).isEqualTo("accepted reference prompt");
            assertThat(request.inputs()).extracting(i -> i.content()[0]).containsExactly((byte) 3, (byte) 7);
            return provider.generate(request);
        }, artifacts).processOne()).isTrue();
        assertThat(jdbc.queryForObject("SELECT conversation_revision_id FROM design_pipeline_jobs WHERE job_id=?",
                UUID.class, seed.jobId())).isEqualTo(source);
        assertThat(jdbc.queryForObject("SELECT conversation_revision_id FROM design_reference_set_versions WHERE reference_version_id=?",
                UUID.class, seed.versionId())).isEqualTo(source);
    }

    @Test
    void referenceEditsUseSelectedHistoricalFourViewSnapshotAndCreateFourNewOutputs(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("edited-slot");
        var fake = new TEST_ONLY_FakeReferenceImageProvider();
        List<ReferenceImageProvider.ReferenceImageRequest> requests = new java.util.ArrayList<>();
        ReferenceImageProvider provider = request -> {
            requests.add(request);
            return fake.generate(request);
        };
        var referenceWorker = worker(provider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir));
        assertThat(referenceWorker.processOne()).isTrue();
        UUID sourceRevision = referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow()
                .getConversationRevisionId();
        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                ApprovalDecision.APPROVED, null, "approve-v1");
        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), seed.projectId(), "blank-edit", null,
                seed.versionId(), "   ", null))
                .isInstanceOfSatisfying(DesignProjectException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DESIGN_REVISION_FEEDBACK_REQUIRED"));

        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), seed.projectId(), "single-view",
                "front", null, null, 1))
                .isInstanceOfSatisfying(DesignProjectException.class, e -> assertThat(e.getCode()).isEqualTo("DESIGN_SINGLE_VIEW_UNSUPPORTED"));
        assertThat(jobs.count()).isOne();
        assertThat(referenceVersions.count()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isOne();
        assertThat(jdbc.queryForList("SELECT reserved_units FROM design_usage_budget_windows", Long.class))
                .containsExactlyInAnyOrder(0L, 0L);

        var second = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "edit-v2", null,
                seed.versionId(), "make the accessory smaller", null);
        assertThat(commands.enqueueReferences(seed.ownerId(), seed.projectId(), "edit-v2", null,
                seed.versionId(), "make the accessory smaller", null).jobId()).isEqualTo(second.jobId());
        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), seed.projectId(), "edit-v2", null,
                seed.versionId(), "different feedback", null))
                .isInstanceOfSatisfying(DesignProjectException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DESIGN_IDEMPOTENCY_CONFLICT"));
        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), seed.projectId(), "edit-v2", null,
                second.versionId(), "make the accessory smaller", null))
                .isInstanceOfSatisfying(DesignProjectException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DESIGN_IDEMPOTENCY_CONFLICT"));
        assertThat(referenceWorker.processOne()).isTrue();
        assertThat(requests).hasSize(2);
        var editV2Request = requests.get(1);
        assertThat(editV2Request.operation()).isEqualTo(ReferenceImageProvider.Operation.REFERENCE_SET_EDITING);
        assertThat(editV2Request.sourceReferenceVersionId()).isEqualTo(seed.versionId());
        assertThat(editV2Request.revisionFeedback()).isEqualTo("make the accessory smaller");
        assertThat(editV2Request.designContext().sourceRevisionId()).isEqualTo(sourceRevision.toString());
        assertThat(editV2Request.sourceReferenceImages()).extracting(ReferenceImageProvider.InputArtifact::artifactKey)
                .containsExactlyElementsOf(sourceArtifactKeys(seed.versionId(), seed.ownerId()));
        assertThat(editV2Request.slots()).containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
        commands.approveReferences(seed.ownerId(), seed.projectId(), second.versionId(),
                ApprovalDecision.APPROVED, null, "approve-v2");

        var third = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "edit-v1-again", null,
                seed.versionId(), "change only the color", null);
        assertThat(referenceWorker.processOne()).isTrue();
        var oldBranchRequest = requests.get(2);
        assertThat(oldBranchRequest.sourceReferenceVersionId()).isEqualTo(seed.versionId());
        assertThat(oldBranchRequest.designContext().acceptedRevisionFeedback()).isEmpty();
        assertThat(oldBranchRequest.sourceReferenceImages()).extracting(ReferenceImageProvider.InputArtifact::artifactKey)
                .containsExactlyElementsOf(sourceArtifactKeys(seed.versionId(), seed.ownerId()));

        assertThat(referenceVersions.findByIdAndOwnerUserId(third.versionId(), seed.ownerId()).orElseThrow().getParentVersionId())
                .isEqualTo(seed.versionId());
        assertThat(referenceVersions.findByIdAndOwnerUserId(second.versionId(), seed.ownerId()).orElseThrow().getParentVersionId())
                .isEqualTo(seed.versionId());
        assertThat(referenceVersions.findByIdAndOwnerUserId(third.versionId(), seed.ownerId()).orElseThrow().getVersionNumber())
                .isEqualTo(3);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(third.versionId(), seed.ownerId())).hasSize(4);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(third.versionId(), seed.ownerId()))
                .extracting(DesignReferenceSetView::getImageVersionId)
                .doesNotContainAnyElementsOf(imageVersionIds(seed.versionId(), seed.ownerId()));
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(third.versionId(), seed.ownerId()))
                .extracting(DesignReferenceSetView::getImageVersionId)
                .doesNotContainAnyElementsOf(imageVersionIds(second.versionId(), seed.ownerId()));
        assertThat(imageArtifactKeys(third.versionId(), seed.ownerId()))
                .doesNotContainAnyElementsOf(sourceArtifactKeys(seed.versionId(), seed.ownerId()))
                .doesNotContainAnyElementsOf(sourceArtifactKeys(second.versionId(), seed.ownerId()));
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.APPROVED);
        assertThat(imageVersions.count()).isEqualTo(12);
    }

    @Test
    void historicalSourceEditRejectsStaleWorkingRevisionAndPinsSelectedSource(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("historical-stale-token");
        assertThat(worker(new TEST_ONLY_FakeReferenceImageProvider(),
                new TEST_ONLY_FilesystemDesignArtifactStore(tempDir)).processOne()).isTrue();
        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                ApprovalDecision.APPROVED, null, "approve-historical-stale-token");
        var draft = conversations.update(seed.projectId(), seed.ownerId(), new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "new working draft", null, null, false, 1, null), List.of(), "new-working-draft");

        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), seed.projectId(), "stale-historical-edit", null,
                seed.versionId(), "revise old source", 1))
                .isInstanceOfSatisfying(DesignProjectException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DESIGN_REVISION_CONFLICT"));
        assertThat(jobs.count()).isOne();

        var accepted = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "current-historical-edit", null,
                seed.versionId(), "revise old source", draft.revision());
        assertThat(referenceVersions.findByIdAndOwnerUserId(accepted.versionId(), seed.ownerId()).orElseThrow()
                .getConversationRevisionId()).isEqualTo(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId())
                .orElseThrow().getConversationRevisionId());
        assertThat(jobs.findById(accepted.jobId()).orElseThrow().getConversationRevisionId())
                .isEqualTo(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow()
                        .getConversationRevisionId());
    }

    @Test
    void historicalSingleViewJobIsHeldWithoutProviderDispatchOrProjectStateAdvance(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("legacy-slot");
        jdbc.update("UPDATE design_pipeline_jobs SET requested_view_slot='left' WHERE job_id=?", seed.jobId());
        var provider = new TEST_ONLY_FakeReferenceImageProvider();

        assertThat(worker(provider, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir)).processOne()).isTrue();

        DesignPipelineJob held = jobs.findById(seed.jobId()).orElseThrow();
        assertThat(held.getSafeErrorCode()).isEqualTo("LEGACY_SINGLE_VIEW_JOB_HELD");
        assertThat(held.getStatus()).isEqualTo(DesignPipelineJobStatus.PROCESSING);
        assertThat(held.getLeaseUntil()).isAfter(Instant.now().plus(Duration.ofDays(3000)));
        assertThat(provider.invocationCount()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM design_projects WHERE project_id=?", String.class, seed.projectId()))
                .isEqualTo(DesignProjectStatus.REFERENCES_QUEUED.name());
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isEqualTo(20L);
    }

    @Test
    void corruptSelectedSourceChecksumFailsBeforeProviderAndPreservesApprovedSource(@TempDir Path tempDir) throws Exception {
        var artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        var seed = enqueueReferenceJob("bad-source-checksum");
        var initialProvider = new TEST_ONLY_FakeReferenceImageProvider();
        worker(initialProvider, artifacts).processOne();
        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                ApprovalDecision.APPROVED, null, "approve-source");
        String sourceKey = sourceArtifactKeys(seed.versionId(), seed.ownerId()).get(0);
        Path artifactPath = tempDir.resolve("owners").resolve(Integer.toString(seed.ownerId())).resolve("projects")
                .resolve(seed.projectId().toString()).resolve(sourceKey.substring(sourceKey.lastIndexOf(':') + 1) + ".artifact");
        byte[] corrupt = Files.readAllBytes(artifactPath);
        corrupt[corrupt.length - 1] ^= 1;
        Files.write(artifactPath, corrupt);
        var edit = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "edit-corrupt-source", null,
                seed.versionId(), "keep the silhouette", null);
        var editingProvider = new TEST_ONLY_FakeReferenceImageProvider();

        worker(editingProvider, artifacts).processOne();

        assertThat(editingProvider.invocationCount()).isZero();
        assertThat(jobs.findById(edit.jobId()).orElseThrow().getSafeErrorCode())
                .isEqualTo("DESIGN_ARTIFACT_INTEGRITY_FAILED");
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.APPROVED);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).hasSize(4);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(edit.versionId(), seed.ownerId())).isEmpty();
    }

    @Test
    void failedReferenceEditPreservesApprovedSourceImagesAndArtifacts(@TempDir Path tempDir) throws Exception {
        var artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        var seed = enqueueReferenceJob("failed-reference-edit");
        var initialProvider = new TEST_ONLY_FakeReferenceImageProvider();
        assertThat(worker(initialProvider, artifacts).processOne()).isTrue();
        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                ApprovalDecision.APPROVED, null, "approve-source-before-failure");
        List<DesignReferenceSetView> sourceViews = views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId());
        Map<String, UUID> sourceImageIdsBySlot = sourceViews.stream().collect(java.util.stream.Collectors.toMap(
                DesignReferenceSetView::getViewSlot, DesignReferenceSetView::getImageVersionId));
        Map<UUID, byte[]> sourceBytes = new HashMap<>();
        Map<UUID, String> sourceKeys = new HashMap<>();
        for (DesignReferenceSetView view : sourceViews) {
            DesignReferenceImageVersion image = imageVersions.findByIdAndOwnerUserId(view.getImageVersionId(), seed.ownerId()).orElseThrow();
            sourceBytes.put(image.getId(), artifacts.read(seed.ownerId(), seed.projectId(), image.getArtifactKey()));
            sourceKeys.put(image.getId(), image.getArtifactKey());
        }
        long sourceFileCount = regularFileCount(tempDir);
        long imageVersionCount = imageVersions.count();

        var edit = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "failed-edit", null,
                seed.versionId(), "change just the accessory", null);
        var failingProvider = new TEST_ONLY_FakeReferenceImageProvider();
        failingProvider.setInvalidOutput(true);
        assertThat(worker(failingProvider, artifacts).processOne()).isTrue();

        assertThat(failingProvider.lastRequest().operation()).isEqualTo(ReferenceImageProvider.Operation.REFERENCE_SET_EDITING);
        assertThat(failingProvider.lastRequest().sourceReferenceVersionId()).isEqualTo(seed.versionId());
        assertThat(jobs.findById(edit.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.FAILED);
        assertThat(jobs.findById(edit.jobId()).orElseThrow().getSafeErrorCode()).isEqualTo("DESIGN_PROVIDER_OUTPUT_INVALID");
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.APPROVED);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId()).stream()
                .collect(java.util.stream.Collectors.toMap(DesignReferenceSetView::getViewSlot, DesignReferenceSetView::getImageVersionId)))
                .isEqualTo(sourceImageIdsBySlot);
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(edit.versionId(), seed.ownerId())).isEmpty();
        assertThat(referenceVersions.findByIdAndOwnerUserId(edit.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.FAILED);
        assertThat(imageVersions.count()).isEqualTo(imageVersionCount);
        assertThat(regularFileCount(tempDir)).isEqualTo(sourceFileCount);
        for (DesignReferenceSetView view : sourceViews) {
            DesignReferenceImageVersion image = imageVersions.findByIdAndOwnerUserId(view.getImageVersionId(), seed.ownerId()).orElseThrow();
            assertThat(image.getArtifactKey()).isEqualTo(sourceKeys.get(image.getId()));
            assertThat(artifacts.read(seed.ownerId(), seed.projectId(), image.getArtifactKey())).isEqualTo(sourceBytes.get(image.getId()));
        }
    }

    @Test
    void selectedReferenceVersionFromAnotherProjectIsRejectedWithoutReservation() throws Exception {
        var seed = enqueueReferenceJob("cross-project-source");
        var secondProject = conversations.create(seed.ownerId(), new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "separate project", null, null, true, null, null), List.of(), "second-project");

        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), secondProject.projectId(),
                "cross-project-edit", null, seed.versionId(), "adjust one feature", null))
                .isInstanceOfSatisfying(DesignProjectException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DESIGN_REFERENCE_VERSION_NOT_FOUND"));
        assertThat(jobs.findByOwnerUserIdAndStageAndIdempotencyKey(seed.ownerId(), DesignStage.REFERENCE_IMAGE,
                "cross-project-edit")).isEmpty();
        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId() + 1, seed.projectId(),
                "cross-owner-edit", null, seed.versionId(), "adjust one feature", null))
                .isInstanceOfSatisfying(DesignProjectException.class,
                        e -> assertThat(e.getCode()).isEqualTo("DESIGN_PROJECT_NOT_FOUND"));
        assertThat(jobs.findByOwnerUserIdAndStageAndIdempotencyKey(seed.ownerId() + 1, DesignStage.REFERENCE_IMAGE,
                "cross-owner-edit")).isEmpty();
        assertThat(jobs.count()).isOne();
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isEqualTo(20L);
    }

    private List<String> sourceArtifactKeys(UUID versionId, Integer ownerId) {
        Map<String, UUID> idsBySlot = views.findByReferenceVersionIdAndOwnerUserId(versionId, ownerId).stream()
                .collect(java.util.stream.Collectors.toMap(DesignReferenceSetView::getViewSlot, DesignReferenceSetView::getImageVersionId));
        return ReferenceViewSlot.canonicalOrder().stream().map(slot -> imageVersions.findByIdAndOwnerUserId(
                        idsBySlot.get(slot.apiValue()), ownerId).orElseThrow().getArtifactKey()).toList();
    }

    private List<UUID> imageVersionIds(UUID versionId, Integer ownerId) {
        return views.findByReferenceVersionIdAndOwnerUserId(versionId, ownerId).stream()
                .map(DesignReferenceSetView::getImageVersionId).toList();
    }

    private List<String> imageArtifactKeys(UUID versionId, Integer ownerId) {
        return views.findByReferenceVersionIdAndOwnerUserId(versionId, ownerId).stream()
                .map(view -> imageVersions.findByIdAndOwnerUserId(view.getImageVersionId(), ownerId).orElseThrow().getArtifactKey())
                .toList();
    }

    @Test
    void legacyWritersCannotCreateUnpinnedPipelineRows() throws Exception {
        var seed = enqueueReferenceJob("legacy-writer");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO design_pipeline_jobs
                    (job_id,project_id,owner_user_id,stage,status,reference_version_id,idempotency_key,request_fingerprint)
                SELECT gen_random_uuid(),project_id,owner_user_id,stage,'PENDING',reference_version_id,'old-writer',request_fingerprint
                  FROM design_pipeline_jobs WHERE job_id=?
                """, seed.jobId())).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("conversation_revision_id");
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO design_reference_set_versions
                    (reference_version_id,reference_set_id,project_id,owner_user_id,version_number,status,
                     normalized_prompt,prompt_profile_version)
                SELECT gen_random_uuid(),reference_set_id,project_id,owner_user_id,2,'GENERATING',normalized_prompt,prompt_profile_version
                  FROM design_reference_set_versions WHERE reference_version_id=?
                """, seed.versionId())).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("conversation_revision_id");
        assertThat(jobs.count()).isOne();
        assertThat(referenceVersions.count()).isOne();
    }

    @Test
    void legacyWorkerClaimsFailClosedAndCurrentWorkerCanResume(@TempDir Path tempDir) throws Exception {
        int owner = jdbc.queryForObject("""
                INSERT INTO users(name,email,password) VALUES ('worker fence','reference-worker-fence@example.invalid','test')
                RETURNING user_id
                """, Integer.class);
        var created = conversations.create(owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "creation prompt", null, null, true, null, null), List.of(), "create");
        var edited = conversations.update(created.projectId(), owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "edited prompt", null, null, false, created.revision(), null), List.of(), "edit");
        var accepted = commands.enqueueReferences(owner, created.projectId(), "generate", null, null, edited.revision());

        assertThatThrownBy(() -> jdbc.update("""
                UPDATE design_pipeline_jobs SET status='PROCESSING',attempt_count=attempt_count+1,
                    lease_until=CURRENT_TIMESTAMP + INTERVAL '1 minute'
                 WHERE job_id=?
                """, accepted.jobId())).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("design_pipeline_current_worker");
        var pending = jobs.findById(accepted.jobId()).orElseThrow();
        assertThat(pending.getAttemptCount()).isZero();
        assertThat(pending.getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        assertThat(commands.enqueueReferences(owner, created.projectId(), "generate", null, null, edited.revision()))
                .isEqualTo(accepted);

        var provider = new TEST_ONLY_FakeReferenceImageProvider();
        assertThat(worker(request -> {
            assertThat(request.normalizedPrompt()).contains("edited prompt");
            return provider.generate(request);
        }, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir)).processOne()).isTrue();
        assertThat(provider.invocationCount()).isOne();
        assertThat(jobs.findById(accepted.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isOne();
    }

    @Test
    void preMigrationReferenceFingerprintStillReplaysOnItsOriginalConversation(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("legacy");
        // Reconstruct the length-prefixed V14 command digest stored before the V26 backfill.
        jdbc.update("""
                UPDATE design_pipeline_jobs SET request_fingerprint=encode(sha256(
                    int4send(36) || convert_to(project_id::text,'UTF8') ||
                    int4send(25) || convert_to('accepted reference prompt','UTF8') ||
                    int4send(3) || convert_to('all','UTF8') || int4send(-1)), 'hex') WHERE job_id=?
                """, seed.jobId());
        conversations.update(seed.projectId(), seed.ownerId(), new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "new draft after cutover", null, null, false, 1, null),
                List.of(), "edit");
        var replay = commands.enqueueReferences(seed.ownerId(), seed.projectId(), "reference-legacy", null, null, null);
        assertThat(replay.jobId()).isEqualTo(seed.jobId());
        assertThat(replay.versionId()).isEqualTo(seed.versionId());
        assertThatThrownBy(() -> commands.enqueueReferences(seed.ownerId(), seed.projectId(), "reference-legacy",
                null, "changed feedback", null))
                .isInstanceOfSatisfying(DesignProjectException.class, e -> assertThat(e.getCode()).isEqualTo("DESIGN_IDEMPOTENCY_CONFLICT"));
        var provider = new TEST_ONLY_FakeReferenceImageProvider();
        assertThat(worker(request -> {
            assertThat(request.normalizedPrompt()).isEqualTo("accepted reference prompt");
            return provider.generate(request);
        }, new TEST_ONLY_FilesystemDesignArtifactStore(tempDir)).processOne()).isTrue();
        assertThat(provider.invocationCount()).isOne();
        assertThat(jobs.count()).isOne();
        assertThat(jdbc.queryForList("SELECT status FROM design_usage_reservations", String.class)).containsExactly("SETTLED");
    }

    @Test
    void concurrentRetriesPinRestoredWorkingRevisionUsingThePostDiscardToken() throws Exception {
        int owner = jdbc.queryForObject("""
                INSERT INTO users(name,email,password) VALUES ('retry','reference-worker-retry@example.invalid','test') RETURNING user_id
                """, Integer.class);
        var saved = conversations.create(owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "saved idea", null, null, true, null, null), List.of(), "create-saved");
        var projectId = saved.projectId();
        var edited = conversations.update(projectId, owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "temporary idea", null, null, false, saved.revision(), null), List.of(), "edit");
        var restored = conversations.discard(projectId, owner, edited.revision());
        assertThat(restored.revision()).isEqualTo(3);
        assertThat(restored.workingRevision()).isOne();

        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<DesignPipelineCommandService.CommandAccepted> enqueue = () -> {
            start.await();
            return commands.enqueueReferences(owner, projectId, "generate", null, null, restored.revision());
        };
        try {
            var first = pool.submit(enqueue);
            var second = pool.submit(enqueue);
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("""
                SELECT r.revision_no FROM design_pipeline_jobs j JOIN design_conversation_revisions r
                    ON r.revision_id=j.conversation_revision_id WHERE j.project_id=?
                """, Integer.class, projectId)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentEditAndEnqueueFollowProjectLockOrder(boolean editFirst) throws Exception {
        int owner = jdbc.queryForObject("""
                INSERT INTO users(name,email,password) VALUES ('race','reference-worker-race@example.invalid','test')
                RETURNING user_id
                """, Integer.class);
        var created = conversations.create(owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "initial idea", null, null, true, null, null), List.of(), "create");
        UUID projectId = created.projectId();
        var editRequest = new CreateDesignProjectRequest("figure", null, "chibi-collectible", "text",
                "replacement idea", null, null, false, created.revision(), null);
        var transactions = new TransactionTemplate(transactionManager);
        var contenderPid = new CompletableFuture<Integer>();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var waiting = transactions.execute(status -> {
                int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                projects.findLockedByIdAndOwner(projectId, owner).orElseThrow();
                var contender = executor.submit(() -> transactions.execute(contenderStatus -> {
                    contenderPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return editFirst
                            ? commands.enqueueReferences(owner, projectId, "race-generate", null, null, created.revision())
                            : conversations.update(projectId, owner, editRequest, List.of(), "edit");
                }));
                awaitProjectLock(holderPid, contenderPid.orTimeout(5, TimeUnit.SECONDS).join(), contender);
                if (editFirst) conversations.update(projectId, owner, editRequest, List.of(), "edit");
                else commands.enqueueReferences(owner, projectId, "race-generate", null, null, created.revision());
                return contender;
            });
            if (editFirst) {
                assertThatThrownBy(() -> waiting.get(10, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(DesignProjectException.class)
                        .satisfies(failure -> assertThat(((DesignProjectException) failure.getCause()).getCode())
                                .isEqualTo("DESIGN_REVISION_CONFLICT"));
            } else {
                waiting.get(10, TimeUnit.SECONDS);
                assertThat(jdbc.queryForObject("""
                        SELECT r.revision_no FROM design_pipeline_jobs j JOIN design_conversation_revisions r
                            ON r.revision_id=j.conversation_revision_id WHERE j.project_id=?
                        """, Integer.class, projectId)).isOne();
                assertThat(commands.enqueueReferences(owner, projectId, "race-generate", null, null, created.revision()).jobId())
                        .isEqualTo(jdbc.queryForObject("SELECT job_id FROM design_pipeline_jobs", UUID.class));
                assertThat(jdbc.queryForList("SELECT reserved_units FROM design_usage_budget_windows", Long.class))
                        .containsExactlyInAnyOrder(20L, 20L);
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(conversations.getForOwner(projectId, owner).workingRevision()).isEqualTo(2);
        int expectedJobs = editFirst ? 0 : 1;
        assertThat(jobs.count()).isEqualTo(expectedJobs);
        assertThat(referenceVersions.count()).isEqualTo(expectedJobs);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isEqualTo(expectedJobs);
        if (editFirst) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_budget_windows", Integer.class)).isZero();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentDiscardAndEnqueueKeepTheAcceptedRevisionAndReservation(boolean discardFirst) throws Exception {
        int owner = jdbc.queryForObject("""
                INSERT INTO users(name,email,password) VALUES ('discard-race','reference-worker-discard-race@example.invalid','test')
                RETURNING user_id
                """, Integer.class);
        var saved = conversations.create(owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "saved baseline", null, null, true, null, null), List.of(), "discard-race-create");
        var edited = conversations.update(saved.projectId(), owner, new CreateDesignProjectRequest("figure", null,
                "chibi-collectible", "text", "working revision", null, null, false, saved.revision(), null), List.of(), "discard-race-edit");
        var transactions = new TransactionTemplate(transactionManager);
        var contenderPid = new CompletableFuture<Integer>();
        var executor = Executors.newSingleThreadExecutor();
        Future<?> result;
        try {
            result = transactions.execute(status -> {
                int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                projects.findLockedByIdAndOwner(saved.projectId(), owner).orElseThrow();
                var contender = executor.submit(() -> transactions.execute(contenderStatus -> {
                    contenderPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    return discardFirst
                            ? commands.enqueueReferences(owner, saved.projectId(), "discard-race-enqueue", null, null, edited.revision())
                            : conversations.discard(saved.projectId(), owner, edited.revision());
                }));
                awaitProjectLock(holderPid, contenderPid.orTimeout(5, TimeUnit.SECONDS).join(), contender);
                if (discardFirst) conversations.discard(saved.projectId(), owner, edited.revision());
                else commands.enqueueReferences(owner, saved.projectId(), "discard-race-enqueue", null, null, edited.revision());
                return contender;
            });
        } finally {
            executor.shutdownNow();
        }
        if (discardFirst) {
            assertThatThrownBy(() -> ((Future<?>) result).get(10, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(DesignProjectException.class)
                    .satisfies(failure -> assertThat(((DesignProjectException) failure.getCause()).getCode())
                            .isEqualTo("DESIGN_REVISION_CONFLICT"));
            assertThat(jobs.count()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isZero();
        } else {
            ((Future<?>) result).get(10, TimeUnit.SECONDS);
            assertThat(jobs.count()).isOne();
            assertThat(jdbc.queryForObject("""
                    SELECT r.revision_no FROM design_pipeline_jobs j JOIN design_conversation_revisions r
                      ON r.revision_id=j.conversation_revision_id WHERE j.project_id=?
                    """, Integer.class, saved.projectId())).isEqualTo(2);
            var state = conversations.getForOwner(saved.projectId(), owner);
            assertThat(state.savedRevision()).isEqualTo(1);
            assertThat(state.workingRevision()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isOne();
        }
    }

    @Test
    void distinctConcurrentGenerationKeysCreateOnlyOneJobAndReservation() throws Exception {
        int owner = jdbc.queryForObject("""
                INSERT INTO users(name,email,password) VALUES ('distinct-race','reference-worker-distinct-race@example.invalid','test')
                RETURNING user_id
                """, Integer.class);
        var created = conversations.create(owner, new CreateDesignProjectRequest("figure", null, "chibi-collectible",
                "text", "initial idea", null, null, true, null, null), List.of(), "distinct-race-create");
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        Callable<String> first = () -> enqueueWithOutcome(start, owner, created.projectId(), created.revision(), "distinct-key-a");
        Callable<String> second = () -> enqueueWithOutcome(start, owner, created.projectId(), created.revision(), "distinct-key-b");
        try {
            var a = pool.submit(first);
            var b = pool.submit(second);
            start.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("ACCEPTED", "DESIGN_REFERENCE_SOURCE_REQUIRED");
        } finally {
            pool.shutdownNow();
        }
        assertThat(jobs.count()).isOne();
        assertThat(referenceVersions.count()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_usage_reservations", Integer.class)).isOne();
    }

    @Test
    void concurrentReferenceApprovalsSerializeAndCreateOneApproval(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("concurrent-reference-approval");
        assertThat(worker(new TEST_ONLY_FakeReferenceImageProvider(),
                new TEST_ONLY_FilesystemDesignArtifactStore(tempDir)).processOne()).isTrue();
        var transactions = new TransactionTemplate(transactionManager);
        var contenderPid = new CompletableFuture<Integer>();
        var executor = Executors.newSingleThreadExecutor();
        Future<String> waiting;
        try {
            waiting = transactions.execute(holder -> {
                int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                projects.findLockedByIdAndOwner(seed.projectId(), seed.ownerId()).orElseThrow();
                Future<String> contender = executor.submit(() -> {
                    try {
                        return transactions.execute(contenderTx -> {
                            contenderPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                                ApprovalDecision.APPROVED, null, "reference-approval-race-b");
                        return "APPROVED";
                        });
                    } catch (DesignProjectException conflict) {
                        return conflict.getCode();
                    }
                });
                awaitProjectLock(holderPid, contenderPid.orTimeout(5, TimeUnit.SECONDS).join(), contender);
                commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                        ApprovalDecision.APPROVED, null, "reference-approval-race-a");
                return contender;
            });
            assertThat(waiting.get(10, TimeUnit.SECONDS)).isEqualTo("DESIGN_APPROVAL_NOT_ALLOWED");
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM design_reference_approvals WHERE reference_version_id=?",
                Integer.class, seed.versionId())).isOne();
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.APPROVED);
    }

    @Test
    void workerClaimWaitsForProjectUpdateAndUsesItsPinnedRevision(@TempDir Path tempDir) throws Exception {
        var seed = enqueueReferenceJob("claim-vs-project-update");
        var artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        var provider = new TEST_ONLY_FakeReferenceImageProvider();
        var worker = worker(request -> {
            assertThat(request.normalizedPrompt()).isEqualTo("accepted reference prompt");
            return provider.generate(request);
        }, artifacts);
        var transactions = new TransactionTemplate(transactionManager);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<Boolean> claimed;
        try {
            claimed = transactions.execute(holder -> {
                int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                projects.findLockedByIdAndOwner(seed.projectId(), seed.ownerId()).orElseThrow();
                Future<Boolean> contender = executor.submit(worker::processOne);
                awaitWorkerProjectLock(holderPid, contender);
                conversations.update(seed.projectId(), seed.ownerId(), new CreateDesignProjectRequest("figure", null,
                        "chibi-collectible", "text", "newer project draft", null, null, false, 1, null), List.of(),
                        "claim-vs-update-draft");
                return contender;
            });
            assertThat(claimed.get(15, TimeUnit.SECONDS)).isTrue();
        } finally {
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT revision_no FROM design_conversation_revisions WHERE revision_id=("
                + "SELECT conversation_revision_id FROM design_pipeline_jobs WHERE job_id=?)", Integer.class, seed.jobId()))
                .isOne();
        assertThat(conversations.getForOwner(seed.projectId(), seed.ownerId()).workingRevision()).isEqualTo(2);
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(provider.invocationCount()).isOne();
    }

    @Test
    void partialProviderDispatchHoldsReservationAndRestartDoesNotRedispatch() throws Exception {
        Seed seed = enqueueReferenceJob("partial-provider-dispatch");
        var dispatchedPosts = new java.util.concurrent.atomic.AtomicInteger();
        ReferenceImageProvider partialDispatch = request -> {
            dispatchedPosts.incrementAndGet(); // the first view POST returned successfully
            dispatchedPosts.incrementAndGet(); // the second view POST was dispatched but its result was unknown
            throw new DesignProviderCallException("GPT_IMAGE_OUTCOME_UNKNOWN",
                    DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
        };
        var worker = worker(partialDispatch, new TEST_ONLY_FilesystemDesignArtifactStore(java.nio.file.Path.of(".mvn-target", "partial-dispatch")));

        assertThat(worker.processOne()).isTrue();

        assertThat(dispatchedPosts).hasValue(2);
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class, seed.jobId()))
                .isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isEqualTo(20L);
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.GENERATING);
        assertThat(imageVersions.count()).isZero();
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).isEmpty();
        assertThat(worker.processOne()).isFalse();
        assertThat(dispatchedPosts).hasValue(2);
    }

    @Test
    void preDispatchFailureSendsNoPostsAndReleasesReservation() throws Exception {
        Seed seed = enqueueReferenceJob("pre-dispatch-provider-failure");
        var outboundPosts = new java.util.concurrent.atomic.AtomicInteger();
        ReferenceImageProvider preDispatchFailure = request -> {
            assertThat(outboundPosts).hasValue(0);
            throw new DesignProviderCallException("GPT_IMAGE_INPUT_INVALID",
                    DesignProviderCallException.DispatchState.NOT_DISPATCHED);
        };
        var worker = worker(preDispatchFailure,
                new TEST_ONLY_FilesystemDesignArtifactStore(java.nio.file.Path.of(".mvn-target", "pre-dispatch-failure")));

        assertThat(worker.processOne()).isTrue();

        assertThat(outboundPosts).hasValue(0);
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.FAILED);
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class, seed.jobId()))
                .isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isZero();
        assertThat(imageVersions.count()).isZero();
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).isEmpty();
        assertThat(worker.processOne()).isFalse();
        assertThat(outboundPosts).hasValue(0);
    }

    @Test
    void artifactPersistenceFailureAfterProviderOutputDoesNotPublishPartialSetOrReleaseUnknownUsage() throws Exception {
        Seed seed = enqueueReferenceJob("artifact-persistence-failure");
        var provider = new TEST_ONLY_FakeReferenceImageProvider();
        DesignArtifactStore failingStore = new DesignArtifactStore() {
            @Override public DesignArtifactDescriptor put(Integer owner, UUID project, String mime, byte[] content)
                    throws java.io.IOException { throw new java.io.IOException("test-only artifact write failure"); }
            @Override public byte[] read(Integer owner, UUID project, String key) { throw new AssertionError("no input artifacts expected"); }
            @Override public void delete(Integer owner, UUID project, String key) { }
        };

        var worker = worker(provider, failingStore);
        assertThat(worker.processOne()).isTrue();

        assertThat(provider.invocationCount()).isOne();
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.FAILED);
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.FAILED);
        assertThat(imageVersions.count()).isZero();
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class, seed.jobId()))
                .isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isEqualTo(20L);
        assertThat(worker.processOne()).isFalse();
        assertThat(provider.invocationCount()).isOne();
    }

    private String enqueueWithOutcome(CountDownLatch start, int owner, UUID projectId, int revision, String key) throws Exception {
        start.await();
        try {
            commands.enqueueReferences(owner, projectId, key, null, null, revision);
            return "ACCEPTED";
        } catch (DesignProjectException conflict) {
            return conflict.getCode();
        }
    }

    private void awaitProjectLock(int holderPid, int contenderPid, Future<?> contender) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (jdbc.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, holderPid, contenderPid)) return;
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        } while (!contender.isDone() && System.nanoTime() < deadline);
        throw new AssertionError("The concurrent operation must wait for the transaction holding the project row lock");
    }

    private void awaitWorkerProjectLock(int holderPid, Future<?> worker) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            List<Integer> pids = jdbc.query("""
                    SELECT pid FROM pg_stat_activity
                     WHERE pid <> ? AND datname=current_database() AND ? = ANY(pg_blocking_pids(pid))
                     ORDER BY query_start DESC LIMIT 1
                    """, (result, row) -> result.getInt(1), holderPid, holderPid);
            if (!pids.isEmpty()) return;
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        } while (!worker.isDone() && System.nanoTime() < deadline);
        throw new AssertionError("Worker claim must reach and wait on the locked project row in PostgreSQL");
    }

    @Test
    void invalidProviderImageFailsJobWithoutPersistingSuccessfulReferenceSet(@TempDir Path tempDir) throws Exception {
        Seed seed = enqueueReferenceJob("worker-invalid");
        TEST_ONLY_FakeReferenceImageProvider provider = new TEST_ONLY_FakeReferenceImageProvider();
        provider.setInvalidOutput(true);
        TEST_ONLY_FilesystemDesignArtifactStore artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        DesignPipelineWorker worker = worker(provider, artifacts);

        assertThat(worker.processOne()).isTrue();

        assertThat(jobs.findById(seed.jobId()).orElseThrow().getStatus()).isEqualTo(DesignPipelineJobStatus.FAILED);
        assertThat(jobs.findById(seed.jobId()).orElseThrow().getSafeErrorCode()).isEqualTo("DESIGN_PROVIDER_OUTPUT_INVALID");
        assertThat(projects.findById(seed.projectId()).orElseThrow().getStatus()).isEqualTo(DesignProjectStatus.FAILED);
        assertThat(referenceVersions.findByIdAndOwnerUserId(seed.versionId(), seed.ownerId()).orElseThrow().getStatus())
                .isEqualTo(DesignVersionStatus.FAILED);
        assertThat(provider.invocationCount()).isEqualTo(1);
        assertThat(imageVersions.count()).isZero();
        assertThat(views.findByReferenceVersionIdAndOwnerUserId(seed.versionId(), seed.ownerId())).isEmpty();
        assertThat(regularFileCount(tempDir)).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM design_usage_reservations WHERE job_id=?", String.class, seed.jobId()))
                .isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT reserved_units FROM design_usage_budget_windows WHERE scope_key='GLOBAL'", Long.class))
                .isEqualTo(20L);
        assertThat(worker.processOne()).isFalse();
        assertThat(provider.invocationCount()).isEqualTo(1);
    }

    @Test
    void persistedChangesRequestedApprovalAdvancesHistoryOrderButReplayDoesNot(@TempDir Path tempDir) throws Exception {
        Seed seed = enqueueReferenceJob("history-feedback");
        jdbc.update("UPDATE design_conversation_states SET saved_revision=1 WHERE project_id=?", seed.projectId());
        TEST_ONLY_FilesystemDesignArtifactStore artifacts = new TEST_ONLY_FilesystemDesignArtifactStore(tempDir);
        DesignPipelineWorker worker = worker(new TEST_ONLY_FakeReferenceImageProvider(), artifacts);
        assertThat(worker.processOne()).isTrue();

        UUID olderProjectId = UUID.randomUUID();
        jdbc.update("INSERT INTO design_projects(project_id,owner_user_id,product_type,style_id,input_mode,normalized_prompt,"
                        + "prompt_profile_version,status,create_idempotency_key,request_fingerprint) "
                        + "VALUES (?,?,'figure','test','text','older project','v1','DRAFT',?,?)",
                olderProjectId, seed.ownerId(), "older-project-" + olderProjectId, "c".repeat(64));
        Instant baseline = Instant.parse("2020-01-01T00:00:00Z");
        jdbc.update("UPDATE design_projects SET updated_at=? WHERE project_id=?", Timestamp.from(baseline), seed.projectId());
        jdbc.update("UPDATE design_projects SET updated_at=? WHERE project_id=?",
                Timestamp.from(baseline.minusSeconds(1)), olderProjectId);

        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                ApprovalDecision.CHANGES_REQUESTED, "adjust the front view", "history-feedback-key");

        Instant afterApproval = jdbc.queryForObject("SELECT updated_at FROM design_projects WHERE project_id=?",
                Timestamp.class, seed.projectId()).toInstant();
        assertThat(afterApproval).isAfter(baseline);
        assertThat(projects.findById(seed.projectId()).orElseThrow().getStatus()).isEqualTo(DesignProjectStatus.REFERENCES_REVIEW);
        assertThat(projects.findByOwnerUserId(seed.ownerId(), PageRequest.of(0, 10,
                Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id")))).getContent())
                .extracting(project -> project.getId()).startsWith(seed.projectId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM design_reference_approvals WHERE reference_version_id=?",
                Integer.class, seed.versionId())).isEqualTo(1);

        commands.approveReferences(seed.ownerId(), seed.projectId(), seed.versionId(),
                ApprovalDecision.CHANGES_REQUESTED, "adjust the front view", "history-feedback-key");

        Instant afterReplay = jdbc.queryForObject("SELECT updated_at FROM design_projects WHERE project_id=?",
                Timestamp.class, seed.projectId()).toInstant();
        assertThat(afterReplay).isEqualTo(afterApproval);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM design_reference_approvals WHERE reference_version_id=?",
                Integer.class, seed.versionId())).isEqualTo(1);
    }

    private Seed enqueueReferenceJob(String suffix) throws Exception {
        return enqueueReferenceJob(suffix, null, "text");
    }

    private Seed enqueueReferenceJob(String suffix, TEST_ONLY_FilesystemDesignArtifactStore artifacts) throws Exception {
        return enqueueReferenceJob(suffix, artifacts, artifacts == null ? "text" : "multi");
    }

    private Seed enqueueReferenceJob(String suffix, TEST_ONLY_FilesystemDesignArtifactStore artifacts, String inputMode) throws Exception {
        int ownerId = jdbc.queryForObject("INSERT INTO users(name,email,password) VALUES (?,?,?) RETURNING user_id",
                Integer.class, "Reference worker test", "reference-worker-" + suffix + "@example.invalid", "test-only");
        UUID projectId = UUID.randomUUID();
        UUID setId = UUID.randomUUID();
        jdbc.update("INSERT INTO design_projects(project_id,owner_user_id,product_type,style_id,input_mode,normalized_prompt,prompt_profile_version,status,create_idempotency_key,request_fingerprint) VALUES (?,?, 'figure','test',?,'small test design','v1','DRAFT',?,?)",
                projectId, ownerId, inputMode, "project-" + suffix, "a".repeat(64));
        UUID revisionId = DesignPipelineTestDatabaseSetup.insertRevision(jdbc, projectId, ownerId, 1, "accepted reference prompt",
                inputMode);
        if (artifacts != null) {
            List<Integer> orders = "image".equals(inputMode) ? List.of(0) : List.of(1, 0);
            for (int order : orders) {
                byte[] content = "image".equals(inputMode) ? tinyPng() : new byte[] {(byte) (order == 0 ? 3 : 7)};
                var input = artifacts.put(ownerId, projectId, "image/png", content);
                jdbc.update("""
                        INSERT INTO design_conversation_inputs
                            (input_id,project_id,owner_user_id,revision_id,input_order,artifact_key,mime_type,byte_size,sha256)
                        VALUES (gen_random_uuid(),?,?,?,?,?,'image/png',?,?)
                        """, projectId, ownerId, revisionId, order, input.artifactKey(), content.length, input.sha256());
            }
        }
        jdbc.update("INSERT INTO design_conversation_states(project_id,owner_user_id,revision,working_revision) VALUES (?,?,1,1)",
                projectId, ownerId);
        jdbc.update("INSERT INTO design_reference_sets(reference_set_id,project_id,owner_user_id) VALUES (?,?,?)", setId, projectId, ownerId);
        DesignPipelineCommandService.CommandAccepted accepted = commands.enqueueReferences(ownerId, projectId,
                "reference-" + suffix, null, null, 1);
        return new Seed(ownerId, projectId, accepted.jobId(), accepted.versionId());
    }

    private DesignPipelineWorker worker(ReferenceImageProvider provider, DesignArtifactStore artifacts) {
        return worker(provider, artifacts, transactionManager);
    }

    private DesignPipelineWorker worker(ReferenceImageProvider provider, DesignArtifactStore artifacts,
                                        PlatformTransactionManager manager) {
        MeshyModelProvider unusedModelProvider = new MeshyModelProvider() {
            @Override public String submit(ModelRequest request) { throw new AssertionError("model provider must not be called"); }
            @Override public TaskStatus status(String reference) { throw new AssertionError("model provider must not be called"); }
            @Override public GeneratedModel result(String reference) { throw new AssertionError("model provider must not be called"); }
        };
        DesignPipelineWorker worker = new DesignPipelineWorker(jobs, projects, inputs, referenceVersions, imageVersions, views, null,
                null, artifacts, provider, unusedModelProvider, imageValidator, (MediaValidationService) null,
                usage, manager);
        worker.setProviderDispatchGate((providerKey, capability) -> true);
        return worker;
    }

    private DesignPipelineWorker worker(ReferenceImageProvider provider, DesignArtifactStore artifacts,
            PlatformTransactionManager manager, DesignProviderProperties providerSettings,
            DesignWorkerProperties workerSettings) {
        MeshyModelProvider unusedModelProvider = new MeshyModelProvider() {
            @Override public String submit(ModelRequest request) { throw new AssertionError("model provider must not be called"); }
            @Override public TaskStatus status(String reference) { throw new AssertionError("model provider must not be called"); }
            @Override public GeneratedModel result(String reference) { throw new AssertionError("model provider must not be called"); }
        };
        DesignPipelineWorker worker = new DesignPipelineWorker(jobs, projects, inputs, referenceVersions, imageVersions, views, null,
                null, artifacts, provider, unusedModelProvider, imageValidator, (MediaValidationService) null,
                usage, manager, providerSettings, workerSettings);
        worker.setProviderDispatchGate((providerKey, capability) -> true);
        return worker;
    }

    private DesignProviderProperties enabledGptSettings() {
        DesignProviderProperties properties = new DesignProviderProperties();
        properties.getGptImage().setEnabled(true);
        properties.getGptImage().setModel("gpt-image-2.6-sunburst");
        return properties;
    }

    private static byte[] tinyPng() throws Exception {
        var image = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xffcc8844);
        try (var output = new java.io.ByteArrayOutputStream()) {
            if (!javax.imageio.ImageIO.write(image, "png", output)) throw new IllegalStateException("PNG writer unavailable");
            return output.toByteArray();
        } finally {
            image.flush();
        }
    }

    private long regularFileCount(Path root) throws Exception {
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    private record Seed(int ownerId, UUID projectId, UUID jobId, UUID versionId) { }
}
