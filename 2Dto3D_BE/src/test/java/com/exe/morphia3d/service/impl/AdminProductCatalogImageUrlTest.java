package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.dto.response.ModelImageResponse;
import com.exe.morphia3d.dto.response.ModelResponse;
import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.entity.Model3d;
import com.exe.morphia3d.entity.ModelImage;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.enums.ModelStatus;
import com.exe.morphia3d.enums.ModelType;
import com.exe.morphia3d.mapper.ModelMapper;
import com.exe.morphia3d.repository.Model3dRepository;
import com.exe.morphia3d.service.MediaUrlResolver;
import com.exe.morphia3d.service.admin3d.Admin3dRestrictedMutationGateway;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminProductCatalogImageUrlTest {
    private static final String NAMESPACE = "admin3d-dev-local";
    private static final UUID OPERATION = UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a");

    @Test
    void mapsPendingLocalImageToAdminOnlyDeliveryRoute() {
        Model3dRepository models = mock(Model3dRepository.class);
        ModelMapper mapper = mock(ModelMapper.class);
        Model3d product = Model3d.builder().id(7).sourceType(ModelType.DESIGNER_MODEL)
                .status(ModelStatus.PENDING).build();
        MediaAsset asset = MediaAsset.builder().id(51L).operationId(OPERATION).mediaKind(MediaKind.IMAGE)
                .provider(MediaProvider.LOCAL_DEV).cloudName(NAMESPACE).providerAssetId(OPERATION + ":51")
                .publicId("product-media/images/" + OPERATION + "/51").resourceType("image")
                .deliveryType("upload").format("png").byteCount(8L).providerVersion(1L)
                .secureUrl("local-dev://" + NAMESPACE + "/product-media/images/" + OPERATION + "/51")
                .state(MediaAssetState.ATTACHED).build();
        ModelImage image = ModelImage.builder().id(9).model(product).mediaAsset(asset).imagePath(asset.getPublicId())
                .isPrimary(true).build();
        product.setImages(new ArrayList<>(List.of(image)));
        ModelResponse response = ModelResponse.builder().id(7).modelImages(new ArrayList<>(List.of(
                ModelImageResponse.builder().id(9).imagePath(asset.getPublicId()).isPrimary(true).build()))).build();
        when(models.findById(7)).thenReturn(Optional.of(product));
        when(mapper.toResponse(product)).thenReturn(response);

        var service = new AdminProductCatalogServiceImpl(models, mapper, mock(Admin3dRestrictedMutationGateway.class),
                mock(EntityManager.class), new MediaUrlResolver(NAMESPACE));

        assertThat(service.get(7).getModelImages().get(0).getImagePath())
                .isEqualTo("/api/admin/products/media/images/51");
    }
}
