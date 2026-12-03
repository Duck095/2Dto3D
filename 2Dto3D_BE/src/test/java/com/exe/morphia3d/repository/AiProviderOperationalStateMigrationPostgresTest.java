package com.exe.morphia3d.repository;

import com.exe.morphia3d.test.support.PostgresTestRoleProvisioning;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class AiProviderOperationalStateMigrationPostgresTest {
    private static final String APP_RUNTIME_PASSWORD = "disposable_provider_runtime";
    private static final String PROVIDER_ADMIN_PASSWORD = "disposable_provider_admin";
    private static final String MIGRATION_ROLE = "ai_provider_state_migrator";
    private static final String MIGRATION_PASSWORD = "disposable_provider_migrator";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("postgres")
            .withUsername("ai_provider_state_test")
            .withPassword("ai_provider_state_test_only");

    @Test
    void freshV32SeedsOnlyDisabledProvidersAndRestrictsRuntimeMutation() {
        createDatabase("ai_provider_state_fresh");
        JdbcTemplate bootstrap = bootstrap("ai_provider_state_fresh");
        DataSource fresh = provision("ai_provider_state_fresh", bootstrap);

        Flyway throughV14 = flyway(fresh, MigrationVersion.fromVersion("14"));
        assertThat(throughV14.migrate().migrationsExecuted).isEqualTo(14);
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(bootstrap);
        Flyway flyway = flyway(fresh, null);
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(19);
        flyway.validate();
        assertThat(bootstrap.queryForObject("""
                SELECT count(*) FROM public.flyway_schema_history WHERE success AND version::int BETWEEN 1 AND 32
                """, Integer.class)).isEqualTo(32);
        assertThat(bootstrap.queryForObject("""
                SELECT max(version::int) FROM public.flyway_schema_history WHERE success
                """, Integer.class)).isEqualTo(33);
        DesignPipelineMigrationPostgresTest.validateDesignEntityMappings(
                POSTGRES.getJdbcUrl().replace("/postgres?", "/ai_provider_state_fresh?"),
                POSTGRES.getUsername(), POSTGRES.getPassword());

        assertThat(bootstrap.queryForList("""
                SELECT provider_key FROM public.ai_provider_operational_state ORDER BY provider_key
                """, String.class)).containsExactly("GPT_IMAGE", "MESHY");
        assertThat(bootstrap.queryForList("""
                SELECT provider_key FROM public.ai_provider_operational_state
                 WHERE dispatch_enabled OR NOT emergency_stopped OR updated_by_user_id IS NOT NULL OR version <> 0
                """, String.class)).isEmpty();
        assertSqlState(() -> bootstrap.update("""
                INSERT INTO public.ai_provider_operational_state(provider_key) VALUES ('OTHER_PROVIDER')
                """), "23514");
        assertThat(bootstrap.queryForList("""
                SELECT column_name FROM information_schema.columns
                 WHERE table_schema='public' AND table_name='ai_provider_operational_state'
                ORDER BY ordinal_position
                """, String.class)).containsExactly("provider_key", "dispatch_enabled", "emergency_stopped",
                "updated_by_user_id", "updated_at", "version");
        assertThat(bootstrap.queryForObject("""
                SELECT pg_catalog.pg_get_userbyid(relowner) FROM pg_catalog.pg_class
                 WHERE oid='public.ai_provider_operational_state'::regclass
                """, String.class)).isEqualTo("ai_provider_control_owner");

        runtimeLogin(bootstrap);
        JdbcTemplate runtime = new JdbcTemplate(databaseAs("ai_provider_state_fresh", "app_runtime", APP_RUNTIME_PASSWORD));
        JdbcTemplate providerAdmin = new JdbcTemplate(databaseAs("ai_provider_state_fresh", "ai_provider_admin",
                PROVIDER_ADMIN_PASSWORD));
        assertRuntimePrivileges(runtime);
        assertProviderAdminPrivileges(providerAdmin);
        var firstWorkerStateView = new com.exe.morphia3d.design.AiProviderOperationalStateService(runtime);
        var secondWorkerStateView = new com.exe.morphia3d.design.AiProviderOperationalStateService(runtime);
        assertThat(firstWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.GPT_IMAGE, true)).isFalse();
        assertThat(firstWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.MESHY, true)).isFalse();
        Integer adminId = insertUser(bootstrap, "ADMIN");
        Integer userId = insertUser(bootstrap, "USER");

        assertSqlState(() -> runtime.queryForObject("""
                SELECT version FROM public.admin_set_ai_provider_operational_state(
                    'GPT_IMAGE', TRUE, FALSE, ?, 0)
                """, Long.class, adminId), "42501");
        assertSqlState(() -> runtime.execute("SET ROLE ai_provider_admin"), "42501");
        assertThat(providerAdmin.queryForObject("""
                SELECT version FROM public.admin_set_ai_provider_operational_state(
                    'GPT_IMAGE', TRUE, FALSE, ?, 0)
                """, Long.class, adminId)).isEqualTo(1L);
        assertThat(firstWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.GPT_IMAGE, true)).isTrue();
        assertThat(secondWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.GPT_IMAGE, true)).isTrue();
        assertThat(secondWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.MESHY, true)).isFalse();
        assertThat(providerAdmin.queryForList("""
                SELECT count(*) FROM public.admin_set_ai_provider_operational_state(
                    'GPT_IMAGE', FALSE, TRUE, ?, 0)
                """, Integer.class, adminId)).containsExactly(0);
        assertSqlState(() -> providerAdmin.queryForObject("""
                SELECT version FROM public.admin_set_ai_provider_operational_state(
                    'MESHY', TRUE, FALSE, ?, 0)
                """, Long.class, userId), "42501");
        assertSqlState(() -> providerAdmin.queryForObject("""
                SELECT version FROM public.admin_set_ai_provider_operational_state(
                    'MESHY', TRUE, FALSE, ?, 0)
                """, Long.class, insertUser(bootstrap, "ADMIN", "UNACTIVE")), "42501");
        assertSqlState(() -> runtime.update("""
                UPDATE public.ai_provider_operational_state SET dispatch_enabled=FALSE WHERE provider_key='GPT_IMAGE'
                """), "42501");
        assertThat(providerAdmin.queryForObject("""
                SELECT version FROM public.admin_set_ai_provider_operational_state(
                    'GPT_IMAGE', FALSE, TRUE, ?, 1)
                """, Long.class, adminId)).isEqualTo(2L);
        assertThat(providerAdmin.queryForList("""
                SELECT version FROM public.admin_set_ai_provider_operational_state(
                    'GPT_IMAGE', TRUE, FALSE, ?, 1)
                """, Long.class, adminId)).isEmpty();
        assertThat(firstWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.GPT_IMAGE, true)).isFalse();
        assertThat(secondWorkerStateView.isEnabled(com.exe.morphia3d.design.AiProviderKey.GPT_IMAGE, true)).isFalse();
        assertThat(bootstrap.queryForObject("""
                SELECT dispatch_enabled AND NOT emergency_stopped FROM public.ai_provider_operational_state
                 WHERE provider_key='GPT_IMAGE'
                """, Boolean.class)).isFalse();
    }

    @Test
    void upgradesV27ThroughV32AndValidatesWithoutReplayingEarlierMigrations() {
        createDatabase("ai_provider_state_upgrade");
        JdbcTemplate upgradeBootstrap = bootstrap("ai_provider_state_upgrade");
        DataSource upgradeDataSource = provision("ai_provider_state_upgrade", upgradeBootstrap);

        Flyway throughV14 = flyway(upgradeDataSource, MigrationVersion.fromVersion("14"));
        assertThat(throughV14.migrate().migrationsExecuted).isEqualTo(14);
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(upgradeBootstrap);
        Flyway throughV27 = flyway(upgradeDataSource, MigrationVersion.fromVersion("27"));
        assertThat(throughV27.migrate().migrationsExecuted).isEqualTo(13);
        throughV27.validate();

        Flyway upgrade = flyway(upgradeDataSource, MigrationVersion.fromVersion("32"));
        assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(5);
        upgrade.validate();
        assertThat(upgrade.migrate().migrationsExecuted).isZero();
        JdbcTemplate upgraded = upgradeBootstrap;
        assertThat(upgraded.queryForList("""
                SELECT provider_key FROM public.ai_provider_operational_state ORDER BY provider_key
                """, String.class)).containsExactly("GPT_IMAGE", "MESHY");
        DesignPipelineMigrationPostgresTest.validateDesignEntityMappings(
                POSTGRES.getJdbcUrl().replace("/postgres?", "/ai_provider_state_upgrade?"),
                POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static JdbcTemplate bootstrap(String database) {
        return new JdbcTemplate(databaseAs(database, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static void createDatabase(String database) {
        JdbcTemplate postgres = bootstrap("postgres");
        Boolean exists = postgres.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_database WHERE datname=?)",
                Boolean.class, database);
        if (!Boolean.TRUE.equals(exists)) postgres.execute("CREATE DATABASE " + database);
    }

    private static DataSource databaseAs(String database, String username, String password) {
        String base = POSTGRES.getJdbcUrl();
        return new DriverManagerDataSource(base.substring(0, base.lastIndexOf('/') + 1) + database, username, password);
    }

    private static DataSource provision(String database, JdbcTemplate bootstrap) {
        Boolean migrationRoleExists = bootstrap.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_roles WHERE rolname=?)
                """, Boolean.class, MIGRATION_ROLE);
        if (!Boolean.TRUE.equals(migrationRoleExists)) {
            bootstrap.execute("CREATE ROLE " + MIGRATION_ROLE + " LOGIN NOINHERIT PASSWORD '" + MIGRATION_PASSWORD + "'");
        }
        PostgresTestRoleProvisioning.provisionMigrationRoles(bootstrap, MIGRATION_ROLE);
        bootstrap.execute("GRANT USAGE, CREATE ON SCHEMA public TO " + MIGRATION_ROLE + " WITH GRANT OPTION");
        bootstrap.execute("ALTER ROLE app_runtime LOGIN PASSWORD '" + APP_RUNTIME_PASSWORD + "'");
        return databaseAs(database, MIGRATION_ROLE, MIGRATION_PASSWORD);
    }

    private static Flyway flyway(DataSource dataSource, MigrationVersion target) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").cleanDisabled(true);
        if (target != null) configuration.target(target);
        return configuration.load();
    }

    private static Integer insertUser(JdbcTemplate jdbc, String role) {
        return insertUser(jdbc, role, "ACTIVE");
    }

    private static Integer insertUser(JdbcTemplate jdbc, String role, String status) {
        return jdbc.queryForObject("""
                INSERT INTO users(name,email,password,role,status)
                VALUES ('Provider test actor',?, 'fixture-only', ?, ?) RETURNING user_id
                """, Integer.class, role.toLowerCase() + "-provider-" + status.toLowerCase() + "@example.invalid",
                role, status);
    }

    private static void runtimeLogin(JdbcTemplate bootstrap) {
        bootstrap.execute("ALTER ROLE app_runtime LOGIN PASSWORD '" + APP_RUNTIME_PASSWORD + "'");
    }

    private static void assertRuntimePrivileges(JdbcTemplate runtime) {
        assertThat(runtime.queryForObject("""
                SELECT has_table_privilege(current_user,'public.ai_provider_operational_state','SELECT')
                """, Boolean.class)).isTrue();
        assertThat(runtime.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM pg_catalog.pg_proc p
                  CROSS JOIN LATERAL pg_catalog.aclexplode(COALESCE(p.proacl, pg_catalog.acldefault('f', p.proowner))) a
                  WHERE p.oid='public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)'::regprocedure
                    AND a.grantee=0 AND a.privilege_type='EXECUTE')
                """, Boolean.class)).isFalse();
        for (String privilege : List.of("INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
            assertThat(runtime.queryForObject("""
                    SELECT has_table_privilege(current_user,'public.ai_provider_operational_state',?)
                    """, Boolean.class, privilege)).as("no table-level %s", privilege).isFalse();
        }
        assertThat(runtime.queryForObject("""
                SELECT has_function_privilege(current_user,
                    'public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)','EXECUTE')
                """, Boolean.class)).isFalse();
        for (String privilege : List.of("INSERT", "UPDATE", "REFERENCES")) {
            assertThat(runtime.queryForList("""
                    SELECT a.attname FROM pg_catalog.pg_attribute a
                     WHERE a.attrelid='public.ai_provider_operational_state'::regclass
                       AND a.attnum>0 AND NOT a.attisdropped
                       AND has_column_privilege(current_user,a.attrelid,a.attnum,?)
                    """, String.class, privilege)).as("no column-level %s", privilege).isEmpty();
        }
        assertThat(runtime.queryForObject("""
                SELECT NOT pg_catalog.pg_has_role(current_user,'ai_provider_control_owner','MEMBER')
                """, Boolean.class)).isTrue();
    }

    private static void assertProviderAdminPrivileges(JdbcTemplate admin) {
        assertThat(admin.queryForObject("SELECT current_user", String.class)).isEqualTo("ai_provider_admin");
        assertThat(admin.queryForObject("""
                SELECT has_function_privilege(current_user,
                    'public.admin_set_ai_provider_operational_state(text,boolean,boolean,integer,bigint)','EXECUTE')
                """, Boolean.class)).isTrue();
        assertThat(admin.queryForObject("SELECT has_schema_privilege(current_user,'public','CREATE')", Boolean.class))
                .isFalse();
        assertThat(admin.queryForObject("""
                SELECT has_table_privilege(current_user,'public.ai_provider_operational_state','SELECT')
                    OR has_table_privilege(current_user,'public.ai_provider_operational_state','UPDATE')
                """, Boolean.class)).isFalse();
        assertThat(admin.queryForObject("""
                SELECT NOT rolsuper AND NOT rolcreatedb AND NOT rolcreaterole AND NOT rolreplication
                    AND NOT rolbypassrls AND NOT rolinherit
                FROM pg_catalog.pg_roles WHERE rolname=current_user
                """, Boolean.class)).isTrue();
    }

    private static void assertSqlState(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String expected) {
        assertThatThrownBy(action).rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,
                sql -> assertThat(sql.getSQLState()).isEqualTo(expected));
    }
}
