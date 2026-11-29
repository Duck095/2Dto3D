package com.exe.morphia3d.controller;

import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.ModelGlbDeliveryService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/products")
public class ProductModelDeliveryController {
    private final ModelGlbDeliveryService delivery;

    @GetMapping("/{id}/model3d")
    public ResponseEntity<StreamingResponseBody> model(@PathVariable Integer id,
                                                       @RequestHeader(value = HttpHeaders.RANGE, required = false) String range,
                                                       HttpServletRequest request) {
        GlbStream stream = delivery.openPublicActiveProduct(id, request.getMethod(), range);
        return AdminProductModelPreviewController.response(stream, id);
    }
}
