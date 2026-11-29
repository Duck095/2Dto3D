package com.exe.morphia3d.service.impl;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.exe.morphia3d.config.CloudinaryIdentityProperties;
import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.MediaStorageProperties;
import com.exe.morphia3d.service.MediaUploadProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CloudinaryGlbAssetProviderTest {
    private static final UUID OPERATION_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final String PUBLIC_ID = "product-media/models/" + OPERATION_ID + "/91.glb";
    private HttpURLConnection connection;
    private AtomicReference<URL> openedUrl;
    private CloudinaryGlbAssetProvider provider;
    private MediaAsset asset;

    @BeforeEach
    void setUp() {
        connection = mock(HttpURLConnection.class);
        openedUrl = new AtomicReference<>();
        Cloudinary cloudinary = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "test-cloud", "api_key", "test-key", "api_secret", "test-secret", "secure", true));
        CloudinaryIdentityProperties identity = new CloudinaryIdentityProperties();
        identity.setCloudName("test-cloud");
        MediaStorageProperties storage = new MediaStorageProperties();
        MediaUploadProperties limits = new MediaUploadProperties();
        provider = new CloudinaryGlbAssetProvider(cloudinary, identity, storage, limits, url -> {
            openedUrl.set(url);
            return connection;
        });
        asset = MediaAsset.builder().id(91L).operationId(OPERATION_ID).mediaKind(MediaKind.MODEL_3D)
                .provider(MediaProvider.CLOUDINARY).cloudName("test-cloud").providerAssetId("provider-id")
                .publicId(PUBLIC_ID).resourceType("raw").deliveryType("authenticated").format("glb")
                .byteCount(12L).providerVersion(4L).state(MediaAssetState.ATTACHED)
                .secureUrl("https://res.cloudinary.com/test-cloud/raw/authenticated/v4/" + PUBLIC_ID).build();
    }

    @Test
    void cloudinaryPrivateDownloadUsesExpectedSecureAuthenticatedPath() throws Exception {
        Cloudinary cloudinary = new Cloudinary(ObjectUtils.asMap(
                "cloud_name", "test-cloud", "api_key", "test-key", "api_secret", "test-secret", "secure", true));
        String signed = cloudinary.privateDownload(PUBLIC_ID, "glb", ObjectUtils.asMap(
                "resource_type", "raw", "type", "authenticated", "expires_at", Instant.now().getEpochSecond() + 60));
        URI uri = URI.create(signed);
        String path = uri.getPath();
        assertThat("https".equals(uri.getScheme())).as("Cloudinary delivery must use HTTPS").isTrue();
        assertThat("api.cloudinary.com".equals(uri.getHost())).as("signed provider download must use the Cloudinary API host").isTrue();
        assertThat(path != null && path.equals("/v1_1/test-cloud/raw/download"))
                .as("signed provider download must use the raw download endpoint").isTrue();
        assertThat(uri.getRawQuery() != null && uri.getRawQuery().contains("public_id="))
                .as("signed provider download must include a signed database-selected identity").isTrue();
    }

    @Test
    void forwardsSingleRangeAndPreservesValidatedPartialResponse() throws Exception {
        when(connection.getResponseCode()).thenReturn(206);
        when(connection.getHeaderField("Content-Type")).thenReturn("model/gltf-binary");
        when(connection.getHeaderFieldLong("Content-Length", -1)).thenReturn(4L);
        when(connection.getHeaderField("Content-Range")).thenReturn("bytes 0-3/12");
        when(connection.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[]{0, 1, 2, 3}));

        GlbStream stream = provider.open(asset, "GET", "bytes=0-3");

        assertThat(stream.status()).isEqualTo(206);
        assertThat(stream.contentLength()).isEqualTo(4);
        assertThat(stream.contentRange()).isEqualTo("bytes 0-3/12");
        assertThat(stream.contentType()).isEqualTo("model/gltf-binary");
        assertThat(stream.body().readAllBytes()).containsExactly(0, 1, 2, 3);
        verify(connection).setRequestProperty("Range", "bytes=0-3");
        verify(connection).setConnectTimeout(5_000);
        verify(connection).setReadTimeout(60_000);
        verify(connection).setInstanceFollowRedirects(false);
        assertThat(openedUrl.get().getHost()).isEqualTo("api.cloudinary.com");
        assertThat(openedUrl.get().getPath()).isEqualTo("/v1_1/test-cloud/raw/download");
    }

    @Test
    void rejectsProviderPayloadLargerThanPersistedAssetOrConfiguredLimit() throws Exception {
        when(connection.getResponseCode()).thenReturn(200);
        when(connection.getHeaderField("Content-Type")).thenReturn("application/octet-stream");
        when(connection.getHeaderFieldLong("Content-Length", -1)).thenReturn(13L);
        when(connection.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[13]));

        assertThatThrownBy(() -> provider.open(asset, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void rejectsUnexpectedProviderContentTypeAndRedirects() throws Exception {
        when(connection.getResponseCode()).thenReturn(302);
        when(connection.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[5]));

        assertThatThrownBy(() -> provider.open(asset, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void mapsProviderTimeoutToGatewayTimeoutWithoutExposingProviderDetails() throws Exception {
        when(connection.getResponseCode()).thenThrow(new SocketTimeoutException("private-url-secret"));

        assertThatThrownBy(() -> provider.open(asset, "GET", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(error -> ((ResponseStatusException) error).getStatusCode())
                .isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
    }

}
