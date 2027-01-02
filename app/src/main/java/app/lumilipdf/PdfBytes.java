package app.lumilipdf;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/**
 * The bytes of a PDF for the readers here ([PdfEncryptor.Parser] and the updaters): an array, a
 * file read piece by piece (only the parts looked at are in memory, a few blocks at a time), or
 * one of those followed by more bytes (an update about to be appended, without a copy of the
 * whole). Not for use by two threads at once: each reader opens its own.
 */
public final class PdfBytes implements Closeable {

    private static final int BLOCK = 1 << 16;
    private static final int BLOCKS = 32;

    public final int length;

    // the bytes at [winStart, winEnd) are win[0 ..): an array is one window over all of it
    private byte[] win;
    private int winStart, winEnd;

    private final FileChannel channel;
    private final Closeable owner;
    private final long[] cachedAt;
    private final byte[][] cached;
    private int next;

    private final PdfBytes base;
    private final byte[] tail;
    private final boolean ownsBase;

    private PdfBytes(byte[] b) {
        length = b.length;
        win = b; winStart = 0; winEnd = b.length;
        channel = null; owner = null; cachedAt = null; cached = null;
        base = null; tail = null; ownsBase = false;
    }

    private PdfBytes(FileChannel ch, Closeable owner, long size) throws IOException {
        if (size > Integer.MAX_VALUE - 8) throw new IOException("file too large");
        length = (int) size;
        channel = ch; this.owner = owner;
        cachedAt = new long[BLOCKS];
        java.util.Arrays.fill(cachedAt, -1);
        cached = new byte[BLOCKS][];
        base = null; tail = null; ownsBase = false;
        win = new byte[0]; winStart = 0; winEnd = 0;
    }

    private PdfBytes(PdfBytes base, byte[] tail, boolean ownsBase) throws IOException {
        if ((long) base.length + tail.length > Integer.MAX_VALUE - 8) throw new IOException("file too large");
        length = base.length + tail.length;
        this.base = base; this.tail = tail; this.ownsBase = ownsBase;
        channel = null; owner = null; cachedAt = null; cached = null;
        win = new byte[0]; winStart = 0; winEnd = 0;
    }

    public static PdfBytes of(byte[] b) { return new PdfBytes(b); }

    /** [f] read as it is looked at; close when done. */
    public static PdfBytes open(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            FileChannel ch = raf.getChannel();
            return new PdfBytes(ch, raf, ch.size());
        } catch (IOException | RuntimeException e) {
            raf.close();
            throw e;
        }
    }

    /** A file open for reading ([owner] is closed with this). */
    public static PdfBytes open(FileChannel ch, Closeable owner) throws IOException {
        return new PdfBytes(ch, owner, ch.size());
    }

    /** These bytes followed by [more] (not copied: this must stay open meanwhile). */
    public PdfBytes plus(byte[] more) throws IOException {
        if (more.length == 0) return this;
        return new PdfBytes(this, more, false);
    }

    /** [base] followed by [more], as one; closing it closes [base]. */
    public static PdfBytes joined(PdfBytes base, byte[] more) throws IOException {
        return new PdfBytes(base, more, true);
    }

    /** The byte at [i] (0 … 255); [i] within [length]. */
    public int at(int i) {
        if (i >= winStart && i < winEnd) return win[i - winStart] & 0xFF;
        move(i);
        return win[i - winStart] & 0xFF;
    }

    private void move(int i) {
        if (i < 0 || i >= length) throw new IndexOutOfBoundsException("at " + i + " of " + length);
        if (base != null) {
            if (i >= base.length) {
                win = tail; winStart = base.length; winEnd = length;
            } else {
                base.at(i);
                win = base.win; winStart = base.winStart; winEnd = base.winEnd;
            }
            return;
        }
        long b = (long) (i / BLOCK) * BLOCK;
        for (int k = 0; k < BLOCKS; k++) {
            if (cachedAt[k] == b) {
                win = cached[k]; winStart = (int) b; winEnd = (int) b + cached[k].length;
                return;
            }
        }
        int n = (int) Math.min(BLOCK, length - b);
        byte[] data = new byte[n];
        ByteBuffer bb = ByteBuffer.wrap(data);
        try {
            while (bb.hasRemaining()) {
                int r = channel.read(bb, b + bb.position());
                if (r < 0) throw new IOException("file shorter than it was");
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        int slot = next;
        next = (next + 1) % BLOCKS;
        cachedAt[slot] = b;
        cached[slot] = data;
        win = data; winStart = (int) b; winEnd = (int) b + n;
    }

    /** Bytes [from, to) copied out. */
    public byte[] slice(int from, int to) {
        if (from < 0 || to > length || from > to) throw new IndexOutOfBoundsException(from + ".." + to + " of " + length);
        byte[] out = new byte[to - from];
        int k = from;
        while (k < to) {
            at(k);
            int n = Math.min(to, winEnd) - k;
            System.arraycopy(win, k - winStart, out, k - from, n);
            k += n;
        }
        return out;
    }

    /** Bytes [from, to) as Latin-1 text. */
    public String ascii(int from, int to) {
        if (win != null && from >= winStart && to <= winEnd) return new String(win, from - winStart, to - from, StandardCharsets.ISO_8859_1);
        return new String(slice(from, to), StandardCharsets.ISO_8859_1);
    }

    /** All of it, in order, into [out]. */
    public void writeTo(OutputStream out) throws IOException {
        if (base == null && channel == null) { out.write(win, 0, length); return; }
        if (base != null) { base.writeTo(out); out.write(tail); return; }
        byte[] buf = new byte[BLOCK];
        long at = 0;
        while (at < length) {
            ByteBuffer bb = ByteBuffer.wrap(buf, 0, (int) Math.min(BLOCK, length - at));
            int r = channel.read(bb, at);
            if (r < 0) throw new IOException("file shorter than it was");
            out.write(buf, 0, r);
            at += r;
        }
    }

    /** Bytes [from, to), in order, into [out]. */
    public void writeTo(OutputStream out, int from, int to) throws IOException {
        if (from < 0 || to > length || from > to) throw new IndexOutOfBoundsException(from + ".." + to + " of " + length);
        int k = from;
        while (k < to) {
            at(k);
            int n = Math.min(to, winEnd) - k;
            out.write(win, k - winStart, n);
            k += n;
        }
    }

    /** All of it as one array (the array itself when that is what this is). */
    public byte[] toArray() {
        if (base == null && channel == null && win.length == length) return win;
        return slice(0, length);
    }

    @Override
    public void close() throws IOException {
        if (owner != null) owner.close();
        else if (channel != null) channel.close();
        else if (base != null && ownsBase) base.close();
    }
}
