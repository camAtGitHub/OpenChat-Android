package au.org.openchat.voice;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;

import java.util.function.IntSupplier;
import java.io.IOException;

final class MicCapture {
    private static final int[] RATES = {16000, 48000, 44100};
    private static final int CHUNK_MS = 20;
    private static final int MIN_RECORD_MS = 300;

    interface Listener {
        void ready();
        void progress(float remaining);
        void finished(Wav wave, String status);
    }

    interface Meter {
        void levels(double input, double noise, double threshold, boolean speaking);
        void failed(String message);
    }

    private volatile boolean finish;
    private volatile boolean cancel;

    boolean finishing() { return finish; }
    void send() { finish = true; }
    void cancel() { cancel = true; }

    void record(boolean autoStop, Config config, Listener listener) {
        capture(autoStop, config, listener, () -> config.sensitivity, null);
    }

    void monitor(IntSupplier sensitivity, Meter meter) {
        capture(false, null, null, sensitivity, meter);
    }

    private void capture(boolean autoStop, Config config, Listener listener,
            IntSupplier sensitivity, Meter meter) {
        if (cancel) return;
        Wav audio = null;
        String status = "";
        AudioRecord mic = null;
        try {
            mic = open();
            if (cancel) return;
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Android couldn't start the microphone.");
            }
            int rate = mic.getSampleRate();
            short[] samples = new short[rate * CHUNK_MS / 1000];
            VoiceDetector detector = new VoiceDetector(rate);
            boolean testing = meter != null;
            byte[] pcm = testing ? null : new byte[samples.length * 2];
            Wav recording = testing ? null : new Wav(rate);
            long started = SystemClock.elapsedRealtime();
            long lastUpdate = 0;
            long recordingStart = autoStop ? -1 : started;
            if (!testing) listener.ready();
            while (!cancel && !finish) {
                long now = SystemClock.elapsedRealtime();
                if (!testing) {
                    if (recordingStart < 0) {
                        if (now - started >= config.idleSeconds * 1000L) break;
                    } else {
                        long elapsed = now - recordingStart;
                        if (elapsed >= config.limitSeconds * 1000L) break;
                        if (now - lastUpdate >= 50) {
                            listener.progress(1f - elapsed / (config.limitSeconds * 1000f));
                            lastUpdate = now;
                        }
                        if (autoStop && detector.pauseReached(config.pauseMs)) break;
                    }
                }
                int count = mic.read(samples, 0, samples.length, AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IOException("Android microphone read failed (" + count + ").");
                if (count == 0) {
                    SystemClock.sleep(8);
                    continue;
                }
                double energy = 0;
                for (int i = 0; i < count; i++) {
                    int sample = samples[i];
                    energy += sample * (double) sample;
                    if (!testing) {
                        pcm[i * 2] = (byte) sample;
                        pcm[i * 2 + 1] = (byte) (sample >>> 8);
                    }
                }
                double rms = Math.sqrt(energy / count);
                int setting = sensitivity.getAsInt();
                detector.accept(rms, count, setting);
                if (testing) {
                    if (now - lastUpdate >= 50) {
                        meter.levels(rms, detector.noise(), detector.activation(setting), detector.speaking());
                        lastUpdate = now;
                    }
                    if (detector.pauseReached(350)) detector.rearm();
                    continue;
                }
                recording.append(pcm, count * 2);
                if (autoStop && recordingStart < 0) {
                    // Keep a short lead-in including the detector's 100 ms activation window.
                    if (!detector.started()) recording.retainLast(rate * 4 / 10);
                    else recordingStart = now;
                }
            }
            if (!cancel && !testing) {
                if (autoStop && !detector.started() && !finish) {
                    status = "Listening stopped. No speech detected.";
                } else if (recording.samples() < rate * MIN_RECORD_MS / 1000) {
                    status = finish ? "Recording was too short." : "No microphone audio received.";
                } else {
                    if (autoStop && detector.started() && !finish) {
                        recording.trimTail(Math.max(0, detector.silentSamples() - rate * 3 / 10));
                    }
                    audio = recording;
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
            if (!cancel) {
                if (meter == null) listener.finished(audio, status);
                else if (!status.isEmpty()) meter.failed(status);
            }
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
