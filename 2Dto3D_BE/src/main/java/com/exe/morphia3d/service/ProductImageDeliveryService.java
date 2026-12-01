package com.exe.morphia3d.service;

import com.exe.morphia3d.entity.ModelImage;
import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.ModelStatus;
import com.exe.morphia3d.enums.ModelType;
import com.exe.morphia3d.config.LocalDevMediaCondition;
import com.exe.morphia3d.repository.ModelImageRepository;
import com.exe.morphia3d.service.impl.LocalDevMediaStorageService;
import org.springframework.http.HttpStatus;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Conditional(LocalDevMediaCondition.class)
public class ProductImageDeliveryService {
    private final ModelImageRepository images;
    private final LocalDevMediaStorageService storage;
    private final MediaUrlResolver urls;

    public ProductImageDeliveryService(ModelImageRepository images, LocalDevMediaStorageService storage,
                                       MediaUrlResolver urls) {
        this.images = images;
        this.storage = storage;
        this.urls = urls;
    }

    @Transactional(readOnly = true)
    public GlbStream openPublishedImage(Long mediaAssetId) {
        ModelImage image = requireImage(mediaAssetId);
        MediaAsset asset = image.getMediaAsset();
        if (asset == null || !("/api/products/media/images/" + mediaAssetId)
                .equals(urls.resolve(asset, MediaKind.IMAGE))
                || image.getModel() == null || image.getModel().getSourceType() != ModelType.DESIGNER_MODEL
                || image.getModel().getStatus() != ModelStatus.ACTIVE) {
            throw notFound();
        }
        return storage.openImage(asset);
    }

    @Transactional(readOnly = true)
    public GlbStream openAdminImage(Long mediaAssetId) {
        ModelImage image = requireImage(mediaAssetId);
        MediaAsset asset = image.getMediaAsset();
        if (asset == null || !("/api/admin/products/media/images/" + mediaAssetId)
                .equals(urls.resolveForAdminImage(asset))
                || image.getModel() == null || image.getModel().getSourceType() != ModelType.DESIGNER_MODEL) {
            throw notFound();
        }
        return storage.openImage(asset);
    }

    private ModelImage requireImage(Long mediaAssetId) {
        if (mediaAssetId == null || mediaAssetId <= 0) throw notFound();
        return images.findByMediaAsset_Id(mediaAssetId).orElseThrow(this::notFound);
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Product image not found");
    }
}
