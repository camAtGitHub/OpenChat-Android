package au.org.openchat.voice;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

final class MicCapture {
    private static final int[] RATES = {16000, 48000, 44100};
    private static final int CHUNK_MS = 20;
    private static final int MAX_RECORD_MS = 60_000;
    private static final int WAIT_FOR_SPEECH_MS = 12_000;
    private static final int MIN_RECORD_MS = 300;

    interface Listener {
        void ready();
        void finished(byte[] wave, String status);
    }

    private volatile boolean finish;
    private volatile boolean cancel;

    boolean finishing() { return finish; }
    void send() { finish = true; }
    void cancel() { cancel = true; }

    void record(boolean autoStop, int pauseMs, Listener listener) {
        byte[] audio = null;
        String status = "";
        AudioRecord mic = null;
        try {
            mic = open();
            if (cancel) return;
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Android couldn't start the microphone.");
            }
            listener.ready();
            int rate = mic.getSampleRate();
            int chunkSamples = rate * CHUNK_MS / 1000;
            short[] samples = new short[chunkSamples];
            byte[] pcm = new byte[chunkSamples * 2];
            ByteArrayOutputStream recording = new ByteArrayOutputStream(rate * 4);
            long started = SystemClock.elapsedRealtime();
            int lastVoicedSample = 0;
            int warmFrames = 0;
            int voicedFrames = 0;
            double noise = 115;
            while (!cancel && !finish) {
                if (SystemClock.elapsedRealtime() - started >= MAX_RECORD_MS) break;
                int count = mic.read(samples, 0, samples.length, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IOException("Android microphone read failed (" + count + ").");
                if (count == 0) {
                    if (autoStop && lastVoicedSample == 0
                            && SystemClock.elapsedRealtime() - started >= WAIT_FOR_SPEECH_MS) break;
                    SystemClock.sleep(8);
                    continue;
                }
                double energy = 0;
                for (int i = 0; i < count; i++) {
                    int sample = samples[i];
                    pcm[i * 2] = (byte) sample;
                    pcm[i * 2 + 1] = (byte) (sample >>> 8);
                    energy += sample * (double) sample;
                }
                recording.write(pcm, 0, count * 2);
                double rms = Math.sqrt(energy / count);
                int totalSamples = recording.size() / 2;
                if (rms >= Math.max(320, noise * 2.8)) {
                    warmFrames += count;
                    if (warmFrames >= rate * 100 / 1000) {
                        voicedFrames += count;
                        lastVoicedSample = totalSamples;
                    }
                } else {
                    warmFrames = Math.max(0, warmFrames - count);
                    if (lastVoicedSample == 0) noise = noise * 0.97 + Math.min(rms, 900) * 0.03;
                }
                if (autoStop && voicedFrames > 0 && (totalSamples - lastVoicedSample) * 1000L >= (long) pauseMs * rate) break;
                if (autoStop && voicedFrames == 0
                        && SystemClock.elapsedRealtime() - started >= WAIT_FOR_SPEECH_MS) break;
            }
            if (!cancel) {
                if (recording.size() < rate * 2 * MIN_RECORD_MS / 1000) {
                    status = finish ? "Recording was too short." : "No microphone audio received.";
                } else if (autoStop && lastVoicedSample == 0 && !finish) {
                    status = "No speech detected. Try Record for manual input.";
                } else {
                    byte[] captured = recording.toByteArray();
                    if (autoStop && lastVoicedSample > 0 && !finish) {
                        int end = Math.min(captured.length, (lastVoicedSample + rate * 3 / 10) * 2);
                        captured = java.util.Arrays.copyOf(captured, end);
                    }
                    audio = Wav.mono16(rate, captured);
                }
            }
        } catch (Exception exception) {
            status = "Microphone · " + exception.getMessage();
        } finally {
            if (mic != null) {
                if (mic.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                    try { mic.stop(); } catch (IllegalStateException ignored) {}
                }
                mic.release();
            }
            if (!cancel) listener.finished(audio, status);
        }
    }

    private static AudioRecord open() throws IOException {
        for (int rate : RATES) {
            int minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) continue;
            AudioRecord mic;
            try {
                mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(minimum, rate / 5));
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            if (mic.getState() == AudioRecord.STATE_INITIALIZED) return mic;
            mic.release();
        }
        throw new IOException("No supported recording format is available.");
    }
}
