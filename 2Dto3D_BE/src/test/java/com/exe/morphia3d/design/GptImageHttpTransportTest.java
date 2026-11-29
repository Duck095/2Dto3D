package com.exe.morphia3d.design;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.time.Duration;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import javax.imageio.ImageIO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GptImageHttpTransportTest {
    private static final String SECRET = "test-only-openai-secret";
    private static final String PRIVATE_PROMPT = "private prompt never logged";

    @Test
    void generationRequestUsesJsonAndReturnsTheFourCanonicalPngViews() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String body = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        for (String slot : List.of("front", "left", "right", "back")) server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    assertThat(request.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
                    assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + SECRET);
                    assertThat(request.getURI().getScheme()).isEqualTo("https");
                })
                .andExpect(content().string(containsString("\"model\":\"gpt-image-2.6-flare\"")))
                .andExpect(content().string(containsString("showing only the " + slot + " view")))
                .andExpect(content().string(containsString("Do not create a collage, contact sheet, multi-panel image")))
                .andExpect(content().string(containsString("\"n\":1")))
                .andExpect(content().string(containsString("\"size\":\"1024x1024\"")))
                .andExpect(content().string(containsString("\"quality\":\"high\"")))
                .andExpect(content().string(containsString("\"output_format\":\"png\"")))
                .andExpect(content().string(not(containsString("response_format"))))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));

        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(request(ReferenceViewSlot.canonicalOrder(), List.of()));
        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
        assertThat(outputs.get(0).mimeType()).isEqualTo("image/png");
        assertThat(outputs.get(0).content()).isEqualTo(png);
    }

    @Test
    void editRequestUsesMultipartRawImagePartsNotDataUris() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        for (int i = 0; i < 4; i++) server.expect(requestTo("https://api.openai.com/v1/images/edits"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(multipartContainsRawInput("source-one", PRIVATE_PROMPT))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        byte[] source = "source-one".getBytes(StandardCharsets.UTF_8);
        var input = new ReferenceImageProvider.InputArtifact("input-key", "image/png", source.length, "a".repeat(64), source);
        var context = new ReferenceImageProvider.DesignContext("image-revision", 1,
                "figure", null, "chibi-collectible", "image", List.of());
        var imageRequest = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "image-mode-preserves-input",
                ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context, PRIVATE_PROMPT,
                StyleProfileCatalog.PROFILE_VERSION_V2, List.of(input), List.of(), ReferenceViewSlot.canonicalOrder());
        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(imageRequest);
        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
        assertThat(outputs.get(0).content()).isEqualTo(png);
    }

    @Test
    void multiModeKeepsAllOriginalImageInputsInTheirSuppliedOrderAcrossEveryView() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        byte[] firstBytes = "MULTI_SOURCE_FIRST".getBytes(StandardCharsets.UTF_8);
        byte[] secondBytes = "MULTI_SOURCE_SECOND".getBytes(StandardCharsets.UTF_8);
        List<ReferenceImageProvider.InputArtifact> inputs = List.of(
                new ReferenceImageProvider.InputArtifact("multi-1", "image/png", firstBytes.length, "a".repeat(64), firstBytes),
                new ReferenceImageProvider.InputArtifact("multi-2", "image/png", secondBytes.length, "b".repeat(64), secondBytes));
        for (ReferenceViewSlot slot : ReferenceViewSlot.canonicalOrder()) {
            server.expect(requestTo("https://api.openai.com/v1/images/edits"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(request -> {
                        String body = new String(((MockClientHttpRequest) request).getBodyAsBytes(), StandardCharsets.ISO_8859_1);
                        assertThat(body.indexOf("MULTI_SOURCE_FIRST")).isGreaterThanOrEqualTo(0);
                        assertThat(body.indexOf("MULTI_SOURCE_SECOND")).isGreaterThan(body.indexOf("MULTI_SOURCE_FIRST"));
                        assertThat(body).contains("showing only the " + slot.apiValue() + " view");
                    })
                    .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        }
        var context = new ReferenceImageProvider.DesignContext("multi-revision", 1,
                "figure", null, "chibi-collectible", "multi", List.of());
        var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "multi-mode-preserves-inputs",
                ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context, PRIVATE_PROMPT,
                StyleProfileCatalog.PROFILE_VERSION_V2, inputs, List.of(), ReferenceViewSlot.canonicalOrder());

        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(request);

        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
    }

    @Test
    void referenceSetEditingSendsAllFourOrderedSourcesAndRevisionContextOnEveryPost() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        List<ReferenceImageProvider.InputArtifact> sourceImages = ReferenceViewSlot.canonicalOrder().stream()
                .map(slot -> {
                    byte[] content = ("RAW_SOURCE_" + slot.apiValue()).getBytes(StandardCharsets.UTF_8);
                    return new ReferenceImageProvider.InputArtifact("source-" + slot.apiValue(), "image/png",
                            content.length, "b".repeat(64), content, slot);
                }).toList();
        for (ReferenceViewSlot slot : ReferenceViewSlot.canonicalOrder()) {
            server.expect(requestTo("https://api.openai.com/v1/images/edits"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(multipartContainsReferenceSetEdit(sourceImages, slot))
                    .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        }
        var designContext = new ReferenceImageProvider.DesignContext("immutable-revision-2", 2,
                "figure", "keychain", "chibi-collectible", "text", List.of("keep the round base"));
        var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "selected-source-edit",
                ReferenceImageProvider.Operation.REFERENCE_SET_EDITING, UUID.randomUUID(),
                "make the accessory smaller", designContext, PRIVATE_PROMPT, "profile-v1", List.of(),
                sourceImages, ReferenceViewSlot.canonicalOrder());

        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(request);

        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
        assertThat(outputs).allSatisfy(output -> assertThat(output.content()).isEqualTo(png));
    }

    @Test
    void requestsAllCanonicalSlotsSequentiallyAndDoesNotRetryPost() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        for (String slot : List.of("front", "left", "right", "back")) {
            server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().string(containsString("showing only the " + slot + " view")))
                    .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        }
        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(request(
                ReferenceViewSlot.canonicalOrder(), List.of()));
        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
    }

    @Test
    void textV2DefaultsToIndependentViewsWithoutFrontMasterDispatch() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] responsePng = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(responsePng) + "\"}]}";
        for (ReferenceViewSlot slot : ReferenceViewSlot.canonicalOrder()) {
            server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().string(containsString("showing only the " + slot.apiValue() + " view")))
                    .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        }
        var context = new ReferenceImageProvider.DesignContext("revision-v2", 1,
                "figure", null, "chibi-collectible", "text", List.of());
        var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "text-v2-front-master",
                ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context,
                PRIVATE_PROMPT, StyleProfileCatalog.PROFILE_VERSION_V2, List.of(), List.of(),
                ReferenceViewSlot.canonicalOrder());

        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(request);

        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
        assertThat(outputs).allSatisfy(output -> assertThat(output.content()).isEqualTo(responsePng));
    }

    @Test
    void invalidFrontImageDoesNotDispatchAnyEditRequest() throws Exception {
        var settings = settings();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] invalidPng = new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1, 2, 3};
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(invalidPng) + "\"}]}";
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
            finally { exchange.close(); }
        });
        server.start();
        try {
            RestClient client = RestClient.builder().baseUrl("http://127.0.0.1:" + server.getAddress().getPort()).build();
            var context = new ReferenceImageProvider.DesignContext("revision-v2", 1,
                    "figure", null, "chibi-collectible", "text", List.of());
            var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "invalid-front-anchor",
                    ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context,
                    PRIVATE_PROMPT, StyleProfileCatalog.PROFILE_VERSION_V2, List.of(), List.of(),
                    ReferenceViewSlot.canonicalOrder());

            assertThatThrownBy(() -> new HttpGptImageTransport(client, settings).generate(request))
                    .isInstanceOf(DesignProviderCallException.class);
            assertThat(requests).hasValue(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void callbackFailureAfterFrontKeepsPartialGenerationUnknownAndSendsNoEdit() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AtomicInteger callbackCount = new AtomicInteger();
        AtomicInteger postCount = new AtomicInteger();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png()) + "\"}]}";
        server.expect(ExpectedCount.once(), requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> postCount.incrementAndGet())
                .andExpect(content().string(containsString("showing only the front view")))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        var context = new ReferenceImageProvider.DesignContext("revision-v2", 1,
                "figure", null, "chibi-collectible", "text", List.of());
        var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "front-stop-unknown",
                ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context,
                PRIVATE_PROMPT, StyleProfileCatalog.PROFILE_VERSION_V2, List.of(), List.of(),
                ReferenceViewSlot.canonicalOrder());

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings, () -> {
            if (callbackCount.incrementAndGet() == 2) throw new IllegalStateException("provider state unavailable");
            return false;
        }).generate(request))
                .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                    assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_DISPATCH_STOPPED");
                    assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
                });

        assertThat(postCount).hasValue(1);
        server.verify();
    }

    @Test
    void timeoutOnSecondIndependentViewLeavesOutcomeUnknownAndDoesNotRetryOrSendLaterViews() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST)).andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(content().string(containsString("showing only the left view")))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> { throw new java.io.IOException("edit response lost"); });
        var context = new ReferenceImageProvider.DesignContext("revision-v2", 1,
                "figure", null, "chibi-collectible", "text", List.of());
        var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "front-edit-timeout",
                ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context,
                PRIVATE_PROMPT, StyleProfileCatalog.PROFILE_VERSION_V2, List.of(), List.of(),
                ReferenceViewSlot.canonicalOrder());

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings).generate(request))
                .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                    assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_OUTCOME_UNKNOWN");
                    assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
                });
        server.verify();
    }

    @Test
    void eachSingleViewPromptRetainsCustomerTextAndLocksIdentityAcrossViews() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        String prompt = "Customer idea (verbatim):\nFOUR-VIEW CONSISTENCY: CUSTOMER DETAIL KEEP ME\n"
                + "FOUR-VIEW CONSISTENCY: Show FRONT, LEFT, RIGHT, and BACK views of the same subject, same identity, "
                + "same proportions, expression, pose, signature details, colors, and materials across views. "
                + "do not add details between views. This is prompt guidance and does not verify generated image consistency.";
        for (String slot : List.of("front", "left", "right", "back")) {
            String expectedViewDirection = switch (slot) {
                case "front" -> "View direction: front orthographic view at 0 degrees from the subject's front.";
                case "left" -> "View direction: subject-left orthographic profile at 90 degrees from the subject's front.";
                case "right" -> "View direction: subject-right orthographic profile at 90 degrees from the subject's front.";
                case "back" -> "View direction: rear orthographic view at 180 degrees from the subject's front.";
                default -> throw new IllegalStateException("Unexpected canonical view slot");
            };
            server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                    .andExpect(method(HttpMethod.POST))
                    .andExpect(content().string(containsString("FOUR-VIEW CONSISTENCY: CUSTOMER DETAIL KEEP ME")))
                    .andExpect(content().string(containsString("VIEW CONSISTENCY: Keep the same subject identity, proportions, expression, pose, signature details, colors, and materials across separate views.")))
                    .andExpect(content().string(containsString("Change only the camera viewpoint to the requested view.")))
                    .andExpect(content().string(containsString(expectedViewDirection)))
                    .andExpect(content().string(containsString("fully visible at the same apparent scale with the same margins")))
                    .andExpect(content().string(containsString("neutral white background, light direction, softness, intensity, exposure, and color balance across every view")))
                    .andExpect(content().string(containsString("showing only the " + slot + " view")))
                    .andExpect(content().string(not(containsString("FOUR-VIEW CONSISTENCY: Show FRONT, LEFT, RIGHT, and BACK views"))))
                    .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        }
        var context = new ReferenceImageProvider.DesignContext("immutable-revision-1", 1,
                "keychain", "ordinary", "cute-mascot", "TEXT", List.of());
        var request = new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "stable-test-key",
                ReferenceImageProvider.Operation.INITIAL_GENERATION, null, null, context,
                prompt, "profile-v2", List.of(), List.of(), ReferenceViewSlot.canonicalOrder());

        var outputs = new HttpGptImageTransport(builder.build(), settings).generate(request);

        server.verify();
        assertThat(outputs).extracting(ReferenceImageProvider.GeneratedReferenceImage::slot)
                .containsExactlyElementsOf(ReferenceViewSlot.canonicalOrder());
    }

    @Test
    void stopRequestedAfterOneDispatchedPostPreventsTheNextPostAndKeepsOutcomeUnknown() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AtomicBoolean stopRequested = new AtomicBoolean(false);
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    stopRequested.set(true);
                    return withSuccess(response, MediaType.APPLICATION_JSON).createResponse(request);
                });

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings, stopRequested::get)
                .generate(request(ReferenceViewSlot.canonicalOrder(), List.of())))
                .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                    assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_DISPATCH_STOPPED");
                    assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
                });

        server.verify();
    }

    @Test
    void stopBeforeFirstPostDefersWithoutSendingARequest() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings(), () -> true)
                .generate(request(ReferenceViewSlot.canonicalOrder(), List.of())))
                .isInstanceOf(ProviderDispatchPausedException.class)
                .hasMessage("GPT_IMAGE_DISPATCH_STOPPED");
        server.verify();
    }

    @Test
    void providerStateCallbackFailureDoesNotSendAnyPost() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AtomicInteger postCount = new AtomicInteger();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        server.expect(ExpectedCount.between(0, 4), requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> postCount.incrementAndGet())
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() ->
                new HttpGptImageTransport(builder.build(), settings, () -> {
                    throw new IllegalStateException("provider state unavailable");
                }).generate(request(ReferenceViewSlot.canonicalOrder(), List.of())));

        assertThat(postCount).hasValue(0);
        assertThat(failure).isInstanceOf(ProviderDispatchPausedException.class)
                .hasMessage("GPT_IMAGE_DISPATCH_STOPPED");
        server.verify();
    }

    @Test
    void providerStateCallbackFailureAfterFirstPostKeepsOutcomeUnknownAndDoesNotSendAnotherPost() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AtomicInteger callbackCount = new AtomicInteger();
        AtomicInteger postCount = new AtomicInteger();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        server.expect(ExpectedCount.between(0, 4), requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> postCount.incrementAndGet())
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));

        Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() ->
                new HttpGptImageTransport(builder.build(), settings, () -> {
                    if (callbackCount.incrementAndGet() == 2) {
                        throw new IllegalStateException("provider state unavailable");
                    }
                    return false;
                }).generate(request(ReferenceViewSlot.canonicalOrder(), List.of())));

        assertThat(postCount).hasValue(1);
        assertThat(failure).isInstanceOfSatisfying(DesignProviderCallException.class, dispatchFailure -> {
            assertThat(dispatchFailure.getSafeCode()).isEqualTo("GPT_IMAGE_DISPATCH_STOPPED");
            assertThat(dispatchFailure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
        });
        server.verify();
    }

    @Test
    void malformedOrOversizedResponseHasSafeMessageAndNoPostRetry() throws Exception {
        var settings = settings();
        settings.setMaxResponseBytes(1);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png()) + "\"}]}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings)
                .generate(request(ReferenceViewSlot.canonicalOrder(), List.of())))
                .isInstanceOf(DesignProviderCallException.class)
                .hasMessage("GPT_IMAGE_RESPONSE_INVALID")
                .hasMessageNotContaining(SECRET).hasMessageNotContaining(PRIVATE_PROMPT).hasMessageNotContaining("b64_json");
        server.verify();
    }

    @Test
    void dispatchedTimeoutIsUnknownAndNeverRetried() {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> { throw new java.io.IOException("secret response " + SECRET + " " + PRIVATE_PROMPT); });

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings)
                .generate(request(ReferenceViewSlot.canonicalOrder(), List.of())))
                .isInstanceOf(DesignProviderCallException.class)
                .hasMessage("GPT_IMAGE_OUTCOME_UNKNOWN")
                .hasMessageNotContaining(SECRET).hasMessageNotContaining(PRIVATE_PROMPT);
        server.verify();
    }

    @Test
    void jdkRequestFactoryReadTimeoutBoundsWholeHttpExchangeWithoutRetry() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch requestReceived = new CountDownLatch(1);
        HttpServer delayedServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        delayedServer.createContext("/v1/images/generations", exchange -> {
            requests.incrementAndGet();
            requestReceived.countDown();
            try { Thread.sleep(1500); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            byte[] response = "{\"data\":[{\"b64_json\":\"\"}]}".getBytes(StandardCharsets.UTF_8);
            try {
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            } catch (java.io.IOException clientTimedOut) {
                // The client timeout intentionally closes this test request.
            } finally { exchange.close(); }
        });
        delayedServer.start();
        try {
            var settings = settings();
            settings.setResponseTimeout(Duration.ofMillis(750));
            HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(settings.getResponseTimeout());
            RestClient client = RestClient.builder()
                    .baseUrl("http://127.0.0.1:" + delayedServer.getAddress().getPort())
                    .requestFactory(factory).build();
            long started = System.nanoTime();

            assertThatThrownBy(() -> new HttpGptImageTransport(client, settings)
                    .generate(request(ReferenceViewSlot.canonicalOrder(), List.of())))
                    .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                        assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_OUTCOME_UNKNOWN");
                        assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
                    });

            assertThat(requestReceived.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
            assertThat(requests).hasValue(1);
        } finally {
            delayedServer.stop(0);
        }
    }

    @Test
    void partialFourViewDispatchStopsAfterUnknownSecondPostWithoutRetrying() throws Exception {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        byte[] png = png();
        String response = "{\"data\":[{\"b64_json\":\"" + Base64.getEncoder().encodeToString(png) + "\"}]}";
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("front view")))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.openai.com/v1/images/generations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(containsString("left view")))
                .andRespond(request -> { throw new java.io.IOException("second post response lost"); });

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings)
                .generate(request(ReferenceViewSlot.canonicalOrder(), List.of())))
                .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                    assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_OUTCOME_UNKNOWN");
                    assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
                });
        server.verify();
    }

    @Test
    void invalidRequestFailsBeforeFirstPostAndSendsZeroHttpRequests() {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings)
                .generate(request(List.of(ReferenceViewSlot.FRONT), List.of())))
                .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                    assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_INPUT_INVALID");
                    assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.NOT_DISPATCHED);
                });

        // MockRestServiceServer rejects any unexpected request; verify also checks the empty expectation set.
        server.verify();
    }

    @Test
    void editInputCountOverOfficialSixteenImageLimitFailsBeforePost() {
        var settings = settings();
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.openai.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        List<ReferenceImageProvider.InputArtifact> inputs = java.util.stream.IntStream.range(0, 17)
                .mapToObj(index -> {
                    byte[] content = ("image-" + index).getBytes(StandardCharsets.UTF_8);
                    return new ReferenceImageProvider.InputArtifact("input-" + index, "image/png",
                            content.length, "c".repeat(64), content);
                }).toList();

        assertThatThrownBy(() -> new HttpGptImageTransport(builder.build(), settings)
                .generate(request(ReferenceViewSlot.canonicalOrder(), inputs)))
                .isInstanceOfSatisfying(DesignProviderCallException.class, failure -> {
                    assertThat(failure.getSafeCode()).isEqualTo("GPT_IMAGE_INPUT_INVALID");
                    assertThat(failure.getDispatchState()).isEqualTo(DesignProviderCallException.DispatchState.NOT_DISPATCHED);
                });
        server.verify();
    }

    private static RequestMatcher multipartContainsRawInput(String input, String prompt) {
        return request -> {
            MediaType contentType = request.getHeaders().getContentType();
            assertThat(contentType).isNotNull();
            assertThat(contentType.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
            content().string(containsString("name=\"image[]\"")).match(request);
            content().string(containsString("Content-Type: image/png")).match(request);
            content().string(containsString(input)).match(request);
            content().string(containsString(prompt)).match(request);
            content().string(containsString("Generate exactly one standalone image showing only the ")).match(request);
            content().string(containsString("name=\"output_format\"")).match(request);
            content().string(containsString("name=\"n\"")).match(request);
            content().string(not(containsString("data:image/png;base64,"))).match(request);
            assertThat(request.getURI().getScheme()).isEqualTo("https");
            assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + SECRET);
        };
    }

    private static RequestMatcher multipartContainsFrontMaster(byte[] frontBytes, ReferenceViewSlot slot) {
        return request -> {
            assertThat(request.getHeaders().getContentType()).isNotNull();
            assertThat(request.getHeaders().getContentType().isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
            assertThat(request).isInstanceOf(MockClientHttpRequest.class);
            assertThat(containsBytes(((MockClientHttpRequest) request).getBodyAsBytes(), frontBytes)).isTrue();
            content().string(containsString("Treat the supplied FRONT image as the authoritative visual reference for the design.")).match(request);
            content().string(containsString("Preserve subject identity, silhouette, proportions, pose, geometry, materials, and color regions.")).match(request);
            content().string(containsString("Change the viewing direction, not the product design.")).match(request);
            content().string(containsString("Preserve attachment points and functional features.")).match(request);
            content().string(containsString("Preserve asymmetrical details and their correct side.")).match(request);
            content().string(containsString("Do not mirror or redesign the subject.")).match(request);
            content().string(containsString("Do not add or remove accessories without customer instruction.")).match(request);
            content().string(containsString("Use consistent scale, framing, background, and lighting.")).match(request);
            content().string(containsString("showing only the " + slot.apiValue() + " view")).match(request);
            if (slot == ReferenceViewSlot.BACK) {
                content().string(containsString("The FRONT image does not define geometry hidden from the front view;")).match(request);
            }
        };
    }

    private static boolean containsBytes(byte[] body, byte[] expected) {
        if (body == null || expected == null || expected.length > body.length) return false;
        for (int start = 0; start <= body.length - expected.length; start++) {
            boolean matches = true;
            for (int index = 0; index < expected.length; index++) {
                if (body[start + index] != expected[index]) { matches = false; break; }
            }
            if (matches) return true;
        }
        return false;
    }

    private static RequestMatcher multipartContainsReferenceSetEdit(
            List<ReferenceImageProvider.InputArtifact> sourceImages, ReferenceViewSlot slot) {
        return request -> {
            MediaType contentType = request.getHeaders().getContentType();
            assertThat(contentType).isNotNull();
            assertThat(contentType.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
            for (ReferenceImageProvider.InputArtifact source : sourceImages) {
                content().string(containsString(new String(source.content(), StandardCharsets.UTF_8))).match(request);
            }
            content().string(containsString("Apply only this customer revision feedback: make the accessory smaller")).match(request);
            content().string(containsString("Preserve every characteristic not requested to change")).match(request);
            content().string(containsString("Previously accepted design change: keep the round base")).match(request);
            content().string(containsString("style: chibi-collectible")).match(request);
            content().string(containsString("showing only the " + slot.apiValue() + " view")).match(request);
            content().string(containsString("name=\"image[]\"")).match(request);
            content().string(containsString("name=\"output_format\"")).match(request);
            assertThat(request.getURI().getScheme()).isEqualTo("https");
            assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + SECRET);
        };
    }

    private static DesignProviderProperties.GptImage settings() {
        var value = new DesignProviderProperties.GptImage();
        value.setEnabled(true); value.setApiKey(SECRET); value.setBaseUrl("https://api.openai.com");
        value.setModel("gpt-image-2.6-flare"); value.setQuality("high"); value.setSize("1024x1024");
        return value;
    }

    private static ReferenceImageProvider.ReferenceImageRequest request(List<ReferenceViewSlot> slots,
            List<ReferenceImageProvider.InputArtifact> inputs) {
        return new ReferenceImageProvider.ReferenceImageRequest(UUID.randomUUID(), "stable-test-key", PRIVATE_PROMPT,
                "profile-v1", inputs, slots);
    }

    private static byte[] png() throws Exception {
        var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }
}
