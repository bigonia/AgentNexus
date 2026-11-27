package com.zwbd.agentnexus.sdui.resource.catalog;

import java.io.IOException;
import java.io.InputStream;

/** Wraps already adapted PNG/JPEG bytes without resizing or reducing colors. */
public final class SdrImageConverter {
    public byte[] convert(InputStream input) throws IOException {
        byte[] source = input.readNBytes(ScreenImageCodec.MAX_BYTES + 1);
        return SdrResourceCodec.encodeImage(source);
    }
}
