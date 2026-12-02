package com.exe.morphia3d.repository;

import com.exe.morphia3d.test.support.PostgresTestRoleProvisioning;
import com.exe.morphia3d.design.DesignPipelineJobStatus;
import com.exe.morphia3d.design.DesignPipelineWorker;
import com.exe.morphia3d.design.DesignProjectStatus;
import com.exe.morphia3d.design.DesignStage;
import com.exe.morphia3d.design.DesignUsageLimits;
import com.exe.morphia3d.design.DesignUsageReservationService;
import com.exe.morphia3d.design.DesignUsageReservationStatus;
import com.exe.morphia3d.design.DesignVersionStatus;
import com.exe.morphia3d.design.DesignModelOperationService;
import com.exe.morphia3d.design.DesignArtifactDescriptor;
import com.exe.morphia3d.design.DesignArtifactStore;
import com.exe.morphia3d.design.MeshyModelProvider;
import com.exe.morphia3d.design.MeshyPostProcessingTransport;
import com.exe.morphia3d.design.ApprovalDecision;
import com.exe.morphia3d.design.DesignImageValidator;
import com.exe.morphia3d.design.GptImageReferenceProviderAdapter;
import com.exe.morphia3d.design.MeshyModelProviderAdapter;
import com.exe.morphia3d.design.UnavailableGptImageTransport;
import com.exe.morphia3d.design.UnavailableMeshyTransport;
import com.exe.morphia3d.entity.DesignModelApproval;
import com.exe.morphia3d.entity.DesignModelVersion;
import com.exe.morphia3d.entity.DesignPipelineJob;
import com.exe.morphia3d.entity.DesignProject;
import com.exe.morphia3d.entity.DesignProjectInput;
import com.exe.morphia3d.entity.DesignReferenceApproval;
import com.exe.morphia3d.entity.DesignReferenceImageVersion;
import com.exe.morphia3d.entity.DesignReferenceSet;
import com.exe.morphia3d.entity.DesignReferenceSetVersion;
import com.exe.morphia3d.entity.DesignReferenceSetView;
import com.exe.morphia3d.entity.DesignUsageBudgetWindow;
import com.exe.morphia3d.entity.DesignUsageReservation;
import com.exe.morphia3d.service.MediaUploadProperties;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.exe.morphia3d.repository.*;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Tests V23 and the design-table boundary through a real app_runtime PostgreSQL login. */
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.flyway.enabled=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({DesignUsageLimits.class, DesignUsageReservationService.class})
@Testcontainers(disabledWithoutDocker = true)
class DesignProjectRuntimePrivilegesPostgresTest {
    private static final String MIGRATOR_PASSWORD = "design_migrator_disposable_only";
    private static final String RUNTIME_PASSWORD = "design_runtime_disposable_only";
    private static final List<String> DESIGN_TABLES = List.of(
            "design_projects", "design_project_inputs", "design_reference_sets",
            "design_reference_set_versions", "design_reference_image_versions", "design_reference_set_views",
            "design_model_versions", "design_reference_approvals", "design_model_approvals",
            "design_pipeline_jobs", "design_usage_budget_windows", "design_usage_reservations");
    private static final Map<String, Set<String>> UPDATE_COLUMNS = Map.of(
            "design_projects", Set.of("status", "updated_at", "row_version", "final_model_version_id",
                    "final_design_finalized_at", "final_design_idempotency_key", "final_design_request_fingerprint"),
            "design_reference_set_versions", Set.of("status"),
            "design_model_versions", Set.of("status", "artifact_key", "mime_type", "byte_size", "sha256", "provider_task_ref",
                    "provider_model", "provider_task_expires_at", "face_count", "split_part_count", "printability_state",
                    "printability_result", "printability_artifact_sha256", "printability_task_ref", "printability_error_code"),
            "design_pipeline_jobs", Set.of("status", "provider_task_ref", "attempt_count", "lease_until", "next_attempt_at",
                    "safe_error_code", "updated_at", "provider_credits_consumed"),
            "design_usage_budget_windows", Set.of("reserved_units", "settled_units", "updated_at"),
            "design_usage_reservations", Set.of("settled_units", "status", "provider_usage_reference", "settled_at"));

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("design_privileges_disposable")
            .withUsername("design_privileges_bootstrap")
            .withPassword("design_privileges_bootstrap_only");

    private static DataSource bootstrapDataSource;
    private static JdbcTemplate bootstrap;
    private static JdbcTemplate runtimeSql;
    private static boolean prepared;

    @Autowired private DesignConversationRevisionRepository conversationRevisions;
    @Autowired private DesignConversationStateRepository conversationStates;
    @Autowired private DesignConversationInputRepository conversationInputs;
    @Autowired private DesignProjectRepository projects;
    @Autowired private DesignProjectInputRepository inputs;
    @Autowired private DesignReferenceSetRepository referenceSets;
    @Autowired private DesignReferenceSetVersionRepository referenceVersions;
    @Autowired private DesignReferenceImageVersionRepository imageVersions;
    @Autowired private DesignReferenceSetViewRepository referenceViews;
    @Autowired private DesignModelVersionRepository modelVersions;
    @Autowired private DesignReferenceApprovalRepository referenceApprovals;
    @Autowired private DesignModelApprovalRepository modelApprovals;
    @Autowired private DesignPipelineJobRepository jobs;
    @Autowired private ColorRepository colors;
    @Autowired private DesignUsageBudgetWindowRepository windows;
    @Autowired private DesignUsageReservationRepository reservations;
    @Autowired private DesignUsageReservationService usage;
    @Autowired private DesignUsageLimits limits;
    @Autowired private TransactionTemplate transactions;
    @Autowired private PlatformTransactionManager transactionManager;

    @DynamicPropertySource
    static void configureRuntimeDataSource(DynamicPropertyRegistry registry) {
        if (!prepared) prepareDisposableDatabase();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "app_runtime");
        registry.add("spring.datasource.password", () -> RUNTIME_PASSWORD);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.flyway.enabled", () -> "false");
    }

    private static void prepareDisposableDatabase() {
        POSTGRES.start();
        bootstrapDataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        bootstrap = new JdbcTemplate(bootstrapDataSource);
        bootstrap.execute("CREATE ROLE test_migrator LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"
                + MIGRATOR_PASSWORD + "'");
        PostgresTestRoleProvisioning.provisionMigrationRoles(bootstrap, "test_migrator");
        bootstrap.execute("GRANT USAGE, CREATE ON SCHEMA public TO test_migrator WITH GRANT OPTION");
        bootstrap.execute("ALTER ROLE app_runtime LOGIN PASSWORD '" + RUNTIME_PASSWORD + "'");

        DriverManagerDataSource migratorDataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), "test_migrator", MIGRATOR_PASSWORD);
        Flyway throughV14 = flyway(migratorDataSource, MigrationVersion.fromVersion("14"));
        throughV14.migrate();
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(bootstrap);
        Flyway throughV22 = flyway(migratorDataSource, MigrationVersion.fromVersion("22"));
        throughV22.migrate();
        throughV22.validate();

        bootstrap.execute("CREATE ROLE design_unrelated_test_group NOLOGIN");
        bootstrap.execute("GRANT SELECT (owner_user_id) ON TABLE public.design_projects TO PUBLIC");
        bootstrap.execute("GRANT UPDATE (owner_user_id) ON TABLE public.design_projects TO app_runtime");
        bootstrap.execute("GRANT design_unrelated_test_group TO app_runtime");

        // The V23 upgrade must reject inherited roles and then apply V24 after the disposable test removes them.
        Flyway upgrade = flyway(migratorDataSource, MigrationVersion.fromVersion("24"));
        assertThatThrownBy(upgrade::migrate).as("V23 rejects inherited app_runtime memberships")
                .satisfies(failure -> assertSqlState(failure, "42501"));
        assertThat(bootstrap.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE version='23' AND success", Integer.class))
                .as("failed V23 remains transactional").isZero();
        bootstrap.execute("REVOKE design_unrelated_test_group FROM app_runtime");
        assertThat(upgrade.migrate().migrationsExecuted).as("V22-to-V24 upgrade count").isEqualTo(2);
        upgrade.validate();

        // Recreate only this disposable schema, then prove a clean V1-to-current migration and repeat.
        flyway(bootstrapDataSource, null, true).clean();
        assertThat(flyway(migratorDataSource, MigrationVersion.fromVersion("14")).migrate().migrationsExecuted)
                .as("fresh V1-to-V14 migration count").isEqualTo(14);
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(bootstrap);
        Flyway throughV24 = flyway(migratorDataSource, MigrationVersion.fromVersion("24"));
        assertThat(14 + throughV24.migrate().migrationsExecuted).as("fresh V1-to-V24 migration count").isEqualTo(24);
        Flyway fresh = flyway(migratorDataSource, null);
        fresh.migrate();
        fresh.validate();
        assertThat(fresh.migrate().migrationsExecuted).as("repeat migration count").isZero();
        fresh.validate();

        runtimeSql = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), "app_runtime", RUNTIME_PASSWORD));
        prepared = true;
    }

    private static Flyway flyway(DataSource dataSource, MigrationVersion target) {
        return flyway(dataSource, target, false);
    }

    private static Flyway flyway(DataSource dataSource, MigrationVersion target, boolean cleanEnabled) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").cleanDisabled(!cleanEnabled);
        if (target != null) configuration.target(target);
        return configuration.load();
    }

    @Test
    void migrationHasExpectedVersionAndOnlyApprovedEffectivePrivileges() {
        assertThat(bootstrap.queryForObject("SELECT max(version::int) FROM flyway_schema_history WHERE success", Integer.class))
                .isEqualTo(33);
        assertThat(bootstrap.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Integer.class))
                .isEqualTo(33);
        assertThat(bootstrap.queryForObject("SELECT checksum FROM flyway_schema_history WHERE version='30' AND success", Integer.class))
                .isEqualTo(1_130_819_994);
        assertThat(bootstrap.queryForObject("SELECT max(version::int) FROM flyway_schema_history WHERE success AND version::int <= 24", Integer.class))
                .isEqualTo(24);
        assertThat(bootstrap.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success AND version::int <= 24", Integer.class))
                .isEqualTo(24);

        for (String table : DESIGN_TABLES) {
            assertThat(hasTablePrivilege(table, "SELECT")).as("SELECT on %s", table).isTrue();
            assertThat(hasTablePrivilege(table, "INSERT")).as("INSERT on %s", table).isTrue();
            assertThat(hasTablePrivilege(table, "DELETE")).as("DELETE on %s", table).isFalse();
            assertThat(hasTablePrivilege(table, "TRUNCATE")).as("TRUNCATE on %s", table).isFalse();
            assertThat(hasTablePrivilege(table, "UPDATE")).as("table-wide UPDATE on %s", table).isFalse();
            assertThat(bootstrap.queryForObject(
                    "SELECT count(*) FROM information_schema.role_table_grants WHERE table_schema='public' AND table_name=? AND grantee='PUBLIC'",
                    Integer.class, table)).as("PUBLIC grants on %s", table).isZero();
            assertThat(bootstrap.queryForObject(
                    "SELECT count(*) FROM information_schema.column_privileges WHERE table_schema='public' AND table_name=? AND grantee='PUBLIC'",
                    Integer.class, table)).as("PUBLIC column grants on %s", table).isZero();
        }

        for (String table : DESIGN_TABLES) {
            List<String> columns = bootstrap.queryForList("SELECT column_name FROM information_schema.columns "
                    + "WHERE table_schema='public' AND table_name=?", String.class, table);
            for (String column : columns) {
                boolean expected = UPDATE_COLUMNS.getOrDefault(table, Set.of()).contains(column);
                assertThat(bootstrap.queryForObject(
                        "SELECT has_column_privilege('app_runtime', 'public.' || ? , ?, 'UPDATE')",
                        Boolean.class, table, column)).as("UPDATE %s.%s", table, column).isEqualTo(expected);
            }
        }

        assertThat(bootstrap.queryForObject("SELECT NOT has_schema_privilege('app_runtime','public','CREATE')", Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT has_sequence_privilege('app_runtime','public.users_user_id_seq','USAGE')", Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT pg_has_role('app_runtime','test_migrator','MEMBER')", Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT pg_has_role('app_runtime','admin3d_owner','MEMBER')", Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT EXISTS (SELECT 1 FROM pg_catalog.pg_auth_members WHERE member='app_runtime'::regrole)", Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT rolsuper AND NOT rolcreaterole AND NOT rolcreatedb AND NOT rolbypassrls "
                + "FROM pg_roles WHERE rolname='app_runtime'", Boolean.class)).isTrue();

        assertThat(bootstrap.queryForObject("SELECT NOT has_table_privilege('app_runtime','public.users','INSERT') "
                + "AND NOT has_column_privilege('app_runtime','public.users','role','INSERT')", Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT has_table_privilege('app_runtime','public.payos_payment_links','SELECT')", Boolean.class)).isTrue();
    }

    @Test
    void actualRuntimePersistsAnalyzeOperationsProviderAccountingAndFinalDesignWithoutLineageUpdates() throws Exception {
        assertThat(runtimeSql.queryForObject("SELECT current_user", String.class)).isEqualTo("app_runtime");
        limits.setPerJobUnits(100);
        limits.setPerOwnerDailyUnits(500);
        limits.setGlobalDailyUnits(2_000);
        int ownerId = createDisposableUser("v30-operations");
        UUID projectId = UUID.randomUUID();
        DesignProject project = new DesignProject();
        project.setId(projectId); project.setOwnerUserId(ownerId); project.setProductType("figure");
        project.setStyleId("v30-runtime"); project.setInputMode("image"); project.setOriginalIdea("v30 runtime");
        project.setNormalizedPrompt("v30 runtime"); project.setPromptProfileVersion("v1");
        project.setStatus(DesignProjectStatus.MODEL_REVIEW); project.setCreateIdempotencyKey("v30-project-" + projectId);
        project.setRequestFingerprint("a".repeat(64)); projects.saveAndFlush(project);

        UUID revisionId = UUID.randomUUID();
        var revision = new com.exe.morphia3d.entity.DesignConversationRevision();
        revision.setId(revisionId); revision.setProjectId(projectId); revision.setOwnerUserId(ownerId); revision.setRevisionNo(1);
        revision.setProductType("figure"); revision.setStyleId("v30-runtime"); revision.setInputMode("image");
        revision.setNormalizedPrompt("v30 runtime"); revision.setPromptProfileVersion("v1");
        revision.setRequestFingerprint("a".repeat(64)); conversationRevisions.saveAndFlush(revision);
        UUID setId = UUID.randomUUID();
        DesignReferenceSet set = new DesignReferenceSet(); set.setId(setId); set.setProjectId(projectId);
        set.setOwnerUserId(ownerId); referenceSets.saveAndFlush(set);
        UUID referenceId = UUID.randomUUID();
        DesignReferenceSetVersion reference = new DesignReferenceSetVersion(); reference.setId(referenceId);
        reference.setReferenceSetId(setId); reference.setProjectId(projectId); reference.setOwnerUserId(ownerId);
        reference.setVersionNumber(1); reference.setStatus(DesignVersionStatus.APPROVED);
        reference.setConversationRevisionId(revisionId); reference.setNormalizedPrompt("v30 runtime");
        reference.setPromptProfileVersion("v1"); referenceVersions.saveAndFlush(reference);

        UUID modelId = UUID.randomUUID();
        byte[] sourceBytes = "disposable source mesh bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String sourceSha = sha256(sourceBytes);
        DesignModelVersion source = new DesignModelVersion(); source.setId(modelId); source.setProjectId(projectId);
        source.setOwnerUserId(ownerId); source.setReferenceVersionId(referenceId); source.setVersionNumber(1);
        source.setStatus(DesignVersionStatus.APPROVED); source.setArtifactKey("v30/source.glb");
        source.setMimeType("model/gltf-binary"); source.setByteSize((long) sourceBytes.length); source.setSha256(sourceSha);
        source.setProviderTaskRef("v30-source-task"); source.setProviderModel("meshy-7.1");
        source.setProviderTaskExpiresAt(Instant.now().plusSeconds(86_400)); source.setFaceCount(100L);
        source.setPrintabilityState("UNAVAILABLE"); modelVersions.saveAndFlush(source);

        Map<String, byte[]> artifactBytes = new HashMap<>(); artifactBytes.put("v30/source.glb", sourceBytes);
        DesignArtifactStore testArtifacts = new DesignArtifactStore() {
            @Override public DesignArtifactDescriptor put(Integer owner, UUID project, String mime, byte[] content) {
                String key = "v30/" + UUID.randomUUID(); artifactBytes.put(key, content.clone());
                return new DesignArtifactDescriptor(key, mime, content.length, sha256(content));
            }
            @Override public byte[] read(Integer owner, UUID project, String key) {
                byte[] content = artifactBytes.get(key);
                if (content == null) throw new IllegalArgumentException("TEST_ARTIFACT_NOT_FOUND");
                return content.clone();
            }
            @Override public void delete(Integer owner, UUID project, String key) { artifactBytes.remove(key); }
        };
        var operations = new DesignModelOperationService(projects, modelVersions, modelApprovals, referenceVersions,
                jobs, usage, testArtifacts, new com.fasterxml.jackson.databind.ObjectMapper(),
                colors, new com.exe.morphia3d.design.DesignAdvancedOperationProperties(true));
        var analyze = operations.enqueue(ownerId, projectId, modelId,
                new DesignModelOperationService.OperationCommand("ANALYZE_PRINTABILITY", "analyze-client-key", null, Map.of(), false));
        DesignPipelineJob analyzeJob = jobs.findById(analyze.operationId()).orElseThrow();
        assertThat(analyzeJob.getStage()).isEqualTo(DesignStage.ANALYZE_PRINTABILITY);
        assertThat(analyzeJob.getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
        assertThat(modelVersions.findByIdAndOwnerUserId(modelId, ownerId).orElseThrow().getPrintabilityState()).isEqualTo("CHECKING");
        var analyzeTransport = new RuntimePostProcessingTransport();
        DesignPipelineWorker analysisWorker = runtimeWorker(testArtifacts);
        analysisWorker.setPostProcessingTransport(analyzeTransport);
        assertThat(analysisWorker.processOne()).isTrue();
        analyzeJob = jobs.findById(analyze.operationId()).orElseThrow();
        analyzeJob.setLeaseUntil(Instant.now().minusSeconds(1)); jobs.saveAndFlush(analyzeJob);
        assertThat(analysisWorker.processOne()).isTrue();
        analyzeJob = jobs.findById(analyze.operationId()).orElseThrow();
        assertThat(analyzeTransport.submitCalls).isEqualTo(1);
        assertThat(analyzeJob.getStatus()).isEqualTo(DesignPipelineJobStatus.COMPLETED);
        assertThat(analyzeJob.getProviderCreditsConsumed()).isZero();
        source = modelVersions.findByIdAndOwnerUserId(modelId, ownerId).orElseThrow();
        assertThat(source.getPrintabilityTaskRef()).isEqualTo(analyzeTransport.taskReference);
        assertThat(source.getPrintabilityState()).isEqualTo("PASS");
        source.setPrintabilityState("NEEDS_FIX"); modelVersions.saveAndFlush(source);

        var retexture = operations.enqueue(ownerId, projectId, modelId,
                new DesignModelOperationService.OperationCommand("RETEXTURE", "retexture-v30", "retexture test", Map.of(), true));
        var split = operations.enqueue(ownerId, projectId, modelId,
                new DesignModelOperationService.OperationCommand("SPLIT", "split-v30", "split test", Map.of("mode", "auto"), true));
        var repair = operations.enqueue(ownerId, projectId, modelId,
                new DesignModelOperationService.OperationCommand("REPAIR", "repair-v30", "repair test", Map.of(), true));
        assertThat(List.of(retexture, split, repair)).allSatisfy(accepted -> {
            DesignPipelineJob job = jobs.findById(accepted.operationId()).orElseThrow();
            assertThat(job.getStatus()).isEqualTo(DesignPipelineJobStatus.PENDING);
            assertThat(job.getProviderCreditCost()).isEqualTo(10L);
            assertThat(reservations.findByJobId(job.getId()).orElseThrow().getStatus()).isEqualTo(DesignUsageReservationStatus.RESERVED);
            DesignModelVersion output = modelVersions.findByIdAndOwnerUserId(accepted.outputModelVersionId(), ownerId).orElseThrow();
            assertThat(output.getSupersedesModelVersionId()).isEqualTo(modelId);
            assertThat(output.getOperationType()).isIn("RETEXTURE", "SPLIT", "REPAIR");
        });

        for (var accepted : List.of(retexture, split, repair)) {
            DesignPipelineJob job = jobs.findById(accepted.operationId()).orElseThrow();
            String taskRef = "v30-provider-" + job.getStage().name().toLowerCase();
            job.setProviderTaskRef(taskRef); job.setProviderCreditsConsumed(8L); job.setStatus(DesignPipelineJobStatus.COMPLETED);
            jobs.saveAndFlush(job);
            DesignModelVersion output = modelVersions.findByIdAndOwnerUserId(accepted.outputModelVersionId(), ownerId).orElseThrow();
            output.setProviderTaskRef(taskRef); output.setProviderModel("meshy-7.1");
            output.setProviderTaskExpiresAt(Instant.now().plusSeconds(86_400)); output.setFaceCount(120L);
            output.setSplitPartCount("SPLIT".equals(output.getOperationType()) ? 2 : null);
            output.setArtifactKey("v30/" + output.getId() + ".glb"); output.setMimeType("model/gltf-binary");
            output.setByteSize(20L); output.setSha256("c".repeat(64)); output.setStatus(DesignVersionStatus.READY_FOR_REVIEW);
            modelVersions.saveAndFlush(output);
            usage.settle(job.getId(), 8L, taskRef);
            assertThat(reservations.findByJobId(job.getId()).orElseThrow().getStatus()).isEqualTo(DesignUsageReservationStatus.SETTLED);
        }

        source = modelVersions.findByIdAndOwnerUserId(modelId, ownerId).orElseThrow();
        source.setPrintabilityState("PASS"); source.setPrintabilityArtifactSha256(source.getSha256());
        modelVersions.saveAndFlush(source);
        var finalized = operations.finalizeDesign(ownerId, projectId, modelId, "v30-finalize");
        assertThat(finalized.modelVersionId()).isEqualTo(modelId);
        assertThat(projects.findByIdAndOwnerUserId(projectId, ownerId).orElseThrow().getFinalModelVersionId()).isEqualTo(modelId);

        assertDenied("UPDATE design_model_versions SET version_number=2 WHERE model_version_id='" + modelId + "'");
        assertDenied("UPDATE design_model_versions SET owner_user_id=999 WHERE model_version_id='" + modelId + "'");
        assertDenied("UPDATE design_pipeline_jobs SET source_model_version_id=NULL WHERE job_id='" + analyze.operationId() + "'");
        assertDenied("UPDATE design_projects SET owner_user_id=999 WHERE project_id='" + projectId + "'");
        assertDenied("DELETE FROM design_model_versions WHERE model_version_id='" + modelId + "'");
        assertDenied("TRUNCATE TABLE design_pipeline_jobs");
    }

    @Test
    void runtimeSqlCannotDeleteTruncateUpdateAppendOnlyOrProtectedColumnsOrChangeSchema() {
        assertDenied("DELETE FROM design_projects WHERE false");
        assertDenied("TRUNCATE TABLE design_projects");
        assertDenied("UPDATE design_project_inputs SET owner_user_id=1 WHERE false");
        assertDenied("UPDATE design_reference_approvals SET decision='APPROVED' WHERE false");
        assertDenied("UPDATE design_projects SET owner_user_id=1 WHERE false");
        assertDenied("UPDATE design_projects SET normalized_prompt='mutated' WHERE false");
        assertDenied("UPDATE design_model_versions SET version_number=2 WHERE false");
        assertDenied("CREATE TABLE public.runtime_privilege_probe(id integer)");
        assertDenied("SET ROLE test_migrator");
    }

    @Test
    void runtimeJpaCanCreateReadAdvanceWorkflowLockJobsAndSettleQuota() {
        limits.setPerJobUnits(100);
        limits.setPerOwnerDailyUnits(500);
        limits.setGlobalDailyUnits(2_000);
        int ownerId = createDisposableUser("owner");
        int otherOwnerId = createDisposableUser("other-owner");

        UUID projectId = UUID.randomUUID();
        DesignProject project = new DesignProject();
        project.setId(projectId); project.setOwnerUserId(ownerId); project.setProductType("figure");
        project.setStyleId("privilege-test"); project.setInputMode("text"); project.setOriginalIdea("test concept");
        project.setNormalizedPrompt("normalized test concept"); project.setPromptProfileVersion("v1");
        project.setStatus(DesignProjectStatus.DRAFT); project.setCreateIdempotencyKey("project-" + projectId);
        project.setRequestFingerprint("a".repeat(64));
        projects.saveAndFlush(project);
        assertThat(projects.findByIdAndOwnerUserId(projectId, ownerId)).isPresent();
        assertThat(projects.findByIdAndOwnerUserId(projectId, otherOwnerId)).isEmpty();
        assertThat(projects.findByOwnerUserId(ownerId, PageRequest.of(0, 10)).getContent())
                .extracting(DesignProject::getId).contains(projectId);

        DesignProjectInput input = new DesignProjectInput();
        input.setId(UUID.randomUUID()); input.setProjectId(projectId); input.setOwnerUserId(ownerId);
        input.setInputOrder(0); input.setArtifactKey("test/input.png"); input.setMimeType("image/png");
        input.setByteSize(1L); input.setSha256("b".repeat(64)); input.setViewHint("front");
        inputs.saveAndFlush(input);
        assertThat(inputs.findByProjectIdAndOwnerUserIdOrderByInputOrder(projectId, ownerId)).hasSize(1);

        DesignReferenceSet referenceSet = new DesignReferenceSet();
        UUID referenceSetId = UUID.randomUUID();
        referenceSet.setId(referenceSetId); referenceSet.setProjectId(projectId); referenceSet.setOwnerUserId(ownerId);
        referenceSets.saveAndFlush(referenceSet);

        DesignReferenceSetVersion reference = new DesignReferenceSetVersion();
        UUID referenceVersionId = UUID.randomUUID();
        reference.setId(referenceVersionId); reference.setReferenceSetId(referenceSetId); reference.setProjectId(projectId);
        reference.setOwnerUserId(ownerId); reference.setVersionNumber(1); reference.setStatus(DesignVersionStatus.READY_FOR_REVIEW);
        reference.setNormalizedPrompt("reference prompt"); reference.setPromptProfileVersion("v1");
        var source = new com.exe.morphia3d.entity.DesignConversationRevision();
        source.setId(UUID.randomUUID()); source.setProjectId(projectId); source.setOwnerUserId(ownerId); source.setRevisionNo(1);
        source.setProductType("figure"); source.setStyleId("privilege-test"); source.setInputMode("text");
        source.setNormalizedPrompt("reference prompt"); source.setPromptProfileVersion("v1"); source.setRequestFingerprint("a".repeat(64));
        conversationRevisions.saveAndFlush(source);
        reference.setConversationRevisionId(source.getId());
        referenceVersions.saveAndFlush(reference);
        reference.setStatus(DesignVersionStatus.APPROVED);
        referenceVersions.saveAndFlush(reference);

        DesignReferenceImageVersion image = new DesignReferenceImageVersion();
        UUID imageId = UUID.randomUUID();
        image.setId(imageId); image.setReferenceSetId(referenceSetId); image.setProjectId(projectId);
        image.setOwnerUserId(ownerId); image.setViewSlot("front"); image.setVersionNumber(1);
        image.setArtifactKey("test/reference.png"); image.setMimeType("image/png"); image.setByteSize(1L);
        image.setSha256("c".repeat(64)); image.setNormalizedPrompt("reference prompt"); image.setPromptProfileVersion("v1");
        imageVersions.saveAndFlush(image);

        DesignReferenceSetView view = new DesignReferenceSetView();
        view.setReferenceVersionId(referenceVersionId); view.setReferenceSetId(referenceSetId);
        view.setProjectId(projectId); view.setViewSlot("front"); view.setImageVersionId(imageId); view.setOwnerUserId(ownerId);
        referenceViews.saveAndFlush(view);

        DesignReferenceApproval referenceApproval = new DesignReferenceApproval();
        referenceApproval.setId(UUID.randomUUID()); referenceApproval.setReferenceVersionId(referenceVersionId);
        referenceApproval.setOwnerUserId(ownerId); referenceApproval.setDecision(ApprovalDecision.APPROVED);
        referenceApproval.setIdempotencyKey("reference-approval-" + projectId);
        referenceApproval.setRequestFingerprint("d".repeat(64));
        referenceApprovals.saveAndFlush(referenceApproval);

        DesignModelVersion model = new DesignModelVersion();
        UUID modelId = UUID.randomUUID();
        model.setId(modelId); model.setProjectId(projectId); model.setOwnerUserId(ownerId);
        model.setReferenceVersionId(referenceVersionId); model.setVersionNumber(1);
        model.setStatus(DesignVersionStatus.GENERATING); model.setProviderTaskRef("disposable-task");
        modelVersions.saveAndFlush(model);
        model.setStatus(DesignVersionStatus.READY_FOR_REVIEW); model.setArtifactKey("test/model.glb");
        model.setMimeType("model/gltf-binary"); model.setByteSize(1L); model.setSha256("e".repeat(64));
        modelVersions.saveAndFlush(model);

        DesignModelApproval modelApproval = new DesignModelApproval();
        modelApproval.setId(UUID.randomUUID()); modelApproval.setModelVersionId(modelId); modelApproval.setOwnerUserId(ownerId);
        modelApproval.setDecision(ApprovalDecision.APPROVED); modelApproval.setIdempotencyKey("model-approval-" + projectId);
        modelApproval.setRequestFingerprint("f".repeat(64));
        modelApprovals.saveAndFlush(modelApproval);

        UUID jobId = UUID.randomUUID();
        DesignPipelineJob job = new DesignPipelineJob();
        job.setId(jobId); job.setProjectId(projectId); job.setOwnerUserId(ownerId); job.setStage(DesignStage.MODEL_MESH);
        job.setStatus(DesignPipelineJobStatus.PENDING); job.setModelVersionId(modelId);
        job.setReferenceVersionId(referenceVersionId); job.setConversationRevisionId(source.getId());
        job.setIdempotencyKey("job-" + jobId); job.setRequestFingerprint("1".repeat(64));
        job.setAttemptCount(0);
        jobs.saveAndFlush(job);
        transactions.executeWithoutResult(status -> {
            var claimed = jobs.lockClaimable(DesignPipelineJobStatus.PENDING, Instant.now().plusSeconds(1), PageRequest.of(0, 10))
                    .stream().filter(candidate -> candidate.getId().equals(jobId)).findFirst().orElseThrow();
            jobs.enableRevisionAwareClaim();
            claimed.setStatus(DesignPipelineJobStatus.PROCESSING); claimed.setProviderTaskRef("worker-task");
            claimed.setAttemptCount(1); claimed.setLeaseUntil(Instant.now().plusSeconds(60));
            jobs.saveAndFlush(claimed);
        });

        DesignProject locked = transactions.execute(status -> projects.findLockedByIdAndOwner(projectId, ownerId).orElseThrow());
        assertThat(locked.getId()).isEqualTo(projectId);
        project.setStatus(DesignProjectStatus.REFERENCES_REVIEW);
        projects.saveAndFlush(project);
        assertThat(projects.findById(projectId).orElseThrow().getStatus()).isEqualTo(DesignProjectStatus.REFERENCES_REVIEW);

        DesignUsageReservation reservation = usage.reserve(jobId, ownerId, 5);
        assertThat(reservation.getStatus()).isEqualTo(DesignUsageReservationStatus.RESERVED);
        assertThat(reservations.findByJobId(jobId)).isPresent();
        assertThat(windows.findByScopeKeyAndWindowDate("GLOBAL", java.time.LocalDate.now(java.time.Clock.systemUTC()))).isPresent();
        usage.settle(jobId, 3, "disposable-usage");
        assertThat(reservations.findByJobId(jobId).orElseThrow().getStatus()).isEqualTo(DesignUsageReservationStatus.SETTLED);

        UUID releaseJobId = UUID.randomUUID();
        DesignPipelineJob releaseJob = new DesignPipelineJob();
        releaseJob.setId(releaseJobId); releaseJob.setProjectId(projectId); releaseJob.setOwnerUserId(ownerId);
        releaseJob.setStage(DesignStage.REFERENCE_IMAGE); releaseJob.setStatus(DesignPipelineJobStatus.PENDING);
        releaseJob.setReferenceVersionId(referenceVersionId);
        releaseJob.setConversationRevisionId(source.getId());
        releaseJob.setIdempotencyKey("release-" + releaseJobId); releaseJob.setRequestFingerprint("2".repeat(64));
        releaseJob.setAttemptCount(0);
        jobs.saveAndFlush(releaseJob);
        usage.reserve(releaseJobId, ownerId, 4);
        usage.releaseZeroCost(releaseJobId);
        assertThat(reservations.findByJobId(releaseJobId).orElseThrow().getStatus()).isEqualTo(DesignUsageReservationStatus.RELEASED);
    }

    @Test
    void actualWorkerClaimsAndLeasesJobWithUnavailableTestProviderWithoutNetworkCalls() {
        limits.setPerJobUnits(100);
        limits.setPerOwnerDailyUnits(500);
        limits.setGlobalDailyUnits(2_000);
        int ownerId = createDisposableUser("worker");

        UUID projectId = UUID.randomUUID();
        DesignProject project = new DesignProject();
        project.setId(projectId); project.setOwnerUserId(ownerId); project.setProductType("figure");
        project.setStyleId("worker-test"); project.setInputMode("text"); project.setOriginalIdea("worker test");
        project.setNormalizedPrompt("worker test"); project.setPromptProfileVersion("v1");
        project.setStatus(DesignProjectStatus.REFERENCES_QUEUED); project.setCreateIdempotencyKey("worker-project-" + projectId);
        project.setRequestFingerprint("3".repeat(64)); projects.saveAndFlush(project);

        UUID setId = UUID.randomUUID();
        DesignReferenceSet set = new DesignReferenceSet();
        set.setId(setId); set.setProjectId(projectId); set.setOwnerUserId(ownerId); referenceSets.saveAndFlush(set);
        UUID referenceId = UUID.randomUUID();
        DesignReferenceSetVersion reference = new DesignReferenceSetVersion();
        reference.setId(referenceId); reference.setReferenceSetId(setId); reference.setProjectId(projectId);
        reference.setOwnerUserId(ownerId); reference.setVersionNumber(1); reference.setStatus(DesignVersionStatus.GENERATING);
        var source = new com.exe.morphia3d.entity.DesignConversationRevision();
        source.setId(UUID.randomUUID()); source.setProjectId(projectId); source.setOwnerUserId(ownerId); source.setRevisionNo(1);
        source.setProductType("figure"); source.setStyleId("worker-test"); source.setInputMode("text");
        source.setNormalizedPrompt("worker test"); source.setPromptProfileVersion("v1"); source.setRequestFingerprint("3".repeat(64));
        conversationRevisions.saveAndFlush(source);
        reference.setConversationRevisionId(source.getId());
        reference.setNormalizedPrompt("worker test"); reference.setPromptProfileVersion("v1"); referenceVersions.saveAndFlush(reference);

        UUID jobId = UUID.randomUUID();
        DesignPipelineJob job = new DesignPipelineJob();
        job.setId(jobId); job.setProjectId(projectId); job.setOwnerUserId(ownerId); job.setStage(DesignStage.REFERENCE_IMAGE);
        job.setStatus(DesignPipelineJobStatus.PENDING); job.setReferenceVersionId(referenceId);
        job.setConversationRevisionId(source.getId());
        job.setIdempotencyKey("worker-job-" + jobId); job.setRequestFingerprint("4".repeat(64)); job.setAttemptCount(0);
        jobs.saveAndFlush(job);
        usage.reserve(jobId, ownerId, 2);

        DesignPipelineWorker worker = new DesignPipelineWorker(jobs, projects, conversationInputs, referenceVersions, imageVersions,
                referenceViews, modelVersions, referenceApprovals, null,
                new GptImageReferenceProviderAdapter(new UnavailableGptImageTransport()),
                new MeshyModelProviderAdapter(new UnavailableMeshyTransport()),
                new DesignImageValidator(new MediaUploadProperties()), null, usage, transactionManager);
        worker.setProviderDispatchGate((providerKey, capability) -> true);
        assertThat(worker.processOne()).isTrue();

        DesignPipelineJob failed = jobs.findById(jobId).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(DesignPipelineJobStatus.FAILED);
        assertThat(failed.getAttemptCount()).isEqualTo(1);
        assertThat(failed.getLeaseUntil()).isNull();
        assertThat(failed.getSafeErrorCode()).isEqualTo("PROVIDER_UNAVAILABLE");
        assertThat(projects.findById(projectId).orElseThrow().getStatus()).isEqualTo(DesignProjectStatus.FAILED);
        assertThat(referenceVersions.findById(referenceId).orElseThrow().getStatus()).isEqualTo(DesignVersionStatus.FAILED);
        assertThat(reservations.findByJobId(jobId).orElseThrow().getStatus()).isEqualTo(DesignUsageReservationStatus.RELEASED);
    }

    private DesignPipelineWorker runtimeWorker(DesignArtifactStore artifacts) {
        DesignPipelineWorker worker = new DesignPipelineWorker(jobs, projects, conversationInputs, referenceVersions,
                imageVersions, referenceViews, modelVersions, referenceApprovals, artifacts,
                request -> { throw new AssertionError("Reference provider must not be called in V30 privilege test"); },
                new MeshyModelProviderAdapter(new UnavailableMeshyTransport()),
                new DesignImageValidator(new MediaUploadProperties()), null, usage, transactionManager);
        worker.setProviderDispatchGate((provider, capability) -> true);
        return worker;
    }

    private static String sha256(byte[] content) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static final class RuntimePostProcessingTransport implements MeshyPostProcessingTransport {
        private int submitCalls;
        private String taskReference;
        @Override public String submit(OperationRequest request) {
            assertThat(request.type()).isEqualTo(com.exe.morphia3d.design.DesignOperationType.ANALYZE_PRINTABILITY);
            submitCalls++;
            taskReference = "v30-analysis-task";
            return taskReference;
        }
        @Override public MeshyModelProvider.TaskStatus status(com.exe.morphia3d.design.DesignOperationType type, String reference) {
            return MeshyModelProvider.TaskStatus.SUCCEEDED;
        }
        @Override public Long consumedCredits(com.exe.morphia3d.design.DesignOperationType type, String reference) { return 0L; }
        @Override public OperationResult result(com.exe.morphia3d.design.DesignOperationType type, String reference) {
            return new OperationResult(null, null, 0L, "{\"status\":\"healthy\"}", null, null);
        }
    }

    @Test
    void runtimeCanCreateEditAndDiscardAConversationWithoutUpdatingProjectIdentity() {
        int owner = createDisposableUser("conversation");
        var catalog = new com.exe.morphia3d.design.StyleProfileCatalog();
        var store = new com.exe.morphia3d.design.DesignConversationStore(conversationRevisions,conversationInputs,conversationStates,projects,
                referenceVersions,modelVersions);
        var service = new com.exe.morphia3d.design.DesignProjectService(projects,inputs,referenceSets,referenceVersions,
                modelVersions,catalog,new com.exe.morphia3d.design.PromptNormalizationService(catalog),
                org.mockito.Mockito.mock(com.exe.morphia3d.service.MediaValidationService.class),
                new com.exe.morphia3d.design.UnconfiguredDesignArtifactStore(),store);
        var first = new com.exe.morphia3d.design.CreateDesignProjectRequest("figure",null,"chibi-collectible",
                "text","original",null,null,true,null,null);
        UUID project = service.create(owner,first,List.of(),"first").projectId();
        var change = new com.exe.morphia3d.design.CreateDesignProjectRequest("figure",null,"chibi-collectible",
                "text","unsaved",null,null,false,1,null);
        assertThat(service.update(project,owner,change,List.of(),"second").workingRevision()).isEqualTo(2);
        assertThat(service.discard(project,owner,2).originalIdea()).isEqualTo("original");
        projects.flush();
        assertThat(service.getForOwner(project,owner).revision()).isEqualTo(3);
        assertThat(service.history(owner,0,10).content()).singleElement().satisfies(row -> assertThat(row.projectId()).isEqualTo(project));
    }

    private int createDisposableUser(String label) {
        return bootstrap.queryForObject("INSERT INTO users(name,email,password) VALUES (?,?, 'disposable-only') RETURNING user_id",
                Integer.class, "Privilege " + label, label + "-" + UUID.randomUUID() + "@example.invalid");
    }

    private boolean hasTablePrivilege(String table, String privilege) {
        return Boolean.TRUE.equals(bootstrap.queryForObject(
                "SELECT has_table_privilege('app_runtime', 'public.' || ?, ?)", Boolean.class, table, privilege));
    }

    private void assertDenied(String sql) {
        assertThatThrownBy(() -> runtimeSql.execute(sql)).as(sql).satisfies(failure -> {
            assertSqlState(failure, "42501");
        });
    }

    private static void assertSqlState(Throwable failure, String expected) {
        Throwable cause = failure;
        while (cause != null && !(cause instanceof java.sql.SQLException)) cause = cause.getCause();
        assertThat(cause).isInstanceOf(java.sql.SQLException.class);
        assertThat(((java.sql.SQLException) cause).getSQLState()).isEqualTo(expected);
    }
}
