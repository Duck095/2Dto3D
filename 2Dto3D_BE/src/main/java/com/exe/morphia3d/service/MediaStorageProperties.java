package com.exe.morphia3d.service;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "media.storage")
public class MediaStorageProperties {

    private String provider = "cloudinary";
    private String localNamespace = "admin3d-dev-local";
    private String localRoot = ".local-media/admin3d-dev";
    private int connectTimeoutMillis = 5_000;
    private int connectionRequestTimeoutMillis = 5_000;
    private int requestTimeoutMillis = 60_000;

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public String getLocalNamespace() { return localNamespace; }
    public void setLocalNamespace(String localNamespace) { this.localNamespace = localNamespace; }
    public String getLocalRoot() { return localRoot; }
    public void setLocalRoot(String localRoot) { this.localRoot = localRoot; }

    public int getConnectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    public void setConnectTimeoutMillis(int connectTimeoutMillis) {
        this.connectTimeoutMillis = connectTimeoutMillis;
    }

    public int getConnectionRequestTimeoutMillis() {
        return connectionRequestTimeoutMillis;
    }

    public void setConnectionRequestTimeoutMillis(int connectionRequestTimeoutMillis) {
        this.connectionRequestTimeoutMillis = connectionRequestTimeoutMillis;
    }

    public int getRequestTimeoutMillis() {
        return requestTimeoutMillis;
    }

    public void setRequestTimeoutMillis(int requestTimeoutMillis) {
        this.requestTimeoutMillis = requestTimeoutMillis;
    }

    public void validate() {
        if (!"cloudinary".equals(provider) && !"local-dev".equals(provider)) {
            throw new IllegalStateException("Media storage provider is not supported");
        }
        if (localNamespace == null || !localNamespace.matches("[a-z0-9][a-z0-9-]{1,62}")
                || localRoot == null || localRoot.isBlank()) {
            throw new IllegalStateException("Local DEV media root and namespace are invalid");
        }
        if (connectTimeoutMillis <= 0 || connectionRequestTimeoutMillis <= 0 || requestTimeoutMillis <= 0) {
            throw new IllegalStateException("Cloudinary timeout settings must be positive");
        }
    }
}
