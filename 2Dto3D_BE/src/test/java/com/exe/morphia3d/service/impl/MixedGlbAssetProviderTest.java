package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.GlbAssetProvider;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.MediaUrlResolver;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MixedGlbAssetProviderTest {
    @Test
    void routesByPersistedProviderAndRejectsUntrustedIdentityWithoutFallback() {
        GlbAssetProvider cloudinary = mock(GlbAssetProvider.class);
        GlbAssetProvider localDev = mock(GlbAssetProvider.class);
        MediaUrlResolver identities = mock(MediaUrlResolver.class);
        MediaAsset local = mock(MediaAsset.class);
        MediaAsset cloud = mock(MediaAsset.class);
        GlbStream localStream = mock(GlbStream.class);
        GlbStream cloudStream = mock(GlbStream.class);
        when(local.getProvider()).thenReturn(MediaProvider.LOCAL_DEV);
        when(cloud.getProvider()).thenReturn(MediaProvider.CLOUDINARY);
        when(identities.isValidModelAsset(local)).thenReturn(true);
        when(identities.isValidModelAsset(cloud)).thenReturn(true);
        when(localDev.open(local, "GET", null)).thenReturn(localStream);
        when(cloudinary.open(cloud, "GET", null)).thenReturn(cloudStream);

        var provider = new MixedGlbAssetProvider(cloudinary, localDev, identities);

        assertEquals(localStream, provider.open(local, "GET", null));
        assertEquals(cloudStream, provider.open(cloud, "GET", null));
        verify(localDev).open(local, "GET", null);
        verify(cloudinary).open(cloud, "GET", null);

        when(identities.isValidModelAsset(local)).thenReturn(false);
        assertThrows(ResponseStatusException.class, () -> provider.open(local, "GET", null));
    }
}
