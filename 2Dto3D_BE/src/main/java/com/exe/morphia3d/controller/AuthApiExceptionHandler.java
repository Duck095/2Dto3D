package com.exe.morphia3d.controller;

import com.exe.morphia3d.service.DuplicateRegistrationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AuthController.class)
public class AuthApiExceptionHandler {
    @ExceptionHandler(DuplicateRegistrationException.class)
    ResponseEntity<Void> duplicateRegistration(DuplicateRegistrationException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).build();
    }
}
