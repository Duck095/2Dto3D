package com.exe.morphia3d.controller;

import com.exe.morphia3d.Morphia3dApplication;
import com.exe.morphia3d.entity.Model3d;
import com.exe.morphia3d.entity.ModelPart;
import com.exe.morphia3d.entity.User;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.enums.ModelStatus;
import com.exe.morphia3d.enums.ModelType;
import com.exe.morphia3d.enums.Role;
import com.exe.morphia3d.enums.UserStatus;
import com.exe.morphia3d.repository.MediaAssetRepository;
import com.exe.morphia3d.repository.Model3dRepository;
import com.exe.morphia3d.repository.ModelPartRepository;
import com.exe.morphia3d.repository.UserRepository;
import com.exe.morphia3d.security.JwtUtil;
import com.exe.morphia3d.security.UserDetailsServiceImpl;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.test.support.PostgresTestRoleProvisioning;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@SpringBootTest(classes = Morphia3dApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProductApiPostgresSmokeTest {
    private static final String DATABASE = "product_api_qa";
    private static final String SEARCH_TERM = "SYS03QA";
    private static final int ACTIVE_PRODUCT_COUNT = 15;

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName(DATABASE)
            .withUsername("product_api_qa")
            .withPassword("product_api_qa_only");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private Model3dRepository modelRepository;
    @Autowired private ModelPartRepository partRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private UserDetailsServiceImpl userDetailsService;

    @MockitoBean private GlbAssetProvider glbAssetProvider;

    private final RestTemplate http = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<Integer> fixtureModelIds = new ArrayList<>();
    private final List<Integer> fixturePartIds = new ArrayList<>();
    private final List<Long> fixtureMediaAssetIds = new ArrayList<>();
    private final List<Integer> fixtureUserIds = new ArrayList<>();
    private final List<String> fixtureCatalogColorNames = new ArrayList<>();
    private final List<String> fixtureCatalogMaterialNames = new ArrayList<>();
    private Process viteProcess;

    @LocalServerPort
    private int port;

    @AfterEach
    void removeOnlyThisTestFixtures() {
        stopVite();
        for (String materialName : fixtureCatalogMaterialNames) {
            jdbc.update("DELETE FROM material_colors WHERE material_id IN (SELECT material_id FROM materials WHERE name=?)", materialName);
            jdbc.update("DELETE FROM materials WHERE name=?", materialName);
        }
        for (String colorName : fixtureCatalogColorNames) {
            jdbc.update("DELETE FROM colors WHERE name=?", colorName);
        }
        partRepository.deleteAllById(fixturePartIds);
        fixtureMediaAssetIds.forEach(id -> jdbc.update("UPDATE model_3d SET media_asset_id=NULL WHERE media_asset_id=?", id));
        modelRepository.deleteAllById(fixtureModelIds);
        fixtureMediaAssetIds.forEach(id -> jdbc.update("DELETE FROM media_asset WHERE id=?", id));
        userRepository.deleteAllById(fixtureUserIds);
        fixturePartIds.clear();
        fixtureModelIds.clear();
        fixtureMediaAssetIds.clear();
        fixtureUserIds.clear();
        fixtureCatalogMaterialNames.clear();
        fixtureCatalogColorNames.clear();
    }

    @DynamicPropertySource
    static void configureDisposablePostgres(DynamicPropertyRegistry registry) {
        if (!POSTGRES.isRunning()) {
            POSTGRES.start();
        }
        JdbcTemplate bootstrap = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        bootstrap.execute("CREATE ROLE test_migrator LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD 'test-migrator-only'");
        PostgresTestRoleProvisioning.provisionMigrationRoles(bootstrap, "test_migrator");
        bootstrap.execute("GRANT USAGE, CREATE ON SCHEMA public TO test_migrator WITH GRANT OPTION");
        var migrator = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), "test_migrator", "test-migrator-only");
        Flyway.configure()
                .dataSource(migrator)
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("14"))
                .load().migrate();
        PostgresTestRoleProvisioning.grantSnapshotReferencePrivileges(bootstrap);
        Flyway.configure()
                .dataSource(migrator)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "false");
    }

    @Test
    void postgresBackedBackendServesFilteredPagedAndVisibleCatalogOverHttp() throws Exception {
        seedCatalogFixture();
        assertThat(port).isPositive();
        assertThat(jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank", String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "25", "26", "27", "28", "29", "30", "31", "32", "33");

        JsonNode firstPage = getJson("/api/products?page=0&size=12&sort=newest", HttpStatus.OK);
        JsonNode secondPage = getJson("/api/products?page=1&size=12&sort=newest", HttpStatus.OK);
        assertThat(firstPage.path("page").asInt()).isZero();
        assertThat(firstPage.path("size").asInt()).isEqualTo(12);
        assertThat(firstPage.path("totalElements").asLong()).isEqualTo(ACTIVE_PRODUCT_COUNT);
        assertThat(firstPage.path("totalPages").asInt()).isEqualTo(2);
        assertThat(firstPage.path("items")).hasSize(12);
        assertThat(secondPage.path("page").asInt()).isEqualTo(1);
        assertThat(secondPage.path("totalElements").asLong()).isEqualTo(ACTIVE_PRODUCT_COUNT);
        assertThat(secondPage.path("items")).hasSize(3);

        List<Integer> pageIds = new ArrayList<>();
        List<String> newestNames = new ArrayList<>();
        firstPage.path("items").forEach(item -> {
            pageIds.add(item.path("id").asInt());
            newestNames.add(item.path("name").asText());
        });
        secondPage.path("items").forEach(item -> {
            pageIds.add(item.path("id").asInt());
            newestNames.add(item.path("name").asText());
        });
        assertThat(new HashSet<>(pageIds)).hasSize(ACTIVE_PRODUCT_COUNT);
        assertThat(newestNames).containsExactlyElementsOf(expectedNamesDescending());

        JsonNode search = getJson("/api/products?page=0&size=12&q=" + SEARCH_TERM, HttpStatus.OK);
        assertThat(search.path("totalElements").asLong()).isEqualTo(ACTIVE_PRODUCT_COUNT);
        assertThat(search.path("items")).hasSize(12);
        search.path("items").forEach(item -> assertThat(item.path("name").asText()).contains(SEARCH_TERM));

        JsonNode nameSorted = getJson("/api/products?page=0&size=12&sort=name_asc", HttpStatus.OK);
        assertThat(nameSorted.path("items")).hasSize(12);
        assertThat(names(nameSorted)).containsExactlyElementsOf(expectedNamesAscending().subList(0, 12));

        int publicId = fixtureModelIds.get(0);
        JsonNode detail = getJson("/api/products/" + publicId, HttpStatus.OK);
        assertThat(detail.path("id").asInt()).isEqualTo(publicId);
        assertThat(detail.path("name").asText()).isEqualTo(expectedName(1));
        assertThat(detail.path("slug").asText()).isEqualTo("sys03qa-product-01");
        assertThat(detail.path("description").asText()).isEqualTo("Public catalog detail fixture");
        assertThat(detail.path("category").asText()).isEqualTo("CatalogQA");
        assertThat(detail.path("sizeXMm").asDouble()).isEqualTo(120.5);
        assertThat(detail.path("sizeYMm").asDouble()).isEqualTo(80.25);
        assertThat(detail.path("sizeZMm").asDouble()).isEqualTo(42.75);
        assertThat(detail.path("images")).isEmpty();
        assertThat(detail.path("model3dUrl").isNull()).isTrue();
        assertThat(detail.path("modelParts")).hasSize(2);
        assertThat(detail.path("modelParts").get(0).path("name").asText()).isEqualTo("Base");
        assertThat(detail.path("modelParts").get(0).path("key").asText()).isEqualTo("base");

        getJson("/api/products/2000000000", HttpStatus.NOT_FOUND);
        getJson("/api/products/" + fixtureModelIds.get(ACTIVE_PRODUCT_COUNT), HttpStatus.NOT_FOUND);
        getJson("/api/products/" + fixtureModelIds.get(ACTIVE_PRODUCT_COUNT + 1), HttpStatus.NOT_FOUND);
        getJson("/api/products/" + fixtureModelIds.get(ACTIVE_PRODUCT_COUNT + 2), HttpStatus.NOT_FOUND);
    }

    @Test
    void springBackendStreamsPrivateDraftGlbToThreeJsWithAuthorizationRangeAndCors() throws Exception {
        startVite();
        byte[] fixture = minimalGlb();
        User admin = saveFixtureUser(Role.ADMIN);
        User user = saveFixtureUser(Role.USER);
        String adminToken = jwtUtil.generateToken(userDetailsService.loadUserByUsername(admin.getEmail()));
        String userToken = jwtUtil.generateToken(userDetailsService.loadUserByUsername(user.getEmail()));

        Model3d draft = model("A2 private GLB fixture", "a2-private-glb-" + UUID.randomUUID(),
                ModelType.DESIGNER_MODEL, ModelStatus.PENDING);
        draft = modelRepository.saveAndFlush(draft);
        fixtureModelIds.add(draft.getId());

        UUID operationId = UUID.randomUUID();
        Long assetId = jdbc.queryForObject("""
                INSERT INTO media_asset(operation_id, media_kind, provider, cloud_name, provider_asset_id,
                    public_id, resource_type, delivery_type, format, byte_count, provider_version, secure_url, state)
                VALUES (?, 'MODEL_3D', 'CLOUDINARY', 'test-cloud', ?, 'pending-fixture', 'raw', 'authenticated',
                    'glb', ?, 42, 'pending-fixture', 'ATTACHED') RETURNING id
                """, Long.class, operationId, "browser-fixture-" + UUID.randomUUID(), fixture.length);
        fixtureMediaAssetIds.add(assetId);
        String publicId = "product-media/models/" + operationId + "/" + assetId + ".glb";
        String secureUrl = "https://res.cloudinary.com/test-cloud/raw/authenticated/v42/" + publicId;
        jdbc.update("UPDATE media_asset SET public_id=?, secure_url=? WHERE id=?", publicId, secureUrl, assetId);
        jdbc.update("UPDATE model_3d SET media_asset_id=? WHERE model_id=?", assetId, draft.getId());

        when(glbAssetProvider.open(any(), anyString(), nullable(String.class))).thenAnswer(invocation -> {
            String method = invocation.getArgument(1);
            String range = invocation.getArgument(2);
            if (range == null) {
                return new GlbStream(200, fixture.length, 52_428_800L, null, "model/gltf-binary",
                        "HEAD".equals(method) ? null : new ByteArrayInputStream(fixture));
            }
            Matcher matcher = Pattern.compile("bytes=(\\d+)-(\\d*)").matcher(range);
            if (!matcher.matches()) throw new IllegalArgumentException("Unexpected test range");
            int start = Integer.parseInt(matcher.group(1));
            int end = matcher.group(2).isEmpty() ? fixture.length - 1
                    : Math.min(Integer.parseInt(matcher.group(2)), fixture.length - 1);
            byte[] chunk = java.util.Arrays.copyOfRange(fixture, start, end + 1);
            return new GlbStream(206, chunk.length, 52_428_800L,
                    "bytes " + start + "-" + end + "/" + fixture.length, "model/gltf-binary",
                    new ByteArrayInputStream(chunk));
        });

        Path frontend = Path.of(System.getProperty("user.dir")).getParent().resolve("2Dto3D_FE");
        Path browserLog = browserLogFile();
        ProcessBuilder browserCommand = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test",
                "--config=playwright.e2e.config.js", "playwright-e2e/private-glb-spring.e2e.js")
                .directory(frontend.toFile())
                .redirectErrorStream(true)
                .redirectOutput(browserLog.toFile());
        browserCommand.environment().put("GLB_BACKEND_URL", "http://127.0.0.1:" + port);
        browserCommand.environment().put("GLB_ADMIN_JWT", adminToken);
        browserCommand.environment().put("GLB_USER_JWT", userToken);
        browserCommand.environment().put("GLB_PRODUCT_ID", draft.getId().toString());
        Process browserTest = browserCommand.start();
        boolean exited = browserTest.waitFor(120, java.util.concurrent.TimeUnit.SECONDS);
        if (!exited) browserTest.destroyForcibly();
        assertThat(exited).as("Spring-backed Three.js Playwright process should finish in time; output: %s", browserLog).isTrue();
        assertThat(browserTest.exitValue()).as("Spring-backed Three.js Playwright process exit code; output: %s", browserLog).isZero();
    }

    @Test
    void springBackendPersistsIndependentMaterialAndColorCatalogInAdminBrowser() throws Exception {
        startVite();
        String runId = "CAT" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String firstColor = "Ocean " + runId;
        String secondColor = "Rose " + runId;
        String materialName = "PLA " + runId;
        fixtureCatalogColorNames.addAll(List.of(firstColor, secondColor));
        fixtureCatalogMaterialNames.add(materialName);

        User admin = saveFixtureUser(Role.ADMIN);
        String adminToken = jwtUtil.generateToken(userDetailsService.loadUserByUsername(admin.getEmail()));
        Path frontend = Path.of(System.getProperty("user.dir")).getParent().resolve("2Dto3D_FE");
        Path browserLog = browserLogFile();
        ProcessBuilder browserCommand = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test",
                "--config=playwright.e2e.config.js", "playwright-e2e/admin-material-catalog.e2e.js")
                .directory(frontend.toFile())
                .redirectErrorStream(true)
                .redirectOutput(browserLog.toFile());
        browserCommand.environment().put("ADMIN_CATALOG_BACKEND_URL", "http://127.0.0.1:" + port);
        browserCommand.environment().put("ADMIN_CATALOG_JWT", adminToken);
        browserCommand.environment().put("ADMIN_CATALOG_RUN_ID", runId);
        Process browserTest = browserCommand.start();
        boolean exited = browserTest.waitFor(120, java.util.concurrent.TimeUnit.SECONDS);
        if (!exited) browserTest.destroyForcibly();
        assertThat(exited).as("Spring-backed material catalog Playwright process should finish in time; output: %s", browserLog).isTrue();
        assertThat(browserTest.exitValue()).as("Spring-backed material catalog Playwright process exit code; output: %s", browserLog).isZero();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM colors WHERE name IN (?, ?)", Integer.class, firstColor, secondColor)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM materials WHERE name=?", Integer.class, materialName)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM material_colors mc
                JOIN materials m ON m.material_id=mc.material_id
                JOIN colors c ON c.color_id=mc.color_id
                WHERE m.name=? AND c.name=?
                """, Integer.class, materialName, firstColor)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM material_colors mc
                JOIN materials m ON m.material_id=mc.material_id
                JOIN colors c ON c.color_id=mc.color_id
                WHERE m.name=? AND c.name=?
                """, Integer.class, materialName, secondColor)).isZero();
    }

    private User saveFixtureUser(Role role) {
        String email = "a2-" + UUID.randomUUID() + "@example.invalid";
        User saved = userRepository.saveAndFlush(User.builder()
                .name("A2 isolated fixture")
                .email(email)
                .password("test-only-not-a-login-credential")
                .role(role)
                .status(UserStatus.ACTIVE)
                .build());
        fixtureUserIds.add(saved.getId());
        return saved;
    }

    private byte[] minimalGlb() {
        byte[] json = "{\"asset\":{\"version\":\"2.0\"},\"scene\":0,\"scenes\":[{\"nodes\":[]}],\"nodes\":[]}"
                .getBytes(StandardCharsets.UTF_8);
        int paddedLength = (json.length + 3) & ~3;
        ByteBuffer buffer = ByteBuffer.allocate(20 + paddedLength).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[]{'g', 'l', 'T', 'F'});
        buffer.putInt(2);
        buffer.putInt(20 + paddedLength);
        buffer.putInt(paddedLength);
        buffer.putInt(0x4e4f534a);
        buffer.put(json);
        while (buffer.position() < buffer.capacity()) buffer.put((byte) 0x20);
        return buffer.array();
    }

    @Test
    void publicProductDetailServesOnlyAttachedValidatedGlbForActiveProducts() throws Exception {
        Model3d active = modelRepository.saveAndFlush(model("SYS03QA media accepted", "sys03qa-media-accepted",
                ModelType.DESIGNER_MODEL, ModelStatus.ACTIVE));
        Model3d pending = modelRepository.saveAndFlush(model("SYS03QA media pending", "sys03qa-media-pending",
                ModelType.DESIGNER_MODEL, ModelStatus.PENDING));
        fixtureModelIds.add(active.getId());
        fixtureModelIds.add(pending.getId());
        UUID operationId = java.util.UUID.randomUUID();
        Long assetId = jdbc.queryForObject("""
                INSERT INTO media_asset(operation_id, media_kind, provider, cloud_name, provider_asset_id,
                    public_id, resource_type, delivery_type, format, byte_count, provider_version, secure_url, state)
                VALUES (?, 'MODEL_3D', 'CLOUDINARY', 'test-cloud', 'test-provider-asset', ?, 'raw', 'upload',
                    'glb', 128, 42, ?, 'ATTACHED') RETURNING id
                """, Long.class, operationId, "product-media/models/" + operationId + "/asset.glb",
                "https://res.cloudinary.com/test-cloud/raw/upload/v42/product-media/models/"
                        + operationId + "/asset.glb");
        fixtureMediaAssetIds.add(assetId);
        jdbc.update("UPDATE media_asset SET public_id=?, secure_url=? WHERE id=?",
                "product-media/models/" + operationId + "/" + assetId + ".glb",
                "https://res.cloudinary.com/test-cloud/raw/upload/v42/product-media/models/"
                        + operationId + "/" + assetId + ".glb", assetId);
        jdbc.update("UPDATE model_3d SET media_asset_id=? WHERE model_id=?", assetId, active.getId());

        JsonNode activeDetail = getJson("/api/products/" + active.getId(), HttpStatus.OK);
        assertThat(activeDetail.path("model3dUrl").asText()).isEqualTo(
                "/api/products/" + active.getId() + "/model3d");
        assertThat(activeDetail.path("modelMeshAppearances").isArray()).isTrue();
        assertThat(activeDetail.path("modelMeshAppearances")).isEmpty();
        getJson("/api/products/" + pending.getId(), HttpStatus.NOT_FOUND);

        jdbc.update("UPDATE model_3d SET media_asset_id=NULL WHERE model_id=?", active.getId());
        JsonNode detachedDetail = getJson("/api/products/" + active.getId(), HttpStatus.OK);
        assertThat(detachedDetail.path("model3dUrl").isNull()).isTrue();

        jdbc.update("UPDATE media_asset SET cloud_name='wrong-cloud' WHERE id=?", assetId);
        jdbc.update("UPDATE model_3d SET media_asset_id=? WHERE model_id=?", assetId, active.getId());
        JsonNode invalidProviderDetail = getJson("/api/products/" + active.getId(), HttpStatus.OK);
        assertThat(invalidProviderDetail.path("model3dUrl").isNull()).isTrue();
    }

    private void seedCatalogFixture() {
        List<Model3d> publicModels = IntStream.rangeClosed(1, ACTIVE_PRODUCT_COUNT)
                .mapToObj(index -> model(expectedName(index), "sys03qa-product-%02d".formatted(index),
                        ModelType.DESIGNER_MODEL, ModelStatus.ACTIVE))
                .map(modelRepository::saveAndFlush)
                .toList();
        publicModels.forEach((model) -> {
            fixtureModelIds.add(model.getId());
            int index = Integer.parseInt(model.getSlug().substring(model.getSlug().length() - 2));
            jdbc.update("UPDATE model_3d SET created_at = ? WHERE model_id = ?",
                    Timestamp.valueOf(LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(index)), model.getId());
        });

        Model3d detail = publicModels.get(0);
        jdbc.update("UPDATE model_3d SET description = ?, size_x_mm = ?, size_y_mm = ?, size_z_mm = ? " +
                        "WHERE model_id = ?",
                "Public catalog detail fixture", 120.5, 80.25, 42.75, detail.getId());
        fixturePartIds.add(partRepository.saveAndFlush(ModelPart.builder()
                .model(detail).partName("Base").partKey("base").build()).getId());
        fixturePartIds.add(partRepository.saveAndFlush(ModelPart.builder()
                .model(detail).partName("Top").partKey("top").build()).getId());

        fixtureModelIds.add(modelRepository.saveAndFlush(model("Hidden inactive SYS03QA fixture",
                "sys03qa-inactive", ModelType.DESIGNER_MODEL, ModelStatus.INACTIVE)).getId());
        fixtureModelIds.add(modelRepository.saveAndFlush(model("Hidden pending SYS03QA fixture",
                "sys03qa-pending", ModelType.DESIGNER_MODEL, ModelStatus.PENDING)).getId());
        fixtureModelIds.add(modelRepository.saveAndFlush(model("Private AI SYS03QA fixture",
                "sys03qa-private-ai", ModelType.AI_MODEL, ModelStatus.ACTIVE)).getId());
    }

    private Model3d model(String name, String slug, ModelType type, ModelStatus status) {
        return Model3d.builder()
                .name(name)
                .slug(slug)
                .description("Public catalog detail fixture")
                .category("CatalogQA")
                .sourceType(type)
                .status(status)
                .build();
    }

    private void startVite() throws Exception {
        Path frontend = Path.of(System.getProperty("user.dir")).getParent().resolve("2Dto3D_FE");
        Path logs = Path.of(System.getProperty("user.dir"), ".mvn-target", "product-api-vite.log");
        java.nio.file.Files.createDirectories(logs.getParent());
        ProcessBuilder builder = new ProcessBuilder("node", "node_modules/vite/bin/vite.js", "--host", "127.0.0.1",
                "--port", "3000", "--strictPort");
        builder.directory(frontend.toFile());
        builder.redirectErrorStream(true).redirectOutput(logs.toFile());
        builder.environment().put("BACKEND_PORT", Integer.toString(port));
        builder.environment().put("VITE_API_BASE_URL", "/api");
        builder.environment().put("VITE_DISABLE_BROWSER_OPEN", "true");
        viteProcess = builder.start();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline && viteProcess != null && viteProcess.isAlive()) {
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new java.net.InetSocketAddress("127.0.0.1", 3000), 300);
                return;
            } catch (java.io.IOException ignored) {
                Thread.sleep(200);
            }
        }
        throw new IllegalStateException("Candidate Vite server did not become ready: "
                + java.nio.file.Files.readString(logs));
    }

    private Path browserLogFile() throws java.io.IOException {
        Path logs = Path.of(System.getProperty("user.dir"), ".mvn-target", "product-api-browser-logs");
        Files.createDirectories(logs);
        return Files.createTempFile(logs, "playwright-", ".log");
    }

    private void stopVite() {
        if (viteProcess == null) return;
        viteProcess.destroy();
        try {
            if (!viteProcess.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) viteProcess.destroyForcibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            viteProcess.destroyForcibly();
        } finally {
            viteProcess = null;
        }
    }

    private JsonNode getJson(String path, HttpStatus expectedStatus) throws Exception {
        ResponseEntity<String> response;
        try {
            response = http.getForEntity("http://127.0.0.1:" + port + path, String.class);
        } catch (HttpStatusCodeException exception) {
            response = ResponseEntity.status(exception.getStatusCode())
                    .body(exception.getResponseBodyAsString());
        }
        assertThat(response.getStatusCode()).isEqualTo(expectedStatus);
        if (expectedStatus == HttpStatus.NOT_FOUND) {
            assertThat(response.getBody()).doesNotContain("Internal Server Error");
            return objectMapper.createObjectNode();
        }
        assertThat(response.getBody()).isNotBlank();
        return objectMapper.readTree(response.getBody());
    }

    private List<String> names(JsonNode response) {
        List<String> names = new ArrayList<>();
        response.path("items").forEach(item -> names.add(item.path("name").asText()));
        return names;
    }

    private String expectedName(int index) {
        return SEARCH_TERM + " Product %02d".formatted(index);
    }

    private List<String> expectedNamesAscending() {
        return IntStream.rangeClosed(1, ACTIVE_PRODUCT_COUNT).mapToObj(this::expectedName).toList();
    }

    private List<String> expectedNamesDescending() {
        List<String> names = new ArrayList<>(expectedNamesAscending());
        java.util.Collections.reverse(names);
        return names;
    }
}
