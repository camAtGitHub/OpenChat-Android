package au.org.openchat.voice;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;

/** Mono PCM blocks avoid reallocating and copying a multi-minute recording. */
final class Wav {
    private static final int BLOCK = 16384;
    private final ArrayDeque<byte[]> blocks = new ArrayDeque<>();
    private final int rate;
    private int offset, size;

    Wav(int rate) {
        if (rate <= 0) throw new IllegalArgumentException("Invalid PCM rate");
        this.rate = rate;
    }

    int samples() { return size / 2; }
    int byteLength() { return 44 + size; }

    void append(byte[] pcm, int length) {
        if ((length & 1) != 0 || length < 0 || length > pcm.length) {
            throw new IllegalArgumentException("Invalid PCM input");
        }
        for (int i = 0; i < length;) {
            int pos = (offset + size) % BLOCK;
            if (pos == 0) blocks.addLast(new byte[BLOCK]);
            int n = Math.min(BLOCK - pos, length - i);
            System.arraycopy(pcm, i, blocks.getLast(), pos, n);
            size += n;
            i += n;
        }
    }

    void retainLast(int samples) {
        int discard = Math.max(0, size - samples * 2);
        offset += discard;
        size -= discard;
        while (offset >= BLOCK) {
            blocks.removeFirst();
            offset -= BLOCK;
        }
    }

    // Called only after capture ends.
    void trimTail(int samples) { size = Math.max(0, size - samples * 2); }

    void writeTo(OutputStream output) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(0x46464952).putInt(36 + size);     // RIFF
        header.putInt(0x45564157).putInt(0x20746d66);  // WAVE, fmt
        header.putInt(16).putShort((short) 1).putShort((short) 1);
        header.putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        header.putInt(0x61746164).putInt(size);
        output.write(header.array());
        int start = offset, remaining = size;
        for (byte[] block : blocks) {
            if (remaining == 0) break;
            int n = Math.min(remaining, BLOCK - start);
            output.write(block, start, n);
            remaining -= n;
            start = 0;
        }
    }
}
