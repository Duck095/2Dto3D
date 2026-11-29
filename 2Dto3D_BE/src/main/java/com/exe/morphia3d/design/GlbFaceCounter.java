package com.exe.morphia3d.design;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Reads triangle counts from the GLB JSON chunk. Unknown primitive modes fail closed. */
public final class GlbFaceCounter {
    private static final int JSON_CHUNK = 0x4E4F534A;
    private static final ObjectMapper JSON = new ObjectMapper();
    private GlbFaceCounter() { }

    public static Long count(byte[] glb) {
        try {
            if (glb == null || glb.length < 20) return null;
            ByteBuffer buffer = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN);
            if (buffer.getInt() != 0x46546C67 || buffer.getInt() != 2 || Integer.toUnsignedLong(buffer.getInt()) != glb.length) return null;
            int jsonLength = buffer.getInt(); int chunkType = buffer.getInt();
            if (chunkType != JSON_CHUNK || jsonLength < 2 || jsonLength > buffer.remaining()) return null;
            byte[] jsonBytes = new byte[jsonLength]; buffer.get(jsonBytes);
            JsonNode root = JSON.readTree(jsonBytes);
            JsonNode accessors = root.path("accessors");
            long total = 0;
            for (JsonNode mesh : root.path("meshes")) for (JsonNode primitive : mesh.path("primitives")) {
                if (primitive.path("mode").asInt(4) != 4) return null;
                JsonNode accessor = primitive.has("indices") ? accessors.path(primitive.path("indices").asInt())
                        : accessors.path(primitive.path("attributes").path("POSITION").asInt(-1));
                if (!accessor.path("count").canConvertToLong()) return null;
                long count = accessor.path("count").asLong();
                if (count < 0) return null;
                long faces = count % 3 == 0 ? count / 3 : -1;
                if (faces < 0) return null;
                total = Math.addExact(total, faces);
            }
            return total > 0 ? total : null;
        } catch (Exception malformed) { return null; }
    }
}
