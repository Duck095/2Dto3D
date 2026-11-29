package com.exe.morphia3d.repository;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.exe.morphia3d.test.support.PostgresTestRoleProvisioning;

final class DesignPipelineTestDatabaseSetup {
    private DesignPipelineTestDatabaseSetup() { }

    static void migratePostgres16(String url, String username, String password) {
        var dataSource = new DriverManagerDataSource(url, username, password);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        PostgresTestRoleProvisioning.provisionMigrationRoles(jdbc, username);

        flyway(dataSource, MigrationVersion.fromVersion("14")).migrate();
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(jdbc);
        Flyway allVersions = flyway(dataSource, null);
        allVersions.migrate();
        allVersions.validate();
    }

    static UUID insertRevision(JdbcTemplate jdbc, UUID projectId, int ownerId, int number, String prompt, String inputMode) {
        return jdbc.queryForObject("""
                INSERT INTO design_conversation_revisions
                    (revision_id,project_id,owner_user_id,revision_no,product_type,style_id,input_mode,
                     normalized_prompt,prompt_profile_version,request_fingerprint)
                VALUES (gen_random_uuid(),?,?,?,'figure','chibi-collectible',?,?,'v1',repeat('a',64))
                RETURNING revision_id
                """, UUID.class, projectId, ownerId, number, inputMode, prompt);
    }

    private static Flyway flyway(javax.sql.DataSource dataSource, MigrationVersion target) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").cleanDisabled(true);
        if (target != null) configuration.target(target);
        return configuration.load();
    }
}
