package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.DeleteResult;
import com.exe.morphia3d.service.MediaAssetIdentity;
import com.exe.morphia3d.service.MediaStorageException;
import com.exe.morphia3d.service.MediaStorageService;
import com.exe.morphia3d.service.MediaUploadIntent;
import com.exe.morphia3d.service.ValidatedMedia;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MixedMediaStorageServiceTest {
    private static final String OPERATION = "155d0e4b-3d27-4c44-894b-5edd30bba0f2";

    @Test
    void uploadsOnlyThroughTheConfiguredCloudinaryProvider() {
        MediaStorageService cloudinary = mock(MediaStorageService.class);
        MediaStorageService local = mock(MediaStorageService.class);
        var intent = mock(MediaUploadIntent.class);
        var media = mock(ValidatedMedia.class);
        var result = mock(com.exe.morphia3d.service.MediaUploadResult.class);
        when(cloudinary.upload(intent, media)).thenReturn(result);

        var mixed = new MixedMediaStorageService(cloudinary, local, "zsxcxwta", "admin3d-dev-local");

        assertEquals(result, mixed.upload(intent, media));
        verify(cloudinary).upload(intent, media);
    }

    @Test
    void cleanupUsesPersistedLocalProviderAndRejectsCrossNamespaceBeforeAdapterCall() {
        MediaStorageService cloudinary = mock(MediaStorageService.class);
        MediaStorageService local = mock(MediaStorageService.class);
        var valid = localIdentity("admin3d-dev-local");
        when(local.delete(valid)).thenReturn(DeleteResult.DELETED);
        var mixed = new MixedMediaStorageService(cloudinary, local, "zsxcxwta", "admin3d-dev-local");

        assertEquals(DeleteResult.DELETED, mixed.delete(valid));
        verify(local).delete(valid);

        clearInvocations(local, cloudinary);
        var wrongNamespace = localIdentity("zsxcxwta");
        assertThrows(MediaStorageException.class, () -> mixed.delete(wrongNamespace));
        verifyNoInteractions(local, cloudinary);
    }

    @Test
    void cleanupDispatchesCloudinaryIdentityAndFailsClosedForLegacyCloudName() {
        MediaStorageService cloudinary = mock(MediaStorageService.class);
        MediaStorageService local = mock(MediaStorageService.class);
        var valid = new MediaAssetIdentity(MediaProvider.CLOUDINARY, "zsxcxwta", "asset-26",
                "product-media/models/" + OPERATION + "/26.glb", MediaKind.MODEL_3D, "raw", "authenticated");
        when(cloudinary.delete(valid)).thenReturn(DeleteResult.DELETED);
        var mixed = new MixedMediaStorageService(cloudinary, local, "zsxcxwta", "admin3d-dev-local");

        assertEquals(DeleteResult.DELETED, mixed.delete(valid));
        verify(cloudinary).delete(valid);

        var pendingUpload = new MediaAssetIdentity(MediaProvider.CLOUDINARY, "zsxcxwta", null,
                valid.publicId(), MediaKind.MODEL_3D, "raw", "authenticated");
        when(cloudinary.delete(pendingUpload)).thenReturn(DeleteResult.NOT_FOUND);
        assertEquals(DeleteResult.NOT_FOUND, mixed.delete(pendingUpload));
        verify(cloudinary).delete(pendingUpload);

        var legacy = new MediaAssetIdentity(MediaProvider.CLOUDINARY, "test-cloud", "asset-26",
                valid.publicId(), MediaKind.MODEL_3D, "raw", "authenticated");
        assertThrows(MediaStorageException.class, () -> mixed.delete(legacy));
    }

    private MediaAssetIdentity localIdentity(String namespace) {
        return new MediaAssetIdentity(MediaProvider.LOCAL_DEV, namespace, OPERATION + ":26",
                "product-media/models/" + OPERATION + "/26.glb", MediaKind.MODEL_3D, "raw", "authenticated");
    }
}
