package app.lumilipdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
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

    // ------------------------------------------------------------------ public entry

    /** Encrypts [pdf] (must be unencrypted) with [password] for opening; all permissions granted. */
    public static void encrypt(byte[] pdf, String password, OutputStream out) throws IOException {
        Parser p = new Parser(pdf);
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
            if (o.stream != null) {
                byte[] data = crypt.encrypt(o.stream);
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
        final byte[] b;
        int i;
        final TreeMap<Integer, Indirect> objects = new TreeMap<>();
        /** False: only object streams keep their data (enough to read the page tree, far less memory). */
        boolean keepStreams = true;
        Dict trailer;

        Parser(byte[] b) { this.b = b; }

        static boolean ws(int c) { return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32; }
        static boolean delim(int c) { return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%'; }

        void skipWs() {
            while (i < b.length) {
                int c = b[i] & 0xFF;
                if (ws(c)) i++;
                else if (c == '%') { while (i < b.length && b[i] != '\n' && b[i] != '\r') i++; }
                else break;
            }
        }

        String word() {
            int s = i;
            while (i < b.length && !ws(b[i] & 0xFF) && !delim(b[i] & 0xFF)) i++;
            return new String(b, s, i - s, StandardCharsets.ISO_8859_1);
        }

        boolean isInt(String s) {
            if (s.isEmpty()) return false;
            for (int k = 0; k < s.length(); k++) if (!Character.isDigit(s.charAt(k))) return false;
            return true;
        }

        /** Walks the file top to bottom: objects (later ones replace earlier), xref, trailers. */
        void parseFile() throws IOException {
            i = 0;
            while (true) {
                skipWs();
                if (i >= b.length) break;
                int start = i;
                int c = b[i] & 0xFF;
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
                    while (i < b.length) {
                        skipWs();
                        int s = i;
                        String x = word();
                        if (x.equals("trailer") || x.isEmpty() && i >= b.length) { i = s; break; }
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
                if (i < b.length && b[i] == '\r') i++;
                if (i < b.length && b[i] == '\n') i++;
                int dataStart = i;
                int len = streamLength((Dict) o.value);
                int end = dataStart + len;
                if (len < 0 || end > b.length || !endstreamAt(end)) end = findEndstream(dataStart);
                o.hasStream = true;
                o.streamStart = dataStart;
                o.streamEnd = end;
                if (keepStreams || isType((Dict) o.value, "/ObjStm")) o.stream = Arrays.copyOfRange(b, dataStart, end);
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
            while (k < b.length && ws(b[k] & 0xFF)) k++;
            return startsWith(k, "endstream");
        }

        private int findEndstream(int from) throws IOException {
            for (int k = from; k + 9 <= b.length; k++) {
                if (startsWith(k, "endstream")) {
                    int e = k;
                    if (e > from && b[e - 1] == '\n') e--;
                    if (e > from && b[e - 1] == '\r') e--;
                    return e;
                }
            }
            throw new IOException("stream data is incomplete");
        }

        private boolean startsWith(int p, String s) {
            if (p + s.length() > b.length) return false;
            for (int k = 0; k < s.length(); k++) if (b[p + k] != s.charAt(k)) return false;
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

        /** Resolves an indirect /Length by finding "n g obj <int>" anywhere in the file. */
        private Integer lengthFromRef(Ref r) {
            Indirect known = objects.get(r.n);
            if (known != null && known.value instanceof Num) return (int) Double.parseDouble(((Num) known.value).raw);
            String head = r.n + " " + r.g + " obj";
            byte[] h = head.getBytes(StandardCharsets.ISO_8859_1);
            outer:
            for (int k = 0; k + h.length < b.length; k++) {
                for (int m = 0; m < h.length; m++) if (b[k + m] != h[m]) continue outer;
                if (k > 0 && !ws(b[k - 1] & 0xFF)) continue;
                int save = i;
                i = k + h.length;
                skipWs();
                String n = word();
                i = save;
                if (isInt(n)) return Integer.parseInt(n);
            }
            return null;
        }

        Obj value() throws IOException {
            skipWs();
            if (i >= b.length) throw new IOException("unexpected end of file");
            int c = b[i] & 0xFF;
            if (c == '/') {
                int s = i++;
                while (i < b.length && !ws(b[i] & 0xFF) && !delim(b[i] & 0xFF)) i++;
                return new Name(new String(b, s, i - s, StandardCharsets.ISO_8859_1));
            }
            if (c == '<') {
                if (i + 1 < b.length && b[i + 1] == '<') {
                    i += 2;
                    Dict d = new Dict();
                    while (true) {
                        skipWs();
                        if (i + 1 < b.length && b[i] == '>' && b[i + 1] == '>') { i += 2; break; }
                        if (i >= b.length) throw new IOException("unterminated dictionary");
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
                while (i < b.length && b[i] != '>') {
                    int d = Character.digit(b[i] & 0xFF, 16);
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
                    if (i >= b.length) throw new IOException("unterminated array");
                    if (b[i] == ']') { i++; break; }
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
                    if (i < b.length && b[i] == 'R' && (i + 1 >= b.length || ws(b[i + 1] & 0xFF) || delim(b[i + 1] & 0xFF))) {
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
            while (i < b.length) {
                int c = b[i++] & 0xFF;
                if (c == '\\') {
                    if (i >= b.length) break;
                    int e = b[i++] & 0xFF;
                    switch (e) {
                        case 'n': bo.write('\n'); break;
                        case 'r': bo.write('\r'); break;
                        case 't': bo.write('\t'); break;
                        case 'b': bo.write('\b'); break;
                        case 'f': bo.write('\f'); break;
                        case '\r': if (i < b.length && b[i] == '\n') i++; break; // line continuation
                        case '\n': break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                for (int n = 0; n < 2 && i < b.length && b[i] >= '0' && b[i] <= '7'; n++) v = v * 8 + (b[i++] - '0');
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
                int n = (int) Double.parseDouble(((Num) d.map.get("/N")).raw);
                int first = (int) Double.parseDouble(((Num) d.map.get("/First")).raw);
                Parser sub = new Parser(data);
                int[] nums = new int[n], offs = new int[n];
                for (int k = 0; k < n; k++) {
                    sub.skipWs(); nums[k] = Integer.parseInt(sub.word());
                    sub.skipWs(); offs[k] = Integer.parseInt(sub.word());
                }
                for (int k = 0; k < n; k++) {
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
            ByteArrayOutputStream bo = new ByteArrayOutputStream(in.length * 3);
            byte[] buf = new byte[65536];
            try {
                while (!inf.finished()) {
                    int n = inf.inflate(buf);
                    if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                    bo.write(buf, 0, n);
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
