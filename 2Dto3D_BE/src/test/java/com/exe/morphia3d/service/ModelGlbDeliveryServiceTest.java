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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelGlbDeliveryServiceTest {
    private static final int PRODUCT_ID = 27;
    private static final long ASSET_ID = 91L;
    private Model3dRepository models;
    private GlbAssetProvider provider;
    private ModelGlbDeliveryService service;
    private MediaAsset asset;

    @BeforeEach
    void setUp() {
        models = mock(Model3dRepository.class);
        provider = mock(GlbAssetProvider.class);
        CloudinaryIdentityProperties identity = new CloudinaryIdentityProperties();
        identity.setCloudName("test-cloud");
        MediaUploadProperties limits = new MediaUploadProperties();
        service = new ModelGlbDeliveryService(models, provider, identity, limits, new MediaUrlResolver("test-cloud"));
        asset = asset("authenticated");
    }

    @Test
    void adminCanStreamAttachedAuthenticatedDraftGlb() throws Exception {
        Model3d draft = model(ModelStatus.PENDING, asset);
        GlbStream expected = stream();
        when(models.findByIdAndSourceType(PRODUCT_ID, ModelType.DESIGNER_MODEL)).thenReturn(Optional.of(draft));
        when(provider.open(asset, "GET", null)).thenReturn(expected);

        assertThat(service.openAdminPreview(PRODUCT_ID, "GET", null)).isSameAs(expected);
        verify(provider).open(asset, "GET", null);
    }

    @Test
    void adminCanStreamAttachedInactiveGlbWithoutMakingItPublic() throws Exception {
        Model3d inactive = model(ModelStatus.INACTIVE, asset);
        GlbStream expected = stream();
        when(models.findByIdAndSourceType(PRODUCT_ID, ModelType.DESIGNER_MODEL)).thenReturn(Optional.of(inactive));
        when(provider.open(asset, "GET", null)).thenReturn(expected);

        assertThat(service.openAdminPreview(PRODUCT_ID, "GET", null)).isSameAs(expected);
        verify(provider).open(asset, "GET", null);
        verify(models, never()).findByIdAndSourceTypeAndStatus(PRODUCT_ID, ModelType.DESIGNER_MODEL,
                ModelStatus.ACTIVE);
    }

    @Test
    void adminCanStreamAttachedLocalDevPrivateDraftGlb() throws Exception {
        String namespace = "admin3d-dev-local";
        asset.setProvider(MediaProvider.LOCAL_DEV);
        asset.setCloudName(namespace);
        asset.setProviderAssetId(asset.getOperationId() + ":" + asset.getId());
        asset.setProviderVersion(1L);
        asset.setSecureUrl("local-dev://" + namespace + "/" + asset.getPublicId());
        CloudinaryIdentityProperties identity = new CloudinaryIdentityProperties();
        identity.setCloudName(namespace);
        service = new ModelGlbDeliveryService(models, provider, identity, new MediaUploadProperties(),
                new MediaUrlResolver(namespace));
        Model3d draft = model(ModelStatus.PENDING, asset);
        GlbStream expected = stream();
        when(models.findByIdAndSourceType(PRODUCT_ID, ModelType.DESIGNER_MODEL)).thenReturn(Optional.of(draft));
        when(provider.open(asset, "GET", null)).thenReturn(expected);

        assertThat(service.openAdminPreview(PRODUCT_ID, "GET", null)).isSameAs(expected);
        verify(provider).open(asset, "GET", null);
    }

    @Test
    void adminPreviewRejectsLegacyPublicDraftWithoutProviderFallback() {
        asset.setDeliveryType("upload");
        when(models.findByIdAndSourceType(PRODUCT_ID, ModelType.DESIGNER_MODEL))
                .thenReturn(Optional.of(model(ModelStatus.PENDING, asset)));

        assertThatThrownBy(() -> service.openAdminPreview(PRODUCT_ID, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        verify(provider, never()).open(asset, "GET", null);
    }

    @Test
    void publicDeliveryOnlyLooksUpActiveDesignerProducts() throws Exception {
        Model3d active = model(ModelStatus.ACTIVE, asset);
        when(models.findByIdAndSourceTypeAndStatus(PRODUCT_ID, ModelType.DESIGNER_MODEL, ModelStatus.ACTIVE))
                .thenReturn(Optional.of(active));
        when(provider.open(asset, "GET", "bytes=0-15")).thenReturn(stream());

        service.openPublicActiveProduct(PRODUCT_ID, "GET", "bytes=0-15");

        verify(provider).open(asset, "GET", "bytes=0-15");
    }

    @Test
    void publicDeliveryReturnsNotFoundForDrafts() {
        when(models.findByIdAndSourceTypeAndStatus(PRODUCT_ID, ModelType.DESIGNER_MODEL, ModelStatus.ACTIVE))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.openPublicActiveProduct(PRODUCT_ID, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        verify(provider, never()).open(asset, "GET", null);
    }

    @Test
    void rejectsMalformedOrUnattachedMediaBeforeProviderAccess() {
        asset.setState(MediaAssetState.PENDING_UPLOAD);
        when(models.findByIdAndSourceType(PRODUCT_ID, ModelType.DESIGNER_MODEL))
                .thenReturn(Optional.of(model(ModelStatus.PENDING, asset)));

        assertThatThrownBy(() -> service.openAdminPreview(PRODUCT_ID, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        verify(provider, never()).open(asset, "GET", null);
    }

    @Test
    void rejectsMultipleRangesBeforeCallingProvider() {
        when(models.findByIdAndSourceType(PRODUCT_ID, ModelType.DESIGNER_MODEL))
                .thenReturn(Optional.of(model(ModelStatus.PENDING, asset)));

        assertThatThrownBy(() -> service.openAdminPreview(PRODUCT_ID, "GET", "bytes=0-1,4-5"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(provider, never()).open(asset, "GET", "bytes=0-1,4-5");
    }

    private static GlbStream stream() {
        return new GlbStream(200, 12, 50L * 1024 * 1024, null, "model/gltf-binary",
                new ByteArrayInputStream(new byte[12]));
    }

    private static Model3d model(ModelStatus status, MediaAsset asset) {
        return Model3d.builder().id(PRODUCT_ID).sourceType(ModelType.DESIGNER_MODEL).status(status).mediaAsset(asset).build();
    }

    private static MediaAsset asset(String deliveryType) {
        UUID operationId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        return MediaAsset.builder().id(ASSET_ID).operationId(operationId).mediaKind(MediaKind.MODEL_3D)
                .provider(MediaProvider.CLOUDINARY).cloudName("test-cloud").providerAssetId("provider-asset")
                .publicId("product-media/models/" + operationId + "/" + ASSET_ID + ".glb")
                .resourceType("raw").deliveryType(deliveryType).format("glb").byteCount(12L)
                .providerVersion(4L).secureUrl("https://res.cloudinary.com/test-cloud/raw/" + deliveryType
                        + "/v4/product-media/models/" + operationId + "/" + ASSET_ID + ".glb")
                .state(MediaAssetState.ATTACHED).build();
    }
}
