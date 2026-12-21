package au.org.openchat.voice;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

final class SpeechQueue {
    interface Fetcher {
        void fetch(Router.RequestScope scope, String text, Router.AudioBody body) throws Exception;
    }

    interface Player {
        void play(Router.RequestScope scope, InputStream input) throws IOException;
    }

    private final Router.RequestScope scope = new Router.RequestScope();
    private final Executor workers;
    private final Fetcher fetcher;
    private final Deque<String> pending = new ArrayDeque<>();
    private final Deque<Audio> scheduled = new ArrayDeque<>();
    private boolean finished;

    SpeechQueue(Executor workers, Fetcher fetcher) {
        this.workers = workers;
        this.fetcher = fetcher;
    }

    synchronized void add(String text) {
        if (finished || scope.cancelled()) return;
        pending.addLast(text);
        schedule();
        notifyAll();
    }

    synchronized void finish() {
        finished = true;
        notifyAll();
    }

    synchronized void cancel() {
        if (scope.cancelled()) return;
        scope.cancel();
        pending.clear();
        scheduled.clear();
        notifyAll();
    }

    void play(Player player) throws IOException, InterruptedException {
        try {
            for (Audio audio; (audio = next()) != null;) {
                player.play(scope, audio);
                synchronized (this) {
                    scope.check();
                    scheduled.removeFirst();
                    schedule();
                }
            }
        } finally {
            cancel();
        }
    }

    private synchronized Audio next() throws IOException, InterruptedException {
        while (scheduled.isEmpty() && !finished && !scope.cancelled()) wait();
        scope.check();
        return scheduled.peekFirst();
    }

    private void schedule() {
        // Keep the current segment in the queue until playback finishes.
        while (scheduled.size() < 2 && !pending.isEmpty()) {
            String text = pending.removeFirst();
            Audio audio = new Audio();
            scheduled.addLast(audio);
            workers.execute(() -> audio.fetch(text));
        }
    }

    private final class Audio extends InputStream {
        private static final int BLOCK_SIZE = 4096;
        private static final int WAIT_MS = 100;
        private final byte[] end = new byte[0];
        // Buffer up to 256 KiB per segment. The HTTP reader waits if playback falls behind.
        private final BlockingQueue<byte[]> blocks = new ArrayBlockingQueue<>(64);
        private Exception failure;
        private byte[] block;
        private int offset;

        void fetch(String text) {
            try {
                scope.check();
                fetcher.fetch(scope, text, this::receive);
            } catch (Exception error) {
                failure = error;
            }
            try {
                enqueue(end);
            } catch (InterruptedIOException stopped) {
                // Playback has already been cancelled, or the worker is shutting down.
            }
        }

        private void receive(InputStream input, String mediaType) throws IOException {
            byte[] buffer = new byte[BLOCK_SIZE];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (count > 0) enqueue(Arrays.copyOf(buffer, count));
            }
        }

        private void enqueue(byte[] bytes) throws InterruptedIOException {
            try {
                do {
                    scope.check();
                } while (!blocks.offer(bytes, WAIT_MS, TimeUnit.MILLISECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Speech download interrupted.");
            }
        }

        @Override public int read() throws IOException {
            return advance() ? block[offset++] & 0xff : -1;
        }

        @Override public int read(byte[] output, int start, int length) throws IOException {
            if (start < 0 || length < 0 || start > output.length - length) throw new IndexOutOfBoundsException();
            if (length == 0) return 0;
            if (!advance()) return -1;
            int count = Math.min(length, block.length - offset);
            System.arraycopy(block, offset, output, start, count);
            offset += count;
            return count;
        }

        private boolean advance() throws IOException {
            scope.check();
            if (block == null || (block != end && offset == block.length)) {
                try {
                    do {
                        scope.check();
                        block = blocks.poll(WAIT_MS, TimeUnit.MILLISECONDS);
                    } while (block == null);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Speech playback interrupted.");
                }
                offset = 0;
            }
            if (block != end) return true;
            if (failure instanceof IOException) throw (IOException) failure;
            if (failure != null) throw new IOException(failure.getMessage(), failure);
            return false;
        }
    }
}
