package com.exe.morphia3d.service.impl;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.cloudinary.utils.ObjectUtils;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.DeleteResult;
import com.exe.morphia3d.service.MediaAssetIdentity;
import com.exe.morphia3d.service.MediaStorageException;
import com.exe.morphia3d.service.MediaStorageProperties;
import com.exe.morphia3d.service.MediaStorageService;
import com.exe.morphia3d.service.MediaUploadIntent;
import com.exe.morphia3d.service.MediaUploadResult;
import com.exe.morphia3d.service.ValidatedMedia;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static com.exe.morphia3d.service.MediaStorageException.Reason.IDENTITY_MISMATCH;
import static com.exe.morphia3d.service.MediaStorageException.Reason.INPUT_STREAM_FAILURE;
import static com.exe.morphia3d.service.MediaStorageException.Reason.INVALID_PROVIDER_RESPONSE;
import static com.exe.morphia3d.service.MediaStorageException.Reason.PROVIDER_UNAVAILABLE;
import static com.exe.morphia3d.service.MediaStorageException.Reason.UNSUPPORTED_IDENTITY;

public class CloudinaryMediaStorageService implements MediaStorageService {

    private static final Logger log = LoggerFactory.getLogger(CloudinaryMediaStorageService.class);

    private static final String CLOUDINARY_DELIVERY_HOST = "res.cloudinary.com";
    private static final long MAX_SDK_UPLOAD_BYTES = 50L * 1024 * 1024;

    public enum FolderPolicy {
        DEFAULT,
        LOCAL_PRODUCT_MEDIA,
        ADMIN3D_DEV_PRODUCT_MEDIA,
        QA_DYNAMIC_PRODUCT_MEDIA
    }

    private final Cloudinary cloudinary;
    private final MediaStorageProperties properties;
    private final FolderPolicy folderPolicy;

    /** Preserves the existing non-QA constructor and upload placement. */
    public CloudinaryMediaStorageService(Cloudinary cloudinary, MediaStorageProperties properties) {
        this(cloudinary, properties, FolderPolicy.DEFAULT);
    }

    public CloudinaryMediaStorageService(Cloudinary cloudinary, MediaStorageProperties properties,
                                        FolderPolicy folderPolicy) {
        this.cloudinary = Objects.requireNonNull(cloudinary);
        this.properties = Objects.requireNonNull(properties);
        this.folderPolicy = Objects.requireNonNull(folderPolicy);
    }

    public FolderPolicy folderPolicy() {
        return folderPolicy;
    }

    @Override
    public MediaUploadResult upload(MediaUploadIntent intent, ValidatedMedia media) {
        long startedAtNanos = System.nanoTime();
        String stage = "request_validation";
        try {
            validateRequest(intent, media);
            stage = "storage_configuration_validation";
            properties.validate();

            stage = "multipart_stream_open";
            InputStream multipartInput = media.file().getInputStream();
            try (InputStream input = new LocalMediaInputStream(multipartInput)) {
                stage = "temporary_file_staging";
                Path stagedFile = stageForSdk(input, media.byteCount(), media.format());
                Map<?, ?> response;
                try {
                    stage = "cloudinary_sdk_invocation";
                    response = cloudinary.uploader().upload(stagedFile.toFile(), uploadOptions(intent));
                } catch (IOException exception) {
                    if (hasLocalReadFailure(exception)) {
                        throw new MediaStorageException(INPUT_STREAM_FAILURE, exception);
                    }
                    throw new MediaStorageException(PROVIDER_UNAVAILABLE, exception);
                } finally {
                    deleteStagedFile(stagedFile);
                }

                stage = "provider_response_validation";
                rejectProviderErrorResponse(response);
                return parseUploadResponse(intent, media, response);
            }
        } catch (CloudinaryProviderResponseException exception) {
            MediaStorageException failure = new MediaStorageException(PROVIDER_UNAVAILABLE, exception);
            logUploadFailure(intent, "cloudinary_provider_response", exception.category(), exception,
                    startedAtNanos, exception.httpStatus() == null ? "unknown" : exception.httpStatus().toString());
            throw failure;
        } catch (MediaStorageException exception) {
            logUploadFailure(intent, stage, exception.getReason().name(), exception, startedAtNanos);
            throw exception;
        } catch (LocalMediaReadException exception) {
            MediaStorageException failure = new MediaStorageException(INPUT_STREAM_FAILURE, exception);
            logUploadFailure(intent, stage, failure.getReason().name(), exception, startedAtNanos);
            throw failure;
        } catch (IOException exception) {
            MediaStorageException failure = new MediaStorageException(INPUT_STREAM_FAILURE, exception);
            logUploadFailure(intent, stage, failure.getReason().name(), exception, startedAtNanos);
            throw failure;
        } catch (RuntimeException exception) {
            MediaStorageException failure = new MediaStorageException(PROVIDER_UNAVAILABLE, exception);
            logUploadFailure(intent, stage, "SDK_RUNTIME_FAILURE", exception, startedAtNanos);
            throw failure;
        }
    }

    private void logUploadFailure(MediaUploadIntent intent, String stage, String category,
                                  Throwable failure, long startedAtNanos) {
        logUploadFailure(intent, stage, category, failure, startedAtNanos, "unknown");
    }

    private void logUploadFailure(MediaUploadIntent intent, String stage, String category,
                                  Throwable failure, long startedAtNanos, String providerHttpStatus) {
        String operationId = intent == null ? "unavailable" : intent.operationId().toString();
        String mediaAssetId = intent == null ? "unavailable" : Long.toString(intent.mediaAssetId());
        String mediaKind = intent == null ? "unavailable" : intent.mediaKind().name();
        Throwable diagnosticCause = failure instanceof MediaStorageException storageFailure
                && storageFailure.getCause() != null ? storageFailure.getCause() : failure;
        String safeCategory = "cloudinary_sdk_invocation".equals(stage)
                && diagnosticCause instanceof IOException ? "SDK_IO_FAILURE" : category;
        String exceptionClass = diagnosticCause == null ? "unavailable" : diagnosticCause.getClass().getSimpleName();
        log.warn("Media upload failed requestCorrelationId={} operationId={} mediaAssetId={} mediaKind={} "
                        + "stage={} elapsedMs={} providerHttpStatus={} providerErrorCategory={} exceptionClass={}",
                operationId, operationId, mediaAssetId, mediaKind, stage,
                (System.nanoTime() - startedAtNanos) / 1_000_000, providerHttpStatus, safeCategory, exceptionClass);
    }

    private void rejectProviderErrorResponse(Map<?, ?> response) {
        if (response == null || !response.containsKey("error")) {
            return;
        }

        Object errorValue = response.get("error");
        if (!(errorValue instanceof Map<?, ?> error)) {
            throw new CloudinaryProviderResponseException(null, "PROVIDER_ERROR_RESPONSE");
        }

        Integer httpStatus = providerHttpStatus(error.get("http_code"));
        throw new CloudinaryProviderResponseException(httpStatus, providerErrorCategory(httpStatus));
    }

    private Integer providerHttpStatus(Object value) {
        if (!(value instanceof Number number)) {
            return null;
        }
        try {
            int status = new BigDecimal(number.toString()).intValueExact();
            return status >= 100 && status <= 599 ? status : null;
        } catch (NumberFormatException | ArithmeticException exception) {
            return null;
        }
    }

    private String providerErrorCategory(Integer httpStatus) {
        if (httpStatus == null) {
            return "PROVIDER_ERROR_RESPONSE";
        }
        if (httpStatus == 401 || httpStatus == 403) {
            return "PROVIDER_AUTHORIZATION_REJECTED";
        }
        if (httpStatus == 400 || httpStatus == 404 || httpStatus == 422) {
            return "PROVIDER_REQUEST_REJECTED";
        }
        if (httpStatus == 420 || httpStatus == 429) {
            return "PROVIDER_RATE_LIMITED";
        }
        if (httpStatus >= 500) {
            return "PROVIDER_SERVER_ERROR";
        }
        return "PROVIDER_HTTP_ERROR";
    }

    @Override
    public DeleteResult delete(MediaAssetIdentity identity) {
        validateDeleteIdentity(identity);
        properties.validate();

        try {
            Map<?, ?> response = cloudinary.uploader().destroy(identity.publicId(), deleteOptions(identity));
            String result = stringValue(response == null ? null : response.get("result"));
            if ("ok".equalsIgnoreCase(result)) {
                return DeleteResult.DELETED;
            }
            if ("not found".equalsIgnoreCase(result)) {
                return DeleteResult.NOT_FOUND;
            }
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        } catch (MediaStorageException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new MediaStorageException(PROVIDER_UNAVAILABLE);
        }
    }

    private void validateRequest(MediaUploadIntent intent, ValidatedMedia media) {
        if (intent == null || media == null || media.file() == null
                || intent.mediaKind() != media.mediaKind()
                || media.byteCount() <= 0 || media.file().getSize() != media.byteCount()
                || !isExpectedFormat(intent.mediaKind(), media.format())) {
            throw new MediaStorageException(UNSUPPORTED_IDENTITY);
        }
        if (media.byteCount() > MAX_SDK_UPLOAD_BYTES) {
            throw new MediaStorageException(MediaStorageException.Reason.INPUT_TOO_LARGE);
        }
    }

    private Path stageForSdk(InputStream input, long expectedBytes, String format) throws IOException {
        String extension = normalizeFormat(format);
        Path stagedFile = Files.createTempFile("2dto3d-cloudinary-", "." + extension);
        boolean staged = false;
        try (OutputStream output = Files.newOutputStream(stagedFile)) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (read > expectedBytes - total || read > MAX_SDK_UPLOAD_BYTES - total) {
                    throw new LocalMediaReadException();
                }
                output.write(buffer, 0, read);
                total += read;
            }
            if (total != expectedBytes) {
                throw new LocalMediaReadException();
            }
            staged = true;
            return stagedFile;
        } finally {
            if (!staged) {
                deleteStagedFile(stagedFile);
            }
        }
    }

    private void deleteStagedFile(Path stagedFile) {
        try {
            Files.deleteIfExists(stagedFile);
        } catch (IOException exception) {
            stagedFile.toFile().deleteOnExit();
        }
    }

    private Map<String, Object> uploadOptions(MediaUploadIntent intent) {
        Map<String, Object> options = ObjectUtils.asMap(
                "public_id", intent.publicId(),
                "resource_type", intent.resourceType(),
                "type", intent.deliveryType(),
                "overwrite", false,
                "use_filename", false,
                "unique_filename", false,
                "return_error", true,
                "connect_timeout", properties.getConnectTimeoutMillis(),
                "connection_request_timeout", properties.getConnectionRequestTimeoutMillis(),
                "timeout", properties.getRequestTimeoutMillis());
        if (folderPolicy == FolderPolicy.LOCAL_PRODUCT_MEDIA
                || folderPolicy == FolderPolicy.ADMIN3D_DEV_PRODUCT_MEDIA
                || folderPolicy == FolderPolicy.QA_DYNAMIC_PRODUCT_MEDIA) {
            String mediaFolder = switch (intent.mediaKind()) {
                case IMAGE -> "product-media/images";
                case MODEL_3D -> "product-media/models";
                case PRINT_3MF -> "product-media/print-files";
            };
            String assetFolder = folderPolicy == FolderPolicy.ADMIN3D_DEV_PRODUCT_MEDIA
                    ? "2dto3d/dev/admin3d/" + mediaFolder : mediaFolder;
            options.put("asset_folder", assetFolder);
        }
        return options;
    }

    private MediaUploadResult parseUploadResponse(MediaUploadIntent intent, ValidatedMedia media, Map<?, ?> response) {
        if (response == null) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }

        String providerAssetId = requiredString(response, "asset_id");
        String publicId = requiredString(response, "public_id");
        String resourceType = requiredString(response, "resource_type");
        String deliveryType = requiredString(response, "type");
        String format = response.containsKey("format")
                ? requiredString(response, "format").toLowerCase(Locale.ROOT)
                : missingRawFormat(intent, media);
        long byteCount = requiredLong(response, "bytes");
        long version = requiredLong(response, "version");
        String secureUrl = requiredString(response, "secure_url");

        String responseCloudName = stringValue(response.get("cloud_name"));
        if (responseCloudName != null && !cloudName().equals(responseCloudName)) {
            throw new MediaStorageException(IDENTITY_MISMATCH);
        }
        if (!intent.publicId().equals(publicId)
                || !intent.resourceType().equals(resourceType)
                || !intent.deliveryType().equals(deliveryType)
                || !formatsMatch(media.format(), format, intent.mediaKind())
                || byteCount != media.byteCount()
                || version <= 0) {
            throw new MediaStorageException(IDENTITY_MISMATCH);
        }
        validateSecureUrl(secureUrl, intent, resourceType, deliveryType, format, version);

        return new MediaUploadResult(MediaProvider.CLOUDINARY, cloudName(), providerAssetId, publicId,
                intent.mediaKind(), resourceType, deliveryType, format, byteCount, version, secureUrl);
    }

    private void validateSecureUrl(String value, MediaUploadIntent intent, String resourceType,
                                   String deliveryType, String format, long version) {
        if ("authenticated".equals(deliveryType)) {
            validateAuthenticatedSecureUrl(value, intent, resourceType, version);
            return;
        }
        try {
            URI uri = new URI(value);
            String publicIdPath = intent.mediaKind() == MediaKind.IMAGE
                    ? intent.publicId() + "." + format : intent.publicId();
            String expectedPath = "/" + cloudName() + "/" + resourceType + "/" + deliveryType
                    + "/v" + version + "/" + publicIdPath;
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !CLOUDINARY_DELIVERY_HOST.equalsIgnoreCase(uri.getHost())
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !expectedPath.equals(uri.getPath())) {
                throw new MediaStorageException(IDENTITY_MISMATCH);
            }
        } catch (URISyntaxException exception) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }
    }

    private void validateAuthenticatedSecureUrl(String value, MediaUploadIntent intent,
                                                String resourceType, long version) {
        try {
            URI uri = new URI(value);
            String path = uri.getPath();
            String prefix = "/" + cloudName() + "/" + resourceType + "/authenticated/";
            String suffix = "/v" + version + "/" + intent.publicId();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !CLOUDINARY_DELIVERY_HOST.equalsIgnoreCase(uri.getHost())
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !"raw".equals(resourceType) || !path.startsWith(prefix) || !path.endsWith(suffix)) {
                throw new MediaStorageException(IDENTITY_MISMATCH);
            }
            String signatureSegment = path.substring(prefix.length(), path.length() - suffix.length());
            if (!signatureSegment.matches("s--[A-Za-z0-9_-]{8,}--")) {
                throw new MediaStorageException(IDENTITY_MISMATCH);
            }
        } catch (URISyntaxException exception) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }
    }

    private Map<String, Object> deleteOptions(MediaAssetIdentity identity) {
        return ObjectUtils.asMap(
                "resource_type", identity.resourceType(),
                "type", identity.deliveryType(),
                "connect_timeout", properties.getConnectTimeoutMillis(),
                "connection_request_timeout", properties.getConnectionRequestTimeoutMillis(),
                "timeout", properties.getRequestTimeoutMillis());
    }

    private void validateDeleteIdentity(MediaAssetIdentity identity) {
        if (identity == null || identity.provider() != MediaProvider.CLOUDINARY
                || !cloudName().equals(identity.cloudName())
                || !expectedResourceType(identity.mediaKind()).equals(identity.resourceType())
                || !isSupportedDeliveryType(identity.deliveryType())
                || !isServerGeneratedPublicId(identity.publicId(), identity.mediaKind())) {
            throw new MediaStorageException(UNSUPPORTED_IDENTITY);
        }
    }

    private boolean isServerGeneratedPublicId(String publicId, MediaKind kind) {
        String[] segments = publicId.split("/", -1);
        String expectedFolder = switch (kind) {
            case IMAGE -> "images";
            case MODEL_3D -> "models";
            case PRINT_3MF -> "print-files";
        };
        if (segments.length != 4 || !"product-media".equals(segments[0])
                || !expectedFolder.equals(segments[1])) {
            return false;
        }
        try {
            if (!segments[2].equals(java.util.UUID.fromString(segments[2]).toString())) {
                return false;
            }
        } catch (IllegalArgumentException exception) {
            return false;
        }

        String assetId = segments[3];
        if (kind == MediaKind.MODEL_3D || kind == MediaKind.PRINT_3MF) {
            String suffix = kind == MediaKind.MODEL_3D ? ".glb" : ".3mf";
            if (!assetId.endsWith(suffix)) {
                return false;
            }
            assetId = assetId.substring(0, assetId.length() - suffix.length());
        } else if (assetId.contains(".")) {
            return false;
        }
        try {
            return Long.parseLong(assetId) > 0;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private boolean isExpectedFormat(MediaKind kind, String format) {
        if (format == null) {
            return false;
        }
        String normalized = normalizeFormat(format);
        return switch (kind) {
            case IMAGE -> "jpeg".equals(normalized) || "png".equals(normalized) || "webp".equals(normalized);
            case MODEL_3D -> "glb".equals(normalized);
            case PRINT_3MF -> "3mf".equals(normalized);
        };
    }

    private boolean formatsMatch(String expected, String returned, MediaKind kind) {
        if (!isExpectedFormat(kind, expected) || !isExpectedFormat(kind, returned)) {
            return false;
        }
        return normalizeFormat(expected).equals(normalizeFormat(returned));
    }

    private String normalizeFormat(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return "jpg".equals(normalized) ? "jpeg" : normalized;
    }

    private String missingRawFormat(MediaUploadIntent intent, ValidatedMedia media) {
        String format = normalizeFormat(media.format());
        if (!"raw".equals(intent.resourceType()) || !isExpectedFormat(intent.mediaKind(), format)
                || !intent.publicId().endsWith("." + format)) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }
        return format;
    }

    private String expectedResourceType(MediaKind kind) {
        return kind == MediaKind.IMAGE ? "image" : "raw";
    }

    private boolean isSupportedDeliveryType(String type) {
        return "upload".equals(type) || "private".equals(type) || "authenticated".equals(type);
    }

    private String requiredString(Map<?, ?> response, String key) {
        String value = stringValue(response.get(key));
        if (value == null) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }
        return value;
    }

    private String stringValue(Object value) {
        if (!(value instanceof String string) || string.isBlank()) {
            return null;
        }
        return string;
    }

    private long requiredLong(Map<?, ?> response, String key) {
        Object value = response.get(key);
        if (!(value instanceof Number number)) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }
        try {
            return new BigDecimal(number.toString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException exception) {
            throw new MediaStorageException(INVALID_PROVIDER_RESPONSE);
        }
    }

    private String cloudName() {
        String configured = cloudinary.config.cloudName;
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("Cloudinary cloud name is not configured");
        }
        return configured;
    }

    private boolean hasLocalReadFailure(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof LocalMediaReadException) {
                return true;
            }
        }
        return false;
    }

    private static final class LocalMediaInputStream extends FilterInputStream {

        private LocalMediaInputStream(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            try {
                return super.read();
            } catch (IOException exception) {
                throw new LocalMediaReadException();
            }
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            try {
                return super.read(bytes, offset, length);
            } catch (IOException exception) {
                throw new LocalMediaReadException();
            }
        }

        @Override
        public long skip(long count) throws IOException {
            try {
                return super.skip(count);
            } catch (IOException exception) {
                throw new LocalMediaReadException();
            }
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } catch (IOException exception) {
                throw new LocalMediaReadException();
            }
        }
    }

    private static final class LocalMediaReadException extends IOException {
        private LocalMediaReadException() {
            super("local media stream failed");
        }
    }

    private static final class CloudinaryProviderResponseException extends RuntimeException {
        private final Integer httpStatus;
        private final String category;

        private CloudinaryProviderResponseException(Integer httpStatus, String category) {
            this.httpStatus = httpStatus;
            this.category = category;
        }

        private Integer httpStatus() {
            return httpStatus;
        }

        private String category() {
            return category;
        }
    }
}
