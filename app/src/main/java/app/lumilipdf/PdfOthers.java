package app.lumilipdf;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Name;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;
import app.lumilipdf.PdfEncryptor.Writer;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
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

    public static int pageFile(byte[] pdf, int index, int[] nums, boolean unhide, OutputStream out) throws IOException {
        return pageFile(PdfBytes.of(pdf), index, nums, unhide, out);
    }

    /**
     * Page [index] (from 0) as a file of its own, of one page, for the engine to draw stamps of
     * it alone (PdfDoc: 深色背景's stamp layer, a stamp taken up, our stamps read where the
     * platform must not read the page): no page content, and of its annotations only the stamps
     * [nums] (null: every stamp), shown even when hidden with [unhide]. Only what they draw with
     * comes along (appearances, pictures, fonts, byte for byte), so it is small however big [pdf]
     * is, and nothing else of [pdf] is read. The page keeps its boxes, turn and (for an appearance
     * without resources of its own) resources, so the stamps come out where and as they are on it.
     * The objects keep their numbers (the page, its tree and the catalog get new ones past all of
     * [pdf]'s): what is looked up by number finds the same thing. Returns how many stamps are on
     * it. Not for an encrypted file: give its plain text.
     */
    public static int pageFile(PdfBytes pdf, int index, int[] nums, boolean unhide, OutputStream out) throws IOException {
        Parser p = open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> pages = pages(p);
        if (index < 0 || index >= pages.size()) throw new IOException("no such page");
        Dict pd = (Dict) pages.get(index).value;
        HashSet<Integer> want = null;
        if (nums != null) {
            want = new HashSet<>();
            for (int n : nums) want.add(n);
        }
        int catNum = p.maxNum() + 1, treeNum = catNum + 1, pageNum = catNum + 2;

        // the stamps, not leading back to the page (and from there to all of the file) or to
        // other annotations
        HashMap<Integer, Obj> values = new HashMap<>();
        Arr annots = new Arr();
        ArrayDeque<Obj> todo = new ArrayDeque<>();
        boolean ownResources = true;
        Obj list = PdfRotate.resolve(p, pd.map.get("/Annots"));
        if (list instanceof Arr) {
            for (Obj item : ((Arr) list).items) {
                Dict ad = PdfRotate.dict(p, item);
                if (ad == null) continue;
                Obj st = PdfRotate.resolve(p, ad.map.get("/Subtype"));
                if (!(st instanceof Name) || !((Name) st).raw.equals("/Stamp")) continue;
                if (want != null && !(item instanceof Ref && want.contains(((Ref) item).n))) continue;
                Dict nd = new Dict();
                for (Map.Entry<String, Obj> e : ad.map.entrySet()) {
                    String k = e.getKey();
                    if (k.equals("/P") || k.equals("/Popup") || k.equals("/IRT") || k.equals("/Parent")) continue;
                    nd.map.put(k, e.getValue());
                }
                nd.map.put("/P", new Ref(pageNum, 0));
                int f = flags(p, nd);
                if (unhide && (f & 2) != 0) nd.map.put("/F", new Num(Integer.toString(f & ~2)));
                if (!ownResources(p, nd)) ownResources = false;
                if (item instanceof Ref) {
                    values.put(((Ref) item).n, nd);
                    annots.items.add(item);
                    todo.add(item);
                } else {
                    annots.items.add(nd);
                    todo.addAll(nd.map.values());
                }
            }
        }

        Dict page = new Dict();
        page.map.put("/Type", new Name("/Page"));
        page.map.put("/Parent", new Ref(treeNum, 0));
        for (String k : new String[] {"/MediaBox", "/CropBox", "/Rotate"}) {
            Obj v = inherited(p, pd, k);
            if (v != null) page.map.put(k, v);
        }
        for (String k : new String[] {"/UserUnit", "/Group"}) {
            Obj v = pd.map.get(k);
            if (v != null) page.map.put(k, v);
        }
        if (!page.map.containsKey("/MediaBox")) {
            Arr box = new Arr();
            for (String v : new String[] {"0", "0", "612", "792"}) box.items.add(new Num(v));
            page.map.put("/MediaBox", box);
        }
        // an appearance without resources of its own is drawn with the page's
        Obj res = ownResources ? null : inherited(p, pd, "/Resources");
        page.map.put("/Resources", res != null ? res : new Dict());
        page.map.put("/Annots", annots);
        todo.addAll(page.map.values());

        Dict tree = new Dict();
        tree.map.put("/Type", new Name("/Pages"));
        Arr kids = new Arr();
        kids.items.add(new Ref(pageNum, 0));
        tree.map.put("/Kids", kids);
        tree.map.put("/Count", new Num("1"));
        Dict catalog = new Dict();
        catalog.map.put("/Type", new Name("/Catalog"));
        catalog.map.put("/Pages", new Ref(treeNum, 0));
        // layers switched off in the file stay off
        Dict oldCatalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        Obj oc = oldCatalog == null ? null : oldCatalog.map.get("/OCProperties");
        if (oc != null) {
            catalog.map.put("/OCProperties", oc);
            todo.add(oc);
        }

        // what that leads to; a page or page tree met on the way is not (null here)
        BitSet seen = new BitSet();
        while (!todo.isEmpty()) {
            Obj o = todo.poll();
            if (o instanceof Ref) {
                int n = ((Ref) o).n;
                if (n <= 0 || n >= catNum || seen.get(n)) continue;
                Indirect io = p.objects.get(n);
                if (io == null || io.value == null) continue;
                Obj v = values.containsKey(n) ? values.get(n) : io.value;
                if (v instanceof Dict && (Parser.isType((Dict) v, "/Page") || Parser.isType((Dict) v, "/Pages"))) continue;
                seen.set(n);
                todo.add(v);
            } else if (o instanceof Dict) {
                todo.addAll(((Dict) o).map.values());
            } else if (o instanceof Arr) {
                todo.addAll(((Arr) o).items);
            }
        }

        TreeMap<Integer, long[]> at = new TreeMap<>();
        Writer w = new Writer(out);
        w.ascii("%PDF-1.7\n");
        w.raw(new byte[] {'%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});
        for (int n = seen.nextSetBit(0); n >= 0; n = seen.nextSetBit(n + 1)) {
            Indirect io = p.objects.get(n);
            Obj v = values.containsKey(n) ? values.get(n) : io.value;
            at.put(n, new long[] {w.pos, io.gen});
            w.ascii(n + " " + io.gen + " obj\n");
            if (io.hasStream && v instanceof Dict) {
                if (io.streamStart < 0 || io.streamEnd > pdf.length || io.streamEnd < io.streamStart) throw new IOException("stream unreadable");
                int len = io.streamEnd - io.streamStart;
                Dict d = new Dict();
                d.map.putAll(((Dict) v).map);
                d.map.put("/Length", new Num(Integer.toString(len)));
                w.obj(d, null);
                w.ascii("\nstream\n");
                pdf.writeTo(out, io.streamStart, io.streamEnd);
                w.pos += len;
                w.ascii("\nendstream");
            } else {
                w.obj(v, null);
            }
            w.ascii("\nendobj\n");
        }
        Obj[] made = {catalog, tree, page};
        for (int k = 0; k < 3; k++) {
            at.put(catNum + k, new long[] {w.pos, 0});
            w.ascii((catNum + k) + " 0 obj\n");
            w.obj(made[k], null);
            w.ascii("\nendobj\n");
        }
        // one subsection per run of numbers: the file's own numbers, however sparse, cost nothing
        long xref = w.pos;
        StringBuilder sb = new StringBuilder("xref\n0 1\n0000000000 65535 f \n");
        List<Integer> keys = new ArrayList<>(at.keySet());
        for (int s = 0; s < keys.size(); ) {
            int e = s;
            while (e + 1 < keys.size() && keys.get(e + 1) == keys.get(e) + 1) e++;
            sb.append(keys.get(s)).append(' ').append(e - s + 1).append('\n');
            for (int k = s; k <= e; k++) {
                long[] a = at.get(keys.get(k));
                sb.append(String.format(java.util.Locale.ROOT, "%010d %05d n \n", a[0], a[1]));
            }
            s = e + 1;
        }
        w.ascii(sb.toString());
        Dict t = new Dict();
        t.map.put("/Size", new Num(Integer.toString(pageNum + 1)));
        t.map.put("/Root", new Ref(catNum, 0));
        w.ascii("trailer\n");
        w.obj(t, null);
        w.ascii("\nstartxref\n" + xref + "\n%%EOF\n");
        w.flush();
        return annots.items.size();
    }

    /** [key] of page [d], or of the nearest page tree node above it that has it. */
    private static Obj inherited(Parser p, Dict d, String key) {
        HashSet<Integer> seen = new HashSet<>();
        for (int k = 0; d != null && k < 64; k++) {
            Obj v = d.map.get(key);
            if (v != null) return v;
            Obj parent = d.map.get("/Parent");
            if (!(parent instanceof Ref) || !seen.add(((Ref) parent).n)) return null;
            d = PdfRotate.dict(p, parent);
        }
        return null;
    }

    /** Every appearance annotation [ad] may show (/AP /N: one, or one per state) has resources of its own. */
    private static boolean ownResources(Parser p, Dict ad) {
        Dict ap = PdfRotate.dict(p, ad.map.get("/AP"));
        if (ap == null) return true;
        Obj n = ap.map.get("/N");
        Indirect io = n instanceof Ref ? p.objects.get(((Ref) n).n) : null;
        if (io != null && io.hasStream) return io.value instanceof Dict && ((Dict) io.value).map.get("/Resources") != null;
        Dict states = PdfRotate.dict(p, n);
        if (states == null) return true;
        for (Obj s : states.map.values()) {
            Indirect so = s instanceof Ref ? p.objects.get(((Ref) s).n) : null;
            if (so != null && so.hasStream && so.value instanceof Dict && ((Dict) so.value).map.get("/Resources") == null) return false;
        }
        return true;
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
