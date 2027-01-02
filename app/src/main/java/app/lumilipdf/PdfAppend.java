package app.lumilipdf;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;

/**
 * Our marks saved as an incremental update, without the engine writing all of the file (PdfDoc:
 * inkUpdate): the engine writes them as usual, but into a file of one blank page like the one
 * they go on ([PdfOthers.pageFile] with no stamps, small however big the file is), and they are
 * taken from there into the file. The rest of the file stays byte for byte as it is.
 */
public final class PdfAppend {

    private PdfAppend() {}

    /**
     * Per entry of page [index]'s /Annots, in order: its /Subtype ("/Stamp"), null when it has
     * none. As many as the entries: the engine's list of the page is this one.
     */
    public static String[] annotTypes(PdfBytes pdf, int index) throws IOException {
        Parser p = PdfOthers.open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> pages = PdfOthers.pages(p);
        if (index < 0 || index >= pages.size()) throw new IOException("no such page");
        Obj a = PdfRotate.resolve(p, ((Dict) pages.get(index).value).map.get("/Annots"));
        if (!(a instanceof Arr)) return new String[0];
        List<Obj> items = ((Arr) a).items;
        String[] out = new String[items.size()];
        for (int i = 0; i < out.length; i++) {
            Dict ad = PdfRotate.dict(p, items.get(i));
            Obj st = ad == null ? null : PdfRotate.resolve(p, ad.map.get("/Subtype"));
            out[i] = st instanceof PdfEncryptor.Name ? ((PdfEncryptor.Name) st).raw : null;
        }
        return out;
    }

    /** Our key: a stamp of ours scaled without keeping its proportions (InkStroke.free). */
    static final String FREE = "/LumiliFree";

    /** Per entry of page [index]'s /Annots: whether it has [FREE] (true). */
    public static boolean[] freeFlags(PdfBytes pdf, int index) throws IOException {
        Parser p = PdfOthers.open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> pages = PdfOthers.pages(p);
        if (index < 0 || index >= pages.size()) throw new IOException("no such page");
        Obj a = PdfRotate.resolve(p, ((Dict) pages.get(index).value).map.get("/Annots"));
        if (!(a instanceof Arr)) return new boolean[0];
        List<Obj> items = ((Arr) a).items;
        boolean[] out = new boolean[items.size()];
        for (int i = 0; i < out.length; i++) {
            Dict ad = PdfRotate.dict(p, items.get(i));
            Obj v = ad == null ? null : PdfRotate.resolve(p, ad.map.get(FREE));
            out[i] = v instanceof PdfEncryptor.Kw && ((PdfEncryptor.Kw) v).raw.equals("true");
        }
        return out;
    }

    /**
     * To append to [pdf]: pages [pages] with the annotation lists [orders] give them. Entry i ≥ 0
     * is entry i of the page's list in [pdf], as it is; −1 − j is the j-th annotation on the page
     * of [made] (a one-page file the engine wrote), copied in with all it draws with under new
     * numbers, marked [FREE] when [free] says so. Throws when an entry is not there: nothing is
     * to be written then.
     */
    public static byte[] graft(PdfBytes pdf, int[] pages, int[][] orders, PdfBytes[] made, boolean[][] free) throws IOException {
        Parser p = PdfOthers.open(pdf);
        if (p == null) throw new IOException("not readable");
        List<Indirect> all = PdfOthers.pages(p);
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        int[] next = {PdfRotate.nextFree(pdf, p)};
        for (int k = 0; k < pages.length; k++) {
            int index = pages[k];
            if (index < 0 || index >= all.size()) throw new IOException("no such page");
            Indirect pg = all.get(index);
            Dict pd = (Dict) pg.value;
            Obj raw = pd.map.get("/Annots");
            Obj had = PdfRotate.resolve(p, raw);
            List<Obj> old = had instanceof Arr ? ((Arr) had).items : java.util.Collections.emptyList();

            Parser m = null;
            List<Obj> ours = java.util.Collections.emptyList();
            if (made[k] != null) {
                m = PdfOthers.open(made[k]);
                if (m == null) throw new IOException("made page not readable");
                List<Indirect> mp = PdfOthers.pages(m);
                if (mp.size() != 1) throw new IOException("made page not one page");
                Obj ml = PdfRotate.resolve(m, ((Dict) mp.get(0).value).map.get("/Annots"));
                if (ml instanceof Arr) ours = ((Arr) ml).items;
            }
            Map<Integer, Integer> numbers = new HashMap<>(); // in [made] → in [pdf]
            ArrayDeque<Integer> todo = new ArrayDeque<>();

            Arr list = new Arr();
            for (int e : orders[k]) {
                if (e >= 0) {
                    if (e >= old.size()) throw new IOException("no annotation " + e + " on page " + index);
                    list.items.add(old.get(e));
                    continue;
                }
                int j = -1 - e;
                if (m == null || j >= ours.size()) throw new IOException("no made annotation " + j + " on page " + index);
                Dict ad = PdfRotate.dict(m, ours.get(j));
                if (ad == null) throw new IOException("made annotation " + j + " unreadable");
                Dict nd = (Dict) copy(m, ad, numbers, todo, next);
                nd.map.put("/P", new Ref(pg.num, pg.gen));
                if (free != null && free[k] != null && j < free[k].length && free[k][j]) nd.map.put(FREE, new PdfEncryptor.Kw("true"));
                Indirect o = new Indirect(next[0]++, 0);
                o.value = nd;
                changed.put(o.num, o);
                list.items.add(new Ref(o.num, 0));
            }
            // what the annotations draw with
            while (!todo.isEmpty()) {
                int n = todo.poll();
                Indirect src = m.objects.get(n);
                Indirect o = new Indirect(numbers.get(n), 0);
                o.value = copy(m, src.value, numbers, todo, next);
                if (src.hasStream) {
                    if (src.streamStart < 0 || src.streamEnd > made[k].length || src.streamEnd < src.streamStart) throw new IOException("stream unreadable");
                    o.stream = made[k].slice(src.streamStart, src.streamEnd);
                }
                changed.put(o.num, o);
            }

            if (raw instanceof Ref && p.objects.get(((Ref) raw).n) != null) {
                Indirect a = new Indirect(((Ref) raw).n, ((Ref) raw).g);
                a.value = list;
                changed.put(a.num, a);
            } else {
                Dict np = new Dict();
                np.map.putAll(pd.map);
                np.map.put("/Annots", list);
                Indirect o = new Indirect(pg.num, pg.gen);
                o.value = np;
                changed.put(o.num, o);
            }
        }
        if (changed.isEmpty()) return new byte[0];
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /**
     * [o] of [m] for [pdf]: objects it leads to get numbers of their own there ([numbers], to be
     * written from [todo]). Not what leads back to the page (/P, /Parent, a page or page tree
     * met on the way): that would bring in all of [m].
     */
    private static Obj copy(Parser m, Obj o, Map<Integer, Integer> numbers, ArrayDeque<Integer> todo, int[] next) {
        if (o instanceof Ref) {
            int n = ((Ref) o).n;
            Integer to = numbers.get(n);
            if (to != null) return new Ref(to, 0);
            Indirect io = m.objects.get(n);
            if (io == null || io.value == null) return null;
            if (io.value instanceof Dict && (Parser.isType((Dict) io.value, "/Page") || Parser.isType((Dict) io.value, "/Pages")
                || Parser.isType((Dict) io.value, "/Catalog"))) return null;
            to = next[0]++;
            numbers.put(n, to);
            todo.add(n);
            return new Ref(to, 0);
        }
        if (o instanceof Dict) {
            Dict d = new Dict();
            for (Map.Entry<String, Obj> e : ((Dict) o).map.entrySet()) {
                String k = e.getKey();
                if (k.equals("/P") || k.equals("/Parent") || k.equals("/Popup") || k.equals("/IRT")) continue;
                Obj v = copy(m, e.getValue(), numbers, todo, next);
                if (v != null) d.map.put(k, v);
            }
            return d;
        }
        if (o instanceof Arr) {
            Arr a = new Arr();
            for (Obj it : ((Arr) o).items) {
                Obj v = copy(m, it, numbers, todo, next);
                if (v != null) a.items.add(v);
            }
            return a;
        }
        return o;
    }
}
