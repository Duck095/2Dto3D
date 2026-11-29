package com.exe.morphia3d.controller;

import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.ModelGlbDeliveryService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/products")
public class AdminProductModelPreviewController {
    private final ModelGlbDeliveryService delivery;

    @GetMapping("/{id}/model-preview")
    public ResponseEntity<StreamingResponseBody> preview(@PathVariable Integer id,
                                                          @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                                                          HttpServletRequest request) {
        return response(delivery.openAdminPreview(id, request.getMethod(), range), id);
    }

    static ResponseEntity<StreamingResponseBody> response(GlbStream stream, Integer productId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(stream.contentType()));
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Cache-Control", "private, no-store, max-age=0");
        headers.set("Vary", "Authorization");
        headers.set("Accept-Ranges", "bytes");
        headers.set("Content-Disposition", "inline; filename=\"product-" + productId + ".glb\"");
        if (stream.status() == 206 && stream.contentRange() != null) headers.set(HttpHeaders.CONTENT_RANGE, stream.contentRange());
        if (stream.status() != 416) headers.setContentLength(stream.contentLength());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(stream.status()).headers(headers);
        if (stream.status() == 416 || stream.body() == null) return builder.build();
        return builder.body(output -> copyBounded(stream, output));
    }

    private static void copyBounded(GlbStream stream, OutputStream output) throws IOException {
        try (stream; InputStream input = stream.body()) {
            byte[] buffer = new byte[16 * 1024];
            long copied = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                copied += read;
                if (copied > stream.maxBytes() || copied > stream.contentLength()) {
                    throw new IOException("Model stream exceeded its validated limit");
                }
                output.write(buffer, 0, read);
            }
            if (copied != stream.contentLength()) throw new IOException("Model stream ended unexpectedly");
        }
    }
}
