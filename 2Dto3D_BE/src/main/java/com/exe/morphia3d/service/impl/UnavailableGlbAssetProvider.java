package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.GlbStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Fails closed when the configured runtime has no external GLB provider. */
public final class UnavailableGlbAssetProvider implements GlbAssetProvider {
    @Override
    public GlbStream open(MediaAsset asset, String method, String range) {
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Model provider is unavailable");
    }
}
