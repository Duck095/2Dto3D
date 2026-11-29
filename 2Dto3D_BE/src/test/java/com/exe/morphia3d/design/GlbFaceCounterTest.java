package com.exe.morphia3d.design;

import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class GlbFaceCounterTest {
    @Test void countsTriangleIndexAccessorsAndRejectsUnsupportedModes() {
        assertEquals(2L, GlbFaceCounter.count(glb("{\"accessors\":[{\"count\":6}],\"meshes\":[{\"primitives\":[{\"indices\":0}]}]}")));
        assertNull(GlbFaceCounter.count(glb("{\"accessors\":[{\"count\":6}],\"meshes\":[{\"primitives\":[{\"indices\":0,\"mode\":1}]}]}")));
    }
    private static byte[] glb(String value) {
        byte[] json = value.getBytes(StandardCharsets.UTF_8);
        int paddedLength = (json.length + 3) & ~3;
        ByteBuffer buffer = ByteBuffer.allocate(20 + paddedLength).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(0x46546C67).putInt(2).putInt(buffer.capacity()).putInt(paddedLength).putInt(0x4E4F534A);
        buffer.put(json); while (buffer.position() < buffer.capacity()) buffer.put((byte) 0x20);
        return buffer.array();
    }
}
