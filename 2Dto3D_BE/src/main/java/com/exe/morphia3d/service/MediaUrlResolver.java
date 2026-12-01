package com.exe.morphia3d.service;

import com.exe.morphia3d.config.CloudinaryIdentityProperties;
import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Locale;

/** Returns stored delivery URLs only when the linked media row matches its expected product identity. */
@Component
public class MediaUrlResolver {

    private static final String DELIVERY_HOST = "res.cloudinary.com";

    private final String cloudName;
    private final String localNamespace;

    @Autowired
    public MediaUrlResolver(CloudinaryIdentityProperties cloudinary, MediaStorageProperties storage) {
        this(cloudinary.getCloudName(), storage.getLocalNamespace());
    }

    public MediaUrlResolver(@Value("${cloudinary.cloud-name}") String cloudName) {
        this(cloudName, cloudName);
    }

    public MediaUrlResolver(String cloudName, String localNamespace) {
        this.cloudName = cloudName;
        this.localNamespace = localNamespace;
    }

    public String resolve(MediaAsset asset, MediaKind expectedKind) {
        if (expectedKind == MediaKind.IMAGE && isValidLocalDevImageAsset(asset)) {
            return "/api/products/media/images/" + asset.getId();
        }
        if (asset == null || expectedKind == null || cloudName == null || cloudName.isBlank()
                || asset.getId() == null || asset.getId() <= 0
                || asset.getOperationId() == null
                || asset.getProvider() != MediaProvider.CLOUDINARY
                || !cloudName.equals(asset.getCloudName())
                || asset.getMediaKind() != expectedKind
                || asset.getState() != MediaAssetState.ATTACHED
                || asset.getProviderAssetId() == null || asset.getProviderAssetId().isBlank()
                || asset.getByteCount() == null || asset.getByteCount() <= 0
                || asset.getProviderVersion() == null || asset.getProviderVersion() <= 0) {
            return null;
        }

        String expectedResource = expectedKind == MediaKind.IMAGE ? "image" : "raw";
        if (!expectedResource.equals(asset.getResourceType()) || !"upload".equals(asset.getDeliveryType())) {
            return null;
        }

        String format = asset.getFormat();
        String normalizedFormat = normalizeFormat(format);
        if (expectedKind == MediaKind.IMAGE) {
            if (!"jpeg".equals(normalizedFormat) && !"png".equals(normalizedFormat)
                    && !"webp".equals(normalizedFormat)) {
                return null;
            }
        } else if (!"glb".equals(normalizedFormat)) {
            return null;
        }

        String folder = expectedKind == MediaKind.IMAGE ? "images" : "models";
        String suffix = expectedKind == MediaKind.MODEL_3D ? ".glb" : "";
        String expectedPublicId = "product-media/" + folder + "/" + asset.getOperationId()
                + "/" + asset.getId() + suffix;
        if (!expectedPublicId.equals(asset.getPublicId())) {
            return null;
        }

        String url = asset.getSecureUrl();
        if (url == null || url.isBlank()) {
            return null;
        }
        String deliveryPath = "/" + cloudName + "/" + expectedResource + "/upload/v"
                + asset.getProviderVersion() + "/" + expectedPublicId
                + (expectedKind == MediaKind.IMAGE ? "." + format : "");
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !DELIVERY_HOST.equalsIgnoreCase(uri.getHost())
                    || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !deliveryPath.equals(uri.getPath())) {
                return null;
            }
            return url;
        } catch (IllegalArgumentException invalidUrl) {
            return null;
        }
    }

    /** Resolves an image URL for ADMIN product management, including pending DEV products. */
    public String resolveForAdminImage(MediaAsset asset) {
        if (isValidLocalDevImageAsset(asset)) {
            return "/api/admin/products/media/images/" + asset.getId();
        }
        return resolve(asset, MediaKind.IMAGE);
    }

    /** Validates a persisted GLB delivery identity without returning the Cloudinary URL to a client. */
    public boolean isValidModelAsset(MediaAsset asset) {
        if (isValidLocalDevModelAsset(asset)) return true;
        if (resolve(asset, MediaKind.MODEL_3D) != null) return true;
        if (asset == null || asset.getId() == null || asset.getId() <= 0 || asset.getOperationId() == null
                || cloudName == null || cloudName.isBlank() || asset.getProvider() != MediaProvider.CLOUDINARY
                || !cloudName.equals(asset.getCloudName()) || asset.getMediaKind() != MediaKind.MODEL_3D
                || asset.getState() != MediaAssetState.ATTACHED || asset.getProviderAssetId() == null
                || asset.getProviderAssetId().isBlank() || asset.getByteCount() == null || asset.getByteCount() <= 0
                || asset.getProviderVersion() == null || asset.getProviderVersion() <= 0
                || !"raw".equals(asset.getResourceType()) || !"authenticated".equals(asset.getDeliveryType())
                || !"glb".equals(normalizeFormat(asset.getFormat()))) return false;

        String expectedPublicId = "product-media/models/" + asset.getOperationId() + "/" + asset.getId() + ".glb";
        if (!expectedPublicId.equals(asset.getPublicId())) return false;
        try {
            URI uri = URI.create(asset.getSecureUrl());
            String path = uri.getPath();
            String prefix = "/" + cloudName + "/raw/authenticated/";
            String suffix = "/v" + asset.getProviderVersion() + "/" + expectedPublicId;
            return "https".equalsIgnoreCase(uri.getScheme()) && DELIVERY_HOST.equalsIgnoreCase(uri.getHost())
                    && (uri.getPort() == -1 || uri.getPort() == 443) && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null && path != null
                    && path.startsWith(prefix) && path.endsWith(suffix);
        } catch (IllegalArgumentException invalidUrl) {
            return false;
        }
    }

    private boolean isValidLocalDevModelAsset(MediaAsset asset) {
        if (asset == null || asset.getId() == null || asset.getId() <= 0 || asset.getOperationId() == null
                || localNamespace == null || !localNamespace.matches("[a-z0-9][a-z0-9-]{1,62}")
                || asset.getProvider() != MediaProvider.LOCAL_DEV || !localNamespace.equals(asset.getCloudName())
                || asset.getMediaKind() != MediaKind.MODEL_3D || asset.getState() != MediaAssetState.ATTACHED
                || !(asset.getOperationId() + ":" + asset.getId()).equals(asset.getProviderAssetId())
                || asset.getByteCount() == null || asset.getByteCount() <= 0
                || asset.getProviderVersion() == null || asset.getProviderVersion() != 1L
                || !"raw".equals(asset.getResourceType()) || !"authenticated".equals(asset.getDeliveryType())
                || !"glb".equals(normalizeFormat(asset.getFormat()))) return false;
        String expectedPublicId = "product-media/models/" + asset.getOperationId() + "/" + asset.getId() + ".glb";
        if (!expectedPublicId.equals(asset.getPublicId())) return false;
        try {
            URI uri = URI.create(asset.getSecureUrl());
            return "local-dev".equalsIgnoreCase(uri.getScheme()) && localNamespace.equals(uri.getHost())
                    && uri.getPort() == -1 && uri.getUserInfo() == null && uri.getQuery() == null
                    && uri.getFragment() == null && ("/" + expectedPublicId).equals(uri.getPath());
        } catch (RuntimeException invalidUrl) {
            return false;
        }
    }

    private boolean isValidLocalDevImageAsset(MediaAsset asset) {
        if (asset == null || asset.getId() == null || asset.getId() <= 0 || asset.getOperationId() == null
                || localNamespace == null || !localNamespace.matches("[a-z0-9][a-z0-9-]{1,62}")
                || asset.getProvider() != MediaProvider.LOCAL_DEV || !localNamespace.equals(asset.getCloudName())
                || asset.getMediaKind() != MediaKind.IMAGE || asset.getState() != MediaAssetState.ATTACHED
                || !(asset.getOperationId() + ":" + asset.getId()).equals(asset.getProviderAssetId())
                || asset.getByteCount() == null || asset.getByteCount() <= 0
                || asset.getProviderVersion() == null || asset.getProviderVersion() != 1L
                || !"image".equals(asset.getResourceType()) || !"upload".equals(asset.getDeliveryType())) return false;
        String format = normalizeFormat(asset.getFormat());
        if (!"jpeg".equals(format) && !"png".equals(format) && !"webp".equals(format)) return false;
        String expectedPublicId = "product-media/images/" + asset.getOperationId() + "/" + asset.getId();
        if (!expectedPublicId.equals(asset.getPublicId())) return false;
        try {
            URI uri = URI.create(asset.getSecureUrl());
            return "local-dev".equalsIgnoreCase(uri.getScheme()) && localNamespace.equals(uri.getHost())
                    && uri.getPort() == -1 && uri.getUserInfo() == null && uri.getQuery() == null
                    && uri.getFragment() == null && ("/" + expectedPublicId).equals(uri.getPath());
        } catch (RuntimeException invalidUrl) {
            return false;
        }
    }

    private String normalizeFormat(String format) {
        if (format == null) {
            return "";
        }
        String normalized = format.trim().toLowerCase(Locale.ROOT);
        return "jpg".equals(normalized) ? "jpeg" : normalized;
    }
}
