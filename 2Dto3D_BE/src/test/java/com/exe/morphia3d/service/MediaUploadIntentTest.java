package com.exe.morphia3d.service;

import com.exe.morphia3d.enums.MediaKind;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MediaUploadIntentTest {
    @Test
    void keepsNewGlbUploadsPrivateWhileImagesRemainPublicAndPrintFilesPrivate() {
        assertThat(intent(MediaKind.MODEL_3D).deliveryType()).isEqualTo("authenticated");
        assertThat(intent(MediaKind.IMAGE).deliveryType()).isEqualTo("upload");
        assertThat(intent(MediaKind.PRINT_3MF).deliveryType()).isEqualTo("authenticated");
    }

    private static MediaUploadIntent intent(MediaKind kind) {
        return MediaUploadIntent.create(11, UUID.randomUUID(), UUID.randomUUID(), kind);
    }
}
