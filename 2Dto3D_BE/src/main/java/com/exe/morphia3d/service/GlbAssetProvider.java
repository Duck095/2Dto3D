package com.exe.morphia3d.service;

import com.exe.morphia3d.entity.MediaAsset;

/** Fetches one already-authorized and database-validated GLB asset. */
public interface GlbAssetProvider {
    GlbStream open(MediaAsset asset, String method, String range);
}
