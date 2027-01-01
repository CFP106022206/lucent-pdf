package app.lumilipdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Name;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;
import app.lumilipdf.PdfEncryptor.Writer;

/**
 * Turns pages by setting their /Rotate, written as an incremental update: the original bytes stay
 * as they are and only the changed page objects are appended, with a new cross-reference section
 * (a table, or a stream when the file uses cross-reference streams). Works for encrypted files too
 * as long as the page objects are not inside an encrypted object stream: a page dictionary holds no
 * stream of its own, and any string in it is written back as the same (encrypted) bytes under the
 * same object number.
 */
public final class PdfRotate {

    private PdfRotate() {}

    /** [deltas]: page index → degrees to add (multiples of 90, either sign). */
    public static byte[] rotate(byte[] pdf, Map<Integer, Integer> deltas) throws IOException {
        Parser p = new Parser(pdf);
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) throw new IOException("document catalog not found");
        boolean encrypted = p.trailer.map.containsKey("/Encrypt");
        if (!encrypted) p.unpackObjectStreams();

        Dict catalog = dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) throw new IOException("document catalog not found");
        List<int[]> pages = new ArrayList<>(); // {object number, effective rotation}
        collect(p, catalog.map.get("/Pages"), 0, pages, new HashSet<>());

        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        for (Map.Entry<Integer, Integer> e : deltas.entrySet()) {
            int idx = e.getKey();
            if (idx < 0 || idx >= pages.size()) throw new IOException("page number out of range");
            int num = pages.get(idx)[0];
            int rot = ((pages.get(idx)[1] + e.getValue()) % 360 + 360) % 360;
            Indirect src = p.objects.get(num);
            Dict d = new Dict();
            d.map.putAll(((Dict) src.value).map);
            d.map.put("/Rotate", new Num(Integer.toString(rot)));
            Indirect o = new Indirect(src.num, src.gen);
            o.value = d;
            changed.put(num, o);
        }
        if (changed.isEmpty()) return pdf;
        return writeUpdate(pdf, p, changed);
    }

    /**
     * Appends [changed] (objects replaced or added, by object number) to [pdf] as an incremental
     * update: the original bytes stay as they are, followed by the objects and a new cross-reference
     * section (a table, or a stream when the file uses cross-reference streams).
     */
    static byte[] writeUpdate(byte[] pdf, Parser p, TreeMap<Integer, Indirect> changed) throws IOException {
        byte[] tail = updateOnly(pdf, p, changed);
        byte[] all = new byte[pdf.length + tail.length];
        System.arraycopy(pdf, 0, all, 0, pdf.length);
        System.arraycopy(tail, 0, all, pdf.length, tail.length);
        return all;
    }

    /**
     * The bytes [writeUpdate] appends to [pdf], without [pdf] itself: the file after the update is
     * [pdf] followed by these (no second copy of a large file in memory).
     */
    static byte[] updateOnly(byte[] pdf, Parser p, TreeMap<Integer, Indirect> changed) throws IOException {
        long prev = lastStartXref(pdf);
        boolean classic = prev >= 0 && startsWith(pdf, (int) prev, "xref");
        int size = Math.max(trailerSize(pdf, prev, classic), (p.objects.isEmpty() ? 0 : p.objects.lastKey()) + 1);
        if (!changed.isEmpty()) size = Math.max(size, changed.lastKey() + 1);

        ByteArrayOutputStream bo = new ByteArrayOutputStream(4096);
        Writer w = new Writer(bo);
        w.pos = pdf.length; // offsets count from the start of the whole file
        if (pdf.length > 0 && pdf[pdf.length - 1] != '\n' && pdf[pdf.length - 1] != '\r') w.ascii("\n");
        TreeMap<Integer, Long> offsets = new TreeMap<>();
        TreeMap<Integer, Integer> gens = new TreeMap<>();
        for (Indirect o : changed.values()) {
            offsets.put(o.num, w.pos);
            gens.put(o.num, o.gen);
            w.ascii(o.num + " " + o.gen + " obj\n");
            if (o.stream != null && o.value instanceof Dict) {
                ((Dict) o.value).map.put("/Length", new Num(Integer.toString(o.stream.length)));
                w.obj(o.value, null);
                w.ascii("\nstream\n");
                w.raw(o.stream);
                w.ascii("\nendstream");
            } else {
                w.obj(o.value, null);
            }
            w.ascii("\nendobj\n");
        }

        Dict t = new Dict();
        for (String k : new String[] {"/Root", "/Info", "/ID", "/Encrypt"}) {
            Obj v = p.trailer.map.get(k);
            if (v != null) t.map.put(k, v);
        }
        if (prev >= 0) t.map.put("/Prev", new Num(Long.toString(prev)));

        if (classic || prev < 0) {
            long xref = w.pos;
            StringBuilder sb = new StringBuilder("xref\n");
            if (prev < 0) sb.append("0 1\n0000000000 65535 f \n");
            for (Map.Entry<Integer, Long> e : offsets.entrySet()) {
                sb.append(e.getKey()).append(" 1\n");
                sb.append(String.format("%010d %05d n \n", e.getValue(), gens.get(e.getKey())));
            }
            w.ascii(sb.toString());
            t.map.put("/Size", new Num(Integer.toString(size)));
            w.ascii("trailer\n");
            w.obj(t, null);
            w.ascii("\nstartxref\n" + xref + "\n%%EOF\n");
        } else {
            // cross-reference stream: type 1 entries, 4-byte offsets, 2-byte generations, unfiltered
            int xnum = size;
            long xref = w.pos;
            offsets.put(xnum, xref);
            gens.put(xnum, 0);
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            Arr index = new Arr();
            for (Map.Entry<Integer, Long> e : offsets.entrySet()) {
                index.items.add(new Num(Integer.toString(e.getKey())));
                index.items.add(new Num("1"));
                long off = e.getValue();
                int g = gens.get(e.getKey());
                data.write(1);
                data.write((int) (off >>> 24) & 0xFF);
                data.write((int) (off >>> 16) & 0xFF);
                data.write((int) (off >>> 8) & 0xFF);
                data.write((int) off & 0xFF);
                data.write((g >>> 8) & 0xFF);
                data.write(g & 0xFF);
            }
            Arr wArr = new Arr();
            wArr.items.add(new Num("1"));
            wArr.items.add(new Num("4"));
            wArr.items.add(new Num("2"));
            Dict x = new Dict();
            x.map.put("/Type", new Name("/XRef"));
            x.map.put("/Size", new Num(Integer.toString(xnum + 1)));
            x.map.put("/Index", index);
            x.map.put("/W", wArr);
            x.map.putAll(t.map);
            byte[] bytes = data.toByteArray();
            x.map.put("/Length", new Num(Integer.toString(bytes.length)));
            w.ascii(xnum + " 0 obj\n");
            w.obj(x, null);
            w.ascii("\nstream\n");
            w.raw(bytes);
            w.ascii("\nendstream\nendobj\n");
            w.ascii("startxref\n" + xref + "\n%%EOF\n");
        }
        w.flush();
        return bo.toByteArray();
    }

    /** The first object number not used yet: for an object added by [writeUpdate]. */
    static int nextFree(byte[] pdf, Parser p) {
        long prev = lastStartXref(pdf);
        boolean classic = prev >= 0 && startsWith(pdf, (int) prev, "xref");
        return Math.max(trailerSize(pdf, prev, classic), (p.objects.isEmpty() ? 0 : p.objects.lastKey()) + 1);
    }

    /**
     * Per page: /Rotate and the lower-left corner of the visible box (CropBox, else MediaBox, both
     * inherited from the page tree), as {rotate, x0, y0} triples; null when the tree cannot be read.
     */
    public static float[] pageGeometry(byte[] pdf) {
        try {
            Parser p = new Parser(pdf);
            p.keepStreams = false;
            p.parseFile();
            if (p.trailer == null) return null;
            if (!p.trailer.map.containsKey("/Encrypt")) p.unpackObjectStreams();
            Dict catalog = dict(p, p.trailer.map.get("/Root"));
            if (catalog == null) return null;
            List<float[]> out = new ArrayList<>();
            geometry(p, catalog.map.get("/Pages"), 0, null, null, out, new HashSet<>());
            float[] r = new float[out.size() * 3];
            for (int k = 0; k < out.size(); k++) System.arraycopy(out.get(k), 0, r, k * 3, 3);
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Per page: 0 no stamp annotation, 1 stamps, 2 a stamp the platform's annotation reader cannot
     * hand over ([platformReads]: text, curves, forms and more). It takes the whole app down on
     * such a stamp (a native JNI abort, which nothing can catch), so those pages are never handed
     * to it. Null when the page tree cannot be read.
     */
    /** [pdf]'s last trailer has an /Encrypt entry (true also when it cannot be read). */
    public static boolean encrypted(byte[] pdf) {
        try {
            Parser p = new Parser(pdf);
            p.keepStreams = false;
            p.parseFile();
            return p.trailer == null || p.trailer.map.containsKey("/Encrypt");
        } catch (Exception e) {
            return true;
        }
    }

    public static int[] stampKinds(byte[] pdf) {
        try {
            Parser p = new Parser(pdf);
            p.keepStreams = false;
            p.parseFile();
            if (p.trailer == null) return null;
            if (!p.trailer.map.containsKey("/Encrypt")) p.unpackObjectStreams();
            Dict catalog = dict(p, p.trailer.map.get("/Root"));
            if (catalog == null) return null;
            List<Dict> pages = new ArrayList<>();
            pageDicts(p, catalog.map.get("/Pages"), pages, new HashSet<>());
            int[] r = new int[pages.size()];
            boolean enc = p.trailer.map.containsKey("/Encrypt");
            for (int k = 0; k < r.length; k++) r[k] = stampKind(p, pdf, pages.get(k), enc);
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    /** The page dictionaries in reading order (an unreadable one as an empty dictionary, so the indices hold). */
    private static void pageDicts(Parser p, Obj node, List<Dict> out, HashSet<Integer> seen) {
        if (!(node instanceof Ref)) return;
        if (!seen.add(((Ref) node).n)) return;
        Indirect io = p.objects.get(((Ref) node).n);
        if (io == null || !(io.value instanceof Dict)) { out.add(new Dict()); return; }
        Dict d = (Dict) io.value;
        Obj kids = resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) pageDicts(p, k, out, seen);
        } else {
            out.add(d);
        }
    }

    private static int stampKind(Parser p, byte[] pdf, Dict page, boolean encrypted) {
        Obj a = resolve(p, page.map.get("/Annots"));
        if (!(a instanceof Arr)) return 0;
        int kind = 0;
        for (Obj item : ((Arr) a).items) {
            Dict ad = dict(p, item);
            if (ad == null) continue;
            Obj st = resolve(p, ad.map.get("/Subtype"));
            if (!(st instanceof Name) || !((Name) st).raw.equals("/Stamp")) continue;
            kind = 1;
            Dict ap = dict(p, ad.map.get("/AP"));
            if (ap == null) continue;
            // an encrypted file's streams cannot be read here: its fonts decide, as before
            if (encrypted ? drawsText(p, ap.map.get("/N"), 0) : !platformReads(p, pdf, ap.map.get("/N"), 0)) return 2;
        }
        return kind;
    }

    /** [o] (a form, or a dictionary of appearance states) has fonts, itself or in a form it draws. */
    private static boolean drawsText(Parser p, Obj o, int depth) {
        if (o == null || depth > 4) return false;
        Obj v = resolve(p, o);
        if (!(v instanceof Dict)) return false;
        Dict d = (Dict) v;
        boolean form = d.map.containsKey("/BBox") || d.map.containsKey("/Resources") || Parser.isType(d, "/XObject");
        if (!form) {
            // appearance states (/On, /Off …): each is a form
            for (Obj s : d.map.values()) if (drawsText(p, s, depth + 1)) return true;
            return false;
        }
        Dict res = dict(p, d.map.get("/Resources"));
        if (res == null) return false;
        Dict fonts = dict(p, res.map.get("/Font"));
        if (fonts != null && !fonts.map.isEmpty()) return true;
        Dict xo = dict(p, res.map.get("/XObject"));
        if (xo != null) for (Obj x : xo.map.values()) if (drawsText(p, x, depth + 1)) return true;
        return false;
    }

    /**
     * [o] (an appearance form, or a dictionary of appearance states) draws only what the
     * platform's annotation reader can hand over (Android 16 pdfClient, StampAnnotation): paths of
     * straight lines, and RGB pictures. Anything else (text, curves, forms inside it, shadings,
     * inline or grey pictures) it hands over as nothing, and then aborts on it (ToJavaStampAnnotation
     * adds the null). Content that cannot be read here counts as not readable.
     */
    static boolean platformReads(Parser p, byte[] pdf, Obj o, int depth) {
        if (o == null) return true;
        if (depth > 4) return false;
        Obj v = resolve(p, o);
        if (!(v instanceof Dict)) return true;
        Dict d = (Dict) v;
        Indirect io = o instanceof Ref ? p.objects.get(((Ref) o).n) : null;
        if (io == null || !io.hasStream) {
            // appearance states (/On, /Off …): each is a form
            for (Obj s : d.map.values()) if (s instanceof Ref && !platformReads(p, pdf, s, depth + 1)) return false;
            return true;
        }
        byte[] c = PdfStampFix.content(p, pdf, io);
        if (c == null) return false;
        return readableOps(p, c, dict(p, d.map.get("/Resources")));
    }

    /** The content [c] uses only operators [platformReads] allows (pictures looked up in [res]). */
    private static boolean readableOps(Parser p, byte[] c, Dict res) {
        int i = 0, n = c.length;
        String name = null;
        while (i < n) {
            int b = c[i] & 0xFF;
            if (b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32) { i++; continue; }
            if (b == '%') { while (i < n && c[i] != '\n' && c[i] != '\r') i++; continue; }
            if (b == '(') {
                int level = 0;
                while (i < n) {
                    int x = c[i++];
                    if (x == '\\') i++;
                    else if (x == '(') level++;
                    else if (x == ')' && --level == 0) break;
                }
                continue;
            }
            if (b == '<') {
                if (i + 1 < n && c[i + 1] == '<') { i += 2; continue; }
                while (i < n && c[i] != '>') i++;
                i++;
                continue;
            }
            if (b == '>' || b == '[' || b == ']' || b == '{' || b == '}' || b == ')') { i++; continue; }
            int start = i;
            if (b == '/') i++;
            while (i < n) {
                int x = c[i] & 0xFF;
                if (x == 0 || x == 9 || x == 10 || x == 12 || x == 13 || x == 32 || x == '(' || x == ')' || x == '<' || x == '>'
                    || x == '[' || x == ']' || x == '{' || x == '}' || x == '/' || x == '%') break;
                i++;
            }
            String w = new String(c, start, i - start, StandardCharsets.ISO_8859_1);
            if (w.isEmpty()) { i++; continue; }
            if (w.charAt(0) == '/') { name = w; continue; }
            char f = w.charAt(0);
            if ((f >= '0' && f <= '9') || f == '-' || f == '+' || f == '.') continue;
            switch (w) {
                case "BT": case "Tj": case "TJ": case "'": case "\"":
                case "c": case "v": case "y": case "sh": case "BI": case "ID": case "EI":
                    return false;
                case "Do": {
                    Dict xo = res == null ? null : dict(p, res.map.get("/XObject"));
                    Dict img = xo == null || name == null ? null : dict(p, xo.map.get(name));
                    if (img == null || !rgbPicture(p, img)) return false;
                    break;
                }
                default:
                    break;
            }
        }
        return true;
    }

    /** [d] is a picture the platform hands over: 8-bit RGB (with a soft mask or not), no stencil mask. */
    private static boolean rgbPicture(Parser p, Dict d) {
        Obj st = resolve(p, d.map.get("/Subtype"));
        if (!(st instanceof Name) || !((Name) st).raw.equals("/Image")) return false;
        Obj im = resolve(p, d.map.get("/ImageMask"));
        if (im instanceof PdfEncryptor.Kw && ((PdfEncryptor.Kw) im).raw.equals("true")) return false;
        Obj bpc = resolve(p, d.map.get("/BitsPerComponent"));
        Obj f = resolve(p, d.map.get("/Filter"));
        boolean jpeg = f instanceof Name && ((Name) f).raw.equals("/DCTDecode");
        if (!jpeg && !(bpc instanceof Num && ((Num) bpc).raw.equals("8"))) return false;
        Obj cs = resolve(p, d.map.get("/ColorSpace"));
        if (cs instanceof Name) return ((Name) cs).raw.equals("/DeviceRGB");
        if (cs instanceof Arr && ((Arr) cs).items.size() >= 2) {
            Obj kind = resolve(p, ((Arr) cs).items.get(0));
            if (!(kind instanceof Name)) return false;
            String k = ((Name) kind).raw;
            if (k.equals("/CalRGB")) return true;
            if (k.equals("/ICCBased")) {
                Dict icc = dict(p, ((Arr) cs).items.get(1));
                Obj nn = icc == null ? null : resolve(p, icc.map.get("/N"));
                return nn instanceof Num && ((Num) nn).raw.equals("3");
            }
        }
        return false;
    }

    static float[] box(Parser p, Obj o) {
        Obj r = resolve(p, o);
        if (!(r instanceof Arr) || ((Arr) r).items.size() < 4) return null;
        float[] v = new float[4];
        for (int k = 0; k < 4; k++) {
            Obj n = resolve(p, ((Arr) r).items.get(k));
            if (!(n instanceof Num)) return null;
            v[k] = (float) Double.parseDouble(((Num) n).raw);
        }
        return v;
    }

    private static void geometry(Parser p, Obj node, int rot, float[] crop, float[] media, List<float[]> out, HashSet<Integer> seen) {
        if (!(node instanceof Ref)) return;
        if (!seen.add(((Ref) node).n)) return;
        Indirect io = p.objects.get(((Ref) node).n);
        if (io == null || !(io.value instanceof Dict)) { out.add(new float[] {rot, 0, 0}); return; }
        Dict d = (Dict) io.value;
        int r = rotation(p, d, rot);
        float[] c = box(p, d.map.get("/CropBox"));
        if (c == null) c = crop;
        float[] m = box(p, d.map.get("/MediaBox"));
        if (m == null) m = media;
        Obj kids = resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) geometry(p, k, r, c, m, out, seen);
        } else {
            float[] b = c != null ? c : m;
            float x0 = 0, y0 = 0;
            if (b != null) {
                x0 = Math.min(b[0], b[2]);
                y0 = Math.min(b[1], b[3]);
                if (m != null && c != null) { // the visible box never reaches outside the media box
                    x0 = Math.max(x0, Math.min(m[0], m[2]));
                    y0 = Math.max(y0, Math.min(m[1], m[3]));
                }
            }
            out.add(new float[] {r, x0, y0});
        }
    }

    static Obj resolve(Parser p, Obj o) {
        for (int k = 0; k < 8 && o instanceof Ref; k++) {
            Indirect io = p.objects.get(((Ref) o).n);
            o = io == null ? null : io.value;
        }
        return o;
    }

    static Dict dict(Parser p, Obj o) {
        Obj r = resolve(p, o);
        return r instanceof Dict ? (Dict) r : null;
    }

    static int rotation(Parser p, Dict d, int inherited) {
        Obj r = resolve(p, d.map.get("/Rotate"));
        if (!(r instanceof Num)) return inherited;
        try {
            int v = (int) Math.round(Double.parseDouble(((Num) r).raw));
            return ((v / 90 * 90) % 360 + 360) % 360;
        } catch (NumberFormatException e) {
            return inherited;
        }
    }

    /** Pages in reading order, walking /Kids; /Rotate is inherited from the page-tree nodes. */
    private static void collect(Parser p, Obj node, int inherited, List<int[]> out, HashSet<Integer> seen) throws IOException {
        if (!(node instanceof Ref)) return;
        int num = ((Ref) node).n;
        if (!seen.add(num)) return;
        Indirect io = p.objects.get(num);
        if (io == null) {
            throw new IOException("page object unreadable (maybe in an encrypted object stream)");
        }
        if (!(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        int rot = rotation(p, d, inherited);
        Obj kids = resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) collect(p, k, rot, out, seen);
        } else {
            out.add(new int[] {num, rot});
        }
    }

    private static boolean startsWith(byte[] b, int at, String s) {
        if (at < 0 || at + s.length() > b.length) return false;
        for (int k = 0; k < s.length(); k++) if (b[at + k] != s.charAt(k)) return false;
        return true;
    }

    /** Offset after the last "startxref", or -1. */
    private static long lastStartXref(byte[] b) {
        String tail = new String(b, Math.max(0, b.length - 2048), Math.min(b.length, 2048), StandardCharsets.ISO_8859_1);
        int k = tail.lastIndexOf("startxref");
        if (k < 0) return -1;
        int s = k + 9;
        while (s < tail.length() && !Character.isDigit(tail.charAt(s))) s++;
        int e = s;
        while (e < tail.length() && Character.isDigit(tail.charAt(e))) e++;
        if (e == s) return -1;
        long v = Long.parseLong(tail.substring(s, e));
        return v < b.length ? v : -1;
    }

    /** /Size of the cross-reference section at [at] (its trailer, or the stream's dictionary). */
    private static int trailerSize(byte[] b, long at, boolean classic) {
        if (at < 0) return 0;
        try {
            Parser q = new Parser(b);
            q.i = (int) at;
            Dict d = null;
            if (classic) {
                String s = new String(b, (int) at, Math.min(b.length - (int) at, 1 << 22), StandardCharsets.ISO_8859_1);
                int k = s.indexOf("trailer");
                if (k < 0) return 0;
                q.i = (int) at + k + 7;
                Obj v = q.value();
                if (v instanceof Dict) d = (Dict) v;
            } else {
                q.skipWs(); q.word(); q.skipWs(); q.word(); q.skipWs(); q.word(); // n g obj
                Obj v = q.value();
                if (v instanceof Dict) d = (Dict) v;
            }
            if (d == null) return 0;
            Obj sz = d.map.get("/Size");
            return sz instanceof Num ? (int) Double.parseDouble(((Num) sz).raw) : 0;
        } catch (Exception e) {
            return 0;
        }
    }
}
