package com.exe.morphia3d.service.impl;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.exe.morphia3d.config.CloudinaryIdentityProperties;
import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.MediaStorageProperties;
import com.exe.morphia3d.service.MediaUploadProperties;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CloudinaryGlbAssetProvider implements GlbAssetProvider {
    private static final String DELIVERY_HOST = "res.cloudinary.com";
    private static final long SIGNED_URL_TTL_SECONDS = 60;
    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private static final Pattern UNSATISFIABLE_RANGE = Pattern.compile("bytes \\*/(\\d+)");

    private final Cloudinary cloudinary;
    private final CloudinaryIdentityProperties identity;
    private final MediaStorageProperties storage;
    private final MediaUploadProperties uploadLimits;
    private final CloudinaryConnectionFactory connections;

    @FunctionalInterface
    interface CloudinaryConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    @Autowired
    public CloudinaryGlbAssetProvider(Cloudinary cloudinary, CloudinaryIdentityProperties identity,
                                      MediaStorageProperties storage, MediaUploadProperties uploadLimits) {
        this(cloudinary, identity, storage, uploadLimits,
                url -> (HttpURLConnection) url.openConnection());
    }

    CloudinaryGlbAssetProvider(Cloudinary cloudinary, CloudinaryIdentityProperties identity,
                               MediaStorageProperties storage, MediaUploadProperties uploadLimits,
                               CloudinaryConnectionFactory connections) {
        this.cloudinary = cloudinary;
        this.identity = identity;
        this.storage = storage;
        this.uploadLimits = uploadLimits;
        this.connections = connections;
    }

    @Override
    public GlbStream open(MediaAsset asset, String method, String range) {
        URI uri = deliveryUri(asset);
        HttpURLConnection connection = null;
        try {
            connection = connections.open(uri.toURL());
            connection.setConnectTimeout(storage.getConnectTimeoutMillis());
            connection.setReadTimeout(storage.getRequestTimeoutMillis());
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (range != null) connection.setRequestProperty("Range", range);
            int status = connection.getResponseCode();
            InputStream body = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return validateResponse(connection, body, status, asset, range, "HEAD".equals(method));
        } catch (IOException failure) {
            disconnect(connection);
            if (failure instanceof java.net.SocketTimeoutException) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Model provider timed out");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider is unavailable");
        }
    }

    private URI deliveryUri(MediaAsset asset) {
        if ("authenticated".equals(asset.getDeliveryType())) {
            String url;
            try {
                long expiresAt = Instant.now().getEpochSecond() + SIGNED_URL_TTL_SECONDS;
                url = cloudinary.privateDownload(asset.getPublicId(), "glb", ObjectUtils.asMap(
                        "resource_type", "raw", "type", "authenticated", "expires_at", expiresAt));
            } catch (Exception failure) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Private model signing failed");
            }
            try {
                URI uri = URI.create(url);
                if (!validPrivateDownloadUri(uri, asset)) throw new IllegalArgumentException("Invalid signed download URL");
                return uri;
            } catch (RuntimeException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Private model URL is invalid");
            }
        }
        if (!"upload".equals(asset.getDeliveryType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Model asset not found");
        }
        String url = asset.getSecureUrl();
        try {
            URI uri = URI.create(url);
            String expectedPrefix = "/" + identity.getCloudName() + "/raw/upload/";
            String expectedSuffix = "/v" + asset.getProviderVersion() + "/" + asset.getPublicId();
            String path = uri.getPath();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !DELIVERY_HOST.equalsIgnoreCase(uri.getHost())
                    || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getUserInfo() != null
                    || path == null || !path.startsWith(expectedPrefix) || !path.endsWith(expectedSuffix)
                    || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("Invalid provider URL");
            }
            return uri;
        } catch (RuntimeException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider URL is invalid");
        }
    }

    private boolean validPrivateDownloadUri(URI uri, MediaAsset asset) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !"api.cloudinary.com".equalsIgnoreCase(uri.getHost())
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getUserInfo() != null
                || !("/v1_1/" + identity.getCloudName() + "/raw/download").equals(uri.getPath())
                || uri.getFragment() != null || uri.getQuery() == null) return false;
        Map<String, String> query = new HashMap<>();
        for (String entry : uri.getRawQuery().split("&")) {
            String[] pair = entry.split("=", 2);
            if (pair.length == 2) {
                query.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
            }
        }
        try {
            long expiresAt = Long.parseLong(query.getOrDefault("expires_at", ""));
            long now = Instant.now().getEpochSecond();
            return asset.getPublicId().equals(query.get("public_id")) && "glb".equals(query.get("format"))
                    && "authenticated".equals(query.get("type")) && query.containsKey("api_key")
                    && query.containsKey("signature") && !query.get("signature").isBlank()
                    && expiresAt >= now && expiresAt <= now + SIGNED_URL_TTL_SECONDS + 2;
        } catch (NumberFormatException invalidExpiry) {
            return false;
        }
    }

    private GlbStream validateResponse(HttpURLConnection connection, InputStream body, int status, MediaAsset asset,
                                       String requestedRange, boolean head) throws IOException {
        if (status == 404) {
            close(connection, body);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Model asset not found");
        }
        if (status == 416 && requestedRange != null) {
            String contentRange = connection.getHeaderField("Content-Range");
            close(connection, body);
            Matcher unsatisfied = contentRange == null ? null : UNSATISFIABLE_RANGE.matcher(contentRange);
            boolean validUnsatisfiedRange = false;
            if (unsatisfied != null && unsatisfied.matches()) {
                try {
                    validUnsatisfiedRange = Long.parseLong(unsatisfied.group(1)) == asset.getByteCount();
                } catch (NumberFormatException ignored) {
                    // Treat provider-supplied malformed values as a safe upstream error.
                }
            }
            if (!validUnsatisfiedRange) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an invalid range response");
            }
            return new GlbStream(416, 0, uploadLimits.getModelMaxBytes(), contentRange,
                    "model/gltf-binary", InputStream.nullInputStream());
        }
        if (status != 200 && status != 206) {
            close(connection, body);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider rejected the request");
        }
        if (requestedRange == null && status != 200 || requestedRange != null && status != 206) {
            close(connection, body);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an invalid range response");
        }

        String type = valueOrEmpty(connection.getHeaderField("Content-Type")).split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (!"model/gltf-binary".equals(type) && !"application/octet-stream".equals(type)) {
            close(connection, body);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an invalid content type");
        }
        long length = connection.getHeaderFieldLong("Content-Length", -1);
        long maxBytes = uploadLimits.getModelMaxBytes();
        if (length < 0 || length > maxBytes || length > asset.getByteCount()) {
            close(connection, body);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an invalid content length");
        }
        String contentRange = null;
        if (status == 206) {
            contentRange = connection.getHeaderField("Content-Range");
            Matcher match = contentRange == null ? null : CONTENT_RANGE.matcher(contentRange);
            if (match == null || !match.matches()) {
                close(connection, body);
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an invalid content range");
            }
            long start;
            long end;
            long total;
            try {
                start = Long.parseLong(match.group(1));
                end = Long.parseLong(match.group(2));
                total = Long.parseLong(match.group(3));
            } catch (NumberFormatException invalidRange) {
                close(connection, body);
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an invalid content range");
            }
            if (end < start || end - start + 1 != length || total != asset.getByteCount()) {
                close(connection, body);
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an inconsistent content range");
            }
        } else if (length != asset.getByteCount()) {
            close(connection, body);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model provider returned an inconsistent model size");
        }
        if (head) close(connection, body);
        return new GlbStream(status, length, maxBytes, contentRange, "model/gltf-binary",
                head ? null : connectionBody(connection, body));
    }

    private InputStream connectionBody(HttpURLConnection connection, InputStream stream) {
        return new FilterInputStream(stream) {
            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    connection.disconnect();
                }
            }
        };
    }

    private void close(HttpURLConnection connection, InputStream stream) {
        try {
            if (stream != null) stream.close();
        } catch (IOException ignored) {
            // Response validation already decided the safe outcome.
        } finally {
            disconnect(connection);
        }
    }

    private void disconnect(HttpURLConnection connection) {
        if (connection != null) connection.disconnect();
    }

    private String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }
}
