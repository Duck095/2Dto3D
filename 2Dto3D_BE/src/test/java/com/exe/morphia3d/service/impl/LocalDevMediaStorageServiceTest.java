package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.DeleteResult;
import com.exe.morphia3d.service.MediaAssetIdentity;
import com.exe.morphia3d.service.MediaUploadIntent;
import com.exe.morphia3d.service.MediaUploadResult;
import com.exe.morphia3d.service.ValidatedMedia;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalDevMediaStorageServiceTest {
    private static final String NAMESPACE = "admin3d-dev-local";
    private static final byte[] MODEL = new byte[] { 'g', 'l', 'T', 'F', 2, 0, 0, 0, 5, 0, 0, 0, 0 };

    @TempDir Path root;

    @Test
    void uploadsByDurableIdentityAndReadsPrivateGlbBackWithByteRanges() throws Exception {
        LocalDevMediaStorageService storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        UUID operation = UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a");
        MediaUploadIntent intent = new MediaUploadIntent(42, operation, UUID.randomUUID(), MediaKind.MODEL_3D);
        ValidatedMedia file = new ValidatedMedia(new MockMultipartFile("model", "flower.glb",
                "model/gltf-binary", MODEL), MediaKind.MODEL_3D, "glb", MODEL.length, null, null);

        MediaUploadResult result = storage.upload(intent, file);

        assertThat(result.provider()).isEqualTo(MediaProvider.LOCAL_DEV);
        assertThat(result.cloudName()).isEqualTo(NAMESPACE);
        assertThat(result.providerAssetId()).isEqualTo(operation + ":42");
        assertThat(result.publicId()).isEqualTo(intent.publicId());
        assertThat(result.deliveryType()).isEqualTo("authenticated");
        assertThat(result.byteCount()).isEqualTo(MODEL.length);
        assertThat(Files.readAllBytes(storage.assetPath(result.publicId()))).containsExactly(MODEL);

        MediaAsset asset = MediaAsset.builder().id(42L).operationId(operation).mediaKind(MediaKind.MODEL_3D)
                .provider(result.provider()).cloudName(result.cloudName()).providerAssetId(result.providerAssetId())
                .publicId(result.publicId()).resourceType(result.resourceType()).deliveryType(result.deliveryType())
                .format(result.format()).byteCount(result.byteCount()).providerVersion(result.providerVersion())
                .secureUrl(result.secureUrl()).state(MediaAssetState.ATTACHED).build();
        GlbStream stream = storage.open(asset, "GET", "bytes=1-3");
        try (InputStream body = stream.body()) {
            assertThat(stream.status()).isEqualTo(206);
            assertThat(stream.contentLength()).isEqualTo(3);
            assertThat(stream.contentRange()).isEqualTo("bytes 1-3/13");
            assertThat(body.readAllBytes()).containsExactly('l', 'T', 'F');
        }
    }

    @Test
    void rejectsAnAssetIdentityOutsideTheConfiguredLocalNamespace() {
        LocalDevMediaStorageService storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        MediaAsset asset = MediaAsset.builder().id(42L)
                .operationId(UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a"))
                .mediaKind(MediaKind.MODEL_3D).provider(MediaProvider.LOCAL_DEV).cloudName("other-dev")
                .providerAssetId("other").publicId("product-media/models/forged/42.glb")
                .resourceType("raw").deliveryType("authenticated").format("glb").byteCount(13L)
                .providerVersion(1L).secureUrl("local-dev://other-dev/not-owned").state(MediaAssetState.ATTACHED).build();

        assertThatThrownBy(() -> storage.open(asset, "GET", null))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void deletesImageBytesByTheValidatedLocalIdentityAndFormatExtension() throws Exception {
        LocalDevMediaStorageService storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        UUID operation = UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a");
        MediaUploadIntent intent = new MediaUploadIntent(43, operation, UUID.randomUUID(), MediaKind.IMAGE);
        byte[] png = new byte[] { 1, 2, 3, 4 };
        ValidatedMedia file = new ValidatedMedia(new MockMultipartFile("image", "flower.png", "image/png", png),
                MediaKind.IMAGE, "png", png.length, null, null);
        MediaUploadResult result = storage.upload(intent, file);
        MediaAssetIdentity identity = new MediaAssetIdentity(result.provider(), result.cloudName(),
                result.providerAssetId(), result.publicId(), result.mediaKind(), result.resourceType(), result.deliveryType());
        assertThat(Files.exists(storage.assetPath(result.publicId(), "png"))).isTrue();
        assertThat(storage.delete(identity)).isEqualTo(DeleteResult.DELETED);
        assertThat(Files.exists(storage.assetPath(result.publicId(), "png"))).isFalse();
    }

    @Test
    void readsAttachedLocalImageByItsExactIdentityWithoutExposingStoragePath() throws Exception {
        LocalDevMediaStorageService storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        UUID operation = UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a");
        MediaUploadIntent intent = new MediaUploadIntent(44, operation, UUID.randomUUID(), MediaKind.IMAGE);
        byte[] png = new byte[] { 1, 2, 3, 4, 5 };
        ValidatedMedia file = new ValidatedMedia(new MockMultipartFile("image", "flower.png", "image/png", png),
                MediaKind.IMAGE, "png", png.length, null, null);
        MediaUploadResult result = storage.upload(intent, file);
        MediaAsset attached = MediaAsset.builder().id(44L).operationId(operation).mediaKind(MediaKind.IMAGE)
                .provider(result.provider()).cloudName(result.cloudName()).providerAssetId(result.providerAssetId())
                .publicId(result.publicId()).resourceType(result.resourceType()).deliveryType(result.deliveryType())
                .format(result.format()).byteCount(result.byteCount()).providerVersion(result.providerVersion())
                .secureUrl(result.secureUrl()).state(MediaAssetState.ATTACHED).build();

        // Recreate the adapter over the same durable root to model an application restart.
        GlbStream stream = new LocalDevMediaStorageService(root, NAMESPACE, 1024).openImage(attached);
        try (InputStream body = stream.body()) {
            assertThat(stream.status()).isEqualTo(200);
            assertThat(stream.contentLength()).isEqualTo(png.length);
            assertThat(stream.contentType()).isEqualTo("image/png");
            assertThat(body.readAllBytes()).containsExactly(png);
        }
        attached.setProviderAssetId("wrong:44");
        assertThatThrownBy(() -> storage.openImage(attached)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void keepsPrivateThreeMfBytesAndChecksumAcrossStorageAdapterRestart() throws Exception {
        LocalDevMediaStorageService storage = new LocalDevMediaStorageService(root, NAMESPACE, 1024);
        UUID operation = UUID.fromString("8ebd34d7-0d7a-46e1-9d9b-425628f0b85a");
        byte[] archive = new byte[] { 'P', 'K', 3, 4, 9, 8, 7, 6 };
        var result = storage.upload(new MediaUploadIntent(53, operation, UUID.randomUUID(), MediaKind.PRINT_3MF),
                new ValidatedMedia(new MockMultipartFile("file", "assembly.3mf", "model/3mf", archive),
                        MediaKind.PRINT_3MF, "3mf", archive.length, null, null));

        assertThat(result.provider()).isEqualTo(MediaProvider.LOCAL_DEV);
        assertThat(result.providerAssetId()).isEqualTo(operation + ":53");
        assertThat(result.deliveryType()).isEqualTo("authenticated");
        byte[] afterRestart = Files.readAllBytes(new LocalDevMediaStorageService(root, NAMESPACE, 1024)
                .assetPath(result.publicId()));
        assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(afterRestart)))
                .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive)));
        assertThat(afterRestart).containsExactly(archive);
    }
}
