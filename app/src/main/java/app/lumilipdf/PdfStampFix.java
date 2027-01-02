package app.lumilipdf;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Name;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Finishes our own stamps in a file the platform has just written, where it cannot itself
 * (PdfDoc.applyInk): only stamps carrying our sign (PdfDoc.markOf) are touched, nothing else.
 *
 * <ul>
 *   <li>the print flag (/F 4): without it strict readers (Acrobat) leave them out when printing;</li>
 *   <li>each one as an object of its own: the platform writes the stamp added last to a page
 *       straight into the page's /Annots, and readers that only take references there (MuPDF and
 *       what is built on it) do not show it at all;</li>
 *   <li>a highlighter blends with the page ([blend]: /Multiply, or /Screen for a dark copy), as
 *       in the viewer: under the text instead of a tinted film over it. The platform writes the
 *       stroke's transparency but no blend mode; a highlighter is what is translucent in our
 *       stamps (PdfDoc.toStroke reads it back the same way).</li>
 *   <li>line ends and corners as the viewer draws them (InkPainter): round, a highlighter's ends
 *       square. The platform writes none, and the default (flat ends, sharp corners) shortens a
 *       highlighter by half its width at each end and spikes a pen's sharp turns.</li>
 * </ul>
 *
 * <p>An encrypted file is left as it is (its strings would need encrypting again).
 */
public final class PdfStampFix {
    private PdfStampFix() {}

    /** Under this opacity a stroke is a highlighter (PdfDoc.toStroke: alpha below 200). */
    private static final double TRANSLUCENT = 200 / 255.0;

    /** "liuli" and version 1, in 0.01 pt units: PdfDoc.MARK_CODE. */
    private static final int[] MARK = {108, 105, 117, 108, 105, 20};

    public static byte[] fixUpdate(byte[] pdf, String blend) throws IOException { return fixUpdate(PdfBytes.of(pdf), blend); }

    /** The bytes to append to [pdf] (an incremental update); empty when nothing needs it. */
    public static byte[] fixUpdate(PdfBytes pdf, String blend) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false; // appearance streams are read from [pdf] when needed
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) return new byte[0];
        if (p.trailer.map.containsKey("/Encrypt")) return new byte[0];
        p.unpackObjectStreams();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) return new byte[0];
        List<Indirect> pages = new ArrayList<>();
        collect(p, catalog.map.get("/Pages"), pages, new HashSet<>());
        int[] next = {PdfRotate.nextFree(pdf, p)};
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        HashSet<Integer> done = new HashSet<>();
        for (Indirect page : pages) page(p, pdf, page, blend, changed, next, done);
        if (changed.isEmpty()) return new byte[0];
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /** Page [index] split by who made its annotations (see [splitPage]). */
    public static final class Split {
        /** To append to the file: the page keeps only our stamps. */
        public final byte[] ours;
        /** To append to the file: the page keeps everything but our stamps. */
        public final byte[] others;
        /** How many of ours there are on the page. */
        public final int count;

        Split(byte[] ours, byte[] others, int count) { this.ours = ours; this.others = others; this.count = count; }
    }

    public static Split splitPage(byte[] pdf, int index) throws IOException { return splitPage(PdfBytes.of(pdf), index); }

    /**
     * Page [index] (from 0) split in two by who made its annotations, for a page the platform
     * must not read (PdfDoc.takeInk: another app's stamp there draws text): the platform reads our
     * stamps from the file with only them on the page, and the renderer goes on with the file
     * without them. Nothing in any annotation changes, only which ones the page lists. Null when
     * the page has none of ours, or the file cannot be handled so (encrypted).
     */
    public static Split splitPage(PdfBytes pdf, int index) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false;
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) return null;
        if (p.trailer.map.containsKey("/Encrypt")) return null;
        p.unpackObjectStreams();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) return null;
        List<Indirect> pages = new ArrayList<>();
        collect(p, catalog.map.get("/Pages"), pages, new HashSet<>());
        if (index < 0 || index >= pages.size()) return null;
        Indirect io = pages.get(index);
        Obj raw = ((Dict) io.value).map.get("/Annots");
        Obj annots = PdfRotate.resolve(p, raw);
        if (!(annots instanceof Arr)) return null;
        Arr mine = new Arr(), rest = new Arr();
        for (Obj item : ((Arr) annots).items) {
            Dict ad = PdfRotate.dict(p, item);
            // ours, and still as the platform wrote it (another app may have drawn it anew since)
            boolean take = ad != null && ours(p, pdf, ad) != null;
            if (take) {
                Dict ap = PdfRotate.dict(p, ad.map.get("/AP"));
                take = ap != null && PdfRotate.platformReads(p, pdf, ap.map.get("/N"), 0);
            }
            (take ? mine : rest).items.add(item);
        }
        if (mine.items.isEmpty()) return null;
        return new Split(listed(pdf, p, io, raw, mine), listed(pdf, p, io, raw, rest), mine.items.size());
    }

    /** The update that makes [page]'s annotations [list] ([raw]: its /Annots as the page has it). */
    private static byte[] listed(PdfBytes pdf, Parser p, Indirect page, Obj raw, Arr list) throws IOException {
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        if (raw instanceof Ref && p.objects.get(((Ref) raw).n) != null) {
            Indirect a = new Indirect(((Ref) raw).n, ((Ref) raw).g);
            a.value = list;
            changed.put(a.num, a);
        } else {
            Indirect np = new Indirect(page.num, page.gen);
            Dict nd = new Dict();
            nd.map.putAll(((Dict) page.value).map);
            nd.map.put("/Annots", list);
            np.value = nd;
            changed.put(np.num, np);
        }
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /** A photo in one of our stamps, as the file has it: all of it, whatever the stamp's box cuts off. */
    public static final class Photo {
        /** Where the picture's unit square goes on the page (PDF space): a b c d e f. */
        public final float[] m;
        public final int width, height;
        /** Its pixels, ARGB, top row first. */
        public final int[] argb;

        Photo(float[] m, int width, int height, int[] argb) { this.m = m; this.width = width; this.height = height; this.argb = argb; }
    }

    public static List<Photo> photos(byte[] pdf, int index) throws IOException { return photos(PdfBytes.of(pdf), index); }

    /**
     * The photos in our stamps on page [index] (from 0), read from the file itself. The platform
     * hands a stamp's picture over only as far as the stamp's box shows it (the rest transparent,
     * and on a turned photo not even that part right), so a photo reaching past its page would
     * lose the rest at the next save. Only pictures the way the platform writes them (8-bit RGB,
     * Flate, with an 8-bit grey Flate soft mask or none); others are left out.
     */
    public static List<Photo> photos(PdfBytes pdf, int index) throws IOException {
        List<Photo> out = new ArrayList<>();
        Parser p = new Parser(pdf);
        p.keepStreams = false;
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) return out;
        if (p.trailer.map.containsKey("/Encrypt")) return out;
        p.unpackObjectStreams();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) return out;
        List<Indirect> pages = new ArrayList<>();
        collect(p, catalog.map.get("/Pages"), pages, new HashSet<>());
        if (index < 0 || index >= pages.size()) return out;
        Obj annots = PdfRotate.resolve(p, ((Dict) pages.get(index).value).map.get("/Annots"));
        if (!(annots instanceof Arr)) return out;
        for (Obj item : ((Arr) annots).items) {
            Dict ad = PdfRotate.dict(p, item);
            Indirect fo = ad == null ? null : ours(p, pdf, ad);
            if (fo == null) continue;
            try {
                Photo ph = photo(p, pdf, ad, fo);
                if (ph != null) out.add(ph);
            } catch (IOException | RuntimeException e) {
                // this one as the platform gives it
            }
        }
        return out;
    }

    private static Photo photo(Parser p, PdfBytes pdf, Dict ad, Indirect fo) throws IOException {
        Dict form = (Dict) fo.value;
        byte[] c = content(p, pdf, fo);
        if (c == null) return null;
        // "a b c d e f cm /Name Do": the last six numbers before cm, the name before Do
        String s = new String(c, StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher mt = java.util.regex.Pattern.compile(
            "(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+cm\\s+/([^\\s/\\[\\]<>()]+)\\s+Do").matcher(s);
        if (!mt.find()) return null;
        float[] cm = new float[6];
        for (int k = 0; k < 6; k++) cm[k] = Float.parseFloat(mt.group(k + 1));
        Dict res = PdfRotate.dict(p, form.map.get("/Resources"));
        Dict xo = res == null ? null : PdfRotate.dict(p, res.map.get("/XObject"));
        Obj ir = xo == null ? null : xo.map.get("/" + mt.group(7));
        if (!(ir instanceof Ref)) return null;
        Indirect img = p.objects.get(((Ref) ir).n);
        if (img == null || !img.hasStream || !(img.value instanceof Dict)) return null;
        Dict id = (Dict) img.value;
        int w = (int) num(p, id.map.get("/Width")), h = (int) num(p, id.map.get("/Height"));
        if (w <= 0 || h <= 0 || (long) w * h > 40_000_000L) return null;
        if (num(p, id.map.get("/BitsPerComponent")) != 8) return null;
        Obj cs = PdfRotate.resolve(p, id.map.get("/ColorSpace"));
        if (!(cs instanceof Name) || !((Name) cs).raw.equals("/DeviceRGB")) return null;
        if (id.map.containsKey("/Decode") || id.map.containsKey("/Mask")) return null;
        byte[] rgb = content(p, pdf, img);
        if (rgb == null || rgb.length < w * h * 3) return null;
        byte[] alpha = null;
        Obj sm = id.map.get("/SMask");
        if (sm != null) {
            Indirect mo = sm instanceof Ref ? p.objects.get(((Ref) sm).n) : null;
            if (mo == null || !mo.hasStream || !(mo.value instanceof Dict)) return null;
            Dict md = (Dict) mo.value;
            if (num(p, md.map.get("/Width")) != w || num(p, md.map.get("/Height")) != h || num(p, md.map.get("/BitsPerComponent")) != 8) return null;
            if (md.map.containsKey("/Decode") || md.map.containsKey("/Matte")) return null;
            alpha = content(p, pdf, mo);
            if (alpha == null || alpha.length < w * h) return null;
        }
        int[] px = new int[w * h];
        for (int k = 0; k < px.length; k++) {
            int a = alpha == null ? 255 : alpha[k] & 0xFF;
            px[k] = a << 24 | (rgb[k * 3] & 0xFF) << 16 | (rgb[k * 3 + 1] & 0xFF) << 8 | (rgb[k * 3 + 2] & 0xFF);
        }
        // the unit square on the page: through cm, the form's matrix, and the fit of its box onto /Rect
        float[] fm = matrix(p, form.map.get("/Matrix"));
        float[] rect = PdfRotate.box(p, ad.map.get("/Rect"));
        float[] bbox = PdfRotate.box(p, form.map.get("/BBox"));
        float[] m = times(cm, fm);
        if (rect != null && bbox != null) m = times(m, fit(bbox, fm, rect));
        return new Photo(m, w, h, px);
    }

    private static double num(Parser p, Obj o) {
        Obj v = PdfRotate.resolve(p, o);
        if (!(v instanceof Num)) return -1;
        try { return Double.parseDouble(((Num) v).raw); } catch (NumberFormatException e) { return -1; }
    }

    private static float[] matrix(Parser p, Obj o) {
        float[] m = {1, 0, 0, 1, 0, 0};
        Obj r = PdfRotate.resolve(p, o);
        if (!(r instanceof Arr) || ((Arr) r).items.size() < 6) return m;
        for (int k = 0; k < 6; k++) {
            double v = num(p, ((Arr) r).items.get(k));
            if (v == -1 && !(PdfRotate.resolve(p, ((Arr) r).items.get(k)) instanceof Num)) return new float[] {1, 0, 0, 1, 0, 0};
            m[k] = (float) v;
        }
        return m;
    }

    /** [a] then [b] (PDF matrices, points as rows). */
    private static float[] times(float[] a, float[] b) {
        return new float[] {
            a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
            a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
            a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5],
        };
    }

    /** How a reader fits the form's box (through its matrix) onto the annotation's rectangle. */
    private static float[] fit(float[] bbox, float[] m, float[] rect) {
        float bx0 = Float.MAX_VALUE, by0 = Float.MAX_VALUE, bx1 = -Float.MAX_VALUE, by1 = -Float.MAX_VALUE;
        for (int c = 0; c < 4; c++) {
            float x = c % 2 == 0 ? bbox[0] : bbox[2];
            float y = c < 2 ? bbox[1] : bbox[3];
            float tx = m[0] * x + m[2] * y + m[4], ty = m[1] * x + m[3] * y + m[5];
            bx0 = Math.min(bx0, tx); bx1 = Math.max(bx1, tx);
            by0 = Math.min(by0, ty); by1 = Math.max(by1, ty);
        }
        float rx0 = Math.min(rect[0], rect[2]), rx1 = Math.max(rect[0], rect[2]);
        float ry0 = Math.min(rect[1], rect[3]), ry1 = Math.max(rect[1], rect[3]);
        if (bx1 - bx0 <= 0 || by1 - by0 <= 0) return new float[] {1, 0, 0, 1, 0, 0};
        float sx = (rx1 - rx0) / (bx1 - bx0), sy = (ry1 - ry0) / (by1 - by0);
        return new float[] {sx, 0, 0, sy, rx0 - bx0 * sx, ry0 - by0 * sy};
    }

    static void collect(Parser p, Obj node, List<Indirect> out, HashSet<Integer> seen) {
        if (!(node instanceof Ref) || !seen.add(((Ref) node).n)) return;
        Indirect io = p.objects.get(((Ref) node).n);
        if (io == null || !(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) collect(p, k, out, seen);
        } else {
            out.add(io);
        }
    }

    private static void page(
        Parser p, PdfBytes pdf, Indirect io, String blend,
        TreeMap<Integer, Indirect> changed, int[] next, HashSet<Integer> done
    ) throws IOException {
        Dict d = (Dict) io.value;
        Obj raw = d.map.get("/Annots");
        Obj annots = PdfRotate.resolve(p, raw);
        if (!(annots instanceof Arr)) return;
        Arr list = new Arr();
        boolean moved = false;
        for (Obj item : ((Arr) annots).items) {
            Dict ad = PdfRotate.dict(p, item);
            Indirect form = ad == null ? null : ours(p, pdf, ad);
            if (form == null) {
                list.items.add(item);
                continue;
            }
            blend(p, pdf, form, blend, changed, done);
            style(p, pdf, form, changed, done);
            Dict nd = new Dict();
            nd.map.putAll(ad.map);
            boolean flag = printFlag(p, nd);
            if (item instanceof Ref) {
                Ref r = (Ref) item;
                if (flag && !changed.containsKey(r.n)) {
                    Indirect o = new Indirect(r.n, r.g);
                    o.value = nd;
                    changed.put(r.n, o);
                }
                list.items.add(item);
            } else {
                Indirect o = new Indirect(next[0]++, 0);
                nd.map.put("/P", new Ref(io.num, io.gen));
                o.value = nd;
                changed.put(o.num, o);
                list.items.add(new Ref(o.num, 0));
                moved = true;
            }
        }
        if (!moved) return;
        if (raw instanceof Ref && p.objects.get(((Ref) raw).n) != null) {
            Indirect a = new Indirect(((Ref) raw).n, ((Ref) raw).g);
            a.value = list;
            changed.put(a.num, a);
        } else {
            Indirect np = new Indirect(io.num, io.gen);
            Dict nd = new Dict();
            nd.map.putAll(d.map);
            nd.map.put("/Annots", list);
            np.value = nd;
            changed.put(np.num, np);
        }
    }

    /** Sets Print in [ad]'s flags; false when it was set already. */
    private static boolean printFlag(Parser p, Dict ad) {
        int flags = 0;
        Obj f = PdfRotate.resolve(p, ad.map.get("/F"));
        if (f instanceof Num) {
            try { flags = (int) Double.parseDouble(((Num) f).raw); } catch (NumberFormatException ignored) {}
        }
        if ((flags & 4) != 0) return false;
        ad.map.put("/F", new Num(Integer.toString(flags | 4)));
        return true;
    }

    /** The appearance form of [ad] when it is one of our stamps (it draws our sign), else null. */
    static Indirect ours(Parser p, PdfBytes pdf, Dict ad) {
        Obj st = PdfRotate.resolve(p, ad.map.get("/Subtype"));
        if (!(st instanceof Name) || !((Name) st).raw.equals("/Stamp")) return null;
        Dict ap = PdfRotate.dict(p, ad.map.get("/AP"));
        Obj n = ap == null ? null : ap.map.get("/N");
        if (!(n instanceof Ref)) return null;
        Indirect fo = p.objects.get(((Ref) n).n);
        if (fo == null || !fo.hasStream || !(fo.value instanceof Dict)) return null;
        byte[] data = content(p, pdf, fo);
        return data != null && hasMark(data) ? fo : null;
    }

    static byte[] content(Parser p, PdfBytes pdf, Indirect io) {
        byte[] raw = io.stream;
        if (raw == null) {
            if (io.streamStart < 0 || io.streamEnd > pdf.length) return null;
            raw = pdf.slice(io.streamStart, io.streamEnd);
        }
        Dict sd = (Dict) io.value;
        Obj f = PdfRotate.resolve(p, sd.map.get("/Filter"));
        if (f instanceof Arr && ((Arr) f).items.size() == 1) f = PdfRotate.resolve(p, ((Arr) f).items.get(0));
        if (f == null) return raw;
        if (f instanceof Name && ((Name) f).raw.equals("/FlateDecode") && sd.map.get("/DecodeParms") == null) {
            try { return Parser.inflate(raw); } catch (IOException e) { return null; }
        }
        return null;
    }

    /**
     * The content draws our sign: a path filled with nothing but straight lines, out along
     * [MARK] and back the same way (as PdfDoc.isMark reads it: by the legs' lengths relative to
     * one another, 2.5 units either way).
     */
    static boolean hasMark(byte[] c) {
        List<double[]> path = new ArrayList<>();
        boolean straight = true;
        double[] nums = new double[6];
        int count = 0;
        int i = 0, len = c.length;
        while (i < len) {
            int ch = c[i] & 0xFF;
            if (Parser.ws(ch)) { i++; continue; }
            if (ch == '%') { while (i < len && c[i] != '\n' && c[i] != '\r') i++; continue; }
            if (ch == '(') { i = skipString(c, i); count = 0; continue; }
            if (ch == '<' || ch == '>' || ch == '[' || ch == ']' || ch == '{' || ch == '}' || ch == '/') {
                i++;
                if (ch == '/') while (i < len && !Parser.ws(c[i] & 0xFF) && !Parser.delim(c[i] & 0xFF)) i++;
                count = 0;
                continue;
            }
            int s = i;
            while (i < len && !Parser.ws(c[i] & 0xFF) && !Parser.delim(c[i] & 0xFF)) i++;
            String w = new String(c, s, i - s, StandardCharsets.ISO_8859_1);
            char w0 = w.charAt(0);
            if (w0 == '-' || w0 == '+' || w0 == '.' || Character.isDigit(w0)) {
                try {
                    double v = Double.parseDouble(w);
                    if (count < nums.length) nums[count] = v;
                    count++;
                } catch (NumberFormatException e) {
                    count = 0;
                }
                continue;
            }
            switch (w) {
                case "m":
                    path.clear();
                    straight = true;
                    if (count == 2) path.add(new double[] {nums[0], nums[1]}); else straight = false;
                    break;
                case "l":
                    if (count == 2) path.add(new double[] {nums[0], nums[1]}); else straight = false;
                    break;
                case "h":
                    break;
                case "c": case "v": case "y": case "re":
                    straight = false;
                    break;
                case "f": case "F": case "f*":
                    if (straight && isMark(path)) return true;
                    path.clear();
                    break;
                default:
                    if (w.equals("S") || w.equals("s") || w.equals("B") || w.equals("B*") || w.equals("b") || w.equals("b*") || w.equals("n")) path.clear();
                    break;
            }
            count = 0;
        }
        return false;
    }

    private static int skipString(byte[] c, int i) {
        int depth = 0;
        while (i < c.length) {
            byte b = c[i++];
            if (b == '\\') { i++; continue; }
            if (b == '(') depth++;
            else if (b == ')' && --depth == 0) break;
        }
        return i;
    }

    private static boolean isMark(List<double[]> pts) {
        List<double[]> v = new ArrayList<>();
        for (double[] q : pts) {
            double[] last = v.isEmpty() ? null : v.get(v.size() - 1);
            if (last == null || Math.abs(last[0] - q[0]) > 1e-3 || Math.abs(last[1] - q[1]) > 1e-3) v.add(q);
        }
        int n = MARK.length;
        if (v.size() != 2 * n + 1) return false;
        double[] legs = new double[n];
        double sum = 0;
        int code = 0;
        for (int k = 0; k < n; k++) {
            legs[k] = Math.hypot(v.get(k + 1)[0] - v.get(k)[0], v.get(k + 1)[1] - v.get(k)[1]);
            sum += legs[k];
            code += MARK[k];
        }
        if (legs[0] <= 0) return false;
        double unit = sum / code, tol = unit * 2.5;
        for (int k = 0; k <= n; k++) {
            double[] f = v.get(k), b = v.get(2 * n - k);
            if (Math.hypot(f[0] - b[0], f[1] - b[1]) > tol) return false;
        }
        for (int k = 0; k < n; k++) if (Math.abs(legs[k] - MARK[k] * unit) > tol) return false;
        return true;
    }

    /** Gives the translucent graphics states of our appearance [fo] the blend mode [blend]. */
    private static void blend(Parser p, PdfBytes pdf, Indirect fo, String blend, TreeMap<Integer, Indirect> changed, HashSet<Integer> done) {
        if (!done.add(fo.num)) return;
        Dict form = (Dict) fo.value;
        Obj resRaw = form.map.get("/Resources");
        Dict res = PdfRotate.dict(p, resRaw);
        if (res == null) return;
        Obj gsRaw = res.map.get("/ExtGState");
        Dict states = PdfRotate.dict(p, gsRaw);
        if (states == null) return;
        Dict newStates = new Dict();
        boolean direct = false;
        for (Map.Entry<String, Obj> e : states.map.entrySet()) {
            Obj v = e.getValue();
            Dict gs = PdfRotate.dict(p, v);
            Dict ng = gs == null ? null : withBlend(p, gs, blend);
            if (ng == null) {
                newStates.map.put(e.getKey(), v);
            } else if (v instanceof Ref) {
                Ref r = (Ref) v;
                if (done.add(-1 - r.n) && !changed.containsKey(r.n)) {
                    Indirect o = new Indirect(r.n, r.g);
                    o.value = ng;
                    changed.put(r.n, o);
                }
                newStates.map.put(e.getKey(), v);
            } else {
                newStates.map.put(e.getKey(), ng);
                direct = true;
            }
        }
        if (!direct) return;
        // a state written into the form's own resources: the one holding it is written again
        if (gsRaw instanceof Ref) {
            put(changed, (Ref) gsRaw, newStates);
        } else {
            Dict nr = new Dict();
            nr.map.putAll(res.map);
            nr.map.put("/ExtGState", newStates);
            if (resRaw instanceof Ref) {
                put(changed, (Ref) resRaw, nr);
            } else {
                byte[] raw = fo.stream != null ? fo.stream
                    : fo.streamStart >= 0 && fo.streamEnd <= pdf.length ? pdf.slice(fo.streamStart, fo.streamEnd) : null;
                if (raw == null || changed.containsKey(fo.num)) return;
                Indirect copy = new Indirect(fo.num, fo.gen);
                Dict cd = new Dict();
                cd.map.putAll(form.map);
                cd.map.remove("/Length");
                cd.map.put("/Resources", nr);
                copy.value = cd;
                copy.stream = raw;
                copy.hasStream = true;
                changed.put(copy.num, copy);
            }
        }
    }

    /** Round corners, and round ends (square for a highlighter), set first thing in our appearance [fo]. */
    private static void style(Parser p, PdfBytes pdf, Indirect fo, TreeMap<Integer, Indirect> changed, HashSet<Integer> done) {
        if (!done.add(-2_000_000_000 + fo.num)) return;
        Indirect cur = changed.containsKey(fo.num) ? changed.get(fo.num) : fo;
        byte[] c = content(p, pdf, cur);
        if (c == null) return;
        String head = new String(c, 0, Math.min(c.length, 16), StandardCharsets.ISO_8859_1);
        if (head.startsWith(STYLE)) return;
        if (!strokes(c)) return;
        int cap = translucent(p, (Dict) cur.value) ? 2 : 1;
        byte[] pre = (STYLE + cap + " J\n").getBytes(StandardCharsets.ISO_8859_1);
        byte[] all = new byte[pre.length + c.length];
        System.arraycopy(pre, 0, all, 0, pre.length);
        System.arraycopy(c, 0, all, pre.length, c.length);
        Indirect copy = new Indirect(fo.num, fo.gen);
        Dict cd = new Dict();
        cd.map.putAll(((Dict) cur.value).map);
        cd.map.remove("/Length");
        cd.map.remove("/DecodeParms");
        cd.map.put("/Filter", new Name("/FlateDecode"));
        copy.value = cd;
        copy.stream = deflate(all);
        copy.hasStream = true;
        changed.put(copy.num, copy);
    }

    /** How our style starts an appearance: line join round, then the line cap. */
    private static final String STYLE = "1 j ";

    /** The content strokes a path somewhere (S, s, B, b and their even-odd forms). */
    private static boolean strokes(byte[] c) {
        for (int i = 0; i < c.length; i++) {
            int ch = c[i];
            if (ch != 'S' && ch != 's' && ch != 'B' && ch != 'b') continue;
            boolean before = i == 0 || Parser.ws(c[i - 1] & 0xFF);
            int j = i + 1;
            if (j < c.length && c[j] == '*' && ch != 'S' && ch != 's') j++;
            boolean after = j >= c.length || Parser.ws(c[j] & 0xFF);
            if (before && after) return true;
        }
        return false;
    }

    /** A graphics state of [form]'s own is translucent (a highlighter). */
    private static boolean translucent(Parser p, Dict form) {
        Dict res = PdfRotate.dict(p, form.map.get("/Resources"));
        Dict states = res == null ? null : PdfRotate.dict(p, res.map.get("/ExtGState"));
        if (states == null) return false;
        for (Obj v : states.map.values()) {
            Dict gs = PdfRotate.dict(p, v);
            if (gs == null) continue;
            double ca = alpha(p, gs.map.get("/CA"));
            if (ca > 0 && ca < TRANSLUCENT) return true;
        }
        return false;
    }

    private static byte[] deflate(byte[] in) {
        java.util.zip.Deflater d = new java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION);
        d.setInput(in);
        d.finish();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(Math.max(64, in.length / 3));
        byte[] buf = new byte[65536];
        while (!d.finished()) bo.write(buf, 0, d.deflate(buf));
        d.end();
        return bo.toByteArray();
    }

    private static void put(TreeMap<Integer, Indirect> changed, Ref r, Obj value) {
        if (changed.containsKey(r.n)) return;
        Indirect o = new Indirect(r.n, r.g);
        o.value = value;
        changed.put(r.n, o);
    }

    /** [gs] with blend mode [blend], if it is translucent and does not have it yet; else null. */
    private static Dict withBlend(Parser p, Dict gs, String blend) {
        double ca = alpha(p, gs.map.get("/CA")), fa = alpha(p, gs.map.get("/ca"));
        boolean translucent = (ca > 0 && ca < TRANSLUCENT) || (fa > 0 && fa < TRANSLUCENT);
        if (!translucent) return null;
        Obj bm = PdfRotate.resolve(p, gs.map.get("/BM"));
        if (bm instanceof Name && ((Name) bm).raw.equals(blend)) return null;
        Dict ng = new Dict();
        ng.map.putAll(gs.map);
        ng.map.put("/BM", new Name(blend));
        return ng;
    }

    private static double alpha(Parser p, Obj o) {
        Obj v = PdfRotate.resolve(p, o);
        if (!(v instanceof Num)) return -1;
        try { return Double.parseDouble(((Num) v).raw); } catch (NumberFormatException e) { return -1; }
    }
}
