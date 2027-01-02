package app.lumilipdf;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Kw;
import app.lumilipdf.PdfEncryptor.Name;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;
import app.lumilipdf.PdfEncryptor.Str;
import app.lumilipdf.PdfEncryptor.Writer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Takes the encryption off a PDF (standard security handler: RC4 40 to 128 bits, AES-128,
 * AES-256 of revisions 5 and 6), with its open password or, for a file that has only
 * restrictions, none. The file is rewritten whole, as [PdfEncryptor] does: every object
 * parsed, its strings and stream data decrypted, object streams unpacked, a new
 * cross-reference table; stream data stays filtered as it was (nothing is re-encoded).
 *
 * The platform engine reads encrypted files but will not write one without its encryption
 * when it has only restrictions (seen: the copy keeps /Encrypt), so 解锁副本 and everything
 * that reads a file's objects here (PdfRotate.stampKinds and the rest) come through this.
 */
public final class PdfDecryptor {

    private PdfDecryptor() {}

    /** The password given does not open the file. */
    public static final class WrongPassword extends IOException {
        WrongPassword() { super("wrong password"); }
    }

    private static final byte[] PAD = {
        0x28, (byte) 0xBF, 0x4E, 0x5E, 0x4E, 0x75, (byte) 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, (byte) 0xFF, (byte) 0xFA, 0x01, 0x08,
        0x2E, 0x2E, 0x00, (byte) 0xB6, (byte) 0xD0, 0x68, 0x3E, (byte) 0x80, 0x2F, 0x0C, (byte) 0xA9, (byte) 0xFE, 0x64, 0x53, 0x69, 0x7A,
    };

    private static final int NONE = 0, RC4 = 1, AES = 2;

    /** Whether [pdf]'s trailer names an /Encrypt dictionary (true also when it cannot be read). */
    public static boolean isEncrypted(byte[] pdf) { return isEncrypted(PdfBytes.of(pdf)); }

    public static boolean isEncrypted(PdfBytes pdf) {
        try {
            Parser p = new Parser(pdf);
            p.keepStreams = false;
            p.parseFile();
            return p.trailer == null || p.trailer.map.containsKey("/Encrypt");
        } catch (Exception e) {
            return true;
        }
    }

    /** [pdf] without its encryption, as bytes; [pdf] itself when it has none. [password]: null for none. */
    public static byte[] decrypt(byte[] pdf, String password) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(pdf.length + 4096);
        if (!decrypt(pdf, password, out)) return pdf;
        return out.toByteArray();
    }

    /**
     * Writes [pdf] without its encryption to [out] and returns true; false (nothing written)
     * when it has none. Throws [WrongPassword] when [password] opens it neither as the open
     * password nor as the owner's.
     */
    public static boolean decrypt(byte[] pdf, String password, OutputStream out) throws IOException {
        return decrypt(PdfBytes.of(pdf), password, out);
    }

    public static boolean decrypt(PdfBytes pdf, String password, OutputStream out) throws IOException {
        Parser p = new Parser(pdf);
        // stream data read from [pdf] one at a time as it is written ([write]), never all of it
        // in memory (a big scan would not fit); object streams are kept, to be unpacked
        p.keepStreams = false;
        p.scan = true;
        p.parseFile();
        if (p.trailer == null || !p.trailer.map.containsKey("/Root")) throw new IOException("document catalog not found");
        Obj encRef = p.trailer.map.get("/Encrypt");
        if (encRef == null) return false;
        int encNum = encRef instanceof Ref ? ((Ref) encRef).n : -1;
        Dict enc = dict(p, encRef);
        if (enc == null) throw new IOException("encryption dictionary not found");
        Obj filter = enc.map.get("/Filter");
        if (!(filter instanceof Name) || !((Name) filter).raw.equals("/Standard")) throw new IOException("not the standard security handler");

        Handler h = new Handler(p, enc);
        h.open(password == null ? "" : password);

        // decrypted in place: the object streams' data first of all, then unpacked (what is in
        // them is not encrypted on its own)
        HashMap<Integer, Integer> later = new HashMap<>();
        for (Indirect o : new ArrayList<>(p.objects.values())) {
            if (o.num == encNum) continue;
            o.value = h.strings(o.value, o.num, o.gen);
            if ((o.stream != null || o.hasStream) && o.value instanceof Dict) {
                Dict d = (Dict) o.value;
                int how = h.streamMethod(d);
                if (how != NONE) {
                    if (o.stream != null) o.stream = h.crypt(how, o.stream, o.num, o.gen);
                    else later.put(o.num, how);
                }
                dropCryptFilter(d);
            }
        }
        p.objects.remove(encNum);
        p.unpackObjectStreams();
        write(p, out, pdf, h, later);
        return true;
    }

    /**
     * [tail], an update worked out on [plain] ([enc] decrypted), as an update to [enc] itself:
     * its strings and streams encrypted as [enc]'s are, objects [plain] does not have numbered
     * past all of [enc]'s (its encryption dictionary and cross-reference streams have numbers
     * [plain] lacks). Empty for an empty [tail]. So what is worked out on a file's plain text
     * (PdfStampFix, PdfOthers, PdfDark…) goes into the encrypted file, which stays as it was.
     */
    public static byte[] encryptUpdate(byte[] enc, byte[] plain, byte[] tail, String password) throws IOException {
        return encryptUpdate(PdfBytes.of(enc), PdfBytes.of(plain), tail, password);
    }

    public static byte[] encryptUpdate(PdfBytes enc, PdfBytes plain, byte[] tail, String password) throws IOException {
        if (tail.length == 0) return tail;
        Parser ep = new Parser(enc);
        ep.keepStreams = false;
        ep.parseFile();
        Obj encRef = ep.trailer == null ? null : ep.trailer.map.get("/Encrypt");
        Dict ed = encRef == null ? null : dict(ep, encRef);
        if (ed == null) throw new IOException("not encrypted");
        Handler h = new Handler(ep, ed);
        h.open(password == null ? "" : password);
        Parser pp = new Parser(plain);
        pp.keepStreams = false;
        pp.parseFile();
        Parser tp = new Parser(tail);
        tp.parseFile();
        int next = Math.max(PdfRotate.fileSize(enc), 1);
        next = Math.max(next, ep.maxNum() + 1);
        next = Math.max(next, pp.maxNum() + 1);
        Map<Integer, Integer> renum = new java.util.HashMap<>();
        for (Indirect o : tp.objects.values()) if (!pp.objects.containsKey(o.num)) renum.put(o.num, next++);
        java.security.SecureRandom rnd = new java.security.SecureRandom();
        java.util.TreeMap<Integer, Indirect> changed = new java.util.TreeMap<>();
        for (Indirect o : tp.objects.values()) {
            Integer to = renum.get(o.num);
            int n = to != null ? to : o.num;
            int g = to != null ? 0 : o.gen;
            Indirect x = new Indirect(n, g);
            x.value = h.sealStrings(renumbered(o.value, renum), n, g, rnd);
            if (o.stream != null && x.value instanceof Dict) {
                int how = h.streamMethod((Dict) x.value);
                x.stream = how == NONE ? o.stream : h.seal(how, o.stream, n, g, rnd);
            }
            changed.put(n, x);
        }
        return PdfRotate.updateOnly(enc, ep, changed);
    }

    private static Obj renumbered(Obj o, Map<Integer, Integer> renum) {
        if (renum.isEmpty()) return o;
        if (o instanceof Ref) {
            Integer to = renum.get(((Ref) o).n);
            return to == null ? o : new Ref(to, 0);
        }
        if (o instanceof Arr) {
            List<Obj> items = ((Arr) o).items;
            for (int k = 0; k < items.size(); k++) items.set(k, renumbered(items.get(k), renum));
        } else if (o instanceof Dict) {
            for (Map.Entry<String, Obj> e : ((Dict) o).map.entrySet()) e.setValue(renumbered(e.getValue(), renum));
        }
        return o;
    }

    /** The key and methods of one file's encryption. */
    private static final class Handler {
        final Parser p;
        final Dict enc;
        final int v, r, lengthBytes, perms;
        final byte[] o, u, oe, ue, id0;
        final boolean encryptMetadata;
        final int strMethod, stmMethod;
        byte[] key;

        Handler(Parser p, Dict enc) throws IOException {
            this.p = p;
            this.enc = enc;
            v = intOf(enc.map.get("/V"), 0);
            r = intOf(enc.map.get("/R"), 2);
            int bits = intOf(enc.map.get("/Length"), 40);
            o = bytesOf(enc.map.get("/O"));
            u = bytesOf(enc.map.get("/U"));
            oe = bytesOf(enc.map.get("/OE"));
            ue = bytesOf(enc.map.get("/UE"));
            perms = intOf(enc.map.get("/P"), 0);
            Obj em = resolve(enc.map.get("/EncryptMetadata"));
            encryptMetadata = !(em instanceof Kw && ((Kw) em).raw.equals("false"));
            Obj id = resolve(p.trailer.map.get("/ID"));
            byte[] first = new byte[0];
            if (id instanceof Arr && !((Arr) id).items.isEmpty()) {
                byte[] b = bytesOf(((Arr) id).items.get(0));
                if (b != null) first = b;
            }
            id0 = first;
            if (o == null || u == null) throw new IOException("encryption dictionary incomplete");
            if (v >= 4) {
                strMethod = method(enc.map.get("/StrF"));
                stmMethod = method(enc.map.get("/StmF"));
                int n = enc.map.containsKey("/Length") ? bits / 8 : 16;
                Dict cf = dict(p, enc.map.get("/CF"));
                Dict std = cf == null ? null : dict(p, cf.map.get(nameOf(enc.map.get("/StmF"), "/StdCF")));
                if (std != null && std.map.get("/Length") instanceof Num) {
                    // in bytes as Acrobat writes it, in bits as the standard says
                    int l = intOf(std.map.get("/Length"), 16);
                    n = l <= 32 ? l : l / 8;
                }
                lengthBytes = v >= 5 ? 32 : Math.max(5, Math.min(16, n));
            } else {
                strMethod = RC4;
                stmMethod = RC4;
                lengthBytes = r == 2 ? 5 : Math.max(5, Math.min(16, bits / 8));
            }
        }

        /** The crypt filter named by [name] (in /CF), as a method. */
        int method(Obj name) throws IOException {
            String n = nameOf(name, "/Identity");
            if (n.equals("/Identity")) return NONE;
            Dict cf = dict(p, enc.map.get("/CF"));
            Dict f = cf == null ? null : dict(p, cf.map.get(n));
            String cfm = f == null ? "/None" : nameOf(f.map.get("/CFM"), "/None");
            switch (cfm) {
                case "/V2": return RC4;
                case "/AESV2":
                case "/AESV3": return AES;
                case "/None": return NONE;
                default: throw new IOException("crypt filter " + cfm);
            }
        }

        /** Finds the file key with [password], as the open password or else as the owner's. */
        void open(String password) throws IOException {
            if (r >= 5) {
                byte[] pw = PdfEncryptor.passwordBytes(password);
                key = aes256User(pw);
                if (key == null) key = aes256Owner(pw);
                if (key == null) throw new WrongPassword();
                return;
            }
            byte[] pw = password.getBytes(StandardCharsets.ISO_8859_1);
            byte[] k = rc4Key(pw);
            if (userOk(k)) { key = k; return; }
            // the owner's password: it opens the open password kept in /O
            byte[] userPw = ownerToUser(pw);
            k = rc4Key(userPw);
            if (userOk(k)) { key = k; return; }
            throw new WrongPassword();
        }

        /** Algorithm 2: the file key from a (user) password. */
        byte[] rc4Key(byte[] pw) throws IOException {
            MessageDigest md = md5();
            md.update(padded(pw));
            md.update(o, 0, Math.min(32, o.length));
            md.update(new byte[] {(byte) perms, (byte) (perms >> 8), (byte) (perms >> 16), (byte) (perms >> 24)});
            md.update(id0);
            if (r >= 4 && !encryptMetadata) md.update(new byte[] {(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
            byte[] h = md.digest();
            int n = lengthBytes;
            if (r >= 3) {
                for (int k = 0; k < 50; k++) {
                    md.reset();
                    md.update(h, 0, n);
                    h = md.digest();
                }
            }
            return Arrays.copyOf(h, n);
        }

        /** Algorithms 4 and 5: [k] is the file key the open password gives. */
        boolean userOk(byte[] k) throws IOException {
            if (r == 2) return Arrays.equals(rc4(k, PAD), Arrays.copyOf(u, 32));
            MessageDigest md = md5();
            md.update(PAD);
            md.update(id0);
            byte[] x = rc4(k, md.digest());
            for (int i = 1; i <= 19; i++) x = rc4(xor(k, i), x);
            return u.length >= 16 && Arrays.equals(x, Arrays.copyOf(u, 16));
        }

        /** Algorithm 7: the open password kept in /O, from the owner's password. */
        byte[] ownerToUser(byte[] ownerPw) throws IOException {
            MessageDigest md = md5();
            byte[] h = md.digest(padded(ownerPw));
            if (r >= 3) for (int k = 0; k < 50; k++) h = md.digest(h);
            byte[] k = Arrays.copyOf(h, lengthBytes);
            byte[] x = Arrays.copyOf(o, 32);
            if (r == 2) return rc4(k, x);
            for (int i = 19; i >= 0; i--) x = rc4(xor(k, i), x);
            return x;
        }

        byte[] aes256User(byte[] pw) throws IOException {
            if (u.length < 48 || ue == null) return null;
            byte[] check = hash(pw, Arrays.copyOfRange(u, 32, 40), new byte[0]);
            if (!Arrays.equals(check, Arrays.copyOf(u, 32))) return null;
            return aesNoPad(hash(pw, Arrays.copyOfRange(u, 40, 48), new byte[0]), ue);
        }

        byte[] aes256Owner(byte[] pw) throws IOException {
            if (o.length < 48 || u.length < 48 || oe == null) return null;
            byte[] u48 = Arrays.copyOf(u, 48);
            byte[] check = hash(pw, Arrays.copyOfRange(o, 32, 40), u48);
            if (!Arrays.equals(check, Arrays.copyOf(o, 32))) return null;
            return aesNoPad(hash(pw, Arrays.copyOfRange(o, 40, 48), u48), oe);
        }

        /** Revision 5: SHA-256; revision 6: algorithm 2.B. */
        byte[] hash(byte[] pw, byte[] salt, byte[] udata) throws IOException {
            try {
                if (r == 5) {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    md.update(pw); md.update(salt); md.update(udata);
                    return md.digest();
                }
                return PdfEncryptor.hash2B(pw, salt, udata);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        /** How a stream is encrypted: as the file says, or not at all (a crypt filter of its own, the metadata left plain). */
        int streamMethod(Dict d) throws IOException {
            if (PdfEncryptor.Parser.isType(d, "/XRef")) return NONE;
            if (!encryptMetadata && PdfEncryptor.Parser.isType(d, "/Metadata")) return NONE;
            String own = ownCryptFilter(d);
            if (own != null) return own.equals("/Identity") ? NONE : method(new Name(own));
            return stmMethod;
        }

        /** [o] with its strings decrypted (object [num] [gen]). */
        Obj strings(Obj o, int num, int gen) throws IOException {
            if (strMethod == NONE) return o;
            if (o instanceof Str) return new Str(crypt(strMethod, ((Str) o).v, num, gen));
            if (o instanceof Arr) {
                List<Obj> items = ((Arr) o).items;
                for (int k = 0; k < items.size(); k++) items.set(k, strings(items.get(k), num, gen));
                return o;
            }
            if (o instanceof Dict) {
                for (Map.Entry<String, Obj> e : ((Dict) o).map.entrySet()) e.setValue(strings(e.getValue(), num, gen));
                return o;
            }
            return o;
        }

        byte[] crypt(int how, byte[] data, int num, int gen) throws IOException {
            byte[] k = objectKey(how, num, gen);
            if (how == RC4) return rc4(k, data);
            return aesCbc(k, data);
        }

        /** [o] with its strings encrypted for object [num] [gen] (the other way from [strings]). */
        Obj sealStrings(Obj o, int num, int gen, java.security.SecureRandom rnd) throws IOException {
            if (strMethod == NONE) return o;
            if (o instanceof Str) return new Str(seal(strMethod, ((Str) o).v, num, gen, rnd));
            if (o instanceof Arr) {
                List<Obj> items = ((Arr) o).items;
                for (int k = 0; k < items.size(); k++) items.set(k, sealStrings(items.get(k), num, gen, rnd));
            } else if (o instanceof Dict) {
                for (Map.Entry<String, Obj> e : ((Dict) o).map.entrySet()) e.setValue(sealStrings(e.getValue(), num, gen, rnd));
            }
            return o;
        }

        byte[] seal(int how, byte[] data, int num, int gen, java.security.SecureRandom rnd) throws IOException {
            byte[] k = objectKey(how, num, gen);
            if (how == RC4) return rc4(k, data);
            try {
                byte[] iv = new byte[16];
                rnd.nextBytes(iv);
                Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
                c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(k, "AES"), new IvParameterSpec(iv));
                byte[] body = c.doFinal(data);
                byte[] out = new byte[16 + body.length];
                System.arraycopy(iv, 0, out, 0, 16);
                System.arraycopy(body, 0, out, 16, body.length);
                return out;
            } catch (Exception e) {
                throw new IOException(e);
            }
        }

        /** Algorithm 1 (revision 5 and 6: the file key itself). */
        byte[] objectKey(int how, int num, int gen) throws IOException {
            if (r >= 5) return key;
            MessageDigest md = md5();
            md.update(key);
            md.update(new byte[] {(byte) num, (byte) (num >> 8), (byte) (num >> 16), (byte) gen, (byte) (gen >> 8)});
            if (how == AES) md.update(new byte[] {0x73, 0x41, 0x6C, 0x54}); // sAlT
            return Arrays.copyOf(md.digest(), Math.min(key.length + 5, 16));
        }
    }

    /** A stream's own crypt filter (/Filter /Crypt with its /Name), or null. */
    private static String ownCryptFilter(Dict d) {
        Obj f = d.map.get("/Filter");
        Obj parms = d.map.get("/DecodeParms");
        if (f instanceof Name && ((Name) f).raw.equals("/Crypt")) return cryptName(parms);
        if (f instanceof Arr) {
            List<Obj> fs = ((Arr) f).items;
            for (int k = 0; k < fs.size(); k++) {
                if (fs.get(k) instanceof Name && ((Name) fs.get(k)).raw.equals("/Crypt")) {
                    Obj pk = parms instanceof Arr && k < ((Arr) parms).items.size() ? ((Arr) parms).items.get(k) : null;
                    return cryptName(pk);
                }
            }
        }
        return null;
    }

    private static String cryptName(Obj parms) {
        if (parms instanceof Dict) {
            Obj n = ((Dict) parms).map.get("/Name");
            if (n instanceof Name) return ((Name) n).raw;
        }
        return "/Identity";
    }

    /** Takes a /Crypt filter out of the stream's filters (the data is plain now). */
    private static void dropCryptFilter(Dict d) {
        Obj f = d.map.get("/Filter");
        if (f instanceof Name && ((Name) f).raw.equals("/Crypt")) {
            d.map.remove("/Filter");
            d.map.remove("/DecodeParms");
            return;
        }
        if (!(f instanceof Arr)) return;
        List<Obj> fs = ((Arr) f).items;
        Obj parms = d.map.get("/DecodeParms");
        for (int k = fs.size() - 1; k >= 0; k--) {
            if (fs.get(k) instanceof Name && ((Name) fs.get(k)).raw.equals("/Crypt")) {
                fs.remove(k);
                if (parms instanceof Arr && k < ((Arr) parms).items.size()) ((Arr) parms).items.remove(k);
            }
        }
        if (fs.isEmpty()) { d.map.remove("/Filter"); d.map.remove("/DecodeParms"); }
    }

    /** The parsed objects as a new file, without encryption. */
    /** [p]'s objects to [out]; streams not kept are read from [pdf] and decrypted with [h] as [later] says, one at a time. */
    private static void write(Parser p, OutputStream out, PdfBytes pdf, Handler h, Map<Integer, Integer> later) throws IOException {
        int maxNum = p.objects.isEmpty() ? 0 : p.objects.lastKey();
        Writer w = new Writer(out);
        w.raw("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1));
        long[] offsets = new long[maxNum + 1];
        int[] gens = new int[maxNum + 1];
        for (Indirect o : p.objects.values()) {
            offsets[o.num] = w.pos;
            gens[o.num] = o.gen;
            w.ascii(o.num + " " + o.gen + " obj\n");
            if ((o.stream != null || o.hasStream) && o.value instanceof Dict) {
                Dict d = (Dict) o.value;
                byte[] data = PdfEncryptor.streamOf(pdf, o);
                Integer how = o.stream == null ? later.get(o.num) : null;
                if (how != null) data = h.crypt(how, data, o.num, o.gen);
                d.map.put("/Length", new Num(Integer.toString(data.length)));
                w.obj(d, null);
                w.ascii("\nstream\n");
                w.raw(data);
                w.ascii("\nendstream");
            } else {
                w.obj(o.value, null);
            }
            w.ascii("\nendobj\n");
        }
        long xref = w.pos;
        StringBuilder sb = new StringBuilder();
        sb.append("xref\n0 ").append(maxNum + 1).append('\n');
        sb.append("0000000000 65535 f \n");
        for (int i = 1; i <= maxNum; i++) {
            if (offsets[i] > 0) sb.append(String.format(java.util.Locale.ROOT, "%010d %05d n \n", offsets[i], gens[i]));
            else sb.append("0000000000 00001 f \n");
        }
        w.ascii(sb.toString());
        Dict t = new Dict();
        t.map.put("/Size", new Num(Integer.toString(maxNum + 1)));
        t.map.put("/Root", p.trailer.map.get("/Root"));
        if (p.trailer.map.containsKey("/Info")) t.map.put("/Info", p.trailer.map.get("/Info"));
        if (p.trailer.map.containsKey("/ID")) t.map.put("/ID", p.trailer.map.get("/ID"));
        w.ascii("trailer\n");
        w.obj(t, null);
        w.ascii("\nstartxref\n" + xref + "\n%%EOF\n");
        w.flush();
    }

    // ------------------------------------------------------------------ helpers

    private static Dict dict(Parser p, Obj o) {
        if (o instanceof Ref) {
            Indirect io = p.objects.get(((Ref) o).n);
            o = io == null ? null : io.value;
        }
        return o instanceof Dict ? (Dict) o : null;
    }

    private static Obj resolve(Obj o) { return o; }

    private static int intOf(Obj o, int dflt) {
        if (!(o instanceof Num)) return dflt;
        try { return (int) (long) Double.parseDouble(((Num) o).raw); } catch (NumberFormatException e) { return dflt; }
    }

    private static byte[] bytesOf(Obj o) { return o instanceof Str ? ((Str) o).v : null; }

    private static String nameOf(Obj o, String dflt) { return o instanceof Name ? ((Name) o).raw : dflt; }

    private static byte[] padded(byte[] pw) {
        byte[] out = new byte[32];
        int n = Math.min(32, pw.length);
        System.arraycopy(pw, 0, out, 0, n);
        System.arraycopy(PAD, 0, out, n, 32 - n);
        return out;
    }

    private static byte[] xor(byte[] k, int i) {
        byte[] out = new byte[k.length];
        for (int j = 0; j < k.length; j++) out[j] = (byte) (k[j] ^ i);
        return out;
    }

    private static MessageDigest md5() throws IOException {
        try { return MessageDigest.getInstance("MD5"); } catch (Exception e) { throw new IOException(e); }
    }

    static byte[] rc4(byte[] key, byte[] data) {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) s[i] = i;
        for (int i = 0, j = 0; i < 256; i++) {
            j = (j + s[i] + (key[i % key.length] & 0xFF)) & 0xFF;
            int t = s[i]; s[i] = s[j]; s[j] = t;
        }
        byte[] out = new byte[data.length];
        for (int k = 0, i = 0, j = 0; k < data.length; k++) {
            i = (i + 1) & 0xFF;
            j = (j + s[i]) & 0xFF;
            int t = s[i]; s[i] = s[j]; s[j] = t;
            out[k] = (byte) (data[k] ^ s[(s[i] + s[j]) & 0xFF]);
        }
        return out;
    }

    /** AES-CBC, the IV first; the padding taken off when it is right (some writers leave it out). */
    private static byte[] aesCbc(byte[] key, byte[] data) throws IOException {
        if (data.length < 32 || data.length % 16 != 0) {
            // nothing but the IV (an empty string), or broken: as empty
            return new byte[0];
        }
        try {
            Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(data, 0, 16));
            byte[] plain = c.doFinal(data, 16, data.length - 16);
            int pad = plain.length == 0 ? 0 : plain[plain.length - 1] & 0xFF;
            if (pad >= 1 && pad <= 16 && pad <= plain.length) {
                boolean ok = true;
                for (int k = plain.length - pad; k < plain.length; k++) if ((plain[k] & 0xFF) != pad) { ok = false; break; }
                if (ok) return Arrays.copyOf(plain, plain.length - pad);
            }
            return plain;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    /** AES-256-CBC with a zero IV and no padding (the file key in /UE, /OE). */
    private static byte[] aesNoPad(byte[] key, byte[] data) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
            return c.doFinal(data, 0, 32);
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
