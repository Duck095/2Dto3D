package com.exe.morphia3d.service;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.entity.Model3d;
import com.exe.morphia3d.entity.ModelImage;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.ModelStatus;
import com.exe.morphia3d.enums.ModelType;
import com.exe.morphia3d.repository.ModelImageRepository;
import com.exe.morphia3d.service.impl.LocalDevMediaStorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductImageDeliveryServiceTest {
    private static final String NAMESPACE = "admin3d-dev-local";
    private static final UUID OPERATION = UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a");

    @TempDir Path root;

    @Test
    void servesAttachedImageOnlyForAnActiveDesignerProduct() throws Exception {
        byte[] imageBytes = new byte[] { 9, 8, 7, 6 };
        var storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        var upload = storage.upload(new MediaUploadIntent(51, OPERATION, UUID.randomUUID(), MediaKind.IMAGE),
                new ValidatedMedia(new MockMultipartFile("image", "flower.png", "image/png", imageBytes),
                        MediaKind.IMAGE, "png", imageBytes.length, null, null));
        MediaAsset asset = MediaAsset.builder().id(51L).operationId(OPERATION).mediaKind(MediaKind.IMAGE)
                .provider(upload.provider()).cloudName(upload.cloudName()).providerAssetId(upload.providerAssetId())
                .publicId(upload.publicId()).resourceType(upload.resourceType()).deliveryType(upload.deliveryType())
                .format(upload.format()).byteCount(upload.byteCount()).providerVersion(upload.providerVersion())
                .secureUrl(upload.secureUrl()).state(MediaAssetState.ATTACHED).build();
        Model3d product = Model3d.builder().sourceType(ModelType.DESIGNER_MODEL).status(ModelStatus.ACTIVE).build();
        ModelImage image = ModelImage.builder().model(product).mediaAsset(asset).build();
        ModelImageRepository repository = mock(ModelImageRepository.class);
        when(repository.findByMediaAsset_Id(51L)).thenReturn(Optional.of(image));
        var service = new ProductImageDeliveryService(repository, storage, new MediaUrlResolver(NAMESPACE));

        GlbStream stream = service.openPublishedImage(51L);
        try (InputStream body = stream.body()) {
            assertThat(stream.contentType()).isEqualTo("image/png");
            assertThat(body.readAllBytes()).containsExactly(imageBytes);
        }
        product.setStatus(ModelStatus.PENDING);
        assertThatThrownBy(() -> service.openPublishedImage(51L))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(failure -> ((ResponseStatusException) failure).getStatusCode().value())
                .isEqualTo(404);
    }

    @Test
    void doesNotDeliverUnattachedOrUnlinkedImageIdentity() {
        ModelImageRepository repository = mock(ModelImageRepository.class);
        when(repository.findByMediaAsset_Id(52L)).thenReturn(Optional.empty());
        var service = new ProductImageDeliveryService(repository,
                new LocalDevMediaStorageService(root, NAMESPACE, 1024), new MediaUrlResolver(NAMESPACE));

        assertThatThrownBy(() -> service.openPublishedImage(52L))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(failure -> ((ResponseStatusException) failure).getStatusCode().value())
                .isEqualTo(404);
    }

    @Test
    void allowsAdminDeliveryForPendingProductWhilePublicDeliveryRemainsDenied() throws Exception {
        byte[] imageBytes = new byte[] { 4, 3, 2, 1 };
        var storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        var upload = storage.upload(new MediaUploadIntent(56, OPERATION, UUID.randomUUID(), MediaKind.IMAGE),
                new ValidatedMedia(new MockMultipartFile("image", "draft.png", "image/png", imageBytes),
                        MediaKind.IMAGE, "png", imageBytes.length, null, null));
        MediaAsset asset = MediaAsset.builder().id(56L).operationId(OPERATION).mediaKind(MediaKind.IMAGE)
                .provider(upload.provider()).cloudName(upload.cloudName()).providerAssetId(upload.providerAssetId())
                .publicId(upload.publicId()).resourceType(upload.resourceType()).deliveryType(upload.deliveryType())
                .format(upload.format()).byteCount(upload.byteCount()).providerVersion(upload.providerVersion())
                .secureUrl(upload.secureUrl()).state(MediaAssetState.ATTACHED).build();
        Model3d product = Model3d.builder().sourceType(ModelType.DESIGNER_MODEL).status(ModelStatus.PENDING).build();
        ModelImage image = ModelImage.builder().model(product).mediaAsset(asset).build();
        ModelImageRepository repository = mock(ModelImageRepository.class);
        when(repository.findByMediaAsset_Id(56L)).thenReturn(Optional.of(image));
        var service = new ProductImageDeliveryService(repository, storage, new MediaUrlResolver(NAMESPACE));

        assertThatThrownBy(() -> service.openPublishedImage(56L))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(failure -> ((ResponseStatusException) failure).getStatusCode().value())
                .isEqualTo(404);
        GlbStream stream = service.openAdminImage(56L);
        try (InputStream body = stream.body()) {
            assertThat(body.readAllBytes()).containsExactly(imageBytes);
        }
    }
}
