package au.org.openchat.voice;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class Wav {
    static byte[] mono16(int rate, byte[] pcm) {
        if (rate <= 0 || (pcm.length & 1) != 0) throw new IllegalArgumentException("Invalid PCM input");
        ByteBuffer output = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        output.putInt(0x46464952).putInt(36 + pcm.length);  // RIFF
        output.putInt(0x45564157).putInt(0x20746d66);     // WAVE, fmt
        output.putInt(16).putShort((short) 1).putShort((short) 1);
        output.putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        output.putInt(0x61746164).putInt(pcm.length).put(pcm); // data
        return output.array();
    }
}
