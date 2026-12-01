package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.GlbStream;

/** Private model read adapter that keeps the storage service as a single MediaStorageService bean. */
public final class LocalDevGlbAssetProvider implements GlbAssetProvider {
    private final LocalDevMediaStorageService storage;

    public LocalDevGlbAssetProvider(LocalDevMediaStorageService storage) {
        this.storage = storage;
    }

    @Override
    public GlbStream open(MediaAsset asset, String method, String range) {
        return storage.open(asset, method, range);
    }
}
