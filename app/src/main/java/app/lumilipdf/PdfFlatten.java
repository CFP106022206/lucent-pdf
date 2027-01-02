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
import java.util.TreeMap;

/**
 * 把标注固定到页面 (导出 PDF): every annotation that shows is painted into its page, as it looks,
 * and taken off the page's annotation list. Any reader, any print setting then shows it, and
 * nobody can pick it up any more.
 *
 * <p>An annotation's look is its normal appearance (/AP /N, the state /AS picks), a form; it is
 * drawn where the annotation is, the way a reader places it (PDF 32000-1 12.5.5): the form's
 * /BBox through its /Matrix, fitted onto /Rect. Nothing in the form changes. The page's content is
 * wrapped in q … Q first, so whatever it leaves set does not reach the annotations.
 *
 * <p>Left as they are: links, form fields (widgets), pop-up notes (those of an annotation that is
 * painted in go with it), annotations marked hidden or not for the screen, ones in optional content
 * (a layer that may be off), and any without an appearance to paint. Printing is not asked about:
 * the platform writes our own stamps without the print flag.
 *
 * <p>The file must not be encrypted (write an unlocked copy first).
 */
public final class PdfFlatten {
    private PdfFlatten() {}

    public static byte[] flattenUpdate(byte[] pdf) throws IOException { return flattenUpdate(PdfBytes.of(pdf)); }

    /** The bytes to append to [pdf] (an incremental update); empty when no page has anything to paint in. */
    public static byte[] flattenUpdate(PdfBytes pdf) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false; // appearance streams are referred to, not read
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) throw new IOException("document catalog not found");
        if (p.trailer.map.containsKey("/Encrypt")) throw new IOException("encrypted");
        p.unpackObjectStreams();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) throw new IOException("document catalog not found");
        int[] next = {PdfRotate.nextFree(pdf, p)};
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        walk(p, pdf, catalog.map.get("/Pages"), null, changed, next, new HashSet<>());
        if (changed.isEmpty()) return new byte[0];
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /** [pdf] with [flattenUpdate] appended. */
    public static byte[] flatten(byte[] pdf) throws IOException {
        byte[] tail = flattenUpdate(PdfBytes.of(pdf));
        if (tail.length == 0) return pdf;
        byte[] all = Arrays.copyOf(pdf, pdf.length + tail.length);
        System.arraycopy(tail, 0, all, pdf.length, tail.length);
        return all;
    }

    private static void walk(
        Parser p, PdfBytes pdf, Obj node, Obj resources,
        TreeMap<Integer, Indirect> changed, int[] next, HashSet<Integer> seen
    ) throws IOException {
        if (!(node instanceof Ref)) return;
        if (!seen.add(((Ref) node).n)) return;
        Indirect io = p.objects.get(((Ref) node).n);
        if (io == null || !(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        Obj res = d.map.containsKey("/Resources") ? d.map.get("/Resources") : resources;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) walk(p, pdf, k, res, changed, next, seen);
            return;
        }
        page(p, pdf, io, d, res, changed, next);
    }

    private static void page(
        Parser p, PdfBytes pdf, Indirect io, Dict d, Obj res,
        TreeMap<Integer, Indirect> changed, int[] next
    ) throws IOException {
        Obj annots = PdfRotate.resolve(p, d.map.get("/Annots"));
        if (!(annots instanceof Arr)) return;
        StringBuilder ops = new StringBuilder();
        Dict xobjects = new Dict();
        List<Obj> kept = new ArrayList<>();
        HashSet<Integer> popups = new HashSet<>();
        int k = 0;
        for (Obj item : ((Arr) annots).items) {
            Dict ad = PdfRotate.dict(p, item);
            String look = ad == null ? null : paint(p, pdf, ad, "/LpFlat" + k, xobjects, changed);
            if (look == null) {
                kept.add(item);
                continue;
            }
            ops.append(look);
            k++;
            Obj pop = ad.map.get("/Popup");
            if (pop instanceof Ref) popups.add(((Ref) pop).n);
        }
        if (k == 0) return;
        // its pop-up note goes with an annotation painted in (nothing to open it from any more)
        List<Obj> left = new ArrayList<>();
        for (Obj item : kept) if (!(item instanceof Ref && popups.contains(((Ref) item).n))) left.add(item);

        // the content: q, as it was, Q, the annotations
        Indirect open = stream(next, "q\n");
        Indirect close = stream(next, "Q\n" + ops);
        changed.put(open.num, open);
        changed.put(close.num, close);
        Arr contents = new Arr();
        contents.items.add(new Ref(open.num, 0));
        Obj c = d.map.get("/Contents");
        Obj cv = PdfRotate.resolve(p, c);
        if (cv instanceof Arr) contents.items.addAll(((Arr) cv).items);
        else if (c != null) contents.items.add(c);
        contents.items.add(new Ref(close.num, 0));

        // its resources, with the appearances as forms of the page
        Dict nr = new Dict();
        Dict r = PdfRotate.dict(p, res);
        if (r != null) nr.map.putAll(r.map);
        Dict xo = new Dict();
        Dict had = r == null ? null : PdfRotate.dict(p, r.map.get("/XObject"));
        if (had != null) xo.map.putAll(had.map);
        xo.map.putAll(xobjects.map);
        nr.map.put("/XObject", xo);

        Indirect page = new Indirect(io.num, io.gen);
        Dict nd = new Dict();
        nd.map.putAll(d.map);
        nd.map.put("/Contents", contents);
        nd.map.put("/Resources", nr);
        if (left.isEmpty()) nd.map.remove("/Annots");
        else {
            Arr a = new Arr();
            a.items.addAll(left);
            nd.map.put("/Annots", a);
        }
        page.value = nd;
        changed.put(page.num, page);
    }

    /**
     * What paints annotation [ad] into the page, its form put in [xobjects] as [name]; null when it
     * stays an annotation (see the class).
     */
    private static String paint(Parser p, PdfBytes pdf, Dict ad, String name, Dict xobjects, TreeMap<Integer, Indirect> changed) throws IOException {
        Obj st = PdfRotate.resolve(p, ad.map.get("/Subtype"));
        if (!(st instanceof Name)) return null;
        String sub = ((Name) st).raw;
        if (sub.equals("/Link") || sub.equals("/Popup") || sub.equals("/Widget")) return null;
        int flags = 0;
        Obj f = PdfRotate.resolve(p, ad.map.get("/F"));
        if (f instanceof Num) {
            try { flags = (int) Double.parseDouble(((Num) f).raw); } catch (NumberFormatException ignored) {}
        }
        if ((flags & (2 | 32)) != 0) return null; // Hidden, NoView
        if (ad.map.containsKey("/OC")) return null;
        Dict ap = PdfRotate.dict(p, ad.map.get("/AP"));
        if (ap == null) return null;
        Obj n = ap.map.get("/N");
        Obj nv = PdfRotate.resolve(p, n);
        if (nv instanceof Dict && !isForm(p, n)) {
            // appearance states: the one /AS names
            Obj as = PdfRotate.resolve(p, ad.map.get("/AS"));
            if (!(as instanceof Name)) return null;
            n = ((Dict) nv).map.get(((Name) as).raw);
        }
        if (!(n instanceof Ref) || !isForm(p, n)) return null;
        Indirect fo = p.objects.get(((Ref) n).n);
        Dict form = (Dict) fo.value;
        float[] rect = PdfRotate.box(p, ad.map.get("/Rect"));
        float[] bbox = PdfRotate.box(p, form.map.get("/BBox"));
        if (rect == null || bbox == null) return null;
        float[] m = matrix(p, form.map.get("/Matrix"));
        // the form's box as the matrix turns it, and the fit onto the annotation's rectangle
        float bx0 = Float.MAX_VALUE, by0 = Float.MAX_VALUE, bx1 = -Float.MAX_VALUE, by1 = -Float.MAX_VALUE;
        for (int c = 0; c < 4; c++) {
            float x = c % 2 == 0 ? bbox[0] : bbox[2];
            float y = c < 2 ? bbox[1] : bbox[3];
            float tx = m[0] * x + m[2] * y + m[4];
            float ty = m[1] * x + m[3] * y + m[5];
            bx0 = Math.min(bx0, tx); bx1 = Math.max(bx1, tx);
            by0 = Math.min(by0, ty); by1 = Math.max(by1, ty);
        }
        float rx0 = Math.min(rect[0], rect[2]), rx1 = Math.max(rect[0], rect[2]);
        float ry0 = Math.min(rect[1], rect[3]), ry1 = Math.max(rect[1], rect[3]);
        if (bx1 - bx0 <= 0 || by1 - by0 <= 0 || rx1 - rx0 <= 0 || ry1 - ry0 <= 0) return null;
        float sx = (rx1 - rx0) / (bx1 - bx0), sy = (ry1 - ry0) / (by1 - by0);
        float ex = rx0 - bx0 * sx, ey = ry0 - by0 * sy;
        if (!form.map.containsKey("/Subtype")) {
            // an appearance without /Subtype /Form: painted with Do it must say it is one
            Indirect copy = new Indirect(fo.num, fo.gen);
            Dict cd = new Dict();
            cd.map.putAll(form.map);
            cd.map.remove("/Length");
            cd.map.put("/Type", new Name("/XObject"));
            cd.map.put("/Subtype", new Name("/Form"));
            copy.value = cd;
            if (fo.stream != null) copy.stream = fo.stream;
            else if (fo.streamStart >= 0 && fo.streamEnd <= pdf.length) copy.stream = pdf.slice(fo.streamStart, fo.streamEnd);
            else return null;
            copy.hasStream = true;
            changed.put(copy.num, copy);
        }
        xobjects.map.put(name, new Ref(fo.num, fo.gen));
        return "q " + f(sx) + " 0 0 " + f(sy) + " " + f(ex) + " " + f(ey) + " cm " + name + " Do Q\n";
    }

    /** [o] is a form: a stream (by reference) with a /BBox. */
    private static boolean isForm(Parser p, Obj o) {
        if (!(o instanceof Ref)) return false;
        Indirect io = p.objects.get(((Ref) o).n);
        return io != null && io.hasStream && io.value instanceof Dict && ((Dict) io.value).map.containsKey("/BBox");
    }

    private static float[] matrix(Parser p, Obj o) {
        float[] m = {1, 0, 0, 1, 0, 0};
        Obj r = PdfRotate.resolve(p, o);
        if (!(r instanceof Arr) || ((Arr) r).items.size() < 6) return m;
        for (int k = 0; k < 6; k++) {
            Obj v = PdfRotate.resolve(p, ((Arr) r).items.get(k));
            if (!(v instanceof Num)) return new float[] {1, 0, 0, 1, 0, 0};
            m[k] = (float) Double.parseDouble(((Num) v).raw);
        }
        return m;
    }

    private static Indirect stream(int[] next, String ops) {
        Indirect o = new Indirect(next[0]++, 0);
        o.value = new Dict();
        o.stream = ops.getBytes(StandardCharsets.ISO_8859_1);
        o.hasStream = true;
        return o;
    }

    private static String f(float v) {
        if (v == Math.rint(v)) return Long.toString((long) v);
        String s = String.format(java.util.Locale.ROOT, "%.6f", v);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }
}
