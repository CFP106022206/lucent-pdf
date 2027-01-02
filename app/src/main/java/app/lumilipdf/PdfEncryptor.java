package app.lumilipdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.Inflater;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Adds an open password to an unencrypted PDF: AES-256 (standard security handler, revision 6,
 * ISO 32000-2), the strongest the format defines and what current readers expect.
 *
 * The platform renderer cannot add encryption (and [PdfDecryptor] takes it off), so this rewrites the file itself:
 * every object is parsed, its strings and stream data are encrypted, and a new file with a fresh
 * cross-reference table is written. Object streams are unpacked into plain objects on the way.
 * No dependencies beyond the JDK's crypto.
 */
public final class PdfEncryptor {

    private PdfEncryptor() {}

    // ------------------------------------------------------------------ object model

    interface Obj {}
    static final class Name implements Obj { final String raw; Name(String r) { raw = r; } }
    static final class Num implements Obj { final String raw; Num(String r) { raw = r; } }
    static final class Str implements Obj { final byte[] v; Str(byte[] v) { this.v = v; } }
    static final class Ref implements Obj { final int n, g; Ref(int n, int g) { this.n = n; this.g = g; } }
    static final class Kw implements Obj { final String raw; Kw(String r) { raw = r; } }
    static final class Arr implements Obj { final List<Obj> items = new ArrayList<>(); }
    static final class Dict implements Obj { final LinkedHashMap<String, Obj> map = new LinkedHashMap<>(); }

    static final class Indirect {
        final int num, gen;
        Obj value;
        byte[] stream; // raw (still filtered) stream bytes, or null
        boolean hasStream; // a stream object, even when its bytes were not kept (Parser.keepStreams)
        int streamStart = -1, streamEnd = -1; // where its bytes are in the parsed file (not for unpacked objects)
        Indirect(int num, int gen) { this.num = num; this.gen = gen; }
    }

    /** [o]'s stream data: kept, or read from [pdf] where the parser found it. */
    static byte[] streamOf(PdfBytes pdf, Indirect o) throws IOException {
        if (o.stream != null) return o.stream;
        if (o.streamStart < 0 || o.streamEnd > pdf.length || o.streamEnd < o.streamStart) throw new IOException("stream of " + o.num + " unreadable");
        return pdf.slice(o.streamStart, o.streamEnd);
    }

    // ------------------------------------------------------------------ public entry

    /** Encrypts [pdf] (must be unencrypted) with [password] for opening; all permissions granted. */
    public static void encrypt(byte[] pdf, String password, OutputStream out) throws IOException {
        encrypt(PdfBytes.of(pdf), password, out);
    }

    public static void encrypt(PdfBytes pdf, String password, OutputStream out) throws IOException {
        Parser p = new Parser(pdf);
        // stream data read from [pdf] one at a time as it is written, never all of it in memory
        p.keepStreams = false;
        p.scan = true;
        p.parseFile();
        if (p.trailer == null || !p.trailer.map.containsKey("/Root")) throw new IOException("document catalog not found");
        if (p.trailer.map.containsKey("/Encrypt")) throw new IOException("file is already encrypted");
        p.unpackObjectStreams();

        SecureRandom rnd = new SecureRandom();
        byte[] fileKey = new byte[32];
        rnd.nextBytes(fileKey);
        byte[] pw = passwordBytes(password);

        Dict enc = buildEncryptDict(pw, fileKey, rnd);

        TreeMap<Integer, Indirect> objs = p.objects;
        int maxNum = objs.isEmpty() ? 0 : objs.lastKey();
        int encNum = maxNum + 1;

        Writer w = new Writer(out);
        w.raw("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1));
        long[] offsets = new long[encNum + 1];
        int[] gens = new int[encNum + 1];
        Crypt crypt = new Crypt(fileKey, rnd);
        for (Indirect o : objs.values()) {
            offsets[o.num] = w.pos;
            gens[o.num] = o.gen;
            w.ascii(o.num + " " + o.gen + " obj\n");
            if (o.value instanceof Dict && (o.stream != null || o.hasStream)) {
                byte[] data = crypt.encrypt(streamOf(pdf, o));
                Dict d = (Dict) o.value;
                d.map.put("/Length", new Num(Integer.toString(data.length)));
                w.obj(d, crypt);
                w.ascii("\nstream\n");
                w.raw(data);
                w.ascii("\nendstream");
            } else {
                w.obj(o.value, crypt);
            }
            w.ascii("\nendobj\n");
        }
        offsets[encNum] = w.pos;
        w.ascii(encNum + " 0 obj\n");
        w.obj(enc, null); // the encryption dictionary itself is never encrypted
        w.ascii("\nendobj\n");

        long xref = w.pos;
        StringBuilder sb = new StringBuilder();
        sb.append("xref\n0 ").append(encNum + 1).append('\n');
        sb.append("0000000000 65535 f \n");
        for (int i = 1; i <= encNum; i++) {
            if (offsets[i] > 0 || i == encNum) sb.append(String.format("%010d %05d n \n", offsets[i], gens[i]));
            else sb.append("0000000000 00001 f \n");
        }
        w.ascii(sb.toString());
        Dict t = new Dict();
        t.map.put("/Size", new Num(Integer.toString(encNum + 1)));
        t.map.put("/Root", p.trailer.map.get("/Root"));
        if (p.trailer.map.containsKey("/Info")) t.map.put("/Info", p.trailer.map.get("/Info"));
        Obj id = p.trailer.map.get("/ID");
        if (id == null) {
            byte[] a = new byte[16];
            rnd.nextBytes(a);
            Arr arr = new Arr();
            arr.items.add(new Str(a));
            arr.items.add(new Str(a.clone()));
            id = arr;
        }
        t.map.put("/ID", id);
        t.map.put("/Encrypt", new Ref(encNum, 0));
        w.ascii("trailer\n");
        w.obj(t, null);
        w.ascii("\nstartxref\n" + xref + "\n%%EOF\n");
        w.flush();
    }

    static byte[] passwordBytes(String password) {
        byte[] b = password.getBytes(StandardCharsets.UTF_8);
        return b.length > 127 ? Arrays.copyOf(b, 127) : b;
    }

    // ------------------------------------------------------------------ security handler (R6)

    private static Dict buildEncryptDict(byte[] pw, byte[] fileKey, SecureRandom rnd) throws IOException {
        try {
            byte[] uvs = new byte[8], uks = new byte[8], ovs = new byte[8], oks = new byte[8];
            rnd.nextBytes(uvs); rnd.nextBytes(uks); rnd.nextBytes(ovs); rnd.nextBytes(oks);
            byte[] u = concat(hash2B(pw, uvs, new byte[0]), uvs, uks);
            byte[] ue = aesNoPad(hash2B(pw, uks, new byte[0]), fileKey);
            // owner password = the same password (it only matters for changing permissions)
            byte[] o = concat(hash2B(pw, ovs, u), ovs, oks);
            byte[] oe = aesNoPad(hash2B(pw, oks, u), fileKey);
            int pval = -4; // every permission
            byte[] perms = new byte[16];
            for (int i = 0; i < 4; i++) perms[i] = (byte) (pval >> (8 * i));
            perms[4] = perms[5] = perms[6] = perms[7] = (byte) 0xFF;
            perms[8] = 'T'; perms[9] = 'a'; perms[10] = 'd'; perms[11] = 'b';
            byte[] tail = new byte[4];
            rnd.nextBytes(tail);
            System.arraycopy(tail, 0, perms, 12, 4);
            Cipher ecb = Cipher.getInstance("AES/ECB/NoPadding");
            ecb.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(fileKey, "AES"));
            byte[] permsEnc = ecb.doFinal(perms);

            Dict cf = new Dict();
            Dict std = new Dict();
            std.map.put("/AuthEvent", new Name("/DocOpen"));
            std.map.put("/CFM", new Name("/AESV3"));
            std.map.put("/Length", new Num("32"));
            cf.map.put("/StdCF", std);
            Dict d = new Dict();
            d.map.put("/Filter", new Name("/Standard"));
            d.map.put("/V", new Num("5"));
            d.map.put("/R", new Num("6"));
            d.map.put("/Length", new Num("256"));
            d.map.put("/CF", cf);
            d.map.put("/StmF", new Name("/StdCF"));
            d.map.put("/StrF", new Name("/StdCF"));
            d.map.put("/O", new Str(o));
            d.map.put("/U", new Str(u));
            d.map.put("/OE", new Str(oe));
            d.map.put("/UE", new Str(ue));
            d.map.put("/P", new Num(Integer.toString(pval)));
            d.map.put("/Perms", new Str(permsEnc));
            d.map.put("/EncryptMetadata", new Kw("true"));
            return d;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /** ISO 32000-2 algorithm 2.B (hash for revision 6). */
    static byte[] hash2B(byte[] pw, byte[] salt, byte[] udata) throws Exception {
        byte[] k = MessageDigest.getInstance("SHA-256").digest(concat(pw, salt, udata));
        Cipher aes = Cipher.getInstance("AES/CBC/NoPadding");
        int round = 0;
        while (true) {
            byte[] block = concat(pw, k, udata);
            byte[] k1 = new byte[block.length * 64];
            for (int i = 0; i < 64; i++) System.arraycopy(block, 0, k1, i * block.length, block.length);
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Arrays.copyOf(k, 16), "AES"),
                new IvParameterSpec(Arrays.copyOfRange(k, 16, 32)));
            byte[] e = aes.doFinal(k1);
            int sum = 0;
            for (int i = 0; i < 16; i++) sum += e[i] & 0xFF;
            String alg = sum % 3 == 0 ? "SHA-256" : sum % 3 == 1 ? "SHA-384" : "SHA-512";
            k = MessageDigest.getInstance(alg).digest(e);
            round++;
            if (round >= 64 && (e[e.length - 1] & 0xFF) <= round - 32) break;
        }
        return Arrays.copyOf(k, 32);
    }

    private static byte[] aesNoPad(byte[] key, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
        return c.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int i = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, i, p.length); i += p.length; }
        return out;
    }

    /** AESV3 object encryption: random IV, then AES-256-CBC with PKCS#7 padding. */
    static final class Crypt {
        final SecretKeySpec key;
        final SecureRandom rnd;
        final Cipher c;
        Crypt(byte[] k, SecureRandom rnd) throws IOException {
            key = new SecretKeySpec(k, "AES");
            this.rnd = rnd;
            try { c = Cipher.getInstance("AES/CBC/PKCS5Padding"); } catch (Exception e) { throw new IOException(e); }
        }
        byte[] encrypt(byte[] data) throws IOException {
            try {
                byte[] iv = new byte[16];
                rnd.nextBytes(iv);
                c.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(iv));
                return concat(iv, c.doFinal(data));
            } catch (Exception e) {
                throw new IOException(e);
            }
        }
    }

    // ------------------------------------------------------------------ writer

    static final class Writer {
        final OutputStream out;
        long pos;
        Writer(OutputStream out) { this.out = out; }
        void raw(byte[] b) throws IOException { out.write(b); pos += b.length; }
        void ascii(String s) throws IOException { raw(s.getBytes(StandardCharsets.ISO_8859_1)); }
        void flush() throws IOException { out.flush(); }

        void obj(Obj o, Crypt crypt) throws IOException {
            if (o instanceof Dict) {
                ascii("<<");
                for (Map.Entry<String, Obj> e : ((Dict) o).map.entrySet()) {
                    ascii(e.getKey());
                    ascii(" ");
                    obj(e.getValue(), crypt);
                    ascii(" ");
                }
                ascii(">>");
            } else if (o instanceof Arr) {
                ascii("[");
                boolean first = true;
                for (Obj i : ((Arr) o).items) {
                    if (!first) ascii(" ");
                    first = false;
                    obj(i, crypt);
                }
                ascii("]");
            } else if (o instanceof Str) {
                byte[] v = ((Str) o).v;
                if (crypt != null) v = crypt.encrypt(v);
                StringBuilder sb = new StringBuilder(v.length * 2 + 2).append('<');
                for (byte b : v) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
                ascii(sb.append('>').toString());
            } else if (o instanceof Ref) {
                ascii(((Ref) o).n + " " + ((Ref) o).g + " R");
            } else if (o instanceof Name) {
                ascii(((Name) o).raw);
            } else if (o instanceof Num) {
                ascii(((Num) o).raw);
            } else if (o instanceof Kw) {
                ascii(((Kw) o).raw);
            } else {
                ascii("null");
            }
        }
    }

    // ------------------------------------------------------------------ parser

    static final class Parser {
        final PdfBytes b;
        /** Bytes in [b]. */
        final int n;
        int i;
        /** By object number. Read as asked for when the file's cross-reference sections could be read ([lazy]). */
        final Objects objects = new Objects();
        /** False: only object streams keep their data (enough to read the page tree, far less memory). */
        boolean keepStreams = true;
        /**
         * Read top to bottom even with [keepStreams] off: every object, its stream's place in the
         * file noted ([Indirect#streamStart]), for what rewrites all of it a stream at a time.
         */
        boolean scan = false;
        Dict trailer;

        /**
         * Objects are read where the cross-reference sections say, when they are first asked for;
         * nothing else of the file is looked at (a big scan is mostly pictures, never touched).
         * Only with [keepStreams] off; when a section is not where it says, the file is read top
         * to bottom after all ([rescan]).
         */
        private boolean lazy;
        private boolean unpackAsked;
        private boolean encryptedFile;
        /** Number → {1, offset, generation}, {2, object stream, index} or {0} (free), the newest section's. */
        private HashMap<Integer, long[]> xref;
        private HashSet<Integer> xrefStreams;
        private HashMap<Integer, ObjStm> objStms;

        Parser(byte[] b) { this(PdfBytes.of(b)); }

        Parser(PdfBytes b) { this.b = b; this.n = b.length; }

        /** The object table: looks an object up in the file the first time it is asked for. */
        final class Objects extends TreeMap<Integer, Indirect> {
            private final HashSet<Integer> gone = new HashSet<>();
            private boolean all;

            Indirect known(int k) { return super.get(k); }
            void loaded(int k, Indirect v) { super.put(k, v); }
            void forget() { super.clear(); gone.clear(); all = false; }
            int highestKnown() { Map.Entry<Integer, Indirect> e = super.lastEntry(); return e == null ? 0 : e.getKey(); }

            @Override public Indirect get(Object k) {
                Indirect v = super.get(k);
                if (v != null || !lazy || all || !(k instanceof Integer)) return v;
                return load((Integer) k);
            }
            @Override public boolean containsKey(Object k) { return get(k) != null; }
            @Override public Indirect put(Integer k, Indirect v) { gone.remove(k); return super.put(k, v); }
            @Override public Indirect remove(Object k) {
                if (k instanceof Integer) gone.add((Integer) k);
                return super.remove(k);
            }
            @Override public java.util.Collection<Indirect> values() { loadAll(); return super.values(); }
            @Override public java.util.Set<Map.Entry<Integer, Indirect>> entrySet() { loadAll(); return super.entrySet(); }
            @Override public java.util.Set<Integer> keySet() { loadAll(); return super.keySet(); }
            @Override public java.util.NavigableSet<Integer> navigableKeySet() { loadAll(); return super.navigableKeySet(); }
            @Override public Integer firstKey() { loadAll(); return super.firstKey(); }
            @Override public Integer lastKey() { loadAll(); return super.lastKey(); }
            @Override public boolean isEmpty() { loadAll(); return super.isEmpty(); }
            @Override public int size() { loadAll(); return super.size(); }
        }

        /** The highest object number in use (0 if none), without reading every object. */
        int maxNum() {
            if (!lazy) return objects.isEmpty() ? 0 : objects.lastKey();
            int m = 0;
            for (Map.Entry<Integer, long[]> e : xref.entrySet()) if (e.getValue()[0] != 0) m = Math.max(m, e.getKey());
            m = Math.max(m, objects.highestKnown());
            return m;
        }

        static boolean ws(int c) { return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32; }
        static boolean delim(int c) { return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%'; }

        void skipWs() {
            while (i < n) {
                int c = b.at(i);
                if (ws(c)) i++;
                else if (c == '%') { while (i < n && b.at(i) != '\n' && b.at(i) != '\r') i++; }
                else break;
            }
        }

        String word() {
            int s = i;
            while (i < n && !ws(b.at(i)) && !delim(b.at(i))) i++;
            return b.ascii(s, i);
        }

        boolean isInt(String s) {
            if (s.isEmpty()) return false;
            for (int k = 0; k < s.length(); k++) if (!Character.isDigit(s.charAt(k))) return false;
            return true;
        }

        /**
         * Reads the file's object table: from its cross-reference sections when [keepStreams] is
         * off and they can be read (objects then read when asked for), else top to bottom.
         */
        void parseFile() throws IOException {
            if (!keepStreams && !scan && readXref()) return;
            lazy = false;
            scanFile();
        }

        /** Walks the file top to bottom: objects (later ones replace earlier), xref, trailers. */
        private void scanFile() throws IOException {
            i = 0;
            while (true) {
                skipWs();
                if (i >= n) break;
                int start = i;
                int c = b.at(i);
                if (delim(c)) { i++; continue; }
                String w = word();
                if (w.isEmpty()) { i++; continue; }
                if (isInt(w)) {
                    int save = i;
                    skipWs();
                    String g = word();
                    skipWs();
                    String kw = word();
                    if (isInt(g) && kw.equals("obj")) {
                        Indirect o = new Indirect(Integer.parseInt(w), Integer.parseInt(g));
                        readIndirectBody(o);
                        objects.put(o.num, o);
                        continue;
                    }
                    i = save;
                } else if (w.equals("trailer")) {
                    skipWs();
                    Obj t = value();
                    if (t instanceof Dict) mergeTrailer((Dict) t);
                } else if (w.equals("xref")) {
                    // skip the table: lines of numbers and n/f until "trailer"
                    while (i < n) {
                        skipWs();
                        int s = i;
                        String x = word();
                        if (x.equals("trailer") || x.isEmpty() && i >= n) { i = s; break; }
                        if (x.isEmpty()) i++;
                    }
                }
                if (i == start) i++;
            }
            // cross-reference streams carry the trailer keys
            for (Indirect o : new ArrayList<>(objects.values())) {
                if (o.value instanceof Dict && isType((Dict) o.value, "/XRef")) {
                    if (trailer == null) mergeTrailer((Dict) o.value);
                    objects.remove(o.num);
                }
            }
        }

        private void mergeTrailer(Dict t) {
            if (trailer == null) trailer = new Dict();
            for (Map.Entry<String, Obj> e : t.map.entrySet()) {
                String k = e.getKey();
                if (k.equals("/Root") || k.equals("/Info") || k.equals("/ID") || k.equals("/Encrypt")) trailer.map.put(k, e.getValue());
            }
        }

        // ---- reading by the cross-reference sections

        /** Offset after the last "startxref" (in the last 2 KB), or -1. */
        static long lastStartXref(PdfBytes b) {
            int from = Math.max(0, b.length - 2048);
            String tail = b.ascii(from, b.length);
            int k = tail.lastIndexOf("startxref");
            if (k < 0) return -1;
            int s = k + 9;
            while (s < tail.length() && !Character.isDigit(tail.charAt(s))) s++;
            int e = s;
            while (e < tail.length() && Character.isDigit(tail.charAt(e))) e++;
            if (e == s || e - s > 12) return -1;
            long v = Long.parseLong(tail.substring(s, e));
            return v < b.length ? v : -1;
        }

        /** The cross-reference sections, newest first: true when they, the trailer and the catalog can be read. */
        private boolean readXref() {
            try {
                long at = lastStartXref(b);
                if (at < 0) return false;
                xref = new HashMap<>();
                xrefStreams = new HashSet<>();
                objStms = new HashMap<>();
                trailer = new Dict();
                HashSet<Long> seen = new HashSet<>();
                List<Dict> trailers = new ArrayList<>();
                while (at >= 0 && seen.add(at) && seen.size() <= 4096) {
                    Dict d = section(at);
                    if (d == null) { resetXref(); return false; }
                    trailers.add(d);
                    // a table written for old readers, the rest of it in a stream
                    Obj hybrid = d.map.get("/XRefStm");
                    if (hybrid instanceof Num && section(num(hybrid)) == null) { resetXref(); return false; }
                    Obj prev = d.map.get("/Prev");
                    at = prev instanceof Num ? num(prev) : -1;
                    if (at >= n) at = -1;
                }
                // oldest first, as read top to bottom: the newest section's value, in the order the keys first came
                for (int k = trailers.size() - 1; k >= 0; k--) mergeTrailer(trailers.get(k));
                Obj root = trailer.map.get("/Root");
                if (!(root instanceof Ref) || xref.isEmpty()) { resetXref(); return false; }
                encryptedFile = trailer.map.containsKey("/Encrypt");
                lazy = true;
                Indirect r = objects.get(((Ref) root).n);
                if (!lazy) return true; // read top to bottom after all (rescan): as parseFile would
                if (r == null || !(r.value instanceof Dict)) { lazy = false; resetXref(); return false; }
                return true;
            } catch (IOException | RuntimeException e) {
                lazy = false;
                resetXref();
                return false;
            }
        }

        private void resetXref() {
            xref = null;
            xrefStreams = null;
            objStms = null;
            trailer = null;
            objects.forget();
        }

        private static long num(Obj o) { return (long) Double.parseDouble(((Num) o).raw); }

        private void entry(int num, long[] e) {
            if (num >= 0 && !xref.containsKey(num)) xref.put(num, e);
        }

        /** One cross-reference section (a table, or a stream) at [at] into [xref]: its trailer dictionary, or null. */
        private Dict section(long at) throws IOException {
            if (at < 0 || at >= n) return null;
            i = (int) at;
            skipWs();
            int s = i;
            String w = word();
            if (w.equals("xref")) {
                while (true) {
                    skipWs();
                    if (i >= n) return null;
                    int here = i;
                    String first = word();
                    if (first.equals("trailer")) break;
                    if (!isInt(first)) return null;
                    skipWs();
                    String count = word();
                    if (!isInt(count)) return null;
                    long start = Long.parseLong(first), cnt = Long.parseLong(count);
                    if (start + cnt > 50_000_000L) return null;
                    for (long k = 0; k < cnt; k++) {
                        skipWs();
                        String off = word();
                        skipWs();
                        String gen = word();
                        skipWs();
                        String type = word();
                        if (!isInt(off) || !isInt(gen)) return null;
                        if (type.equals("n")) entry((int) (start + k), new long[] {1, Long.parseLong(off), Long.parseLong(gen)});
                        else if (type.equals("f")) entry((int) (start + k), new long[] {0});
                        else return null;
                    }
                    if (i == here) return null;
                }
                skipWs();
                Obj t = value();
                return t instanceof Dict ? (Dict) t : null;
            }
            // a cross-reference stream: "n g obj << /Type /XRef … >> stream"
            i = s;
            String a = word();
            skipWs();
            String g = word();
            skipWs();
            String kw = word();
            if (!isInt(a) || !isInt(g) || !kw.equals("obj")) return null;
            Indirect o = new Indirect(Integer.parseInt(a), Integer.parseInt(g));
            boolean keep = keepStreams;
            keepStreams = true;
            try {
                readIndirectBody(o);
            } finally {
                keepStreams = keep;
            }
            if (!(o.value instanceof Dict) || o.stream == null || !isType((Dict) o.value, "/XRef")) return null;
            Dict d = (Dict) o.value;
            xrefStreams.add(o.num);
            byte[] data = decoded(d, o.stream);
            if (data == null) return null;
            Obj wo = d.map.get("/W");
            if (!(wo instanceof Arr) || ((Arr) wo).items.size() < 3) return null;
            int[] wd = new int[3];
            for (int k = 0; k < 3; k++) {
                Obj x = ((Arr) wo).items.get(k);
                if (!(x instanceof Num)) return null;
                wd[k] = (int) num(x);
                if (wd[k] < 0 || wd[k] > 8) return null;
            }
            int row = wd[0] + wd[1] + wd[2];
            if (row == 0) return null;
            List<long[]> ranges = new ArrayList<>();
            Obj idx = d.map.get("/Index");
            if (idx instanceof Arr) {
                List<Obj> it = ((Arr) idx).items;
                for (int k = 0; k + 1 < it.size(); k += 2) {
                    if (!(it.get(k) instanceof Num) || !(it.get(k + 1) instanceof Num)) return null;
                    ranges.add(new long[] {num(it.get(k)), num(it.get(k + 1))});
                }
            } else {
                Obj sz = d.map.get("/Size");
                if (!(sz instanceof Num)) return null;
                ranges.add(new long[] {0, num(sz)});
            }
            int p = 0;
            for (long[] r : ranges) {
                if (r[0] + r[1] > 50_000_000L) return null;
                for (long k = 0; k < r[1]; k++) {
                    if (p + row > data.length) return null;
                    long type = wd[0] == 0 ? 1 : field(data, p, wd[0]);
                    long f2 = field(data, p + wd[0], wd[1]);
                    long f3 = field(data, p + wd[0] + wd[1], wd[2]);
                    p += row;
                    int number = (int) (r[0] + k);
                    if (type == 0) entry(number, new long[] {0});
                    else if (type == 1) entry(number, new long[] {1, f2, f3});
                    else if (type == 2) entry(number, new long[] {2, f2, f3});
                    // other types: reserved, as if absent
                }
            }
            return d;
        }

        private static long field(byte[] d, int at, int w) {
            long v = 0;
            for (int k = 0; k < w; k++) v = (v << 8) | (d[at + k] & 0xFF);
            return v;
        }

        /** A cross-reference or object stream's data: unfiltered or Flate, with a PNG predictor or none. */
        private static byte[] decoded(Dict d, byte[] raw) throws IOException {
            Obj f = d.map.get("/Filter");
            if (f instanceof Arr && ((Arr) f).items.size() == 1) f = ((Arr) f).items.get(0);
            Obj parms = d.map.get("/DecodeParms");
            if (parms instanceof Arr && ((Arr) parms).items.size() == 1) parms = ((Arr) parms).items.get(0);
            byte[] data;
            if (f == null) data = raw;
            else if (f instanceof Name && ((Name) f).raw.equals("/FlateDecode")) data = inflate(raw);
            else return null;
            if (!(parms instanceof Dict)) return data;
            Obj pr = ((Dict) parms).map.get("/Predictor");
            int predictor = pr instanceof Num ? (int) num(pr) : 1;
            if (predictor == 1) return data;
            if (predictor < 10) return null;
            Obj co = ((Dict) parms).map.get("/Columns");
            int cols = co instanceof Num ? (int) num(co) : 1;
            Obj cl = ((Dict) parms).map.get("/Colors");
            int colors = cl instanceof Num ? (int) num(cl) : 1;
            Obj bp = ((Dict) parms).map.get("/BitsPerComponent");
            int bpc = bp instanceof Num ? (int) num(bp) : 8;
            int bpp = Math.max(1, colors * bpc / 8);
            int width = (cols * colors * bpc + 7) / 8;
            if (width <= 0) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
            byte[] prev = new byte[width], cur = new byte[width];
            for (int at = 0; at + 1 + width <= data.length; at += 1 + width) {
                int type = data[at] & 0xFF;
                for (int k = 0; k < width; k++) {
                    int x = data[at + 1 + k] & 0xFF;
                    int left = k >= bpp ? cur[k - bpp] & 0xFF : 0;
                    int up = prev[k] & 0xFF;
                    int ul = k >= bpp ? prev[k - bpp] & 0xFF : 0;
                    switch (type) {
                        case 0: break;
                        case 1: x += left; break;
                        case 2: x += up; break;
                        case 3: x += (left + up) / 2; break;
                        case 4: {
                            int pp = left + up - ul;
                            int pa = Math.abs(pp - left), pb = Math.abs(pp - up), pc = Math.abs(pp - ul);
                            x += pa <= pb && pa <= pc ? left : pb <= pc ? up : ul;
                            break;
                        }
                        default: return null;
                    }
                    cur[k] = (byte) x;
                }
                out.write(cur, 0, width);
                byte[] t = prev; prev = cur; cur = t;
            }
            return out.toByteArray();
        }

        /** Object [num] read from where the sections say, into [objects]; null when there is none. */
        private Indirect load(int num) {
            if (objects.gone.contains(num)) return null;
            long[] e = xref.get(num);
            if (e == null || e[0] == 0) return null;
            Indirect o;
            try {
                o = e[0] == 1 ? readAt(num, e[1]) : fromStream(num, (int) e[1], (int) e[2]);
            } catch (IOException | RuntimeException ex) {
                return rescan() ? objects.known(num) : null;
            }
            if (o != null) objects.loaded(num, o);
            return o;
        }

        private Indirect readAt(int num, long off) throws IOException {
            if (off < 0 || off >= n) throw new IOException("object " + num + " out of the file");
            int save = i;
            try {
                i = (int) off;
                skipWs();
                String a = word();
                skipWs();
                String g = word();
                skipWs();
                String kw = word();
                if (!isInt(a) || !isInt(g) || !kw.equals("obj") || Integer.parseInt(a) != num) throw new IOException("object " + num + " is not where the file says");
                Indirect o = new Indirect(num, Integer.parseInt(g));
                readIndirectBody(o);
                return o;
            } finally {
                i = save;
            }
        }

        /** An object stream's objects, parsed once. */
        private final class ObjStm {
            final Parser sub;
            final int first;
            final int[] nums, offs;

            ObjStm(Indirect c) throws IOException {
                Dict d = (Dict) c.value;
                byte[] data = decoded(d, c.stream);
                if (data == null) throw new IOException("object stream filter");
                int count = (int) num(d.map.get("/N"));
                first = (int) num(d.map.get("/First"));
                sub = new Parser(data);
                nums = new int[count];
                offs = new int[count];
                for (int k = 0; k < count; k++) {
                    sub.skipWs(); nums[k] = Integer.parseInt(sub.word());
                    sub.skipWs(); offs[k] = Integer.parseInt(sub.word());
                }
            }

            Indirect object(int num, int index) throws IOException {
                int k = index >= 0 && index < nums.length && nums[index] == num ? index : -1;
                for (int m = 0; k < 0 && m < nums.length; m++) if (nums[m] == num) k = m;
                if (k < 0) throw new IOException("object " + num + " not in its object stream");
                sub.i = first + offs[k];
                Indirect io = new Indirect(num, 0);
                io.value = sub.value();
                return io;
            }
        }

        private Indirect fromStream(int num, int stm, int index) throws IOException {
            // an encrypted file's object streams are not read here (as without unpackObjectStreams)
            if (encryptedFile) return null;
            ObjStm s = objStms.get(stm);
            if (s == null) {
                long[] e = xref.get(stm);
                if (e == null || e[0] != 1) throw new IOException("object stream " + stm + " not in the file");
                boolean keep = keepStreams;
                Indirect c;
                keepStreams = true;
                try {
                    c = readAt(stm, e[1]);
                } finally {
                    keepStreams = keep;
                }
                if (!(c.value instanceof Dict) || c.stream == null) throw new IOException("object stream " + stm + " unreadable");
                s = new ObjStm(c);
                objStms.put(stm, s);
            }
            return s.object(num, index);
        }

        /** Every object of the file read (for what goes through all of them). */
        private void loadAll() {
            if (!lazy || objects.all) return;
            HashSet<Integer> containers = new HashSet<>();
            for (long[] e : xref.values()) if (e[0] == 2) containers.add((int) e[1]);
            List<Integer> nums = new ArrayList<>(xref.keySet());
            java.util.Collections.sort(nums);
            for (int num : nums) {
                if (xrefStreams.contains(num) || (!encryptedFile && containers.contains(num))) continue;
                if (objects.known(num) == null) load(num);
                if (!lazy) return; // read top to bottom instead
            }
            objects.all = true;
        }

        /** The sections were wrong somewhere: the whole file read top to bottom after all. True if that worked. */
        private boolean rescan() {
            lazy = false;
            xref = null;
            xrefStreams = null;
            objStms = null;
            objects.forget();
            Dict had = trailer;
            trailer = null;
            int save = i;
            try {
                scanFile();
                if (unpackAsked) unpackScanned();
                return true;
            } catch (IOException | RuntimeException e) {
                if (trailer == null) trailer = had;
                return false;
            } finally {
                i = save;
            }
        }

        // ---- objects

        static boolean isType(Dict d, String type) {
            Obj t = d.map.get("/Type");
            return t instanceof Name && ((Name) t).raw.equals(type);
        }

        void readIndirectBody(Indirect o) throws IOException {
            skipWs();
            o.value = value();
            skipWs();
            int save = i;
            String kw = word();
            if (kw.equals("stream") && o.value instanceof Dict) {
                if (i < n && b.at(i) == '\r') i++;
                if (i < n && b.at(i) == '\n') i++;
                int dataStart = i;
                int len = streamLength((Dict) o.value);
                int end = dataStart + len;
                if (len < 0 || end > n || end < dataStart || !endstreamAt(end)) end = findEndstream(dataStart);
                o.hasStream = true;
                o.streamStart = dataStart;
                o.streamEnd = end;
                if (keepStreams || isType((Dict) o.value, "/ObjStm")) o.stream = b.slice(dataStart, end);
                i = end;
                skipWs();
                word(); // endstream
                skipWs();
                save = i;
                kw = word();
            }
            if (!kw.equals("endobj")) i = save;
        }

        private boolean endstreamAt(int p) {
            int k = p;
            while (k < n && ws(b.at(k))) k++;
            return startsWith(k, "endstream");
        }

        private int findEndstream(int from) throws IOException {
            for (int k = from; k + 9 <= n; k++) {
                if (b.at(k) == 'e' && startsWith(k, "endstream")) {
                    int e = k;
                    if (e > from && b.at(e - 1) == '\n') e--;
                    if (e > from && b.at(e - 1) == '\r') e--;
                    return e;
                }
            }
            throw new IOException("stream data is incomplete");
        }

        private boolean startsWith(int p, String s) {
            if (p < 0 || p + s.length() > n) return false;
            for (int k = 0; k < s.length(); k++) if (b.at(p + k) != s.charAt(k)) return false;
            return true;
        }

        private int streamLength(Dict d) {
            Obj l = d.map.get("/Length");
            if (l instanceof Num) {
                try { return (int) Double.parseDouble(((Num) l).raw); } catch (NumberFormatException e) { return -1; }
            }
            if (l instanceof Ref) {
                Integer v = lengthFromRef((Ref) l);
                return v == null ? -1 : v;
            }
            return -1;
        }

        /** Resolves an indirect /Length: the object if known (or where the sections say), else "n g obj <int>" anywhere in the file. */
        private Integer lengthFromRef(Ref r) {
            Indirect known = objects.get(r.n);
            if (known != null && known.value instanceof Num) {
                try { return (int) Double.parseDouble(((Num) known.value).raw); } catch (NumberFormatException e) { return null; }
            }
            if (lazy) return null; // the stream's end is looked for instead
            String head = r.n + " " + r.g + " obj";
            byte[] h = head.getBytes(StandardCharsets.ISO_8859_1);
            outer:
            for (int k = 0; k + h.length < n; k++) {
                if (b.at(k) != (h[0] & 0xFF)) continue;
                for (int m = 1; m < h.length; m++) if (b.at(k + m) != (h[m] & 0xFF)) continue outer;
                if (k > 0 && !ws(b.at(k - 1))) continue;
                int save = i;
                i = k + h.length;
                skipWs();
                String num = word();
                i = save;
                if (isInt(num)) return Integer.parseInt(num);
            }
            return null;
        }

        Obj value() throws IOException {
            skipWs();
            if (i >= n) throw new IOException("unexpected end of file");
            int c = b.at(i);
            if (c == '/') {
                int s = i++;
                while (i < n && !ws(b.at(i)) && !delim(b.at(i))) i++;
                return new Name(b.ascii(s, i));
            }
            if (c == '<') {
                if (i + 1 < n && b.at(i + 1) == '<') {
                    i += 2;
                    Dict d = new Dict();
                    while (true) {
                        skipWs();
                        if (i + 1 < n && b.at(i) == '>' && b.at(i + 1) == '>') { i += 2; break; }
                        if (i >= n) throw new IOException("unterminated dictionary");
                        Obj k = value();
                        if (!(k instanceof Name)) continue;
                        Obj v = value();
                        d.map.put(((Name) k).raw, v);
                    }
                    return d;
                }
                i++;
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                int hi = -1;
                while (i < n && b.at(i) != '>') {
                    int d = Character.digit(b.at(i), 16);
                    i++;
                    if (d < 0) continue;
                    if (hi < 0) hi = d; else { bo.write(hi * 16 + d); hi = -1; }
                }
                if (hi >= 0) bo.write(hi * 16);
                i++;
                return new Str(bo.toByteArray());
            }
            if (c == '(') return new Str(literal());
            if (c == '[') {
                i++;
                Arr a = new Arr();
                while (true) {
                    skipWs();
                    if (i >= n) throw new IOException("unterminated array");
                    if (b.at(i) == ']') { i++; break; }
                    a.items.add(value());
                }
                return a;
            }
            String w = word();
            if (w.isEmpty()) { i++; return new Kw("null"); }
            if (isInt(w)) {
                // maybe "n g R"
                int save = i;
                skipWs();
                String g = word();
                if (isInt(g)) {
                    skipWs();
                    if (i < n && b.at(i) == 'R' && (i + 1 >= n || ws(b.at(i + 1)) || delim(b.at(i + 1)))) {
                        i++;
                        return new Ref(Integer.parseInt(w), Integer.parseInt(g));
                    }
                }
                i = save;
                return new Num(w);
            }
            if (w.equals("true") || w.equals("false") || w.equals("null")) return new Kw(w);
            if (!w.isEmpty() && (Character.isDigit(w.charAt(0)) || w.charAt(0) == '-' || w.charAt(0) == '+' || w.charAt(0) == '.')) return new Num(w);
            return new Kw(w);
        }

        private byte[] literal() {
            i++; // (
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            int depth = 1;
            while (i < n) {
                int c = b.at(i++);
                if (c == '\\') {
                    if (i >= n) break;
                    int e = b.at(i++);
                    switch (e) {
                        case 'n': bo.write('\n'); break;
                        case 'r': bo.write('\r'); break;
                        case 't': bo.write('\t'); break;
                        case 'b': bo.write('\b'); break;
                        case 'f': bo.write('\f'); break;
                        case '\r': if (i < n && b.at(i) == '\n') i++; break; // line continuation
                        case '\n': break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                for (int k = 0; k < 2 && i < n && b.at(i) >= '0' && b.at(i) <= '7'; k++) v = v * 8 + (b.at(i++) - '0');
                                bo.write(v & 0xFF);
                            } else bo.write(e);
                    }
                } else if (c == '(') { depth++; bo.write(c); }
                else if (c == ')') { if (--depth == 0) break; bo.write(c); }
                else bo.write(c);
            }
            return bo.toByteArray();
        }

        /** Object streams become plain objects (their contents are then encrypted per object). */
        void unpackObjectStreams() throws IOException {
            unpackAsked = true;
            if (lazy) return; // read from them when asked for
            unpackScanned();
        }

        private void unpackScanned() throws IOException {
            for (Indirect o : new ArrayList<>(objects.values())) {
                if (o.stream == null || !(o.value instanceof Dict) || !isType((Dict) o.value, "/ObjStm")) continue;
                Dict d = (Dict) o.value;
                // compressed as a rule; a writer may leave it plain
                Obj f = d.map.get("/Filter");
                if (f instanceof Arr && ((Arr) f).items.size() == 1) f = ((Arr) f).items.get(0);
                byte[] data;
                if (f == null) data = o.stream;
                else if (f instanceof Name && ((Name) f).raw.equals("/FlateDecode")) data = inflate(o.stream);
                else throw new IOException("object stream filter");
                int cnt = (int) Double.parseDouble(((Num) d.map.get("/N")).raw);
                int first = (int) Double.parseDouble(((Num) d.map.get("/First")).raw);
                Parser sub = new Parser(data);
                int[] nums = new int[cnt], offs = new int[cnt];
                for (int k = 0; k < cnt; k++) {
                    sub.skipWs(); nums[k] = Integer.parseInt(sub.word());
                    sub.skipWs(); offs[k] = Integer.parseInt(sub.word());
                }
                for (int k = 0; k < cnt; k++) {
                    sub.i = first + offs[k];
                    Indirect io = new Indirect(nums[k], 0);
                    io.value = sub.value();
                    // an object written later in the file (an update) wins
                    if (!objects.containsKey(nums[k]) || objects.get(nums[k]) == o) objects.put(nums[k], io);
                    else if (!objects.containsKey(nums[k])) objects.put(nums[k], io);
                }
                objects.remove(o.num);
            }
        }

        static byte[] inflate(byte[] in) throws IOException {
            Inflater inf = new Inflater();
            inf.setInput(in);
            ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(64, Math.min(in.length, 1 << 24) * 3));
            byte[] buf = new byte[65536];
            try {
                while (!inf.finished()) {
                    int k = inf.inflate(buf);
                    if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                    bo.write(buf, 0, k);
                }
            } catch (java.util.zip.DataFormatException e) {
                throw new IOException("can't inflate object stream");
            } finally {
                inf.end();
            }
            return bo.toByteArray();
        }
    }
}
