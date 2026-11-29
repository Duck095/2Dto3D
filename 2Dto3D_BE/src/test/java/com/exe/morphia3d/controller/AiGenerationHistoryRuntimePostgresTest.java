package com.exe.morphia3d.controller;

import com.exe.morphia3d.Morphia3dApplication;
import com.exe.morphia3d.config.TestOnlyAiGenerationConfiguration;
import com.exe.morphia3d.entity.User;
import com.exe.morphia3d.enums.Role;
import com.exe.morphia3d.enums.UserStatus;
import com.exe.morphia3d.security.UserPrincipal;
import com.exe.morphia3d.service.ai.AiGenerationArtifactStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Reproduces least-privilege legacy generation reads with a real app_runtime login. */
@SpringBootTest(classes = Morphia3dApplication.class)
@Import(TestOnlyAiGenerationConfiguration.class)
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "app.features.ai.enabled=true",
        "app.ai-generation.enabled=false",
        "app.ai-generation.worker-enabled=false"
})
@Testcontainers(disabledWithoutDocker = true)
class AiGenerationHistoryRuntimePostgresTest {
    private static final String RUNTIME_PASSWORD = "ai_history_runtime_disposable_only";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("ai_history_runtime_test")
            .withUsername("ai_history_bootstrap")
            .withPassword("ai_history_bootstrap_only");

    private static JdbcTemplate bootstrap;
    private static boolean prepared;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        if (!prepared) prepareDatabase();
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "app_runtime");
        properties.add("spring.datasource.password", () -> RUNTIME_PASSWORD);
        properties.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.flyway.enabled", () -> "false");
    }

    private static void prepareDatabase() {
        POSTGRES.start();
        DataSource bootstrapSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        bootstrap = new JdbcTemplate(bootstrapSource);
        com.exe.morphia3d.test.support.PostgresTestRoleProvisioning.provisionMigrationRoles(
                bootstrap, POSTGRES.getUsername());
        Flyway throughV14 = flyway(bootstrapSource, MigrationVersion.fromVersion("14"));
        throughV14.migrate();
        com.exe.morphia3d.test.support.PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(bootstrap);
        Flyway throughV26 = flyway(bootstrapSource, MigrationVersion.fromVersion("26"));
        throughV26.migrate();
        throughV26.validate();
        bootstrap.execute("ALTER ROLE app_runtime LOGIN PASSWORD '" + RUNTIME_PASSWORD + "'");
        // Reproduce the narrow pre-V27 intended ACL, then prove V27 replaces it with final projection grants.
        bootstrap.execute("GRANT SELECT (generation_job_id,user_id,status,created_at,updated_at,finished_at,"
                + "error_code,error_message,result_model_id,retry_of) ON TABLE public.ai_generation_jobs TO app_runtime");
        Flyway v27 = flyway(bootstrapSource, null);
        v27.migrate();
        v27.validate();
        assertThat(bootstrap.queryForObject("SELECT version FROM flyway_schema_history WHERE version='27' AND success", String.class))
                .isEqualTo("27");
        prepared = true;
    }

    private static Flyway flyway(DataSource dataSource, MigrationVersion target) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").cleanDisabled(true);
        if (target != null) configuration.target(target);
        return configuration.load();
    }

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate runtime;
    @Autowired private AiGenerationArtifactStore artifacts;
    private MockMvc mvc;

    @BeforeEach
    void configureMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void ownerHistoryEndpointWorksWithOnlyItsColumnGrants() throws Exception {
        Integer ownerId = insertUser("history-owner");
        UUID jobId = insertJob(ownerId, "PENDING", Instant.parse("2026-11-26T08:00:00Z"));

        assertThatThrownBy(() -> runtime.queryForObject(
                "SELECT prompt FROM ai_generation_jobs WHERE generation_job_id=?", String.class, jobId))
                .hasRootCauseMessage("ERROR: permission denied for table ai_generation_jobs");

        mvc.perform(get("/api/ai-studio/generations/history")
                        .param("page", "0").param("size", "20")
                        .with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(jobId.toString()));
    }

    @Test
    void emptyHistoryReturnsEmptyPage() throws Exception {
        Integer ownerId = insertUser("empty-history-owner");
        mvc.perform(get("/api/ai-studio/generations/history").with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.number").value(0));
    }

    @Test
    void historyPreservesStablePaginationOrderingAndOwnerIsolation() throws Exception {
        Integer ownerId = insertUser("ordered-history-owner");
        Integer otherId = insertUser("other-history-owner");
        Instant created = Instant.parse("2026-11-26T08:00:00Z");
        UUID older = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID newer = UUID.fromString("10000000-0000-0000-0000-000000000002");
        insertJob(ownerId, "FAILED", created, older);
        insertJob(ownerId, "PENDING", created, newer);
        insertJob(otherId, "COMPLETED", created.plusSeconds(10));

        mvc.perform(get("/api/ai-studio/generations/history").param("page", "0").param("size", "1")
                        .with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(newer.toString()))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2));

        mvc.perform(get("/api/ai-studio/generations/history").param("page", "1").param("size", "1")
                        .with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(older.toString()));
    }

    @Test
    void anonymousHistoryIsUnauthorized() throws Exception {
        mvc.perform(get("/api/ai-studio/generations/history"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void detailIsOwnerScopedAndDoesNotExposeInternalFields() throws Exception {
        Integer ownerId = insertUser("detail-owner");
        Integer otherId = insertUser("detail-other");
        UUID id = insertJob(ownerId, "FAILED", Instant.parse("2026-11-26T08:00:00Z"));

        mvc.perform(get("/api/ai-studio/generations/{id}", id).with(authenticationFor(otherId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_GENERATION_NOT_FOUND"));
        var response = mvc.perform(get("/api/ai-studio/generations/{id}", id).with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andReturn().getResponse().getContentAsString();
        assertThat(response).doesNotContain("TEST_ONLY prompt", "providerReference", "inputArtifactKey", "resultArtifactKey");

        UUID retryId = insertJob(ownerId, "PENDING", Instant.parse("2026-11-26T08:01:00Z"));
        bootstrap.update("UPDATE ai_generation_jobs SET retry_of=? WHERE generation_job_id=?", id, retryId);
        mvc.perform(get("/api/ai-studio/generations/{id}", retryId).with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retryOf").value(id.toString()))
                .andExpect(jsonPath("$.modelUrl").doesNotExist());
    }

    @Test
    void resultRequiresOwnerCompletedStateAndExistingArtifact() throws Exception {
        Integer ownerId = insertUser("result-owner");
        Integer otherId = insertUser("result-other");
        UUID pending = insertJob(ownerId, "PENDING", Instant.parse("2026-11-26T08:00:00Z"));
        mvc.perform(get("/api/ai-studio/generations/{id}/result", pending).with(authenticationFor(ownerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AI_RESULT_NOT_READY"));
        mvc.perform(get("/api/ai-studio/generations/{id}/result", pending).with(authenticationFor(otherId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_GENERATION_NOT_FOUND"));

        UUID completedWithoutArtifact = insertJob(ownerId, "COMPLETED", Instant.parse("2026-11-26T07:59:59Z"));
        mvc.perform(get("/api/ai-studio/generations/{id}/result", completedWithoutArtifact)
                        .with(authenticationFor(ownerId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AI_RESULT_NOT_READY"));

        UUID completed = insertJob(ownerId, "COMPLETED", Instant.parse("2026-11-26T08:01:00Z"));
        byte[] glb = { 'g', 'l', 'T', 'F', 2, 0, 0, 0 };
        String artifactKey = artifacts.storeResult(completed, glb).key();
        bootstrap.update("UPDATE ai_generation_jobs SET result_artifact_key=? WHERE generation_job_id=?", artifactKey, completed);
        var historyBody = mvc.perform(get("/api/ai-studio/generations/history").with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].modelUrl").value("/api/ai-studio/generations/" + completed + "/result"))
                .andReturn().getResponse().getContentAsString();
        assertThat(historyBody).doesNotContain(artifactKey, "resultArtifactKey", "result_artifact_key");
        mvc.perform(get("/api/ai-studio/generations/{id}/result", completed).with(authenticationFor(ownerId)))
                .andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(glb));
    }

    @Test
    void appRuntimeHasOnlyRequiredReadColumnsAndNoLegacyWritesOrSessionAccess() {
        assertThat(runtime.queryForObject("SELECT current_user", String.class)).isEqualTo("app_runtime");
        Integer ownerId = insertUser("acl-write-denial-owner");
        UUID jobId = insertJob(ownerId, "PENDING", Instant.parse("2026-11-26T08:00:00Z"));
        assertThatThrownBy(() -> runtime.update("INSERT INTO ai_generation_jobs (generation_job_id) VALUES (?)", UUID.randomUUID()))
                .hasRootCauseMessage("ERROR: permission denied for table ai_generation_jobs");
        assertThatThrownBy(() -> runtime.update("UPDATE ai_generation_jobs SET prompt='forbidden' WHERE generation_job_id=?", jobId))
                .hasRootCauseMessage("ERROR: permission denied for table ai_generation_jobs");
        assertThatThrownBy(() -> runtime.update("DELETE FROM ai_generation_jobs WHERE generation_job_id=?", jobId))
                .hasRootCauseMessage("ERROR: permission denied for table ai_generation_jobs");
        assertThat(runtime.queryForObject("SELECT has_table_privilege('public.ai_generation_jobs','SELECT')", Boolean.class)).isFalse();
        assertThat(runtime.queryForObject("SELECT has_table_privilege('public.ai_generation_jobs','INSERT')", Boolean.class)).isFalse();
        assertThat(runtime.queryForObject("SELECT has_table_privilege('public.ai_generation_jobs','UPDATE')", Boolean.class)).isFalse();
        assertThat(runtime.queryForObject("SELECT has_table_privilege('public.ai_generation_jobs','DELETE')", Boolean.class)).isFalse();
        assertThat(runtime.queryForObject("SELECT has_table_privilege('public.ai_generation_jobs','TRUNCATE')", Boolean.class)).isFalse();
        for (String column : new String[]{"generation_job_id", "user_id", "status", "created_at", "updated_at",
                "finished_at", "error_code", "error_message", "result_model_id", "retry_of", "result_artifact_key"}) {
            assertThat(runtime.queryForObject("SELECT has_column_privilege('app_runtime','public.ai_generation_jobs',?, 'SELECT')",
                    Boolean.class, column)).as("SELECT on %s", column).isTrue();
        }
        for (String column : new String[]{"prompt", "request_hash", "idempotency_key", "provider_reference",
                "input_artifact_key", "processing_lease_owner", "processing_lease_until", "next_attempt_at", "quality"}) {
            assertThat(runtime.queryForObject("SELECT has_column_privilege('app_runtime','public.ai_generation_jobs',?, 'SELECT')",
                    Boolean.class, column)).as("protected SELECT on %s", column).isFalse();
            assertThatThrownBy(() -> runtime.queryForObject(
                    "SELECT " + column + " FROM ai_generation_jobs LIMIT 1", Object.class))
                    .hasRootCauseMessage("ERROR: permission denied for table ai_generation_jobs");
        }
        assertThat(bootstrap.queryForObject("""
                SELECT NOT EXISTS (
                    SELECT 1 FROM information_schema.role_table_grants
                     WHERE table_schema='public' AND table_name='ai_generation_jobs' AND grantee='PUBLIC'
                ) AND NOT EXISTS (
                    SELECT 1 FROM information_schema.column_privileges
                     WHERE table_schema='public' AND table_name='ai_generation_jobs' AND grantee='PUBLIC'
                )
                """, Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("SELECT NOT EXISTS (SELECT 1 FROM pg_auth_members WHERE member='app_runtime'::regrole)",
                Boolean.class)).isTrue();
        assertThat(runtime.queryForObject("SELECT has_table_privilege('public.ai_generation_sessions','SELECT')", Boolean.class)).isFalse();
        assertThat(bootstrap.queryForObject("""
                SELECT NOT EXISTS (
                    SELECT 1 FROM pg_attribute
                     WHERE attrelid='public.ai_generation_sessions'::regclass AND attnum > 0 AND NOT attisdropped
                       AND (has_column_privilege('app_runtime','public.ai_generation_sessions',attname,'SELECT')
                         OR has_column_privilege('app_runtime','public.ai_generation_sessions',attname,'INSERT')
                         OR has_column_privilege('app_runtime','public.ai_generation_sessions',attname,'UPDATE'))
                ) AND NOT EXISTS (
                    SELECT 1 FROM information_schema.column_privileges
                     WHERE table_schema='public' AND table_name='ai_generation_sessions' AND grantee='PUBLIC'
                ) AND NOT EXISTS (
                    SELECT 1 FROM information_schema.role_table_grants
                     WHERE table_schema='public' AND table_name='ai_generation_sessions' AND grantee='PUBLIC'
                )
                """, Boolean.class)).isTrue();
        assertThat(bootstrap.queryForObject("""
                SELECT NOT EXISTS (
                    SELECT 1 FROM information_schema.column_privileges
                     WHERE table_schema='public' AND table_name='ai_generation_jobs'
                       AND grantee='app_runtime' AND privilege_type='SELECT'
                       AND column_name NOT IN ('generation_job_id','user_id','status','created_at','updated_at',
                           'finished_at','error_code','error_message','result_model_id','retry_of','result_artifact_key')
                )
                """, Boolean.class)).isTrue();
    }

    @Test
    void unavailableLegacyCreateAndRetryFailClosedBeforeProtectedEntityReads() throws Exception {
        Integer ownerId = insertUser("mutation-owner");
        UUID failed = insertJob(ownerId, "FAILED", Instant.parse("2026-11-26T08:00:00Z"));
        int before = bootstrap.queryForObject("SELECT count(*) FROM ai_generation_jobs WHERE user_id=?", Integer.class, ownerId);
        MockMultipartFile data = new MockMultipartFile("data", "", "application/json",
                "{\"prompt\":\"small lamp\",\"style\":\"modern\",\"inputMode\":\"text\"}"
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        mvc.perform(multipart("/api/ai-studio/generations").file(data)
                        .header("Idempotency-Key", "disabled-create-" + UUID.randomUUID())
                        .with(authenticationFor(ownerId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_PROVIDER_NOT_CONFIGURED"));
        mvc.perform(post("/api/ai-studio/generations/{id}/retry", failed)
                        .header("Idempotency-Key", "disabled-retry-" + UUID.randomUUID())
                        .with(authenticationFor(ownerId)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_PROVIDER_NOT_CONFIGURED"));
        assertThat(bootstrap.queryForObject("SELECT count(*) FROM ai_generation_jobs WHERE user_id=?", Integer.class, ownerId))
                .isEqualTo(before);
    }

    private static Integer insertUser(String suffix) {
        return bootstrap.queryForObject("""
                INSERT INTO users(name,email,password,role,status)
                VALUES (?, ?, 'test-only', 'USER', 'ACTIVE') RETURNING user_id
                """, Integer.class, "AI history " + suffix, suffix + "-" + UUID.randomUUID() + "@example.invalid");
    }

    private static UUID insertJob(Integer ownerId, String status, Instant createdAt) {
        return insertJob(ownerId, status, createdAt, UUID.randomUUID());
    }

    private static UUID insertJob(Integer ownerId, String status, Instant createdAt, UUID id) {
        bootstrap.update("""
                INSERT INTO ai_generation_jobs
                    (generation_job_id,user_id,idempotency_key,request_hash,prompt,style,quality,input_mode,
                     status,attempt_count,created_at,updated_at)
                VALUES (?, ?, ?, repeat('a',64), 'TEST_ONLY prompt', 'TEST_ONLY style',
                        'TEST_ONLY quality', 'text', ?, 0, ?, ?)
                """, id, ownerId, "history-" + id, status, Timestamp.from(createdAt), Timestamp.from(createdAt));
        return id;
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor authenticationFor(Integer ownerId) {
        User user = User.builder().id(ownerId).name("AI history user")
                .email("history-principal-" + ownerId + "@example.invalid").password("test-only")
                .role(Role.USER).status(UserStatus.ACTIVE).build();
        UserPrincipal principal = new UserPrincipal(user);
        return authentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                principal, null, principal.getAuthorities()));
    }
}
