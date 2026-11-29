package com.exe.morphia3d.design;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Meshy 3D post-processing APIs. Each create request is sent once; polling is read-only. */
public final class HttpMeshyPostProcessingTransport implements MeshyPostProcessingTransport {
    private static final long MAX_MODEL_BYTES = 100L * 1024 * 1024;
    private static final String ASSET_HOST = "assets.meshy.ai";
    private final RestClient client;
    private final DesignProviderProperties.Meshy settings;
    private final ObjectMapper json;
    private final java.util.function.BooleanSupplier dispatchAllowed;
    private final DesignAdvancedOperationProperties advancedOperations;

    public HttpMeshyPostProcessingTransport(RestClient client, DesignProviderProperties.Meshy settings) {
        this(client, settings, new ObjectMapper(), () -> true, new DesignAdvancedOperationProperties());
    }

    public HttpMeshyPostProcessingTransport(RestClient client, DesignProviderProperties.Meshy settings,
            java.util.function.BooleanSupplier dispatchAllowed) {
        this(client, settings, new ObjectMapper(), dispatchAllowed, new DesignAdvancedOperationProperties());
    }

    HttpMeshyPostProcessingTransport(RestClient client, DesignProviderProperties.Meshy settings,
            ObjectMapper json, java.util.function.BooleanSupplier dispatchAllowed) {
        this(client, settings, json, dispatchAllowed, new DesignAdvancedOperationProperties());
    }

    HttpMeshyPostProcessingTransport(RestClient client, DesignProviderProperties.Meshy settings,
            java.util.function.BooleanSupplier dispatchAllowed, DesignAdvancedOperationProperties advancedOperations) {
        this(client, settings, new ObjectMapper(), dispatchAllowed, advancedOperations);
    }

    HttpMeshyPostProcessingTransport(RestClient client, DesignProviderProperties.Meshy settings,
            ObjectMapper json, java.util.function.BooleanSupplier dispatchAllowed,
            DesignAdvancedOperationProperties advancedOperations) {
        this.client = java.util.Objects.requireNonNull(client);
        this.settings = java.util.Objects.requireNonNull(settings);
        this.json = java.util.Objects.requireNonNull(json);
        this.dispatchAllowed = java.util.Objects.requireNonNull(dispatchAllowed);
        this.advancedOperations = java.util.Objects.requireNonNull(advancedOperations);
        if (!settings.isEnabled() || settings.getApiKey() == null || settings.getApiKey().isBlank()) {
            throw new IllegalStateException("MESHY_TRANSPORT_NOT_CONFIGURED");
        }
    }

    @Override public String submit(OperationRequest request) {
        if (request != null && DesignOperationPolicy.isAdvancedOperation(request.type())
                && !advancedOperations.isEnabled()) throw notDispatched("DESIGN_ADVANCED_OPERATION_DISABLED");
        Map<String, Object> body = requestBody(request);
        requireDispatchAllowed();
        try {
            JsonNode response = client.post().uri(path(request.type()))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON).body(body)
                    .exchange((req, res) -> readJson(res));
            String result = response.path("result").asText(null);
            if (!validTaskReference(result)) throw unknown("MESHY_OPERATION_SUBMIT_RESPONSE_INVALID");
            return result;
        } catch (DesignProviderCallException safe) { throw safe; }
        catch (Exception failure) { throw unknown("MESHY_OPERATION_SUBMIT_OUTCOME_UNKNOWN"); }
    }

    @Override public MeshyModelProvider.TaskStatus status(DesignOperationType type, String taskReference) {
        requireDispatchAllowed();
        JsonNode task = readTask(type, taskReference);
        return switch (task.path("status").asText("").toUpperCase(Locale.ROOT)) {
            case "PENDING" -> MeshyModelProvider.TaskStatus.PENDING;
            case "IN_PROGRESS", "PROCESSING" -> MeshyModelProvider.TaskStatus.PROCESSING;
            case "SUCCEEDED" -> MeshyModelProvider.TaskStatus.SUCCEEDED;
            case "FAILED", "CANCELED", "CANCELLED" -> MeshyModelProvider.TaskStatus.FAILED;
            default -> MeshyModelProvider.TaskStatus.UNKNOWN;
        };
    }

    @Override public Long consumedCredits(DesignOperationType type, String taskReference) {
        requireDispatchAllowed();
        return consumedCredits(readTask(type, taskReference));
    }

    @Override public OperationResult result(DesignOperationType type, String taskReference) {
        requireDispatchAllowed();
        JsonNode task = readTask(type, taskReference);
        if (!"SUCCEEDED".equalsIgnoreCase(task.path("status").asText())) throw unknown("MESHY_OPERATION_RESULT_NOT_READY");
        if (type == DesignOperationType.ANALYZE_PRINTABILITY) {
            JsonNode report = task.path("printability");
            if (report.isMissingNode() || report.isNull()) throw unknown("MESHY_PRINTABILITY_RESULT_MISSING");
            return new OperationResult(null, null, consumedCredits(task), report.toString(), null, null);
        }
        String modelUrl = task.path("model_urls").path("glb").asText(null);
        URI assetUri = parseAssetUri(modelUrl);
        requireDispatchAllowed();
        try {
            byte[] bytes = client.get().uri(assetUri).exchange((req, res) -> {
                if (!res.getStatusCode().is2xxSuccessful()) throw new DesignProviderReadRetryException("MESHY_OPERATION_DOWNLOAD_READ_RETRY");
                long length = res.getHeaders().getContentLength();
                if (length > settings.getMaxDownloadBytes()) throw unknown("MESHY_OPERATION_RESULT_TOO_LARGE");
                return bounded(res.getBody(), settings.getMaxDownloadBytes());
            });
            if (bytes.length == 0) throw unknown("MESHY_OPERATION_RESULT_EMPTY");
            int count = task.path("part_count").canConvertToInt() ? task.path("part_count").asInt() : 0;
            java.time.Instant created = null;
            try { created = java.time.Instant.parse(task.path("created_at").asText()); } catch (Exception ignored) { }
            String model = task.path("ai_model").asText(null);
            return new OperationResult(bytes, "model/gltf-binary", consumedCredits(task), null,
                    count > 0 ? count : null, null, model, created);
        } catch (DesignProviderCallException | DesignProviderReadRetryException safe) { throw safe; }
        catch (Exception failure) { throw new DesignProviderReadRetryException("MESHY_OPERATION_DOWNLOAD_READ_RETRY"); }
    }

    private Map<String, Object> requestBody(OperationRequest request) {
        if (request == null || request.type() == null) throw notDispatched("MESHY_OPERATION_REQUEST_INVALID");
        Map<String, Object> body = new LinkedHashMap<>();
        switch (request.type()) {
            case ANALYZE_PRINTABILITY -> {
                if (validTaskReference(request.sourceTaskReference())) body.put("input_task_id", request.sourceTaskReference());
                else body.put("model_url", modelDataUri(request.modelContent()));
            }
            case RETEXTURE -> {
                body.put("model_url", modelDataUri(request.modelContent()));
                if (request.styleImageDataUri() != null && !request.styleImageDataUri().isBlank()) {
                    if (!validStyleImage(request.styleImageDataUri())) {
                        throw notDispatched("MESHY_STYLE_IMAGE_INVALID");
                    }
                    body.put("image_style_url", request.styleImageDataUri());
                } else {
                    String prompt = request.instructions() == null ? "" : request.instructions().trim();
                    if (prompt.isBlank() || prompt.length() > 800) throw notDispatched("MESHY_RETEXTURE_PROMPT_INVALID");
                    body.put("text_style_prompt", prompt);
                }
                body.put("ai_model", "meshy-7"); body.put("enable_original_uv", true);
                body.put("texture_resolution", "2k"); body.put("target_formats", java.util.List.of("glb"));
            }
            case SPLIT -> {
                if (!validTaskReference(request.sourceTaskReference())) throw notDispatched("MESHY_SPLIT_SOURCE_TASK_UNAVAILABLE");
                String mode = optionString(request, "mode", "auto");
                if (!Set.of("auto", "by_parts", "by_color").contains(mode)) throw notDispatched("MESHY_SPLIT_MODE_UNSUPPORTED");
                body.put("input_task_id", request.sourceTaskReference()); body.put("mode", mode);
                String prompt = request.instructions() == null ? "" : request.instructions().trim();
                if (prompt.length() > 600) throw notDispatched("MESHY_SPLIT_PROMPT_INVALID");
                if (prompt.isBlank()) {
                    if (!"auto".equals(mode)) throw notDispatched("MESHY_SPLIT_PROMPT_REQUIRED");
                    prompt = "Automatically split the model into logical parts while preserving its overall shape.";
                }
                body.put("prompt", prompt);
                body.put("keep_texture", true); body.put("target_formats", java.util.List.of("glb"));
            }
            case REPAIR -> {
                if (validTaskReference(request.sourceTaskReference())) body.put("input_task_id", request.sourceTaskReference());
                else body.put("model_url", modelDataUri(request.modelContent()));
            }
        }
        return body;
    }

    private String optionString(OperationRequest request, String key, String fallback) {
        Object value = request.options().get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private String modelDataUri(byte[] content) {
        if (content == null || content.length == 0 || content.length > MAX_MODEL_BYTES
                || content.length > settings.getMaxDownloadBytes()) throw notDispatched("MESHY_OPERATION_MODEL_INVALID");
        return "data:application/octet-stream;base64," + Base64.getEncoder().encodeToString(content);
    }

    private static boolean validStyleImage(String value) {
        if (value == null || !value.matches("data:image/(png|jpeg|webp);base64,[A-Za-z0-9+/=]+")) return false;
        String encoded = value.substring(value.indexOf(',') + 1);
        if (encoded.length() > 4L * ((20L * 1024 * 1024 + 2) / 3)) return false;
        try { return Base64.getDecoder().decode(encoded).length <= 20L * 1024 * 1024; }
        catch (IllegalArgumentException malformed) { return false; }
    }

    private JsonNode readTask(DesignOperationType type, String taskReference) {
        if (!validTaskReference(taskReference)) throw unknown("MESHY_OPERATION_TASK_REFERENCE_INVALID");
        try {
            return client.get().uri(path(type) + "/{taskId}", taskReference)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.getApiKey())
                    .exchange((req, res) -> readJson(res));
        } catch (DesignProviderCallException safe) { throw safe; }
        catch (Exception failure) { throw new DesignProviderReadRetryException("MESHY_OPERATION_STATUS_READ_RETRY"); }
    }

    private JsonNode readJson(org.springframework.http.client.ClientHttpResponse response) throws java.io.IOException {
        if (!response.getStatusCode().is2xxSuccessful()) throw unknown("MESHY_OPERATION_PROVIDER_REJECTED");
        if (response.getHeaders().getContentLength() > settings.getMaxDownloadBytes()) throw unknown("MESHY_OPERATION_RESPONSE_TOO_LARGE");
        try (var input = response.getBody()) {
            byte[] bytes = bounded(input, settings.getMaxDownloadBytes());
            return json.readTree(bytes);
        } catch (DesignProviderCallException safe) { throw safe; }
        catch (Exception malformed) { throw unknown("MESHY_OPERATION_RESPONSE_INVALID"); }
    }

    private byte[] bounded(java.io.InputStream input, long maximum) throws java.io.IOException {
        var out = new java.io.ByteArrayOutputStream((int) Math.min(maximum, 8192));
        byte[] buffer = new byte[8192]; long total = 0; int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > maximum) throw unknown("MESHY_OPERATION_RESULT_TOO_LARGE");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private URI parseAssetUri(String value) {
        try {
            URI uri = URI.create(value == null ? "" : value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !ASSET_HOST.equalsIgnoreCase(uri.getHost())
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawPath() == null
                    || !uri.getRawPath().endsWith(".glb")) throw new IllegalArgumentException();
            return uri;
        } catch (Exception invalid) { throw unknown("MESHY_OPERATION_RESULT_URL_INVALID"); }
    }

    private static String path(DesignOperationType type) {
        return switch (type) {
            case ANALYZE_PRINTABILITY -> "/openapi/v1/print/analyze";
            case RETEXTURE -> "/openapi/v1/retexture";
            case SPLIT -> "/openapi/v1/print/split";
            case REPAIR -> "/openapi/v1/print/repair";
        };
    }

    private void requireDispatchAllowed() {
        try { if (dispatchAllowed.getAsBoolean()) return; }
        catch (RuntimeException unavailable) { /* fail closed */ }
        throw new ProviderDispatchPausedException("MESHY_DISPATCH_STOPPED");
    }
    private static boolean validTaskReference(String value) {
        return value != null && !value.isBlank() && value.length() <= 256
                && value.chars().noneMatch(c -> Character.isISOControl(c) || Character.isWhitespace(c)
                    || c == '/' || c == '\\' || c == '?' || c == '#');
    }
    private static Long consumedCredits(JsonNode task) {
        JsonNode value = task.path("consumed_credits");
        return value.isIntegralNumber() && value.canConvertToLong() && value.asLong() >= 0 ? value.asLong() : null;
    }
    private static DesignProviderCallException notDispatched(String code) {
        return new DesignProviderCallException(code, DesignProviderCallException.DispatchState.NOT_DISPATCHED);
    }
    private static DesignProviderCallException unknown(String code) {
        return new DesignProviderCallException(code, DesignProviderCallException.DispatchState.OUTCOME_UNKNOWN);
    }
}
