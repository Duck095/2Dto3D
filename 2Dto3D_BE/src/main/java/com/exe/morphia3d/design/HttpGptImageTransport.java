package com.exe.morphia3d.design;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.exe.morphia3d.service.MediaUploadProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** OpenAI Images API transport. It deliberately has no POST retry policy. */
public final class HttpGptImageTransport implements GptImageTransport {
    private static final Logger LOG = LoggerFactory.getLogger(HttpGptImageTransport.class);
    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    private static final Set<String> INPUT_MIMES = Set.of("image/png", "image/jpeg", "image/webp");

    private final RestClient client;
    private final DesignProviderProperties.GptImage settings;
    private final ObjectMapper json;
    private final BooleanSupplier providerDispatchPaused;
    private final DesignImageValidator imageValidator;

    public HttpGptImageTransport(RestClient client, DesignProviderProperties.GptImage settings) {
        this(client, settings, new ObjectMapper(), () -> false, defaultImageValidator());
    }

    HttpGptImageTransport(RestClient client, DesignProviderProperties.GptImage settings,
            BooleanSupplier providerDispatchPaused) {
        this(client, settings, new ObjectMapper(), providerDispatchPaused, defaultImageValidator());
    }

    HttpGptImageTransport(RestClient client, DesignProviderProperties.GptImage settings, ObjectMapper json) {
        this(client, settings, json, () -> false, defaultImageValidator());
    }

    HttpGptImageTransport(RestClient client, DesignProviderProperties.GptImage settings, ObjectMapper json,
            BooleanSupplier providerDispatchPaused) {
        this(client, settings, json, providerDispatchPaused, defaultImageValidator());
    }

    HttpGptImageTransport(RestClient client, DesignProviderProperties.GptImage settings, ObjectMapper json,
            BooleanSupplier providerDispatchPaused, DesignImageValidator imageValidator) {
        this.client = java.util.Objects.requireNonNull(client);
        this.settings = java.util.Objects.requireNonNull(settings);
        this.json = java.util.Objects.requireNonNull(json);
        this.providerDispatchPaused = java.util.Objects.requireNonNull(providerDispatchPaused);
        this.imageValidator = java.util.Objects.requireNonNull(imageValidator);
        if (!settings.isEnabled() || settings.getApiKey() == null || settings.getApiKey().isBlank()) {
            throw new IllegalStateException("GPT_IMAGE_TRANSPORT_NOT_CONFIGURED");
        }
    }

    @Override
    public List<ReferenceImageProvider.GeneratedReferenceImage> generate(
            ReferenceImageProvider.ReferenceImageRequest request) {
        validateRequest(request);
        LOG.info("GPT_IMAGE_GENERATION_SET jobId={} strategy={} profileVersion={} operation={} inputMode={}",
                request.jobId(), request.generationStrategy(), request.profileVersion(), request.operation(),
                request.designContext() == null ? "unknown" : request.designContext().inputMode());
        if (request.generationStrategy() == ReferenceImageProvider.GenerationStrategy.FRONT_MASTER) {
            return generateFromFrontMaster(request);
        }
        return generateIndependentViews(request);
    }

    private List<ReferenceImageProvider.GeneratedReferenceImage> generateIndependentViews(
            ReferenceImageProvider.ReferenceImageRequest request) {
        List<ReferenceImageProvider.GeneratedReferenceImage> results = new ArrayList<>(request.slots().size());
        for (ReferenceViewSlot slot : request.slots()) {
            boolean priorPostDispatched = !results.isEmpty();
            byte[] bytes = request.inputs().isEmpty() && request.sourceReferenceImages().isEmpty()
                    ? postGeneration(slotPrompt(request, slot), slot, priorPostDispatched)
                    : postEdit(request, slot, priorPostDispatched);
            results.add(new ReferenceImageProvider.GeneratedReferenceImage(slot, "image/png", bytes, null));
        }
        return List.copyOf(results);
    }

    private List<ReferenceImageProvider.GeneratedReferenceImage> generateFromFrontMaster(
            ReferenceImageProvider.ReferenceImageRequest request) {
        byte[] frontBytes = postGeneration(slotPrompt(request, ReferenceViewSlot.FRONT), ReferenceViewSlot.FRONT, false);
        var frontAnchor = new ReferenceImageProvider.InputArtifact("front-master:" + request.jobId(),
                "image/png", frontBytes.length, sha256(frontBytes), frontBytes, ReferenceViewSlot.FRONT);
        List<ReferenceImageProvider.GeneratedReferenceImage> results = new ArrayList<>(request.slots().size());
        results.add(new ReferenceImageProvider.GeneratedReferenceImage(ReferenceViewSlot.FRONT, "image/png", frontBytes, null));
        for (ReferenceViewSlot slot : request.slots()) {
            if (slot == ReferenceViewSlot.FRONT) continue;
            byte[] bytes = postEdit(request, slot, List.of(frontAnchor), true);
            results.add(new ReferenceImageProvider.GeneratedReferenceImage(slot, "image/png", bytes, null));
        }
        return List.copyOf(results);
    }

    private byte[] postGeneration(String prompt, ReferenceViewSlot slot, boolean priorPostDispatched) {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("model", settings.getModel());
        body.put("prompt", prompt);
        body.put("n", 1);
        body.put("size", settings.getSize());
        body.put("quality", settings.getQuality());
        body.put("output_format", "png");
        return send("/v1/images/generations", MediaType.APPLICATION_JSON, body, slot, priorPostDispatched);
    }

    private byte[] postEdit(ReferenceImageProvider.ReferenceImageRequest request, ReferenceViewSlot slot,
            boolean priorPostDispatched) {
        List<ReferenceImageProvider.InputArtifact> editInputs = new ArrayList<>(request.sourceReferenceImages());
        editInputs.addAll(request.inputs());
        return postEdit(request, slot, editInputs, priorPostDispatched);
    }

    private byte[] postEdit(ReferenceImageProvider.ReferenceImageRequest request, ReferenceViewSlot slot,
            List<ReferenceImageProvider.InputArtifact> editInputs, boolean priorPostDispatched) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        int index = 0;
        for (ReferenceImageProvider.InputArtifact input : editInputs) {
            index++;
            HttpHeaders partHeaders = new HttpHeaders();
            partHeaders.setContentType(MediaType.parseMediaType(input.mimeType()));
            partHeaders.setContentDisposition(ContentDisposition.formData().name("image[]")
                    .filename("input-" + index + extensionFor(input.mimeType())).build());
            form.add("image[]", new org.springframework.http.HttpEntity<>(input.content(), partHeaders));
        }
        addPart(form, "model", settings.getModel());
        addPart(form, "prompt", slotPrompt(request, slot));
        addPart(form, "n", "1");
        addPart(form, "size", settings.getSize());
        addPart(form, "quality", settings.getQuality());
        addPart(form, "output_format", "png");
        return send("/v1/images/edits", MediaType.MULTIPART_FORM_DATA, form, slot, priorPostDispatched);
    }

    private byte[] send(String endpoint, MediaType contentType, Object body, ReferenceViewSlot slot,
            boolean priorPostDispatched) {
        if (isProviderDispatchPaused()) {
            if (priorPostDispatched) {
                throw new DesignProviderCallException("GPT_IMAGE_DISPATCH_STOPPED",
                        DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
            }
            throw new ProviderDispatchPausedException("GPT_IMAGE_DISPATCH_STOPPED");
        }
        try {
            LOG.info("GPT_IMAGE_POST_ATTEMPT slot={} endpoint={}", slot.apiValue(), endpoint);
            return client.post().uri(endpoint).contentType(contentType)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.getApiKey())
                    .body(body)
                    .exchange((request, response) -> parseResponse(response, slot));
        } catch (DesignProviderCallException failure) {
            throw failure;
        } catch (Exception failure) {
            // RestClient does not expose a safe way to prove that a POST was never dispatched.
            throw new DesignProviderCallException("GPT_IMAGE_OUTCOME_UNKNOWN",
                    DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
        }
    }

    private boolean isProviderDispatchPaused() {
        try {
            return providerDispatchPaused.getAsBoolean();
        } catch (RuntimeException unavailableProviderState) {
            return true;
        }
    }

    private byte[] parseResponse(ClientHttpResponse response, ReferenceViewSlot slot) throws IOException {
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw unknownResponse();
        }
        long contentLength = response.getHeaders().getContentLength();
        if (contentLength > settings.getMaxResponseBytes()) throw unknownResponse();
        byte[] responseBytes = readBounded(response.getBody(), settings.getMaxResponseBytes());
        try {
            JsonNode responseBody = json.readTree(responseBytes);
            logSafeUsage(responseBody.path("usage"), slot);
            JsonNode data = responseBody.path("data");
            if (!data.isArray() || data.size() != 1) throw unknownResponse();
            JsonNode encoded = data.get(0).path("b64_json");
            if (!encoded.isTextual() || encoded.textValue().isBlank()) throw unknownResponse();
            byte[] image = Base64.getDecoder().decode(encoded.textValue());
            if (image.length == 0 || image.length > settings.getMaxResponseBytes() || !hasPngSignature(image)) {
                throw unknownResponse();
            }
            imageValidator.validate(image, "image/png");
            return image;
        } catch (DesignProviderCallException safe) {
            throw safe;
        } catch (Exception invalid) {
            throw unknownResponse();
        }
    }

    private void logSafeUsage(JsonNode usage, ReferenceViewSlot slot) {
        if (usage == null || !usage.isObject()) return;
        JsonNode details = usage.path("input_tokens_details");
        LOG.info("GPT_IMAGE_USAGE slot={} total_tokens={} input_tokens={} output_tokens={} text_input_tokens={} image_input_tokens={}",
                slot.apiValue(), safeTokenCount(usage.path("total_tokens")), safeTokenCount(usage.path("input_tokens")),
                safeTokenCount(usage.path("output_tokens")), safeTokenCount(details.path("text_tokens")),
                safeTokenCount(details.path("image_tokens")));
    }

    private Long safeTokenCount(JsonNode value) {
        return value != null && value.canConvertToLong() && value.longValue() >= 0 ? value.longValue() : null;
    }

    private void validateRequest(ReferenceImageProvider.ReferenceImageRequest request) {
        if (request == null || request.jobId() == null || request.idempotencyKey() == null
                || request.idempotencyKey().isBlank() || request.normalizedPrompt() == null
                || request.normalizedPrompt().isBlank() || request.slots() == null || request.slots().isEmpty()
                || request.slots().size() > 4 || EnumSet.copyOf(request.slots()).size() != request.slots().size()) {
            throw notDispatched("GPT_IMAGE_REQUEST_INVALID");
        }
        if (request.operation() == null || request.inputs() == null || request.sourceReferenceImages() == null
                || request.slots().size() != 4 || !request.slots().equals(ReferenceViewSlot.canonicalOrder())) {
            throw notDispatched("GPT_IMAGE_INPUT_INVALID");
        }
        if (request.inputs().size() + request.sourceReferenceImages().size() > 16) throw notDispatched("GPT_IMAGE_INPUT_INVALID");
        if (request.operation() == ReferenceImageProvider.Operation.REFERENCE_SET_EDITING
                && (request.sourceReferenceVersionId() == null || request.designContext() == null
                || request.revisionFeedback() == null || request.revisionFeedback().isBlank()
                || !hasCanonicalSourceViews(request.sourceReferenceImages()))) {
            throw notDispatched("GPT_IMAGE_INPUT_INVALID");
        }
        if (request.generationStrategy() == ReferenceImageProvider.GenerationStrategy.FRONT_MASTER
                && (request.operation() != ReferenceImageProvider.Operation.INITIAL_GENERATION
                || request.designContext() == null || !"text".equalsIgnoreCase(request.designContext().inputMode())
                || !request.inputs().isEmpty() || !request.sourceReferenceImages().isEmpty())) {
            throw notDispatched("GPT_IMAGE_INPUT_INVALID");
        }
        for (ReferenceImageProvider.InputArtifact input : java.util.stream.Stream.concat(
                request.sourceReferenceImages().stream(), request.inputs().stream()).toList()) {
            if (input == null || input.content() == null || input.content().length == 0
                    || !INPUT_MIMES.contains(input.mimeType()) || input.content().length >= 50L * 1024 * 1024
                    || input.byteSize() != input.content().length) {
                throw notDispatched("GPT_IMAGE_INPUT_INVALID");
            }
        }
    }

    private boolean hasCanonicalSourceViews(List<ReferenceImageProvider.InputArtifact> inputs) {
        if (inputs == null || inputs.size() != ReferenceViewSlot.canonicalOrder().size()) return false;
        for (int index = 0; index < inputs.size(); index++) {
            if (inputs.get(index) == null || inputs.get(index).viewSlot() != ReferenceViewSlot.canonicalOrder().get(index)) return false;
        }
        return true;
    }

    private String slotPrompt(ReferenceImageProvider.ReferenceImageRequest request, ReferenceViewSlot slot) {
        String normalizedPrompt = request.normalizedPrompt();
        String systemConsistencyMarker = "\nFOUR-VIEW CONSISTENCY: Show FRONT, LEFT, RIGHT, and BACK views of the same subject";
        int systemConsistencyStart = normalizedPrompt.lastIndexOf(systemConsistencyMarker);
        if (systemConsistencyStart >= 0) {
            int systemConsistencyEnd = normalizedPrompt.indexOf('\n', systemConsistencyStart + 1);
            normalizedPrompt = normalizedPrompt.substring(0, systemConsistencyStart)
                    + (systemConsistencyEnd >= 0 ? normalizedPrompt.substring(systemConsistencyEnd) : "");
        }
        String singleViewPrompt = normalizedPrompt.strip();
        StringBuilder prompt = new StringBuilder(singleViewPrompt);
        ReferenceImageProvider.DesignContext context = request.designContext();
        if (context != null) {
            prompt.append("\nImmutable source revision: ").append(context.sourceRevisionNumber())
                    .append("; product type: ").append(context.productType())
                    .append("; keychain variant: ").append(context.keychainVariant())
                    .append("; style: ").append(context.styleId())
                    .append("; input mode: ").append(context.inputMode()).append('.');
            for (String accepted : context.acceptedRevisionFeedback()) {
                prompt.append("\nPreviously accepted design change: ").append(accepted);
            }
            switch (context.productType()) {
                case "keychain" -> prompt.append("\nKeep the selected keychain variant and the exact attachment point location and geometry unchanged across views.");
                case "night-light" -> prompt.append("\nKeep the lamp shell and base shape consistent, with the diffuser in the same location; do not invent electrical components or dimensions.");
                case "figure" -> prompt.append("\nKeep the figure identity, expression, pose, proportions, and signature details unchanged across views.");
                default -> { }
            }
        }
        if (request.operation() == ReferenceImageProvider.Operation.REFERENCE_SET_EDITING) {
            prompt.append("\nEdit the selected four-view reference set. Apply only this customer revision feedback: ")
                    .append(request.revisionFeedback() == null ? "(none)" : request.revisionFeedback())
                    .append(". Preserve every characteristic not requested to change. Use the supplied source images as the design to revise.");
        } else {
            prompt.append("\nCreate the initial design reference view from the immutable design inputs.");
        }
        if (request.generationStrategy() == ReferenceImageProvider.GenerationStrategy.FRONT_MASTER
                && slot != ReferenceViewSlot.FRONT) {
            prompt.append("\nFRONT MASTER REFERENCE CONTRACT: Treat the supplied FRONT image as the authoritative visual reference for the design.")
                    .append(" Preserve subject identity, silhouette, proportions, pose, geometry, materials, and color regions.")
                    .append(" Change the viewing direction, not the product design.")
                    .append(" Preserve attachment points and functional features.")
                    .append(" Preserve asymmetrical details and their correct side.")
                    .append(" Do not mirror or redesign the subject.")
                    .append(" Do not add or remove accessories without customer instruction.")
                    .append(" Use consistent scale, framing, background, and lighting.");
            if (slot == ReferenceViewSlot.BACK) {
                prompt.append(" The FRONT image does not define geometry hidden from the front view; infer only what the customer specified or what visible design evidence supports.");
            }
        }
        return prompt.append("\nVIEW CONSISTENCY: Keep the same subject identity, proportions, expression, pose, signature details, colors, and materials across separate views.")
                .append(" Keep the same geometry and customer-requested details; do not add, remove, or redesign features between views.")
                .append(" Change only the camera viewpoint to the requested view.")
                .append(" Keep the subject centered and fully visible at the same apparent scale with the same margins, orthographic camera, neutral white background, light direction, softness, intensity, exposure, and color balance across every view.")
                .append("\n").append(viewDirection(slot))
                .append("\nGenerate exactly one standalone image showing only the ")
                .append(slot.apiValue()).append(" view of the designed object. Do not create a collage, contact sheet, multi-panel image, or any other view.")
                .toString();
    }

    private String viewDirection(ReferenceViewSlot slot) {
        return switch (slot) {
            case FRONT -> "View direction: front orthographic view at 0 degrees from the subject's front.";
            case LEFT -> "View direction: subject-left orthographic profile at 90 degrees from the subject's front.";
            case RIGHT -> "View direction: subject-right orthographic profile at 90 degrees from the subject's front.";
            case BACK -> "View direction: rear orthographic view at 180 degrees from the subject's front.";
        };
    }

    private static String extensionFor(String mimeType) {
        return switch (mimeType) {
            case "image/png" -> ".png";
            case "image/jpeg" -> ".jpg";
            case "image/webp" -> ".webp";
            default -> throw notDispatched("GPT_IMAGE_INPUT_INVALID");
        };
    }

    private static void addPart(MultiValueMap<String, Object> form, String name, String value) {
        form.add(name, new org.springframework.http.HttpEntity<>(value));
    }

    private static byte[] readBounded(InputStream input, long maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream((int) Math.min(maximum, 8192));
        byte[] buffer = new byte[8192];
        long count = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            count += read;
            if (count > maximum) throw unknownResponse();
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static boolean hasPngSignature(byte[] bytes) {
        if (bytes.length < PNG_SIGNATURE.length) return false;
        for (int i = 0; i < PNG_SIGNATURE.length; i++) if (bytes[i] != PNG_SIGNATURE[i]) return false;
        return true;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }

    private static DesignImageValidator defaultImageValidator() {
        return new DesignImageValidator(new MediaUploadProperties());
    }

    private static DesignProviderCallException unknownResponse() {
        return new DesignProviderCallException("GPT_IMAGE_RESPONSE_INVALID",
                DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
    }

    private static DesignProviderCallException notDispatched(String safeCode) {
        return new DesignProviderCallException(safeCode, DesignProviderCallException.DispatchState.NOT_DISPATCHED);
    }
}
