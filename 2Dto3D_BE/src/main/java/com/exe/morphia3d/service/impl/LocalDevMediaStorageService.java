package com.exe.morphia3d.service.impl;

import com.exe.morphia3d.entity.MediaAsset;
import com.exe.morphia3d.enums.MediaAssetState;
import com.exe.morphia3d.enums.MediaKind;
import com.exe.morphia3d.enums.MediaProvider;
import com.exe.morphia3d.service.DeleteResult;
import com.exe.morphia3d.service.GlbStream;
import com.exe.morphia3d.service.MediaAssetIdentity;
import com.exe.morphia3d.service.MediaStorageException;
import com.exe.morphia3d.service.MediaStorageService;
import com.exe.morphia3d.service.MediaUploadIntent;
import com.exe.morphia3d.service.MediaUploadResult;
import com.exe.morphia3d.service.ValidatedMedia;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LocalDevMediaStorageService implements MediaStorageService {
    private static final Pattern PUBLIC_ID = Pattern.compile(
            "^product-media/(images|models|print-files)/([0-9a-fA-F-]{36})/([1-9][0-9]*)(?:\\.(glb|3mf))?$");
    private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");
    private final Path root;
    private final String namespace;
    private final long maxBytes;

    public LocalDevMediaStorageService(Path root, String namespace, long maxBytes) {
        this.root = Objects.requireNonNull(root, "local media root is required").toAbsolutePath().normalize();
        if (namespace == null || !namespace.matches("[a-z0-9][a-z0-9-]{1,62}") || maxBytes <= 0) {
            throw new IllegalArgumentException("Local DEV media identity and size limit are invalid");
        }
        this.namespace = namespace;
        this.maxBytes = maxBytes;
    }

    @Override
    public MediaUploadResult upload(MediaUploadIntent intent, ValidatedMedia media) {
        if (intent == null || media == null || media.file() == null || media.byteCount() <= 0
                || media.byteCount() > maxBytes || media.file().getSize() != media.byteCount()
                || intent.mediaKind() != media.mediaKind() || !expectedFormat(media.mediaKind(), media.format())
                || !expectedPublicId(intent.publicId(), intent.mediaKind(), media.format())) {
            throw new MediaStorageException(MediaStorageException.Reason.UNSUPPORTED_IDENTITY);
        }

        Path target = assetPath(intent.publicId(), media.format());
        Path staged = null;
        try {
            Path trustedRoot = Files.createDirectories(root).toRealPath();
            Path parent = Files.createDirectories(target.getParent()).toRealPath();
            if (!parent.startsWith(trustedRoot)) throw new IOException("Local media path escaped its root");
            target = parent.resolve(target.getFileName()).normalize();
            if (!target.startsWith(trustedRoot) || Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new FileAlreadyExistsException("Local media identity already exists");
            }
            staged = Files.createTempFile(parent, ".2dto3d-upload-", ".part");
            long copied;
            try (InputStream input = media.file().getInputStream()) {
                copied = copyBounded(input, staged, media.byteCount());
            }
            if (copied != media.byteCount()) throw new IOException("Local media byte count did not match validation");
            // Same-directory move without REPLACE_EXISTING preserves the identity's no-overwrite rule.
            Files.move(staged, target);
            staged = null;
            return new MediaUploadResult(MediaProvider.LOCAL_DEV, namespace,
                    intent.operationId() + ":" + intent.mediaAssetId(), intent.publicId(), intent.mediaKind(),
                    intent.resourceType(), intent.deliveryType(), normalizeFormat(media.format()), media.byteCount(),
                    1, "local-dev://" + namespace + "/" + intent.publicId());
        } catch (MediaStorageException failure) {
            throw failure;
        } catch (FileAlreadyExistsException conflict) {
            throw new MediaStorageException(MediaStorageException.Reason.IDENTITY_MISMATCH);
        } catch (IOException | RuntimeException failure) {
            throw new MediaStorageException(MediaStorageException.Reason.PROVIDER_UNAVAILABLE);
        } finally {
            if (staged != null) {
                try { Files.deleteIfExists(staged); } catch (IOException ignored) { }
            }
        }
    }

    public GlbStream open(MediaAsset asset, String method, String range) {
        Path file = requireModelPath(asset);
        try {
            long length = Files.size(file);
            if (length != asset.getByteCount() || length > maxBytes) throw notFound();
            if ("HEAD".equals(method)) return new GlbStream(200, length, maxBytes, null,
                    "model/gltf-binary", null);
            if (!"GET".equals(method)) throw new MediaStorageException(MediaStorageException.Reason.UNSUPPORTED_IDENTITY);

            long start = 0;
            long end = length - 1;
            int status = 200;
            String contentRange = null;
            if (range != null) {
                Matcher matcher = RANGE.matcher(range.trim());
                if (!matcher.matches() || (matcher.group(1).isEmpty() && matcher.group(2).isEmpty())) throw notFound();
                if (matcher.group(1).isEmpty()) {
                    long suffix = Long.parseLong(matcher.group(2));
                    if (suffix <= 0) return unsatisfied(length);
                    start = Math.max(0, length - suffix);
                } else {
                    start = Long.parseLong(matcher.group(1));
                    if (!matcher.group(2).isEmpty()) end = Math.min(end, Long.parseLong(matcher.group(2)));
                }
                if (start >= length || start > end) return unsatisfied(length);
                status = 206;
                contentRange = "bytes " + start + "-" + end + "/" + length;
            }
            long selectedLength = end - start + 1;
            InputStream input = Files.newInputStream(file);
            input.skipNBytes(start);
            return new GlbStream(status, selectedLength, maxBytes, contentRange, "model/gltf-binary",
                    new BoundedInputStream(input, selectedLength));
        } catch (IOException | NumberFormatException failure) {
            throw new MediaStorageException(MediaStorageException.Reason.PROVIDER_UNAVAILABLE);
        }
    }

    public GlbStream openImage(MediaAsset asset) {
        Path file = requireImagePath(asset);
        try {
            long length = Files.size(file);
            if (length != asset.getByteCount() || length <= 0 || length > maxBytes) throw notFound();
            String format = normalizeFormat(asset.getFormat());
            String contentType = "jpeg".equals(format) || "jpg".equals(format) ? "image/jpeg" : "image/" + format;
            return new GlbStream(200, length, maxBytes, null, contentType,
                    new BoundedInputStream(Files.newInputStream(file), length));
        } catch (IOException failure) {
            throw new MediaStorageException(MediaStorageException.Reason.PROVIDER_UNAVAILABLE);
        }
    }

    @Override
    public DeleteResult delete(MediaAssetIdentity identity) {
        String format = identity == null ? null : extension(identity.publicId());
        if (identity == null || identity.provider() != MediaProvider.LOCAL_DEV
                || !namespace.equals(identity.cloudName()) || !expectedDelivery(identity.mediaKind(), identity.deliveryType())
                || !expectedPublicId(identity.publicId(), identity.mediaKind(),
                        identity.mediaKind() == MediaKind.IMAGE ? "png" : format)
                || !validProviderAssetId(identity)) {
            throw new MediaStorageException(MediaStorageException.Reason.UNSUPPORTED_IDENTITY);
        }
        try {
            Path trustedRoot = Files.createDirectories(root).toRealPath();
            Path expected = identity.mediaKind() == MediaKind.IMAGE
                    ? findImagePath(trustedRoot, identity.publicId()) : assetPath(identity.publicId(), format);
            if (expected == null) return DeleteResult.NOT_FOUND;
            Path parentCandidate = expected.getParent();
            if (!Files.exists(parentCandidate, LinkOption.NOFOLLOW_LINKS)) return DeleteResult.NOT_FOUND;
            Path parent = parentCandidate.toRealPath();
            if (!parent.startsWith(trustedRoot)) throw new IOException("Local media path escaped its root");
            Path target = parent.resolve(expected.getFileName()).normalize();
            if (!target.startsWith(trustedRoot)) throw new IOException("Local media path escaped its root");
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Path real = target.toRealPath();
                if (!real.startsWith(trustedRoot) || !Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Local media target is not a regular file in its root");
                }
            }
            return Files.deleteIfExists(target)
                    ? DeleteResult.DELETED : DeleteResult.NOT_FOUND;
        } catch (MediaStorageException failure) {
            throw failure;
        } catch (IOException failure) {
            throw new MediaStorageException(MediaStorageException.Reason.PROVIDER_UNAVAILABLE);
        }
    }

    public Path assetPath(String publicId) {
        return assetPath(publicId, extension(publicId));
    }

    public Path assetPath(String publicId, String format) {
        Matcher matcher = PUBLIC_ID.matcher(Objects.requireNonNull(publicId));
        if (!matcher.matches()) throw new MediaStorageException(MediaStorageException.Reason.UNSUPPORTED_IDENTITY);
        String folder = matcher.group(1);
        String operationId = matcher.group(2);
        String assetId = matcher.group(3);
        String idExtension = matcher.group(4);
        String normalizedFormat = normalizeFormat(format);
        String suffix = idExtension == null ? "." + normalizedFormat : "";
        return root.resolve("product-media").resolve(folder).resolve(operationId)
                .resolve(assetId + suffix).normalize();
    }

    private Path requireModelPath(MediaAsset asset) {
        if (asset == null || asset.getId() == null || asset.getId() <= 0 || asset.getOperationId() == null
                || asset.getProvider() != MediaProvider.LOCAL_DEV || !namespace.equals(asset.getCloudName())
                || asset.getMediaKind() != MediaKind.MODEL_3D || asset.getState() != MediaAssetState.ATTACHED
                || asset.getByteCount() == null || asset.getByteCount() <= 0
                || asset.getProviderVersion() == null || asset.getProviderVersion() != 1L
                || !"raw".equals(asset.getResourceType()) || !"authenticated".equals(asset.getDeliveryType())
                || !"glb".equalsIgnoreCase(asset.getFormat())
                || !(asset.getOperationId() + ":" + asset.getId()).equals(asset.getProviderAssetId())
                || !expectedPublicId(asset.getPublicId(), MediaKind.MODEL_3D, "glb")
                || !("local-dev://" + namespace + "/" + asset.getPublicId()).equals(asset.getSecureUrl())) {
            throw notFound();
        }
        Path file = assetPath(asset.getPublicId(), "glb");
        try {
            Path trustedRoot = Files.createDirectories(root).toRealPath();
            Path realFile = file.toRealPath();
            if (!realFile.startsWith(trustedRoot) || !Files.isRegularFile(realFile, LinkOption.NOFOLLOW_LINKS)) throw notFound();
            return realFile;
        } catch (IOException failure) {
            throw notFound();
        }
    }

    private Path requireImagePath(MediaAsset asset) {
        String format = asset == null ? null : normalizeFormat(asset.getFormat());
        if (asset == null || asset.getId() == null || asset.getId() <= 0 || asset.getOperationId() == null
                || asset.getProvider() != MediaProvider.LOCAL_DEV || !namespace.equals(asset.getCloudName())
                || asset.getMediaKind() != MediaKind.IMAGE || asset.getState() != MediaAssetState.ATTACHED
                || asset.getByteCount() == null || asset.getByteCount() <= 0
                || asset.getProviderVersion() == null || asset.getProviderVersion() != 1L
                || !"image".equals(asset.getResourceType()) || !"upload".equals(asset.getDeliveryType())
                || !SetOfFormats.image(format)
                || !(asset.getOperationId() + ":" + asset.getId()).equals(asset.getProviderAssetId())
                || !expectedPublicId(asset.getPublicId(), MediaKind.IMAGE, format)
                || !("local-dev://" + namespace + "/" + asset.getPublicId()).equals(asset.getSecureUrl())) {
            throw notFound();
        }
        try {
            Path trustedRoot = Files.createDirectories(root).toRealPath();
            Path candidate = findImagePath(trustedRoot, asset.getPublicId());
            if (candidate == null) throw notFound();
            Path realFile = candidate.toRealPath();
            if (!realFile.startsWith(trustedRoot) || !Files.isRegularFile(realFile, LinkOption.NOFOLLOW_LINKS)
                    || !realFile.getFileName().toString().toLowerCase(Locale.ROOT)
                    .endsWith("." + ("jpeg".equals(format) ? "jpg" : format))) throw notFound();
            return realFile;
        } catch (IOException failure) {
            throw notFound();
        }
    }

    private boolean expectedPublicId(String publicId, MediaKind kind, String format) {
        if (publicId == null || kind == null || format == null) return false;
        Matcher matcher = PUBLIC_ID.matcher(publicId);
        if (!matcher.matches()) return false;
        String expectedFolder = switch (kind) {
            case IMAGE -> "images";
            case MODEL_3D -> "models";
            case PRINT_3MF -> "print-files";
        };
        String expectedExtension = kind == MediaKind.IMAGE ? null : kind == MediaKind.MODEL_3D ? "glb" : "3mf";
        return expectedFolder.equals(matcher.group(1))
                && (expectedExtension == null ? matcher.group(4) == null : expectedExtension.equals(matcher.group(4)))
                && (kind == MediaKind.IMAGE ? SetOfFormats.image(format) : expectedExtension.equalsIgnoreCase(format));
    }

    private boolean expectedFormat(MediaKind kind, String format) {
        return switch (kind) {
            case IMAGE -> SetOfFormats.image(format);
            case MODEL_3D -> "glb".equalsIgnoreCase(format);
            case PRINT_3MF -> "3mf".equalsIgnoreCase(format);
        };
    }

    private boolean expectedDelivery(MediaKind kind, String deliveryType) {
        return MediaUploadIntent.deliveryType(kind).equals(deliveryType);
    }

    private boolean validProviderAssetId(MediaAssetIdentity identity) {
        Matcher matcher = PUBLIC_ID.matcher(identity.publicId());
        if (!matcher.matches()) return false;
        return (matcher.group(2) + ":" + matcher.group(3)).equals(identity.providerAssetId());
    }

    private Path findImagePath(Path trustedRoot, String publicId) throws IOException {
        Path stem = assetPath(publicId, "png");
        Path parent = stem.getParent();
        if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) return null;
        Path realParent = parent.toRealPath();
        if (!realParent.startsWith(trustedRoot)) throw new IOException("Local media path escaped its root");
        String fileStem = stem.getFileName().toString().replaceFirst("\\.png$", "");
        Path found = null;
        for (String format : new String[] { "png", "jpeg", "jpg", "webp" }) {
            Path candidate = realParent.resolve(fileStem + "." + format);
            if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                if (found != null) throw new IOException("Multiple files share a local image identity");
                found = candidate;
            }
        }
        return found;
    }

    private String extension(String publicId) {
        Matcher matcher = PUBLIC_ID.matcher(Objects.requireNonNull(publicId));
        return matcher.matches() ? matcher.group(4) : null;
    }

    private String normalizeFormat(String format) { return format == null ? "" : format.trim().toLowerCase(Locale.ROOT); }

    private long copyBounded(InputStream input, Path target, long expected) throws IOException {
        long total = 0;
        try (var output = Files.newOutputStream(target)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > expected || total > maxBytes) throw new IOException("Local media size limit exceeded");
                output.write(buffer, 0, read);
            }
        }
        return total;
    }

    private GlbStream unsatisfied(long length) { return new GlbStream(416, 0, maxBytes,
            "bytes */" + length, "model/gltf-binary", null); }

    private MediaStorageException notFound() {
        return new MediaStorageException(MediaStorageException.Reason.UNSUPPORTED_IDENTITY);
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private long remaining;
        private BoundedInputStream(InputStream input, long limit) { super(input); remaining = limit; }
        @Override public int read() throws IOException {
            if (remaining == 0) return -1;
            int value = super.read();
            if (value != -1) remaining--;
            return value;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            if (remaining == 0) return -1;
            int read = super.read(bytes, offset, (int) Math.min(length, remaining));
            if (read > 0) remaining -= read;
            return read;
        }
    }

    private static final class SetOfFormats {
        private static boolean image(String value) {
            if (value == null) return false;
            String format = value.toLowerCase(Locale.ROOT);
            return format.equals("png") || format.equals("jpeg") || format.equals("jpg") || format.equals("webp");
        }
    }
}
