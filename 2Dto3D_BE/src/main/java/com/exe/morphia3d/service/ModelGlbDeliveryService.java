package com.exe.morphia3d.service;

import com.exe.morphia3d.config.CloudinaryIdentityProperties;
import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.entity.Model3d;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.enums.ModelStatus;
import com.exe.morphia3d.enums.ModelType;
import com.exe.morphia3d.repository.Model3dRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.regex.Pattern;

@Service
public class ModelGlbDeliveryService {
    private static final Pattern SINGLE_RANGE = Pattern.compile("bytes=(?:\\d+-\\d*|-\\d+)");
    private final Model3dRepository models;
    private final GlbAssetProvider provider;
    private final CloudinaryIdentityProperties identity;
    private final MediaUploadProperties limits;
    private final MediaUrlResolver mediaUrlResolver;

    public ModelGlbDeliveryService(Model3dRepository models, GlbAssetProvider provider,
                                   CloudinaryIdentityProperties identity, MediaUploadProperties limits,
                                   MediaUrlResolver mediaUrlResolver) {
        this.models = models;
        this.provider = provider;
        this.identity = identity;
        this.limits = limits;
        this.mediaUrlResolver = mediaUrlResolver;
    }

    @Transactional(readOnly = true)
    public GlbStream openAdminPreview(Integer productId, String method, String range) {
        validateRequest(method, range);
        Model3d model = models.findByIdAndSourceType(productId, ModelType.DESIGNER_MODEL)
                .filter(candidate -> candidate.getStatus() == ModelStatus.PENDING
                        || candidate.getStatus() == ModelStatus.ACTIVE
                        || candidate.getStatus() == ModelStatus.INACTIVE)
                .orElseThrow(this::notFound);
        MediaAsset asset = requireValidAsset(model);
        if (!"authenticated".equals(asset.getDeliveryType())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Private preview is not configured for this model");
        }
        return provider.open(asset, method, range);
    }

    @Transactional(readOnly = true)
    public GlbStream openPublicActiveProduct(Integer productId, String method, String range) {
        validateRequest(method, range);
        Model3d model = models.findByIdAndSourceTypeAndStatus(productId, ModelType.DESIGNER_MODEL, ModelStatus.ACTIVE)
                .orElseThrow(this::notFound);
        MediaAsset asset = requireValidAsset(model);
        if (!"authenticated".equals(asset.getDeliveryType()) && !"upload".equals(asset.getDeliveryType())) {
            throw notFound();
        }
        if ("upload".equals(asset.getDeliveryType()) && mediaUrlResolver.resolve(asset, MediaKind.MODEL_3D) == null) {
            throw notFound();
        }
        return provider.open(asset, method, range);
    }

    private MediaAsset requireValidAsset(Model3d model) {
        MediaAsset asset = model.getMediaAsset();
        if (asset == null || asset.getId() == null || asset.getId() <= 0 || asset.getOperationId() == null
                || asset.getMediaKind() != MediaKind.MODEL_3D || asset.getState() != MediaAssetState.ATTACHED
                || asset.getByteCount() == null || asset.getByteCount() < 12
                || asset.getByteCount() > limits.getModelMaxBytes() || !"raw".equals(asset.getResourceType())
                || !"glb".equalsIgnoreCase(asset.getFormat())) {
            throw notFound();
        }
        String expectedId = "product-media/models/" + asset.getOperationId() + "/" + asset.getId() + ".glb";
        if (!expectedId.equals(asset.getPublicId())) throw notFound();

        if (asset.getProvider() == MediaProvider.LOCAL_DEV) {
            if (!"authenticated".equals(asset.getDeliveryType()) || !mediaUrlResolver.isValidModelAsset(asset)) {
                throw notFound();
            }
            return asset;
        }

        if (asset.getProvider() != MediaProvider.CLOUDINARY || !equals(identity.getCloudName(), asset.getCloudName())
                || asset.getProviderAssetId() == null || asset.getProviderAssetId().isBlank()
                || asset.getProviderVersion() == null || asset.getProviderVersion() <= 0) throw notFound();
        if ("authenticated".equals(asset.getDeliveryType()) && !validAuthenticatedMetadata(asset)) throw notFound();
        if (!"authenticated".equals(asset.getDeliveryType()) && !"upload".equals(asset.getDeliveryType())) throw notFound();
        return asset;
    }

    private boolean validAuthenticatedMetadata(MediaAsset asset) {
        try {
            URI uri = URI.create(asset.getSecureUrl());
            String path = uri.getPath();
            String prefix = "/" + identity.getCloudName() + "/raw/authenticated/";
            String suffix = "/v" + asset.getProviderVersion() + "/" + asset.getPublicId();
            return "https".equalsIgnoreCase(uri.getScheme()) && "res.cloudinary.com".equalsIgnoreCase(uri.getHost())
                    && (uri.getPort() == -1 || uri.getPort() == 443) && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null && path != null
                    && path.startsWith(prefix) && path.endsWith(suffix);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private void validateRequest(String method, String range) {
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            throw new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED, "Only GET and HEAD are supported");
        }
        if (range != null && !SINGLE_RANGE.matcher(range.trim()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only one valid byte range is supported");
        }
    }

    private boolean equals(String left, String right) {
        return left != null && left.equals(right);
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Model asset not found");
    }
}
