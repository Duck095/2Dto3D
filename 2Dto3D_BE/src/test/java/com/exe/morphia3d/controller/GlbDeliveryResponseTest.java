package com.exe.morphia3d.controller;

import com.exe.morphia3d.service.GlbStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GlbDeliveryResponseTest {
    @Test
    void streamsRangeBodyAndSetsNoStoreHeadersWithoutProviderUrl() throws Exception {
        byte[] bytes = new byte[]{0, 1, 2, 3};
        GlbStream stream = new GlbStream(206, bytes.length, 50L * 1024 * 1024,
                "bytes 0-3/12", "model/gltf-binary", new ByteArrayInputStream(bytes));

        var response = AdminProductModelPreviewController.response(stream, 27);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        response.getBody().writeTo(output);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("model/gltf-binary"));
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE)).isEqualTo("bytes 0-3/12");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("private, no-store, max-age=0");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(output.toByteArray()).containsExactly(bytes);
        assertThat(response.getHeaders().toString()).doesNotContain("res.cloudinary.com", "private_download");
    }

    @Test
    void refusesToStreamMoreBytesThanProviderLengthOrMaximum() {
        GlbStream stream = new GlbStream(200, 2, 2,
                null, "model/gltf-binary", new ByteArrayInputStream(new byte[]{1, 2, 3}));
        var response = AdminProductModelPreviewController.response(stream, 27);

        assertThatThrownBy(() -> response.getBody().writeTo(new ByteArrayOutputStream()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeded its validated limit");
    }

    @Test
    void headResponseHasMetadataAndNoBody() {
        GlbStream stream = new GlbStream(200, 12, 50L * 1024 * 1024,
                null, "model/gltf-binary", null);

        var response = AdminProductModelPreviewController.response(stream, 27);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentLength()).isEqualTo(12);
        assertThat(response.getBody()).isNull();
    }
}
