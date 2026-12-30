package app.lucentpdf;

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

import app.lucentpdf.PdfEncryptor.Arr;
import app.lucentpdf.PdfEncryptor.Dict;
import app.lucentpdf.PdfEncryptor.Indirect;
import app.lucentpdf.PdfEncryptor.Name;
import app.lucentpdf.PdfEncryptor.Num;
import app.lucentpdf.PdfEncryptor.Obj;
import app.lucentpdf.PdfEncryptor.Parser;
import app.lucentpdf.PdfEncryptor.Ref;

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
        byte[] tail = arrangeUpdate(pdf, src, turn, like);
        byte[] all = new byte[pdf.length + tail.length];
        System.arraycopy(pdf, 0, all, 0, pdf.length);
        System.arraycopy(tail, 0, all, pdf.length, tail.length);
        return all;
    }

    /** As [arrange], only the bytes to append to [pdf]. */
    public static byte[] arrangeUpdate(byte[] pdf, int[] src, int[] turn, int[] like) throws IOException {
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
        Ref[] first = new Ref[leaves.size()];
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
                if (!copy) first[src[k]] = new Ref(num, gen);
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
        redirect(p, leaves, used, first, changed);
        return PdfRotate.updateOnly(pdf, p, changed);
    }

    private static final java.util.Set<String> FitTypes = new HashSet<>(java.util.Arrays.asList(
        "/XYZ", "/Fit", "/FitH", "/FitV", "/FitR", "/FitB", "/FitBH", "/FitBV"));

    /**
     * Pages left out: bookmarks (the outline), links, named destinations and the open action that
     * went to one of them now go to the page that followed it (or, at the end, the one before),
     * fitted. A moved, turned or copied page is still the same object: what pointed at it still
     * does. Found by their shape ([page /Fit…]) in every object, wherever they are.
     */
    private static void redirect(Parser p, List<Leaf> leaves, boolean[] used, Ref[] first, TreeMap<Integer, Indirect> changed) {
        HashMap<Integer, Ref> gone = new HashMap<>();
        for (int d = 0; d < leaves.size(); d++) {
            if (used[d]) continue;
            Ref to = null;
            for (int e = d + 1; e < leaves.size() && to == null; e++) if (used[e]) to = first[e];
            for (int e = d - 1; e >= 0 && to == null; e--) if (used[e]) to = first[e];
            if (to != null) gone.put(leaves.get(d).num, to);
        }
        if (gone.isEmpty()) return;
        for (Indirect io : new ArrayList<>(p.objects.values())) {
            if (io.hasStream || io.stream != null || io.value == null || gone.containsKey(io.num)) continue;
            Indirect c = changed.get(io.num);
            Obj base = c != null ? c.value : io.value;
            Obj fixed = fix(base, gone);
            if (fixed == base) continue;
            Indirect o = new Indirect(io.num, io.gen);
            o.value = fixed;
            changed.put(io.num, o);
        }
    }

    /** [o] with destinations to pages in [gone] pointed elsewhere; [o] itself when there are none. */
    private static Obj fix(Obj o, HashMap<Integer, Ref> gone) {
        if (o instanceof Arr) {
            List<Obj> items = ((Arr) o).items;
            if (items.size() >= 2 && items.get(0) instanceof Ref && gone.containsKey(((Ref) items.get(0)).n)
                && items.get(1) instanceof Name && FitTypes.contains(((Name) items.get(1)).raw)) {
                Arr a = new Arr();
                a.items.add(gone.get(((Ref) items.get(0)).n));
                a.items.add(new Name("/Fit"));
                return a;
            }
            Arr out = null;
            for (int k = 0; k < items.size(); k++) {
                Obj x = items.get(k);
                Obj y = fix(x, gone);
                if (y != x) {
                    if (out == null) { out = new Arr(); out.items.addAll(items); }
                    out.items.set(k, y);
                }
            }
            return out != null ? out : o;
        }
        if (o instanceof Dict) {
            Dict out = null;
            for (java.util.Map.Entry<String, Obj> e : ((Dict) o).map.entrySet()) {
                Obj y = fix(e.getValue(), gone);
                if (y != e.getValue()) {
                    if (out == null) { out = new Dict(); out.map.putAll(((Dict) o).map); }
                    out.map.put(e.getKey(), y);
                }
            }
            return out != null ? out : o;
        }
        return o;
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

    private static Parser open(byte[] pdf) throws IOException {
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
