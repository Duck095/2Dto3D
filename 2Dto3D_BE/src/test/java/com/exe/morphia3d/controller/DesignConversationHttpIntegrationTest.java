package com.exe.morphia3d.controller;

import com.exe.morphia3d.Morphia3dApplication;
import com.exe.morphia3d.entity.User;
import com.exe.morphia3d.enums.Role;
import com.exe.morphia3d.enums.UserStatus;
import com.exe.morphia3d.repository.UserRepository;
import com.exe.morphia3d.security.UserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = Morphia3dApplication.class, properties = {"app.features.ai.enabled=true", "app.design.worker.enabled=false"})
@ActiveProfiles("test")
@Import(DesignProjectHistoryHttpIntegrationTest.ArtifactConfiguration.class)
class DesignConversationHttpIntegrationTest {
    private static final String PROJECTS = "/api/ai-studio/projects";
    private static final ObjectMapper JSON = new ObjectMapper();
    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired DesignProjectHistoryHttpIntegrationTest.TestDesignArtifactStore artifacts;
    MockMvc mvc;
    RequestPostProcessor owner;

    @BeforeEach void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        owner = customer();
    }

    RequestPostProcessor customer() {
        User user = users.saveAndFlush(User.builder().name("Conversation fixture")
                .email(UUID.randomUUID()+"@example.invalid").password("fixture").role(Role.USER).status(UserStatus.ACTIVE).build());
        var principal = new UserPrincipal(user);
        return authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    Map<String,Object> draft(String idea, boolean save) {
        return new HashMap<>(Map.of("productType","figure","styleId","chibi-collectible",
                "inputMode","text","originalIdea",idea,"save",save));
    }

    MockMultipartFile data(Map<String,Object> draft) throws Exception {
        return new MockMultipartFile("data", "", "application/json", JSON.writeValueAsBytes(draft));
    }

    JsonNode json(ResultActions result) throws Exception {
        return JSON.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    String create(boolean save) throws Exception {
        return json(mvc.perform(multipart(PROJECTS).file(data(draft("first",save)))
                .header("Idempotency-Key", UUID.randomUUID()).with(owner))).get("projectId").asText();
    }

    String conversation(String id) { return PROJECTS+"/"+id+"/conversation"; }

    ResultActions update(String id, int expected, String idea, boolean save, String key, RequestPostProcessor actor) throws Exception {
        var body = draft(idea,save);
        body.put("expectedRevision",expected);
        return mvc.perform(put(conversation(id)).contentType("application/json").content(JSON.writeValueAsBytes(body))
                .header("Idempotency-Key",key).with(actor));
    }

    @Test void technicalCreationStaysHiddenUntilSaved() throws Exception {
        String id = create(false);
        mvc.perform(get(PROJECTS).with(owner)).andExpect(jsonPath("$.totalElements").value(0));
        update(id,1,"saved",true,"save",owner).andExpect(status().isOk()).andExpect(jsonPath("$.savedRevision").value(2));
        mvc.perform(get(PROJECTS).with(owner)).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].originalIdea").value("saved"))
                .andExpect(jsonPath("$.content[0].projectId").value(id));
    }

    @Test void savedCreateExposesWorkingAndSavedRevisionOne() throws Exception {
        String id = create(true);
        mvc.perform(get(conversation(id)).with(owner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.workingRevision").value(1)).andExpect(jsonPath("$.savedRevision").value(1))
                .andExpect(jsonPath("$.historyVisible").value(true));
    }

    @Test void retryReturnsAcceptedRevisionAndStaleOrChangedCommandsConflict() throws Exception {
        String id = create(true);
        JsonNode accepted = json(update(id,1,"saved second",true,"second",owner));
        update(id,2,"third",false,"third",owner).andExpect(status().isOk());
        assertThat(json(update(id,1,"saved second",true,"second",owner)).get("revision")).isEqualTo(accepted.get("revision"));
        update(id,1,"different",true,"second",owner).andExpect(status().isConflict());
        update(id,1,"stale",false,"new",owner).andExpect(status().isConflict());
        mvc.perform(get(conversation(id)).with(owner)).andExpect(jsonPath("$.originalIdea").value("third"));
    }

    @Test void exactReplayAfterDiscardReturnsOriginalPromptPointersAndOrderedInputs() throws Exception {
        String id = create(true);
        var body = draft("two reference views", false);
        body.put("inputMode","multi");
        body.put("expectedRevision",1);
        body.put("clientSlots",List.of("front-slot","left-slot"));
        body.put("viewHints",List.of("front","left"));
        var front = new MockMultipartFile("images","front.png","image/png",png(0xff0000));
        var left = new MockMultipartFile("images","left.png","image/png",png(0x00ff00));
        Callable<JsonNode> send = () -> json(mvc.perform(multipart(HttpMethod.PUT,conversation(id)).file(data(body))
                .file(front).file(left).header("Idempotency-Key","two-views").with(owner)));
        JsonNode accepted = send.call();
        assertThat(accepted.path("inputs").size()).isEqualTo(2);
        assertThat(accepted.at("/inputs/0/viewHint").asText()).isEqualTo("front");
        assertThat(accepted.at("/inputs/1/viewHint").asText()).isEqualTo("left");
        assertThat(accepted.at("/inputs/0/sha256")).isNotEqualTo(accepted.at("/inputs/1/sha256"));
        update(id,2,"saved third",true,"third",owner).andExpect(status().isOk());
        update(id,3,"temporary fourth",false,"fourth",owner).andExpect(status().isOk());
        mvc.perform(post(conversation(id)+"/discard").contentType("application/json").content("{\"expectedRevision\":4}").with(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workingRevision").value(3));
        JsonNode replay = send.call();
        assertThat(replay.path("revision").asInt()).isEqualTo(2);
        assertThat(replay.path("workingRevision").asInt()).isEqualTo(2);
        assertThat(replay.path("savedRevision").asInt()).isEqualTo(1);
        assertThat(replay.path("originalIdea").asText()).isEqualTo("two reference views");
        assertThat(replay.path("normalizedPrompt").asText()).contains("two reference views");
        assertThat(replay.path("normalizedPrompt")).isEqualTo(accepted.path("normalizedPrompt"));
        assertThat(replay.path("inputs")).isEqualTo(accepted.path("inputs"));
        mvc.perform(get(conversation(id)).with(owner)).andExpect(jsonPath("$.revision").value(5))
                .andExpect(jsonPath("$.originalIdea").value("saved third"));
    }

    private byte[] png(int color) throws Exception {
        var image = new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB);
        image.setRGB(0,0,color);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image,"png",bytes);
        return bytes.toByteArray();
    }

    @Test void discardRestoresSavedDraftAndRejectsPreDiscardWriters() throws Exception {
        String id = create(true);
        update(id,1,"third party edits",false,"working",owner).andExpect(status().isOk());
        mvc.perform(post(conversation(id)+"/discard").contentType("application/json").content("{\"expectedRevision\":2}").with(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workingRevision").value(1))
                .andExpect(jsonPath("$.revision").value(3)).andExpect(jsonPath("$.originalIdea").value("first"));
        update(id,1,"stale after discard",true,"stale",owner).andExpect(status().isConflict());
    }

    @Test void foreignOwnerReceivesSameNotFoundOnReadWriteAndDiscard() throws Exception {
        String id = create(true);
        var stranger = customer();
        mvc.perform(get(conversation(id)).with(stranger)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DESIGN_PROJECT_NOT_FOUND"));
        update(id,1,"attack",true,"key",stranger).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DESIGN_PROJECT_NOT_FOUND"));
        mvc.perform(post(conversation(id)+"/discard").contentType("application/json").content("{\"expectedRevision\":1}").with(stranger))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DESIGN_PROJECT_NOT_FOUND"));
    }

    @Test void simultaneousWritersCommitOneRevision() throws Exception {
        String id = create(true);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            int writesBefore = artifacts.putCount();
            var body = draft("concurrent",true);
            body.put("expectedRevision",1);
            body.put("inputMode","image");
            var png = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",png);
            Callable<Integer> write = () -> {
                var command = multipart(HttpMethod.PUT,conversation(id)).file(data(body))
                        .file(new MockMultipartFile("images","race.png","image/png",png.toByteArray()))
                        .header("Idempotency-Key",UUID.randomUUID()).with(owner);
                start.await();
                return mvc.perform(command).andReturn().getResponse().getStatus();
            };
            var a = pool.submit(write);
            var b = pool.submit(write);
            start.countDown();
            assertThat(List.of(a.get(10,TimeUnit.SECONDS), b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
            mvc.perform(get(conversation(id)).with(owner)).andExpect(jsonPath("$.workingRevision").value(2));
            assertThat(artifacts.putCount() - writesBefore).isOne();
            assertThat(jdbc.queryForObject("select count(*) from design_conversation_inputs where project_id=?",Integer.class,UUID.fromString(id))).isOne();
            assertThat(jdbc.queryForObject("select count(*) from design_conversation_revisions where project_id=?",Integer.class,UUID.fromString(id))).isEqualTo(2);
        } finally { pool.shutdownNow(); }
    }

    @Test void technicalProjectWithPersistedActiveWorkRemainsVisibleAfterDiscard() throws Exception {
        String id = create(false);
        UUID project = UUID.fromString(id), job = UUID.randomUUID(), ref = UUID.randomUUID();
        jdbc.update("""
                insert into design_reference_set_versions(reference_version_id,reference_set_id,owner_user_id,project_id,
                    conversation_revision_id,version_number,status,normalized_prompt,prompt_profile_version,created_at)
                select ?,reference_set_id,owner_user_id,project_id,
                    (select revision_id from design_conversation_revisions where project_id=? and revision_no=1),
                    1,'GENERATING','test prompt','v1',now()
                from design_reference_sets where project_id=?
                """,ref,project,project);
        jdbc.update("""
                insert into design_pipeline_jobs(job_id,project_id,owner_user_id,conversation_revision_id,stage,status,reference_version_id,
                    idempotency_key,request_fingerprint,attempt_count,provider_credit_cost,created_at,updated_at)
                select ?,project_id,owner_user_id,
                    (select revision_id from design_conversation_revisions where project_id=? and revision_no=1),
                    'REFERENCE_IMAGE','PENDING',?,'accepted',repeat('a',64),0,0,now(),now()
                from design_projects where project_id=?
                """,job,project,ref,project);
        mvc.perform(get(PROJECTS).with(owner)).andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].activeWork").value(true));
        mvc.perform(post(conversation(id)+"/discard").contentType("application/json").content("{\"expectedRevision\":1}").with(owner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workingRevision").isEmpty()).andExpect(jsonPath("$.historyVisible").value(true));
        mvc.perform(get(PROJECTS).with(owner)).andExpect(jsonPath("$.content[0].projectId").value(id))
                .andExpect(jsonPath("$.content[0].activeWork").value(true))
                .andExpect(jsonPath("$.content[0].workingRevision").isEmpty())
                .andExpect(jsonPath("$.content[0].savedRevision").isEmpty())
                .andExpect(jsonPath("$.content[0].originalIdea").isEmpty())
                .andExpect(jsonPath("$.content[0].styleId").isEmpty())
                .andExpect(jsonPath("$.content[0].inputMode").isEmpty())
                .andExpect(jsonPath("$.content[0].keychainVariant").isEmpty())
                .andExpect(jsonPath("$.content[0].productType").isEmpty());
        assertThat(jdbc.queryForObject("select count(*) from design_conversation_revisions where project_id=?",Integer.class,project)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from design_pipeline_jobs where job_id=?",Integer.class,job)).isOne();
        jdbc.update("update design_pipeline_jobs set status='FAILED' where job_id=?",job);
        mvc.perform(get(PROJECTS).with(owner)).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test void completedLegacyProjectDetailMatchesHistoryWhenConversationPointersAreMissing() throws Exception {
        String id = create(false);
        UUID projectId = UUID.fromString(id);
        UUID reference = UUID.randomUUID();
        jdbc.update("""
                insert into design_reference_set_versions(reference_version_id,reference_set_id,owner_user_id,project_id,
                    conversation_revision_id,version_number,status,normalized_prompt,prompt_profile_version,created_at)
                select ?,reference_set_id,owner_user_id,project_id,
                    (select revision_id from design_conversation_revisions where project_id=? and revision_no=1),
                    1,'APPROVED','legacy accepted prompt','v1',now()
                from design_reference_sets where project_id=?
                """, reference, projectId, projectId);
        jdbc.update("UPDATE design_projects SET status='COMPLETED' WHERE project_id=?", projectId);
        jdbc.update("UPDATE design_conversation_states SET revision=2,working_revision=NULL,saved_revision=NULL WHERE project_id=?", projectId);
        mvc.perform(get(conversation(id)).with(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(id))
                .andExpect(jsonPath("$.productType").value("figure"))
                .andExpect(jsonPath("$.styleId").value("chibi-collectible"))
                .andExpect(jsonPath("$.inputMode").value("text"))
                .andExpect(jsonPath("$.originalIdea").value("first"))
                .andExpect(jsonPath("$.workingRevision").isEmpty())
                .andExpect(jsonPath("$.savedRevision").isEmpty())
                .andExpect(jsonPath("$.revision").value(2));

        mvc.perform(get(PROJECTS + "?page=0&size=20").with(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].projectId").value(id))
                .andExpect(jsonPath("$.content[0].productType").value("figure"))
                .andExpect(jsonPath("$.content[0].inputMode").value("text"))
                .andExpect(jsonPath("$.content[0].originalIdea").value("first"))
                .andExpect(jsonPath("$.content[0].workingRevision").isEmpty())
                .andExpect(jsonPath("$.content[0].savedRevision").isEmpty());
    }

    @Test void parallelCreateWithSameIntentReturnsTheSameProject() throws Exception {
        String key = UUID.randomUUID().toString();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<String> create = () -> {
                var command = multipart(PROJECTS).file(data(draft("shared create",true))).header("Idempotency-Key",key).with(owner);
                start.await();
                return json(mvc.perform(command)).path("projectId").asText();
            };
            var first = pool.submit(create);
            var second = pool.submit(create);
            start.countDown();
            assertThat(first.get(10,TimeUnit.SECONDS)).isEqualTo(second.get(10,TimeUnit.SECONDS));
            mvc.perform(get(PROJECTS).with(owner)).andExpect(jsonPath("$.totalElements").value(1));
            mvc.perform(multipart(PROJECTS).file(data(draft("shared create",false))).header("Idempotency-Key",key).with(owner))
                    .andExpect(status().isConflict());
        } finally { pool.shutdownNow(); }
    }

    @Test void replacedImageCanBeRetainedAndDownloadedOnlyByOwner() throws Exception {
        String id = create(true);
        var body = draft("image draft",true);
        body.put("inputMode","image"); body.put("expectedRevision",1);
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",png);
        JsonNode image = json(mvc.perform(multipart(HttpMethod.PUT,conversation(id)).file(data(body))
                .file(new MockMultipartFile("images","ref.png","image/png",png.toByteArray()))
                .header("Idempotency-Key","image").with(owner)));
        String input = image.path("inputs").get(0).get("inputId").asText();
        body.put("expectedRevision",2); body.put("inputIds",List.of(input)); body.put("originalIdea","retained");
        JsonNode retained = json(mvc.perform(put(conversation(id)).contentType("application/json").content(JSON.writeValueAsBytes(body))
                .header("Idempotency-Key","retain").with(owner)));
        String url = PROJECTS+"/"+id+"/inputs/"+retained.path("inputs").get(0).get("inputId").asText()+"/content";
        mvc.perform(get(url).with(owner)).andExpect(status().isOk()).andExpect(content().bytes(png.toByteArray()));
        mvc.perform(get(url).with(customer())).andExpect(status().isNotFound());
    }
}
