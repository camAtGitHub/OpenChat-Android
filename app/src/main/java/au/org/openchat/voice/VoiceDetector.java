package au.org.openchat.voice;

/** Shared by the local settings meter and hands-free capture. All levels are PCM RMS. */
final class VoiceDetector {
    private final int rate;
    private double noise = 115;
    private int warmSamples, totalSamples, lastVoice;
    private boolean speaking;

    VoiceDetector(int rate) { this.rate = rate; }

    double noise() { return noise; }
    boolean started() { return lastVoice > 0; }
    boolean speaking() { return speaking; }
    int silentSamples() { return totalSamples - lastVoice; }

    double activation(int sensitivity) {
        // The centre of the slider preserves the original adaptive threshold.
        return Math.max(320, noise * 2.8) * Math.pow(4, (50 - sensitivity) / 50.0);
    }

    void accept(double rms, int count, int sensitivity) {
        totalSamples += count;
        double threshold = activation(sensitivity);
        // A lower release level avoids chopping off quieter syllables.
        if (rms >= (speaking ? 0.75 : 1.0) * threshold) {
            warmSamples = Math.min(rate / 10, warmSamples + count);
            if (warmSamples >= rate / 10) {
                speaking = true;
                lastVoice = totalSamples;
            }
        } else {
            speaking = false;
            warmSamples = Math.max(0, warmSamples - count);
            if (!started()) noise = noise * 0.97 + Math.min(rms, 900) * 0.03;
        }
    }

    boolean pauseReached(int pauseMs) {
        return started() && silentSamples() * 1000L >= (long) pauseMs * rate;
    }

    // Continue tracking the room between test phrases, without saving samples.
    void rearm() {
        totalSamples = lastVoice = warmSamples = 0;
        speaking = false;
    }
}
