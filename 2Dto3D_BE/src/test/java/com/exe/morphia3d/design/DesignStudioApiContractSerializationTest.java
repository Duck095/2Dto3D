package com.exe.morphia3d.design;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DesignStudioApiContractSerializationTest {
    private static final UUID PROJECT = UUID.fromString("4149c998-6112-4907-9bfe-a422abd849ef");
    private static final UUID DETAIL_PROJECT = UUID.fromString("f0000000-0000-4000-8000-000000000010");
    private static final UUID REFERENCE = UUID.fromString("f0000000-0000-4000-8000-000000000001");
    private static final UUID MODEL = UUID.fromString("f0000000-0000-4000-8000-000000000002");
    private static final UUID JOB = UUID.fromString("f0000000-0000-4000-8000-000000000003");
    private static final UUID EVENT = UUID.fromString("f0000000-0000-4000-8000-000000000004");
    private static final Instant CREATED = Instant.parse("2026-11-29T00:00:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void actualBackendDtosSerializeToTheSharedHistoryDetailPipelineAndTimelineContract() throws Exception {
        JsonNode contract;
        try (var input = getClass().getResourceAsStream("/contracts/ai-studio-v30-responses.json")) {
            assertThat(input).as("shared Backend/Frontend API contract fixture").isNotNull();
            contract = objectMapper.readTree(input);
        }

        var historySummary = new DesignProjectSummaryResponse(PROJECT, "figure", null, "chibi-collectible",
                "image", null, "COMPLETED", CREATED, CREATED, REFERENCE, MODEL, 1, 1, false);
        var history = new DesignProjectSummaryResponse.Page(List.of(historySummary), 0, 20, 1, 1, true, true);
        JsonNode historyJson = objectMapper.valueToTree(history);
        assertThat(historyJson.toString()).isEqualTo(contract.get("history").toString());

        var detail = new DesignProjectResponse(DETAIL_PROJECT, "figure", null, "chibi-collectible", "text",
                "A legacy fox design", "A legacy fox design", "v1", "COMPLETED", CREATED, List.of(),
                null, null, 2, true, false);
        JsonNode detailJson = objectMapper.valueToTree(detail);
        assertThat(detailJson.toString()).isEqualTo(contract.get("projectDetail").toString());

        var referenceVersion = new DesignPipelineStatusResponse.ReferenceVersion(REFERENCE, 1, "APPROVED",
                List.of("front", "left", "right", "back"), null, CREATED, null);
        var printability = new DesignPipelineStatusResponse.Printability("UNAVAILABLE", null, null, null, null);
        var modelVersion = new DesignPipelineStatusResponse.ModelVersion(MODEL, 1, REFERENCE, "APPROVED", null,
                true, CREATED, printability, false, "SOURCE_MODEL_UNAVAILABLE", "MODEL_MESH", null);
        var job = new DesignPipelineStatusResponse.PipelineJob(JOB, "MODEL_MESH", "COMPLETED", null, 1,
                CREATED, CREATED, null);
        var operation = new DesignPipelineStatusResponse.Operation(JOB, "MODEL_MESH", null, MODEL, "COMPLETED",
                null, null, 0L, null, "SETTLED", CREATED, CREATED);
        var pipeline = new DesignPipelineStatusResponse(PROJECT, "COMPLETED", List.of(referenceVersion),
                List.of(modelVersion), List.of(job), false, false, "image", List.of(operation), null);
        JsonNode pipelineJson = objectMapper.valueToTree(pipeline);
        assertThat(pipelineJson.toString()).isEqualTo(contract.get("pipeline").toString());

        var timelineEvent = new DesignProjectTimelineResponse.Event(EVENT, "PROJECT_STATUS", "PROJECT_STATUS_SNAPSHOT",
                CREATED, null, "COMPLETED", null, null, null, null, null, null, null, null, null, null,
                null, null, null, List.of());
        var timeline = new DesignProjectTimelineResponse(PROJECT, List.of(timelineEvent));
        JsonNode timelineJson = objectMapper.valueToTree(timeline);
        assertThat(timelineJson.toString()).isEqualTo(contract.get("timeline").toString());
    }

    @Test
    void printabilityReportSerializesAsTheProviderJsonObject() throws Exception {
        JsonNode report = objectMapper.readTree("""
                {"status":"warning","metrics":{"is_watertight":true,"degenerate_faces":73492},"warning_count":1}
                """);
        var reportMap = DesignPipelineStatusService.printabilityReportMap(report);
        var printability = new DesignPipelineStatusResponse.Printability("NEEDS_FIX", reportMap,
                "47796f55a2880e853232b8f3a79a440cd98b575bd226ae9dad7770f5a4547f96", "task-1", null);
        String apiJson = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(printability);
        JsonNode serialized = objectMapper.readTree(apiJson);

        assertThat(serialized.path("report").path("status").asText()).isEqualTo("warning");
        assertThat(serialized.path("report").path("metrics").path("is_watertight").asBoolean()).isTrue();
        assertThat(serialized.path("report").path("metrics").path("degenerate_faces").asInt()).isEqualTo(73492);
        assertThat(serialized.path("report").has("nodeType")).isFalse();
    }
}
