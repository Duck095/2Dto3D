package com.exe.morphia3d.controller;

import com.exe.morphia3d.dto.response.ProductApiErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = {AdminProductModelPreviewController.class, ProductModelDeliveryController.class})
public class GlbDeliveryExceptionHandler {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ProductApiErrorResponse> handleStatusException(ResponseStatusException exception) {
        HttpStatus status = HttpStatus.valueOf(exception.getStatusCode().value());
        return ResponseEntity.status(status).body(new ProductApiErrorResponse(
                status.value(), status.getReasonPhrase(), exception.getReason()));
    }
}
