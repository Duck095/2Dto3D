package com.exe.morphia3d.design;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MeshyPostProcessingTransportTest {
    private static final String SECRET = "test-only-secret";
    private static final String TASK = "018a210d-8ba4-705c-b111-1f1776f7f578";

    @Test
    void analyzeUsesSuccessfulSourceTaskAndParsesFreePrintabilityResult() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.meshy.ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.meshy.ai/openapi/v1/print/analyze"))
                .andExpect(method(HttpMethod.POST)).andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + SECRET))
                .andExpect(content().string(containsString("\"input_task_id\":\"" + TASK + "\"")))
                .andRespond(withSuccess("{\"result\":\"" + TASK + "\"}", MediaType.APPLICATION_JSON));
        var transport = new HttpMeshyPostProcessingTransport(builder.build(), settings());
        assertThat(transport.submit(request(DesignOperationType.ANALYZE_PRINTABILITY, TASK)))
                .isEqualTo(TASK);
        server.verify();
    }

    @Test
    void retextureCreatesNewTaskFromStoredModelAndDoesNotUseGeometryGeneration() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.meshy.ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.meshy.ai/openapi/v1/retexture"))
                .andExpect(method(HttpMethod.POST)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().string(containsString("\"model_url\":\"data:application/octet-stream;base64,AQI=\"")))
                .andExpect(content().string(containsString("\"text_style_prompt\":\"warm amber\"")))
                .andExpect(content().string(containsString("\"texture_resolution\":\"2k\"")))
                .andRespond(withSuccess("{\"result\":\"" + TASK + "\"}", MediaType.APPLICATION_JSON));
        assertThat(enabledTransport(builder.build(), () -> true)
                .submit(request(DesignOperationType.RETEXTURE, null))).isEqualTo(TASK);
        server.verify();
    }

    @Test
    void splitRequiresTaskReferenceAndKeepsTexture() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.meshy.ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.meshy.ai/openapi/v1/print/split"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("\"input_task_id\":\"" + TASK + "\"")))
                .andExpect(content().string(containsString("\"prompt\":")))
                .andExpect(content().string(containsString("\"keep_texture\":true")))
                .andRespond(withSuccess("{\"result\":\"" + TASK + "\"}", MediaType.APPLICATION_JSON));
        assertThat(enabledTransport(builder.build(), () -> true)
                .submit(request(DesignOperationType.SPLIT, TASK))).isEqualTo(TASK);
        server.verify();
    }

    @Test
    void namedSplitModesRequireOwnerPromptBeforeAnyPost() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.meshy.ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var request = new MeshyPostProcessingTransport.OperationRequest(DesignOperationType.SPLIT,
                TASK, null, null, null, Map.of("mode", "by_parts"));
        assertThatThrownBy(() -> enabledTransport(builder.build(), () -> true).submit(request))
                .isInstanceOf(DesignProviderCallException.class).hasMessage("MESHY_SPLIT_PROMPT_REQUIRED");
        server.verify();
    }

    @Test
    void providerGateFailureDoesNotSendAnyOperationPost() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.meshy.ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var transport = enabledTransport(builder.build(), () -> false);
        assertThatThrownBy(() -> transport.submit(request(DesignOperationType.REPAIR, TASK)))
                .isInstanceOf(ProviderDispatchPausedException.class).hasMessage("MESHY_DISPATCH_STOPPED");
        server.verify();
    }

    @Test
    void advancedOperationsAreRejectedByDefaultBeforeAnyProviderPost() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.meshy.ai");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        assertThatThrownBy(() -> new HttpMeshyPostProcessingTransport(builder.build(), settings())
                .submit(request(DesignOperationType.RETEXTURE, null)))
                .isInstanceOf(DesignProviderCallException.class)
                .hasMessage("DESIGN_ADVANCED_OPERATION_DISABLED");
        server.verify();
    }

    private static MeshyPostProcessingTransport.OperationRequest request(DesignOperationType type, String taskRef) {
        return new MeshyPostProcessingTransport.OperationRequest(type, taskRef,
                new byte[]{1, 2}, "warm amber", null, Map.of("mode", "auto", "keepTexture", true));
    }

    private static HttpMeshyPostProcessingTransport enabledTransport(RestClient client,
            java.util.function.BooleanSupplier dispatchAllowed) {
        return new HttpMeshyPostProcessingTransport(client, settings(), dispatchAllowed,
                new DesignAdvancedOperationProperties(true));
    }

    private static DesignProviderProperties.Meshy settings() {
        var value = new DesignProviderProperties.Meshy();
        value.setEnabled(true); value.setApiKey(SECRET); value.setBaseUrl("https://api.meshy.ai");
        value.setModel("meshy-7.1");
        return value;
    }
}
