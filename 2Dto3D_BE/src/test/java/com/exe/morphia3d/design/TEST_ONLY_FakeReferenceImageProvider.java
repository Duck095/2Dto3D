package com.exe.morphia3d.design;

import java.util.List;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

public final class TEST_ONLY_FakeReferenceImageProvider implements ReferenceImageProvider {
    private final AtomicInteger invocations = new AtomicInteger();
    private volatile List<ReferenceViewSlot> lastRequestedSlots = List.of();
    private volatile ReferenceImageRequest lastRequest;
    private volatile boolean invalidOutput;

    @Override public List<GeneratedReferenceImage> generate(ReferenceImageRequest request) {
        invocations.incrementAndGet();
        lastRequestedSlots = List.copyOf(request.slots());
        lastRequest = request;
        return request.slots().stream().map(slot -> new GeneratedReferenceImage(slot, "image/png",
                invalidOutput ? new byte[]{1, 2, 3} : validPng(slot), 1L)).toList();
    }

    public int invocationCount() { return invocations.get(); }
    public List<ReferenceViewSlot> lastRequestedSlots() { return lastRequestedSlots; }
    public ReferenceImageRequest lastRequest() { return lastRequest; }
    public void setInvalidOutput(boolean invalidOutput) { this.invalidOutput = invalidOutput; }

    private byte[] validPng(ReferenceViewSlot slot) {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0xff336699 + slot.ordinal() * 0x00030303);
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", output)) throw new IllegalStateException("PNG writer unavailable");
            return output.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException("PNG fixture generation failed", impossible);
        } finally {
            image.flush();
        }
    }
}
