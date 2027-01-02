package app.lumilipdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.TreeMap;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Name;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;

/**
 * New documents and page edits: an empty one-page PDF, and the pages put in a new order — moved,
 * turned, copied, deleted, blank ones added (管理页面). Page-tree edits are written as an
 * incremental update, as [PdfRotate] does; encrypted files work too as long as their page tree is
 * not inside an encrypted object stream.
 */
public final class PdfPages {

    private PdfPages() {}

    /** A4 portrait, in points. */
    public static final float A4_W = 595.276f, A4_H = 841.89f;

    /** A new document of one blank [w] × [h] page; /Producer is [producer]. */
    public static byte[] blank(float w, float h, String producer) {
        String date = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(new Date());
        int off = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000;
        String tz = (off >= 0 ? "+" : "-") + String.format(Locale.US, "%02d'%02d'", Math.abs(off) / 60, Math.abs(off) % 60);
        byte[] id = new byte[16];
        new SecureRandom().nextBytes(id);
        StringBuilder hex = new StringBuilder();
        for (byte b : id) hex.append(String.format("%02X", b & 0xFF));
        String[] objs = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + num(w) + " " + num(h) + "] /Resources << >> >>",
            "<< /Producer (" + ascii(producer) + ") /CreationDate (D:" + date + tz + ") /ModDate (D:" + date + tz + ") >>",
        };
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] head = "%PDF-1.7\n".getBytes(StandardCharsets.ISO_8859_1);
        bo.write(head, 0, head.length);
        // a binary comment line, so the file is taken as binary
        byte[] bin = {'%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'};
        bo.write(bin, 0, bin.length);
        long[] at = new long[objs.length];
        for (int k = 0; k < objs.length; k++) {
            at[k] = bo.size();
            byte[] o = ((k + 1) + " 0 obj\n" + objs[k] + "\nendobj\n").getBytes(StandardCharsets.ISO_8859_1);
            bo.write(o, 0, o.length);
        }
        long xref = bo.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (objs.length + 1) + "\n0000000000 65535 f \n");
        for (long a : at) x.append(String.format(Locale.US, "%010d 00000 n \n", a));
        x.append("trailer\n<< /Size ").append(objs.length + 1).append(" /Root 1 0 R /Info 4 0 R /ID [<")
            .append(hex).append("> <").append(hex).append(">] >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        byte[] t = x.toString().getBytes(StandardCharsets.ISO_8859_1);
        bo.write(t, 0, t.length);
        return bo.toByteArray();
    }

    /**
     * The pages in a new order (管理页面): entry k of the result is page [src][k] of [pdf] (counted
     * as they are now), turned by [turn][k] degrees, or with src -1 a blank page the size of page
     * [like][k]. A page may be left out (deleted) or come more than once (copied: the copy gets its
     * own markup, cloned). Written as an incremental update; the root page-tree node stays and holds
     * all the pages directly, the nodes under it are left unused. A page keeps its own object and
     * with it its markup, links and everything else; what it inherited from those nodes is written
     * into it.
     */
    public static byte[] arrange(byte[] pdf, int[] src, int[] turn, int[] like) throws IOException {
        byte[] tail = arrangeUpdate(PdfBytes.of(pdf), src, turn, like);
        byte[] all = new byte[pdf.length + tail.length];
        System.arraycopy(pdf, 0, all, 0, pdf.length);
        System.arraycopy(tail, 0, all, pdf.length, tail.length);
        return all;
    }

    public static byte[] arrangeUpdate(byte[] pdf, int[] src, int[] turn, int[] like) throws IOException { return arrangeUpdate(PdfBytes.of(pdf), src, turn, like); }

    /** As [arrange], only the bytes to append to [pdf]. */
    public static byte[] arrangeUpdate(PdfBytes pdf, int[] src, int[] turn, int[] like) throws IOException {
        if (src.length == 0) throw new IOException("no pages left");
        Parser p = open(pdf);
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null || !(catalog.map.get("/Pages") instanceof Ref)) throw new IOException("document catalog not found");
        Indirect root = p.objects.get(((Ref) catalog.map.get("/Pages")).n);
        if (root == null || !(root.value instanceof Dict) || Parser.isType((Dict) root.value, "/Page")) {
            throw new IOException("page tree unreadable (maybe in an encrypted object stream)");
        }
        List<Leaf> leaves = new ArrayList<>();
        leaves(p, new Ref(root.num, root.gen), new ArrayList<>(), leaves, new HashSet<>());
        if (leaves.isEmpty()) throw new IOException("page tree unreadable (maybe in an encrypted object stream)");

        int[] next = {PdfRotate.nextFree(pdf, p)};
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        boolean[] used = new boolean[leaves.size()];
        Arr kids = new Arr();
        for (int k = 0; k < src.length; k++) {
            int t = ((turn[k] % 360) + 360) % 360;
            if (src[k] >= 0) {
                if (src[k] >= leaves.size()) throw new IOException("page number out of range");
                Leaf l = leaves.get(src[k]);
                boolean copy = used[src[k]];
                used[src[k]] = true;
                Dict d = new Dict();
                d.map.putAll(l.dict.map);
                boolean modified = false;
                // what came from the nodes between the root and the page (the root stays its parent)
                for (String key : new String[] {"/Resources", "/MediaBox", "/CropBox", "/Rotate"}) {
                    if (d.map.containsKey(key)) continue;
                    for (int c = l.chain.size() - 1; c >= 1; c--) {
                        Obj v = l.chain.get(c).map.get(key);
                        if (v != null) { d.map.put(key, v); modified = true; break; }
                    }
                }
                Obj par = d.map.get("/Parent");
                if (!(par instanceof Ref) || ((Ref) par).n != root.num) {
                    d.map.put("/Parent", new Ref(root.num, root.gen));
                    modified = true;
                }
                if (t != 0) {
                    d.map.put("/Rotate", new Num(Integer.toString((l.rotation(p) + t) % 360)));
                    modified = true;
                }
                int num = l.num, gen = l.gen;
                if (copy) {
                    num = next[0]++;
                    gen = 0;
                    cloneAnnots(p, d, num, next, changed);
                    modified = true;
                }
                if (modified) {
                    Indirect o = new Indirect(num, gen);
                    o.value = d;
                    changed.put(num, o);
                }
                kids.items.add(new Ref(num, gen));
            } else {
                int li = like[k] >= 0 && like[k] < leaves.size() ? like[k] : leaves.size() - 1;
                Leaf l = leaves.get(li);
                int rot = l.rotation(p);
                float[] media = null, crop = null;
                for (Dict d : l.all()) {
                    float[] m = PdfRotate.box(p, d.map.get("/MediaBox"));
                    if (m != null) media = m;
                    float[] c = PdfRotate.box(p, d.map.get("/CropBox"));
                    if (c != null) crop = c;
                }
                if (media == null) media = new float[] {0, 0, A4_W, A4_H};
                Dict page = new Dict();
                page.map.put("/Type", new Name("/Page"));
                page.map.put("/Parent", new Ref(root.num, root.gen));
                page.map.put("/MediaBox", arr(media));
                if (crop != null) page.map.put("/CropBox", arr(crop));
                if ((rot + t) % 360 != 0) page.map.put("/Rotate", new Num(Integer.toString((rot + t) % 360)));
                page.map.put("/Resources", new Dict());
                int num = next[0]++;
                Indirect o = new Indirect(num, 0);
                o.value = page;
                changed.put(num, o);
                kids.items.add(new Ref(num, 0));
            }
        }
        Dict rd = (Dict) editable(root, changed).value;
        rd.map.put("/Kids", kids);
        rd.map.put("/Count", new Num(Integer.toString(src.length)));
        unlink(p, catalog, kids, leaves, used, changed);
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    /**
     * Pages left out take what pointed at them along: a link on a remaining page that went to one
     * of them is taken off (the text stays, it is just no longer a link), a bookmark that went to
     * one is taken out of the outline (or, if it has bookmarks under it, stays as a heading that
     * goes nowhere), and an open action to one is dropped. Pointing them at some other page would
     * be a guess, and after deleting most of a document all of them would end up on the same one.
     * A moved, turned or copied page is still the same object: what pointed at it still does.
     */
    private static void unlink(Parser p, Dict catalog, Arr kids, List<Leaf> leaves, boolean[] used, TreeMap<Integer, Indirect> changed) throws IOException {
        HashSet<Integer> gone = new HashSet<>();
        for (int d = 0; d < leaves.size(); d++) if (!used[d]) gone.add(leaves.get(d).num);
        if (gone.isEmpty()) return;
        Dead dead = new Dead(p, gone);
        dead.names(catalog);

        // links on the pages that stay (copies included: their links are clones)
        for (Obj k : kids.items) {
            int n = ((Ref) k).n;
            Indirect page = changed.containsKey(n) ? changed.get(n) : p.objects.get(n);
            if (page == null || !(page.value instanceof Dict)) continue;
            Obj an = ((Dict) page.value).map.get("/Annots");
            Indirect holder = an instanceof Ref ? p.objects.get(((Ref) an).n) : null;
            if (holder != null && changed.containsKey(holder.num)) holder = changed.get(holder.num);
            Obj list = holder != null ? holder.value : an;
            if (!(list instanceof Arr)) continue;
            Arr kept = new Arr();
            for (Obj item : ((Arr) list).items) {
                Obj v = item instanceof Ref && changed.containsKey(((Ref) item).n) ? changed.get(((Ref) item).n).value : PdfRotate.resolve(p, item);
                if (v instanceof Dict && subtype((Dict) v, "/Link") && dead.item((Dict) v)) continue;
                kept.items.add(item);
            }
            if (kept.items.size() == ((Arr) list).items.size()) continue;
            if (holder != null) {
                editable(holder, changed).value = kept;
            } else {
                ((Dict) editable(page, changed).value).map.put("/Annots", kept);
            }
        }

        // bookmarks
        Obj ol = catalog.map.get("/Outlines");
        if (ol instanceof Ref && p.objects.get(((Ref) ol).n) != null) {
            outline(p, ((Ref) ol).n, true, dead, changed, new HashSet<>());
        }

        // the open action
        Obj open = PdfRotate.resolve(p, catalog.map.get("/OpenAction"));
        boolean deadOpen = open instanceof Arr ? dead.dest(open) : open instanceof Dict && dead.action((Dict) open);
        if (deadOpen) {
            Obj root = p.trailer.map.get("/Root");
            Indirect c = p.objects.get(((Ref) root).n);
            ((Dict) editable(c, changed).value).map.remove("/OpenAction");
        }
    }

    /**
     * Goes through the bookmarks under [num], taking out those that go to a page left out; returns
     * how many lines its bookmarks take when it is open (the magnitude of its /Count).
     */
    private static int outline(Parser p, int num, boolean top, Dead dead, TreeMap<Integer, Indirect> changed, HashSet<Integer> seen) throws IOException {
        if (!seen.add(num)) return 0;
        List<Integer> kids = new ArrayList<>();
        Dict node = cur(p, num, changed);
        if (node == null) return 0;
        Obj at = node.map.get("/First");
        while (at instanceof Ref && kids.size() < 100000) {
            int n = ((Ref) at).n;
            if (seen.contains(n) || kids.contains(n)) break;
            Dict kd = cur(p, n, changed);
            if (kd == null) break;
            kids.add(n);
            at = kd.map.get("/Next");
        }
        List<Integer> kept = new ArrayList<>();
        int lines = 0;
        for (int n : kids) {
            int sub = outline(p, n, false, dead, changed, seen);
            Dict kd = cur(p, n, changed);
            if (dead.item(kd)) {
                if (!(kd.map.get("/First") instanceof Ref)) continue; // nothing under it: out
                Dict e = (Dict) editable(p.objects.get(n), changed).value;
                e.map.remove("/Dest");
                e.map.remove("/A");
                kd = e;
            }
            kept.add(n);
            lines += 1 + (count(p, kd.map.get("/Count")) > 0 ? sub : 0);
        }
        if (!kept.equals(kids)) {
            for (int k = 0; k < kept.size(); k++) {
                Dict e = (Dict) editable(p.objects.get(kept.get(k)), changed).value;
                if (k > 0) e.map.put("/Prev", ref(p, kept.get(k - 1))); else e.map.remove("/Prev");
                if (k < kept.size() - 1) e.map.put("/Next", ref(p, kept.get(k + 1))); else e.map.remove("/Next");
            }
            Dict e = (Dict) editable(p.objects.get(num), changed).value;
            if (kept.isEmpty()) {
                e.map.remove("/First");
                e.map.remove("/Last");
                if (e.map.containsKey("/Count")) e.map.put("/Count", new Num("0"));
            } else {
                e.map.put("/First", ref(p, kept.get(0)));
                e.map.put("/Last", ref(p, kept.get(kept.size() - 1)));
            }
            node = e;
        }
        int old = count(p, node.map.get("/Count"));
        int now = top || old > 0 ? lines : -lines;
        if (!kept.isEmpty() && old != now && (old != 0 || top)) {
            ((Dict) editable(p.objects.get(num), changed).value).map.put("/Count", new Num(Integer.toString(now)));
        }
        return lines;
    }

    private static int count(Parser p, Obj o) {
        Obj v = PdfRotate.resolve(p, o);
        if (!(v instanceof Num)) return 0;
        try {
            return (int) Double.parseDouble(((Num) v).raw);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Dict cur(Parser p, int num, TreeMap<Integer, Indirect> changed) {
        Indirect c = changed.containsKey(num) ? changed.get(num) : p.objects.get(num);
        return c != null && c.value instanceof Dict ? (Dict) c.value : null;
    }

    private static Ref ref(Parser p, int num) {
        Indirect o = p.objects.get(num);
        return new Ref(num, o == null ? 0 : o.gen);
    }

    /** Which destinations go to a page left out: direct ones, and named ones through the catalog. */
    private static final class Dead {
        final Parser p;
        final HashSet<Integer> gone;
        final HashSet<String> names = new HashSet<>();

        Dead(Parser p, HashSet<Integer> gone) {
            this.p = p;
            this.gone = gone;
        }

        /** The named destinations that go to a page left out (old /Dests dictionary, /Names tree). */
        void names(Dict catalog) {
            Dict old = PdfRotate.dict(p, catalog.map.get("/Dests"));
            if (old != null) {
                for (java.util.Map.Entry<String, Obj> e : old.map.entrySet()) {
                    if (direct(e.getValue())) names.add("N" + e.getKey());
                }
            }
            Dict nm = PdfRotate.dict(p, catalog.map.get("/Names"));
            if (nm != null) tree(nm.map.get("/Dests"), new HashSet<>(), 0);
        }

        private void tree(Obj node, HashSet<Integer> seen, int depth) {
            if (depth > 64) return;
            if (node instanceof Ref && !seen.add(((Ref) node).n)) return;
            Obj v = PdfRotate.resolve(p, node);
            if (!(v instanceof Dict)) return;
            Obj kids = PdfRotate.resolve(p, ((Dict) v).map.get("/Kids"));
            if (kids instanceof Arr) for (Obj k : ((Arr) kids).items) tree(k, seen, depth + 1);
            Obj list = PdfRotate.resolve(p, ((Dict) v).map.get("/Names"));
            if (!(list instanceof Arr)) return;
            List<Obj> items = ((Arr) list).items;
            for (int k = 0; k + 1 < items.size(); k += 2) {
                Obj key = PdfRotate.resolve(p, items.get(k));
                if (key instanceof PdfEncryptor.Str && direct(items.get(k + 1))) {
                    names.add("S" + new String(((PdfEncryptor.Str) key).v, java.nio.charset.StandardCharsets.ISO_8859_1));
                }
            }
        }

        /** An explicit destination ([page /Fit…], or a dictionary holding one in /D) to a page left out. */
        private boolean direct(Obj o) {
            Obj v = PdfRotate.resolve(p, o);
            if (v instanceof Dict) v = PdfRotate.resolve(p, ((Dict) v).map.get("/D"));
            if (!(v instanceof Arr) || ((Arr) v).items.isEmpty()) return false;
            Obj pg = ((Arr) v).items.get(0);
            return pg instanceof Ref && gone.contains(((Ref) pg).n);
        }

        /** A destination (explicit or named) to a page left out. */
        boolean dest(Obj o) {
            Obj v = PdfRotate.resolve(p, o);
            if (v instanceof Name) return names.contains("N" + ((Name) v).raw);
            if (v instanceof PdfEncryptor.Str) {
                return names.contains("S" + new String(((PdfEncryptor.Str) v).v, java.nio.charset.StandardCharsets.ISO_8859_1));
            }
            return direct(v);
        }

        /** A go-to action to a page left out. */
        boolean action(Dict a) {
            Obj s = a.map.get("/S");
            return s instanceof Name && ((Name) s).raw.equals("/GoTo") && dest(a.map.get("/D"));
        }

        /** A link or bookmark that goes to a page left out (by /Dest or by a go-to action). */
        boolean item(Dict d) {
            if (d.map.containsKey("/Dest")) return dest(d.map.get("/Dest"));
            Obj a = PdfRotate.resolve(p, d.map.get("/A"));
            return a instanceof Dict && action((Dict) a);
        }
    }

    /** A page as found in the tree: its object, its dictionary and the nodes above it (root first). */
    private static final class Leaf {
        int num, gen;
        Dict dict;
        List<Dict> chain;

        List<Dict> all() {
            List<Dict> a = new ArrayList<>(chain);
            a.add(dict);
            return a;
        }

        int rotation(Parser p) {
            int r = 0;
            for (Dict d : all()) r = PdfRotate.rotation(p, d, r);
            return r;
        }
    }

    private static void leaves(Parser p, Obj node, List<Dict> chain, List<Leaf> out, HashSet<Integer> seen) throws IOException {
        if (!(node instanceof Ref)) return;
        int num = ((Ref) node).n;
        if (!seen.add(num)) return;
        Indirect io = p.objects.get(num);
        if (io == null) throw new IOException("page object unreadable (maybe in an encrypted object stream)");
        if (!(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            chain.add(d);
            for (Obj k : ((Arr) kids).items) leaves(p, k, chain, out, seen);
            chain.remove(chain.size() - 1);
        } else {
            Leaf l = new Leaf();
            l.num = io.num;
            l.gen = io.gen;
            l.dict = d;
            l.chain = new ArrayList<>(chain);
            out.add(l);
        }
    }

    /**
     * Gives the copied page [d] (object [page]) markup of its own: each annotation cloned, pointing
     * at the copy. Form fields stay with the original (a field belongs on one page) and so do popup
     * notes. In a file encrypted the older way (keys per object), a cloned annotation's strings
     * would no longer decrypt: refused there.
     */
    private static void cloneAnnots(Parser p, Dict d, int page, int[] next, TreeMap<Integer, Indirect> changed) throws IOException {
        Obj a = PdfRotate.resolve(p, d.map.get("/Annots"));
        if (!(a instanceof Arr)) { d.map.remove("/Annots"); return; }
        Arr out = new Arr();
        for (Obj item : ((Arr) a).items) {
            Obj v = PdfRotate.resolve(p, item);
            if (!(v instanceof Dict)) continue;
            Dict ad = (Dict) v;
            if (subtype(ad, "/Widget") || subtype(ad, "/Popup")) continue;
            if (oldEncryption(p)) throw new IOException("encrypted");
            Dict c = new Dict();
            c.map.putAll(ad.map);
            c.map.remove("/Popup");
            c.map.put("/P", new Ref(page, 0));
            if (item instanceof Ref) {
                int n = next[0]++;
                Indirect o = new Indirect(n, 0);
                o.value = c;
                changed.put(n, o);
                out.items.add(new Ref(n, 0));
            } else out.items.add(c);
        }
        if (out.items.isEmpty()) d.map.remove("/Annots"); else d.map.put("/Annots", out);
    }

    private static boolean subtype(Dict d, String type) {
        Obj v = d.map.get("/Subtype");
        return v instanceof Name && ((Name) v).raw.equals(type);
    }

    /** Encrypted with a key per object (revision 4 and older): strings cannot move to a new object. */
    private static boolean oldEncryption(Parser p) {
        Dict e = PdfRotate.dict(p, p.trailer.map.get("/Encrypt"));
        if (e == null) return false;
        Obj r = PdfRotate.resolve(p, e.map.get("/R"));
        try {
            return !(r instanceof Num) || Double.parseDouble(((Num) r).raw) < 5;
        } catch (NumberFormatException ex) {
            return true;
        }
    }

    // ---- page tree ----

    private static Parser open(PdfBytes pdf) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false; // only dictionaries change: no copy of every stream in memory
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) throw new IOException("document catalog not found");
        if (!p.trailer.map.containsKey("/Encrypt")) p.unpackObjectStreams();
        return p;
    }

    /** A copy of [o] in [changed] (the one already there when it was edited before), to change. */
    private static Indirect editable(Indirect o, TreeMap<Integer, Indirect> changed) {
        Indirect c = changed.get(o.num);
        if (c != null) return c;
        c = new Indirect(o.num, o.gen);
        if (o.value instanceof Dict) {
            Dict d = new Dict();
            d.map.putAll(((Dict) o.value).map);
            c.value = d;
        } else if (o.value instanceof Arr) {
            Arr a = new Arr();
            a.items.addAll(((Arr) o.value).items);
            c.value = a;
        } else c.value = o.value;
        changed.put(o.num, c);
        return c;
    }

    private static Arr arr(float[] v) {
        Arr a = new Arr();
        for (float f : v) a.items.add(new Num(num(f)));
        return a;
    }

    private static String num(float f) {
        if (f == Math.rint(f)) return Long.toString((long) f);
        String s = String.format(Locale.US, "%.4f", f);
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /** [s] as a literal string body: printable ASCII only, with ( ) \ escaped. */
    private static String ascii(String s) {
        StringBuilder b = new StringBuilder();
        for (char ch : s.toCharArray()) {
            if (ch < 0x20 || ch > 0x7E) continue;
            if (ch == '(' || ch == ')' || ch == '\\') b.append('\\');
            b.append(ch);
        }
        return b.toString();
    }
}
