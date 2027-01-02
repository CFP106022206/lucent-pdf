package app.lumilipdf;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Name;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.TreeMap;
import java.util.zip.Deflater;

/**
 * Writes 深色背景 into a PDF, so it opens dark anywhere: the same look as the viewer's
 * [DarkMatrix] (lightness inverted, hues kept, a little softened), but with transparency in the
 * page itself, so text stays text, nothing is turned into pictures, and the file hardly grows.
 *
 * <p>Each page's content becomes a form XObject, painted twice:
 * <ol>
 *   <li>on white paper as it is, then a white rectangle with blend mode Difference over it: every
 *       colour inverted (white paper black, black text white, but red cyan);</li>
 *   <li>the page once more, as an isolated group laid on with blend mode Hue: each spot takes back its own hue, while keeping
 *       the saturation and the (inverted) luminosity under it. Inverting keeps saturation and
 *       turns luminosity L into 1 − L, so the result is the page with only its lightness turned
 *       over. Hue blending leaves luminosity and saturation alone, so overlapping objects do not
 *       add up: the last one painted at a spot gives the hue, as it gives the colour on paper;</li>
 *   <li>a 90% grey with Multiply: the softening;</li>
 *   <li>a dark grey with Screen: black paper turns that grey (out = grey + (1 − grey)·in), as
 *       the viewer's paper ([PAPER]).</li>
 * </ol>
 * Annotations are drawn after the page content, outside all this, so markup and photos keep their
 * colours, as in the viewer.
 *
 * <p>The file must not be encrypted (write an unlocked copy first).
 */
public final class PdfDark {
    private PdfDark() {}

    /** The paper's dark grey, #161618: the viewer's DarkPaper (PdfViewer.kt). */
    private static final String PAPER = f(0x16 / 255f) + " " + f(0x16 / 255f) + " " + f(0x18 / 255f) + " rg\n";

    public static byte[] darkUpdate(byte[] pdf, boolean[] already) throws IOException { return darkUpdate(PdfBytes.of(pdf), already); }

    /**
     * The bytes to append to [pdf] (an incremental update) that make every page dark, except
     * those [already] dark of themselves (null: none), which stay as they are.
     */
    public static byte[] darkUpdate(PdfBytes pdf, boolean[] already) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false; // content streams are read from [pdf] when needed
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) throw new IOException("document catalog not found");
        if (p.trailer.map.containsKey("/Encrypt")) throw new IOException("encrypted");
        p.unpackObjectStreams();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) throw new IOException("document catalog not found");

        int[] next = {PdfRotate.nextFree(pdf, p)};
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        // the three blend modes, shared by every page
        Ref diff = add(changed, next, gs("/Difference"));
        Ref hue = add(changed, next, gs("/Hue"));
        Ref mul = add(changed, next, gs("/Multiply"));
        Ref scr = add(changed, next, gs("/Screen"));
        int[] done = {0};
        walk(p, pdf, catalog.map.get("/Pages"), null, null, changed, next, new HashSet<>(), diff, hue, mul, scr, done, already);
        if (done[0] == 0) throw new IOException("no pages found");
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /** [pdf] with [darkUpdate] appended. */
    public static byte[] dark(byte[] pdf, boolean[] already) throws IOException {
        byte[] tail = darkUpdate(PdfBytes.of(pdf), already);
        byte[] all = Arrays.copyOf(pdf, pdf.length + tail.length);
        System.arraycopy(tail, 0, all, pdf.length, tail.length);
        return all;
    }

    private static void walk(
        Parser p, PdfBytes pdf, Obj node, Obj resources, float[] media,
        TreeMap<Integer, Indirect> changed, int[] next, HashSet<Integer> seen,
        Ref diff, Ref hue, Ref mul, Ref scr, int[] done, boolean[] already
    ) throws IOException {
        if (!(node instanceof Ref)) return;
        if (!seen.add(((Ref) node).n)) return;
        Indirect io = p.objects.get(((Ref) node).n);
        if (io == null || !(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        Obj res = d.map.containsKey("/Resources") ? d.map.get("/Resources") : resources;
        float[] m = PdfRotate.box(p, d.map.get("/MediaBox"));
        if (m == null) m = media;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) walk(p, pdf, k, res, m, changed, next, seen, diff, hue, mul, scr, done, already);
            return;
        }
        int index = done[0]++;
        if (already != null && index < already.length && already[index]) return;
        if (m == null) m = new float[] {0, 0, 612, 792};
        float x0 = Math.min(m[0], m[2]), y0 = Math.min(m[1], m[3]);
        float w = Math.abs(m[2] - m[0]), h = Math.abs(m[3] - m[1]);

        // the page as it was, as a form
        Dict form = new Dict();
        form.map.put("/Type", new Name("/XObject"));
        form.map.put("/Subtype", new Name("/Form"));
        Arr bbox = new Arr();
        for (float v : new float[] {x0, y0, x0 + w, y0 + h}) bbox.items.add(num(v));
        form.map.put("/BBox", bbox);
        if (res != null) form.map.put("/Resources", res);
        Indirect formObj = new Indirect(next[0]++, 0);
        formObj.value = form;
        formObj.stream = contents(p, pdf, d.map.get("/Contents"), form);
        changed.put(formObj.num, formObj);

        // the second pass, as an isolated group: the page's own graphics states often name the
        // Normal blend mode outright (Chrome, Word), which would win over the Hue set around it;
        // inside the group they paint normally, and the finished group is laid on with Hue
        Dict top = new Dict();
        top.map.put("/Type", new Name("/XObject"));
        top.map.put("/Subtype", new Name("/Form"));
        top.map.put("/BBox", bbox);
        Dict tg = new Dict();
        tg.map.put("/Type", new Name("/Group"));
        tg.map.put("/S", new Name("/Transparency"));
        tg.map.put("/CS", new Name("/DeviceRGB"));
        tg.map.put("/I", new PdfEncryptor.Kw("true"));
        top.map.put("/Group", tg);
        Dict topXo = new Dict();
        topXo.map.put("/LpPage", new Ref(formObj.num, 0));
        Dict topRes = new Dict();
        topRes.map.put("/XObject", topXo);
        top.map.put("/Resources", topRes);
        Indirect topObj = new Indirect(next[0]++, 0);
        topObj.value = top;
        topObj.stream = "/LpPage Do\n".getBytes(StandardCharsets.ISO_8859_1);
        changed.put(topObj.num, topObj);

        // what the page draws now
        String r = f(x0) + " " + f(y0) + " " + f(w) + " " + f(h) + " re f\n";
        String ops = "q\n1 g\n" + r + "/LpPage Do\n/LpDiff gs\n1 g\n" + r + "/LpHue gs\n/LpTop Do\n/LpMul gs\n0.9 g\n" + r + "/LpScr gs\n" + PAPER + r + "Q\n";
        Dict cd = new Dict();
        Indirect content = new Indirect(next[0]++, 0);
        content.value = cd;
        content.stream = ops.getBytes(StandardCharsets.ISO_8859_1);
        changed.put(content.num, content);

        Dict xo = new Dict();
        xo.map.put("/LpPage", new Ref(formObj.num, 0));
        xo.map.put("/LpTop", new Ref(topObj.num, 0));
        Dict ext = new Dict();
        ext.map.put("/LpDiff", diff);
        ext.map.put("/LpHue", hue);
        ext.map.put("/LpMul", mul);
        ext.map.put("/LpScr", scr);
        Dict pageRes = new Dict();
        pageRes.map.put("/XObject", xo);
        pageRes.map.put("/ExtGState", ext);

        Indirect page = new Indirect(io.num, io.gen);
        Dict nd = new Dict();
        nd.map.putAll(d.map);
        nd.map.put("/Contents", new Ref(content.num, 0));
        nd.map.put("/Resources", pageRes);
        if (!nd.map.containsKey("/Group")) {
            // blend in RGB (a CMYK page would otherwise invert in ink, not in light)
            Dict g = new Dict();
            g.map.put("/Type", new Name("/Group"));
            g.map.put("/S", new Name("/Transparency"));
            g.map.put("/CS", new Name("/DeviceRGB"));
            nd.map.put("/Group", g);
        }
        page.value = nd;
        changed.put(page.num, page);
    }

    /**
     * The page's content as one stream for [form] (its filter set there): a single stream is
     * taken as it is; several are decompressed, joined and compressed again.
     */
    private static byte[] contents(Parser p, PdfBytes pdf, Obj c, Dict form) throws IOException {
        Obj v = c;
        if (v instanceof Ref) {
            Indirect io = p.objects.get(((Ref) v).n);
            if (io != null && io.hasStream && io.value instanceof Dict) {
                Dict sd = (Dict) io.value;
                for (String k : new String[] {"/Filter", "/DecodeParms"}) {
                    Obj x = PdfRotate.resolve(p, sd.map.get(k));
                    if (x != null) form.map.put(k, x);
                }
                return raw(pdf, io);
            }
            v = io == null ? null : io.value;
        }
        if (!(v instanceof Arr)) return new byte[0];
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (Obj item : ((Arr) v).items) {
            if (!(item instanceof Ref)) continue;
            Indirect io = p.objects.get(((Ref) item).n);
            if (io == null || !io.hasStream || !(io.value instanceof Dict)) continue;
            all.write(decoded(p, (Dict) io.value, raw(pdf, io)));
            all.write('\n');
        }
        form.map.put("/Filter", new Name("/FlateDecode"));
        return deflate(all.toByteArray());
    }

    private static byte[] raw(PdfBytes pdf, Indirect io) throws IOException {
        if (io.stream != null) return io.stream;
        if (io.streamStart < 0 || io.streamEnd > pdf.length) throw new IOException("page content unreadable");
        return pdf.slice(io.streamStart, io.streamEnd);
    }

    /** Stream data without its filter; only Flate (without predictors) or none. */
    private static byte[] decoded(Parser p, Dict sd, byte[] data) throws IOException {
        Obj f = PdfRotate.resolve(p, sd.map.get("/Filter"));
        if (f instanceof Arr && ((Arr) f).items.size() == 1) f = PdfRotate.resolve(p, ((Arr) f).items.get(0));
        if (f == null || f instanceof Arr && ((Arr) f).items.isEmpty()) return data;
        if (f instanceof Name && ((Name) f).raw.equals("/FlateDecode") && sd.map.get("/DecodeParms") == null) {
            return Parser.inflate(data);
        }
        throw new IOException("unsupported page content filter");
    }

    private static byte[] deflate(byte[] in) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION);
        d.setInput(in);
        d.finish();
        ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(64, in.length / 3));
        byte[] buf = new byte[65536];
        while (!d.finished()) {
            int n = d.deflate(buf);
            bo.write(buf, 0, n);
        }
        d.end();
        return bo.toByteArray();
    }

    private static Dict gs(String mode) {
        Dict d = new Dict();
        d.map.put("/Type", new Name("/ExtGState"));
        d.map.put("/BM", new Name(mode));
        return d;
    }

    private static Ref add(TreeMap<Integer, Indirect> changed, int[] next, Obj value) {
        Indirect o = new Indirect(next[0]++, 0);
        o.value = value;
        changed.put(o.num, o);
        return new Ref(o.num, 0);
    }

    private static Num num(float v) { return new Num(f(v)); }

    private static String f(float v) {
        if (v == Math.rint(v)) return Long.toString((long) v);
        String s = String.format(java.util.Locale.ROOT, "%.4f", v);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }
}
