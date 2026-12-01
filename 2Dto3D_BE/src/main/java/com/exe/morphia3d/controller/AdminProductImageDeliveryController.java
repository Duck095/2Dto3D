package com.exe.morphia3d.controller;

import com.exe.morphia3d.config.LocalDevMediaCondition;
import com.exe.morphia3d.service.ProductImageDeliveryService;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@Conditional(LocalDevMediaCondition.class)
@RequestMapping("/api/admin/products/media/images")
public class AdminProductImageDeliveryController {
    private final ProductImageDeliveryService delivery;

    public AdminProductImageDeliveryController(ProductImageDeliveryService delivery) {
        this.delivery = delivery;
    }

    @GetMapping("/{mediaAssetId}")
    public ResponseEntity<StreamingResponseBody> image(@PathVariable Long mediaAssetId) {
        return ProductImageDeliveryController.response(delivery.openAdminImage(mediaAssetId), mediaAssetId);
    }
}
