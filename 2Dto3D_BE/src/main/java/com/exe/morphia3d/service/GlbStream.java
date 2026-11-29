package com.exe.morphia3d.service;

import java.io.IOException;
import java.io.InputStream;

/** Provider response body kept as a stream so controller delivery does not buffer the model. */
public record GlbStream(int status, long contentLength, long maxBytes,
                        String contentRange, String contentType, InputStream body) implements AutoCloseable {
    @Override
    public void close() throws IOException {
        if (body != null) body.close();
    }
}
