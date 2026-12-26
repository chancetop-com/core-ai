package ai.core.cli.antigravity;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Behaves like the pipe to a process: it does not mind which thread writes, or that the thread ends. */
class MemoryPipe {
    private static final byte[] END = new byte[0];

    final BlockingQueue<byte[]> chunks = new LinkedBlockingQueue<>();
    final OutputStream output = new Output(chunks);
    final InputStream input = new Input(chunks);

    private static final class Output extends OutputStream {
        private final BlockingQueue<byte[]> chunks;
        private volatile boolean closed;

        Output(BlockingQueue<byte[]> chunks) {
            this.chunks = chunks;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (closed) throw new IOException("closed");
            if (length > 0) chunks.add(Arrays.copyOfRange(bytes, offset, offset + length));
        }

        @Override
        public void close() {
            closed = true;
            chunks.add(END);
        }
    }

    private static final class Input extends InputStream {
        private final BlockingQueue<byte[]> chunks;
        private byte[] current = new byte[0];
        private int position;

        Input(BlockingQueue<byte[]> chunks) {
            this.chunks = chunks;
        }

        @Override
        public int read() throws IOException {
            var one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (position == current.length && !next()) return -1;
            int count = Math.min(length, current.length - position);
            System.arraycopy(current, position, target, offset, count);
            position += count;
            return count;
        }

        private boolean next() throws IOException {
            try {
                current = chunks.take();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            position = 0;
            if (current.length > 0) return true;
            chunks.add(END);
            return false;
        }
    }
}
