package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.MediaUrlResolver;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

/** Dispatches validated persisted GLBs to their own provider; it never falls back across providers. */
public final class MixedGlbAssetProvider implements GlbAssetProvider {
    private final GlbAssetProvider cloudinary;
    private final GlbAssetProvider localDev;
    private final MediaUrlResolver identities;

    public MixedGlbAssetProvider(GlbAssetProvider cloudinary, GlbAssetProvider localDev,
                                 MediaUrlResolver identities) {
        this.cloudinary = Objects.requireNonNull(cloudinary);
        this.localDev = Objects.requireNonNull(localDev);
        this.identities = Objects.requireNonNull(identities);
    }

    @Override
    public GlbStream open(MediaAsset asset, String method, String range) {
        if (!identities.isValidModelAsset(asset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Model asset not found");
        }
        if (asset.getProvider() == MediaProvider.LOCAL_DEV) return localDev.open(asset, method, range);
        if (asset.getProvider() == MediaProvider.CLOUDINARY) return cloudinary.open(asset, method, range);
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Model asset not found");
    }
}
