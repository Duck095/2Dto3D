package com.exe.morphia3d.controller;

import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.ProductImageDeliveryService;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductImageDeliveryControllerTest {
    @Test
    void sendsSafeTypedImageWithoutCachePersistence() {
        ProductImageDeliveryService service = mock(ProductImageDeliveryService.class);
        when(service.openPublishedImage(51L)).thenReturn(new GlbStream(200, 4, 1024, null,
                "image/png", new ByteArrayInputStream(new byte[] { 1, 2, 3, 4 })));

        var response = new ProductImageDeliveryController(service).image(51L);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getCacheControl()).contains("private", "no-store");
    }
}
