package com.exe.morphia3d.service;

public class DuplicateRegistrationException extends RuntimeException {
    public DuplicateRegistrationException() {
        super("Email is already registered");
    }
}
