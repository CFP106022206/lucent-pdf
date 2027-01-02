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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Other apps' stamps as whole things to move, resize or delete (PdfDoc.liftOthers): found,
 * drawn alone, hidden while the viewer shows them as marks, and put back where they were left.
 * Only which page lists them, their /Rect, /P and the hidden flag ever change: what they draw,
 * who made them and their notes stay as they are. Our own stamps ([PdfStampFix#ours]) are not
 * among them (they are taken apart instead). An encrypted file has none.
 */
public final class PdfOthers {
    private PdfOthers() {}

    /** Flags that keep a stamp where it is: hidden (2), not shown (32), read-only (64), locked (128). */
    private static final int KEEP = 2 | 32 | 64 | 128;

    /** What [place] does with a stamp. */
    public static final int STAY = 0, MOVE = 1, DELETE = 2;

    public static double[][] list(byte[] pdf) throws IOException { return list(PdfBytes.of(pdf)); }

    /**
     * Per page (from 0): for each stamp that may be moved, object number, generation and its
     * /Rect (x0, y0, x1, y1, PDF space, lower left first). Null when the file cannot be read so.
     */
    public static double[][] list(PdfBytes pdf) throws IOException {
        Parser p = open(pdf);
        if (p == null) return null;
        List<Indirect> pages = pages(p);
        double[][] out = new double[pages.size()][];
        for (int k = 0; k < out.length; k++) {
            List<Double> v = new ArrayList<>();
            Obj annots = PdfRotate.resolve(p, ((Dict) pages.get(k).value).map.get("/Annots"));
            if (annots instanceof Arr) {
                for (Obj item : ((Arr) annots).items) {
                    if (!(item instanceof Ref)) continue; // written into the page's list itself: not ours to move
                    Dict ad = PdfRotate.dict(p, item);
                    if (ad == null) continue;
                    Obj st = PdfRotate.resolve(p, ad.map.get("/Subtype"));
                    if (!(st instanceof Name) || !((Name) st).raw.equals("/Stamp")) continue;
                    if ((flags(p, ad) & KEEP) != 0 || ad.map.get("/AP") == null) continue;
                    // ours are taken apart instead, unless the platform could not read them any more
                    if (PdfStampFix.ours(p, pdf, ad) != null) {
                        Dict ap = PdfRotate.dict(p, ad.map.get("/AP"));
                        if (ap != null && PdfRotate.platformReads(p, pdf, ap.map.get("/N"), 0)) continue;
                    }
                    float[] r = PdfRotate.box(p, ad.map.get("/Rect"));
                    if (r == null) continue;
                    float x0 = Math.min(r[0], r[2]), x1 = Math.max(r[0], r[2]);
                    float y0 = Math.min(r[1], r[3]), y1 = Math.max(r[1], r[3]);
                    if (x1 - x0 < 0.5f || y1 - y0 < 0.5f) continue;
                    Ref ref = (Ref) item;
                    v.add((double) ref.n); v.add((double) ref.g);
                    v.add((double) x0); v.add((double) y0); v.add((double) x1); v.add((double) y1);
                }
            }
            double[] a = new double[v.size()];
            for (int i = 0; i < a.length; i++) a[i] = v.get(i);
            out[k] = a;
        }
        return out;
    }

    public static byte[] alone(byte[] pdf, int index, int num, int gen) throws IOException { return alone(PdfBytes.of(pdf), index, num, gen); }

    /**
     * To append to [pdf]: page [index] with nothing on it but the stamp [num] (no page content,
     * no other annotation), so that what the stamp draws can be drawn alone.
     */
    public static byte[] alone(PdfBytes pdf, int index, int num, int gen) throws IOException {
        Parser p = open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> pages = pages(p);
        if (index < 0 || index >= pages.size()) throw new IOException("no such page");
        Indirect io = pages.get(index);
        int[] next = {PdfRotate.nextFree(pdf, p)};
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        Indirect empty = new Indirect(next[0]++, 0);
        empty.value = new Dict();
        empty.stream = new byte[0];
        empty.hasStream = true;
        changed.put(empty.num, empty);
        Dict nd = new Dict();
        nd.map.putAll(((Dict) io.value).map);
        nd.map.put("/Contents", new Ref(empty.num, 0));
        Arr only = new Arr();
        only.items.add(new Ref(num, gen));
        nd.map.put("/Annots", only);
        // taken up ([hide]): drawn all the same
        Indirect st = p.objects.get(num);
        if (st != null && st.value instanceof Dict && (flags(p, (Dict) st.value) & 2) != 0) {
            Dict sd = new Dict();
            sd.map.putAll(((Dict) st.value).map);
            sd.map.put("/F", new Num(Integer.toString(flags(p, sd) & ~2)));
            Indirect so = new Indirect(st.num, st.gen);
            so.value = sd;
            changed.put(so.num, so);
        }
        Indirect np = new Indirect(io.num, io.gen);
        np.value = nd;
        changed.put(np.num, np);
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    public static byte[] stampsOnly(byte[] pdf) throws IOException { return stampsOnly(PdfBytes.of(pdf)); }

    /**
     * To append to [pdf]: every page drawn without its own content, so that only the annotations
     * show (PdfDoc.stampLayer: other apps' stamps kept out of 深色背景's filter). Every page, not
     * only those with annotations now: the layer may be asked for a page whose stamps were just
     * taken off (markup mode), which must then come out clear, not as the whole page unfiltered.
     */
    public static byte[] stampsOnly(PdfBytes pdf) throws IOException {
        Parser p = open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> pages = pages(p);
        int[] next = {PdfRotate.nextFree(pdf, p)};
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        Indirect empty = null;
        for (Indirect io : pages) {
            if (empty == null) {
                empty = new Indirect(next[0]++, 0);
                empty.value = new Dict();
                empty.stream = new byte[0];
                empty.hasStream = true;
                changed.put(empty.num, empty);
            }
            Dict nd = new Dict();
            nd.map.putAll(((Dict) io.value).map);
            nd.map.put("/Contents", new Ref(empty.num, 0));
            Indirect np = new Indirect(io.num, io.gen);
            np.value = nd;
            changed.put(np.num, np);
        }
        if (changed.isEmpty()) return new byte[0];
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    public static byte[] hide(byte[] pdf, int[] nums) throws IOException { return hide(PdfBytes.of(pdf), nums); }

    /** To append to [pdf]: the stamps [nums] hidden (shown by the viewer meanwhile, as marks). */
    public static byte[] hide(PdfBytes pdf, int[] nums) throws IOException {
        Parser p = open(pdf);
        if (p == null) throw new IOException("not readable");
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        for (int num : nums) {
            Indirect io = p.objects.get(num);
            if (io == null || !(io.value instanceof Dict)) throw new IOException("no stamp " + num);
            Dict nd = new Dict();
            nd.map.putAll(((Dict) io.value).map);
            nd.map.put("/F", new Num(Integer.toString(flags(p, nd) | 2)));
            Indirect o = new Indirect(io.num, io.gen);
            o.value = nd;
            changed.put(o.num, o);
        }
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    public static byte[] place(byte[] pdf, int[] nums, int[] from, int[] to, int[] what, float[] rects) throws IOException { return place(PdfBytes.of(pdf), nums, from, to, what, rects); }

    /**
     * To append to [pdf]: the stamps [nums] (hidden by [hide], on pages [from]) shown again:
     * where they were ([STAY]), at [rects] (four each, PDF space of page [to], which may be
     * another page: [MOVE]), or taken off their page ([DELETE]). A stamp's note window goes
     * along to another page, and off with it.
     */
    public static byte[] place(PdfBytes pdf, int[] nums, int[] from, int[] to, int[] what, float[] rects) throws IOException {
        Parser p = open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> pages = pages(p);
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        Map<Integer, Arr> lists = new HashMap<>();
        for (int i = 0; i < nums.length; i++) {
            Indirect io = p.objects.get(nums[i]);
            if (io == null || !(io.value instanceof Dict)) throw new IOException("no stamp " + nums[i]);
            if (from[i] < 0 || from[i] >= pages.size() || to[i] < 0 || to[i] >= pages.size()) throw new IOException("no such page");
            Dict ad = (Dict) io.value;
            Obj popup = ad.map.get("/Popup");
            Ref pop = popup instanceof Ref && p.objects.get(((Ref) popup).n) != null ? (Ref) popup : null;
            if (what[i] == DELETE) {
                Arr l = list(p, pages, from[i], lists);
                drop(l, io.num);
                if (pop != null) drop(l, pop.n);
                continue;
            }
            Dict nd = new Dict();
            nd.map.putAll(ad.map);
            nd.map.put("/F", new Num(Integer.toString(flags(p, nd) & ~2)));
            if (what[i] == MOVE) {
                Arr r = new Arr();
                for (int k = 0; k < 4; k++) r.items.add(new Num(num(rects[i * 4 + k])));
                nd.map.put("/Rect", r);
                if (to[i] != from[i]) {
                    Indirect tp = pages.get(to[i]);
                    Arr a = list(p, pages, from[i], lists), b = list(p, pages, to[i], lists);
                    drop(a, io.num);
                    b.items.add(new Ref(io.num, io.gen));
                    nd.map.put("/P", new Ref(tp.num, tp.gen));
                    if (pop != null) {
                        drop(a, pop.n);
                        b.items.add(pop);
                        Indirect po = p.objects.get(pop.n);
                        if (po.value instanceof Dict) {
                            Dict pd = new Dict();
                            pd.map.putAll(((Dict) po.value).map);
                            pd.map.put("/P", new Ref(tp.num, tp.gen));
                            Indirect o = new Indirect(po.num, po.gen);
                            o.value = pd;
                            changed.put(o.num, o);
                        }
                    }
                }
            }
            Indirect o = new Indirect(io.num, io.gen);
            o.value = nd;
            changed.put(o.num, o);
        }
        for (Map.Entry<Integer, Arr> e : lists.entrySet()) {
            Indirect pg = pages.get(e.getKey());
            Obj raw = ((Dict) pg.value).map.get("/Annots");
            if (raw instanceof Ref && p.objects.get(((Ref) raw).n) != null) {
                Indirect a = new Indirect(((Ref) raw).n, ((Ref) raw).g);
                a.value = e.getValue();
                changed.put(a.num, a);
            } else {
                Indirect cur = changed.get(pg.num);
                Dict nd = new Dict();
                nd.map.putAll(((Dict) (cur != null ? cur.value : pg.value)).map);
                nd.map.put("/Annots", e.getValue());
                Indirect np = new Indirect(pg.num, pg.gen);
                np.value = nd;
                changed.put(np.num, np);
            }
        }
        if (changed.isEmpty()) return new byte[0];
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /** Page [k]'s annotation list as it is being changed (a copy, made the first time). */
    private static Arr list(Parser p, List<Indirect> pages, int k, Map<Integer, Arr> lists) {
        Arr l = lists.get(k);
        if (l != null) return l;
        l = new Arr();
        Obj a = PdfRotate.resolve(p, ((Dict) pages.get(k).value).map.get("/Annots"));
        if (a instanceof Arr) l.items.addAll(((Arr) a).items);
        lists.put(k, l);
        return l;
    }

    private static void drop(Arr l, int num) {
        l.items.removeIf(it -> it instanceof Ref && ((Ref) it).n == num);
    }

    private static Parser open(PdfBytes pdf) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false;
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) return null;
        if (p.trailer.map.containsKey("/Encrypt")) return null;
        p.unpackObjectStreams();
        return p;
    }

    private static List<Indirect> pages(Parser p) {
        List<Indirect> pages = new ArrayList<>();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog != null) PdfStampFix.collect(p, catalog.map.get("/Pages"), pages, new HashSet<>());
        return pages;
    }

    private static int flags(Parser p, Dict ad) {
        Obj f = PdfRotate.resolve(p, ad.map.get("/F"));
        if (!(f instanceof Num)) return 0;
        try { return (int) Double.parseDouble(((Num) f).raw); } catch (NumberFormatException e) { return 0; }
    }

    private static String num(float v) {
        if (v == Math.rint(v)) return Long.toString((long) v);
        String s = String.format(java.util.Locale.ROOT, "%.4f", v);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }
}
