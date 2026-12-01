package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.DeleteResult;
import com.exe.morphia3d.service.MediaAssetIdentity;
import com.exe.morphia3d.service.MediaStorageException;
import com.exe.morphia3d.service.MediaStorageService;
import com.exe.morphia3d.service.MediaUploadIntent;
import com.exe.morphia3d.service.MediaUploadResult;
import com.exe.morphia3d.service.ValidatedMedia;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Cloudinary receives new uploads; cleanup is routed only by a validated persisted provider identity. */
public final class MixedMediaStorageService implements MediaStorageService {
    private static final Pattern PUBLIC_ID = Pattern.compile(
            "^product-media/(images|models|print-files)/([0-9a-fA-F-]{36})/([1-9][0-9]*)(?:\\.(glb|3mf))?$");

    private final MediaStorageService cloudinary;
    private final MediaStorageService localDev;
    private final String cloudName;
    private final String localNamespace;

    public MixedMediaStorageService(MediaStorageService cloudinary, MediaStorageService localDev,
                                    String cloudName, String localNamespace) {
        this.cloudinary = Objects.requireNonNull(cloudinary);
        this.localDev = Objects.requireNonNull(localDev);
        this.cloudName = requireIdentity(cloudName);
        this.localNamespace = requireIdentity(localNamespace);
        if (this.cloudName.equals(this.localNamespace)) {
            throw new IllegalArgumentException("Cloudinary and LOCAL_DEV identities must be distinct");
        }
    }

    @Override
    public MediaUploadResult upload(MediaUploadIntent intent, ValidatedMedia media) {
        return cloudinary.upload(intent, media);
    }

    @Override
    public DeleteResult delete(MediaAssetIdentity identity) {
        validateIdentity(identity);
        return switch (identity.provider()) {
            case CLOUDINARY -> cloudinary.delete(identity);
            case LOCAL_DEV -> localDev.delete(identity);
        };
    }

    private void validateIdentity(MediaAssetIdentity identity) {
        if (identity == null) throw unsupported();
        Matcher match = PUBLIC_ID.matcher(identity.publicId());
        if (!match.matches()) throw unsupported();
        try {
            if (!UUID.fromString(match.group(2)).toString().equalsIgnoreCase(match.group(2))) throw unsupported();
        } catch (IllegalArgumentException invalidOperationId) {
            throw unsupported();
        }
        String expectedFolder = switch (identity.mediaKind()) {
            case IMAGE -> "images";
            case MODEL_3D -> "models";
            case PRINT_3MF -> "print-files";
        };
        String expectedExtension = switch (identity.mediaKind()) {
            case IMAGE -> null;
            case MODEL_3D -> "glb";
            case PRINT_3MF -> "3mf";
        };
        String expectedResource = identity.mediaKind() == MediaKind.IMAGE ? "image" : "raw";
        String expectedDelivery = identity.mediaKind() == MediaKind.IMAGE ? "upload" : "authenticated";
        if (!expectedFolder.equals(match.group(1)) || !Objects.equals(expectedExtension, match.group(4))
                || !expectedResource.equals(identity.resourceType())
                || !expectedDelivery.equals(identity.deliveryType())) throw unsupported();

        String expectedProviderAssetId = match.group(2) + ":" + match.group(3);
        if (identity.provider() == MediaProvider.LOCAL_DEV) {
            if (!localNamespace.equals(identity.cloudName())
                    || !expectedProviderAssetId.equals(identity.providerAssetId())) throw unsupported();
        } else if (!cloudName.equals(identity.cloudName())) {
            throw unsupported();
        }
    }

    private String requireIdentity(String value) {
        if (value == null || !value.matches("[a-z0-9][a-z0-9-]{1,62}")) {
            throw new IllegalArgumentException("Mixed media identity is invalid");
        }
        return value;
    }

    private MediaStorageException unsupported() {
        return new MediaStorageException(MediaStorageException.Reason.UNSUPPORTED_IDENTITY);
    }
}
