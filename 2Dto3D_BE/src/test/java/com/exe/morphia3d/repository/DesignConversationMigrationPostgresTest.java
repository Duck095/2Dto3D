package com.exe.morphia3d.repository;

import com.exe.morphia3d.test.support.PostgresTestRoleProvisioning;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

@Testcontainers
class DesignConversationMigrationPostgresTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("conversation_disposable");
    static Flyway flyway(DataSource database, String target) {
        return Flyway.configure().dataSource(database).schemas("public").target(target).load();
    }

    @Test void legacyUpgradeBackfillsInputsAndRestrictsRuntimeToItsRequiredColumns() {
        var bootstrap = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),PG.getUsername(),PG.getPassword()));
        bootstrap.execute("CREATE ROLE test_migrator LOGIN NOINHERIT PASSWORD 'disposable_migrator'");
        PostgresTestRoleProvisioning.provisionMigrationRoles(bootstrap,"test_migrator");
        bootstrap.execute("GRANT USAGE, CREATE ON SCHEMA public TO test_migrator WITH GRANT OPTION");
        bootstrap.execute("ALTER ROLE app_runtime LOGIN PASSWORD 'disposable_runtime'");
        var database = new DriverManagerDataSource(PG.getJdbcUrl(),"test_migrator","disposable_migrator");
        flyway(database,"14").migrate();
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(bootstrap);
        flyway(database,"24").migrate();
        int owner = bootstrap.queryForObject("INSERT INTO users(name,email,password) VALUES ('Legacy','owner@example.invalid','test') RETURNING user_id",Integer.class);
        UUID project = UUID.randomUUID(), source = UUID.randomUUID();
        bootstrap.update("""
            INSERT INTO design_projects(project_id,owner_user_id,product_type,style_id,input_mode,original_idea,
                normalized_prompt,prompt_profile_version,status,create_idempotency_key,request_fingerprint)
            VALUES (?,?,'figure','cute','image','legacy idea','normalized','v1','DRAFT','first',repeat('a',64))
            """,project,owner);
        bootstrap.update("""
            INSERT INTO design_project_inputs(input_id,project_id,owner_user_id,input_order,artifact_key,mime_type,byte_size,sha256)
            VALUES (?,?,?,0,'existing-key','image/png',8,repeat('a',64))
            """,source,project,owner);
        var upgrade = flyway(database,"latest");
        assertThat(upgrade.migrate().migrationsExecuted).as("upgrade from V24 installs conversation storage").isGreaterThanOrEqualTo(1);
        upgrade.validate();
        assertThat(upgrade.migrate().migrationsExecuted).isZero();
        var runtime = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(),"app_runtime","disposable_runtime"));
        assertThat(runtime.queryForObject("select saved_revision from design_conversation_states where project_id=? and working_revision=1",Integer.class,project)).isEqualTo(1);
        assertThat(runtime.queryForObject("select original_idea from design_conversation_revisions where project_id=? and revision_no=1",String.class,project)).isEqualTo("legacy idea");
        assertThat(runtime.queryForObject("select artifact_key from design_conversation_inputs where input_id=? and project_id=?",String.class,source,project)).isEqualTo("existing-key");
        assertConversationPrivileges(runtime);
        for (String table : java.util.List.of("design_conversation_revisions","design_conversation_states","design_conversation_inputs")) {
            for (String privilege : java.util.List.of("SELECT","INSERT","UPDATE","DELETE","TRUNCATE")) {
                assertThat(runtime.queryForObject("select has_table_privilege(current_user,?,?)",Boolean.class,table,privilege))
                        .as("table-level %s on %s",privilege,table).isFalse();
            }
        }
        assertThat(runtime.update("update design_conversation_states set revision=2 where project_id=?",project)).isOne();
        assertSqlState(() -> runtime.update("update design_conversation_revisions set original_idea='mutated' where project_id=?",project),"42501");
        assertSqlState(() -> runtime.update("delete from design_conversation_inputs where project_id=?",project),"42501");
        assertSqlState(() -> runtime.update("update design_conversation_states set owner_user_id=0 where project_id=?",project),"42501");
        assertSqlState(() -> runtime.update("update design_conversation_states set working_revision=99,revision=99 where project_id=?",project),"23503");
        assertSqlState(() -> runtime.update("update design_conversation_states set revision=null where project_id=?",project),"23502");
        assertSqlState(() -> bootstrap.update("update design_conversation_revisions set style_id=repeat('x',65) where project_id=?",project),"22001");
        assertSqlState(() -> bootstrap.update("insert into design_conversation_inputs select * from design_conversation_inputs"),"23505");
        runtime.update("""
                insert into design_conversation_revisions(revision_id,project_id,owner_user_id,revision_no,product_type,style_id,
                    input_mode,original_idea,normalized_prompt,prompt_profile_version,request_fingerprint,saved_revision_after)
                select gen_random_uuid(),project_id,owner_user_id,2,product_type,style_id,input_mode,'revision two',
                    normalized_prompt,prompt_profile_version,request_fingerprint,2 from design_conversation_revisions where project_id=?
                """,project);
        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertSqlState(() -> runtime.update("update design_conversation_states set working_revision=null, saved_revision=1 where project_id=?",project),"23514"),
                () -> assertSqlState(() -> runtime.update("update design_conversation_states set working_revision=1, saved_revision=2 where project_id=?",project),"23514")
        );
    }

    private static void assertConversationPrivileges(JdbcTemplate runtime) {
        Map<String,Set<String>> readableAndInsertable = Map.of(
                "design_conversation_states", Set.of("project_id","owner_user_id","revision","working_revision","saved_revision"),
                "design_conversation_revisions", Set.of("revision_id","project_id","owner_user_id","revision_no","product_type",
                        "keychain_variant","style_id","input_mode","original_idea","normalized_prompt","prompt_profile_version",
                        "idempotency_key","request_fingerprint","saved_revision_after","created_at"),
                "design_conversation_inputs", Set.of("input_id","project_id","owner_user_id","revision_id","input_order",
                        "artifact_key","mime_type","byte_size","sha256","client_slot","view_hint"));
        for (var entry : readableAndInsertable.entrySet()) {
            String table = entry.getKey();
            Set<String> mutable = table.equals("design_conversation_states")
                    ? Set.of("revision","working_revision","saved_revision") : Set.of();
            for (String privilege : List.of("SELECT","INSERT","UPDATE","REFERENCES")) {
                var actual = runtime.queryForList("""
                        select a.attname from pg_catalog.pg_attribute a
                        where a.attrelid = cast(? as regclass) and a.attnum > 0 and not a.attisdropped
                            and has_column_privilege(current_user, a.attrelid, a.attnum, ?)
                        """,String.class,"public."+table,privilege);
                Set<String> expected = switch (privilege) {
                    case "SELECT", "INSERT" -> entry.getValue();
                    case "UPDATE" -> mutable;
                    default -> Set.of();
                };
                assertThat(actual).as("%s %s column allowlist",table,privilege)
                        .containsExactlyInAnyOrderElementsOf(expected);
            }
            var publicGrants = runtime.queryForList("""
                    select acl.privilege_type
                    from pg_catalog.pg_class r, lateral aclexplode(coalesce(r.relacl, acldefault('r', r.relowner))) acl
                    where r.oid = cast(? as regclass) and acl.grantee = 0
                    union all
                    select acl.privilege_type
                    from pg_catalog.pg_attribute a, lateral aclexplode(a.attacl) acl
                    where a.attrelid = cast(? as regclass) and a.attnum > 0 and not a.attisdropped and acl.grantee = 0
                    """,String.class,"public."+table,"public."+table);
            assertThat(publicGrants).as("PUBLIC table and column grants on %s",table).isEmpty();
        }
    }

    static void assertSqlState(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code) {
        assertThatThrownBy(action).rootCause().isInstanceOfSatisfying(java.sql.SQLException.class,
                sql -> assertThat(sql.getSQLState()).isEqualTo(code));
    }
}
