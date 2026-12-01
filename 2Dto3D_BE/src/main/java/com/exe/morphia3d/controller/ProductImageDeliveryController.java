package com.exe.morphia3d.controller;

import com.exe.morphia3d.config.LocalDevMediaCondition;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.ProductImageDeliveryService;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;

@RestController
@Conditional(LocalDevMediaCondition.class)
@RequestMapping("/api/products/media/images")
public class ProductImageDeliveryController {
    private final ProductImageDeliveryService delivery;

    public ProductImageDeliveryController(ProductImageDeliveryService delivery) {
        this.delivery = delivery;
    }

    @GetMapping("/{mediaAssetId}")
    public ResponseEntity<StreamingResponseBody> image(@PathVariable Long mediaAssetId) {
        GlbStream stream = delivery.openPublishedImage(mediaAssetId);
        return response(stream, mediaAssetId);
    }

    static ResponseEntity<StreamingResponseBody> response(GlbStream stream, Long mediaAssetId) {
        StreamingResponseBody body = output -> {
            try (stream; var input = stream.body()) {
                if (input != null) input.transferTo(output);
            } catch (IOException failure) {
                throw new IllegalStateException("Product image delivery failed", failure);
            }
        };
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType(stream.contentType()))
                .contentLength(stream.contentLength())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=product-image-" + mediaAssetId)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(body);
    }
}
