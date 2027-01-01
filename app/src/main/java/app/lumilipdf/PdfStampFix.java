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

    /** The bytes to append to [pdf] (an incremental update); empty when nothing needs it. */
    public static byte[] fixUpdate(byte[] pdf, String blend) throws IOException {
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

    private static void collect(Parser p, Obj node, List<Indirect> out, HashSet<Integer> seen) {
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
        Parser p, byte[] pdf, Indirect io, String blend,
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
    private static Indirect ours(Parser p, byte[] pdf, Dict ad) {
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

    private static byte[] content(Parser p, byte[] pdf, Indirect io) {
        byte[] raw = io.stream;
        if (raw == null) {
            if (io.streamStart < 0 || io.streamEnd > pdf.length) return null;
            raw = Arrays.copyOfRange(pdf, io.streamStart, io.streamEnd);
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
            String w = new String(c, s, i - s, java.nio.charset.StandardCharsets.ISO_8859_1);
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
    private static void blend(Parser p, byte[] pdf, Indirect fo, String blend, TreeMap<Integer, Indirect> changed, HashSet<Integer> done) {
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
                    : fo.streamStart >= 0 && fo.streamEnd <= pdf.length ? Arrays.copyOfRange(pdf, fo.streamStart, fo.streamEnd) : null;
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
