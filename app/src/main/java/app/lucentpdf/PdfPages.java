package app.lucentpdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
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
 * New documents and pages: an empty one-page PDF, a blank page added after the last one, and that
 * page taken away again (its undo). Page-tree edits are written as an incremental update, as
 * [PdfRotate] does; a new page holds no string and no stream, so encrypted files work too as long
 * as their page tree is not inside an encrypted object stream.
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
     * Adds a blank page after the last one, with the last page's size and turn (its media box,
     * crop box and /Rotate, inherited ones included), so the new page looks like the one before.
     */
    public static byte[] appendBlank(byte[] pdf) throws IOException {
        Parser p = open(pdf);
        Last last = last(p);
        int rot = 0;
        float[] media = null, crop = null;
        for (Dict d : last.chain) {
            rot = PdfRotate.rotation(p, d, rot);
            float[] m = PdfRotate.box(p, d.map.get("/MediaBox"));
            if (m != null) media = m;
            float[] c = PdfRotate.box(p, d.map.get("/CropBox"));
            if (c != null) crop = c;
        }
        if (media == null) media = new float[] {0, 0, A4_W, A4_H};

        int num = PdfRotate.nextFree(pdf, p);
        Indirect parent = p.objects.get(last.path.get(last.path.size() - 1));
        Dict page = new Dict();
        page.map.put("/Type", new Name("/Page"));
        page.map.put("/Parent", new Ref(parent.num, parent.gen));
        page.map.put("/MediaBox", arr(media));
        if (crop != null) page.map.put("/CropBox", arr(crop));
        if (rot != 0) page.map.put("/Rotate", new Num(Integer.toString(rot)));
        page.map.put("/Resources", new Dict());
        Indirect np = new Indirect(num, 0);
        np.value = page;

        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        changed.put(num, np);
        editKids(p, parent, changed, kids -> kids.add(new Ref(num, 0)));
        recount(p, last.path, changed, +1);
        return PdfRotate.writeUpdate(pdf, p, changed);
    }

    /** Takes the last page out of the page tree (the page object stays, unused). Not the only page. */
    public static byte[] removeLast(byte[] pdf) throws IOException {
        Parser p = open(pdf);
        Last last = last(p);
        if (countPages(p) < 2) throw new IOException("the only page");
        Indirect parent = p.objects.get(last.path.get(last.path.size() - 1));
        TreeMap<Integer, Indirect> changed = new TreeMap<>();
        boolean[] found = {false};
        editKids(p, parent, changed, kids -> {
            for (int k = kids.size() - 1; k >= 0; k--) {
                if (kids.get(k) instanceof Ref && ((Ref) kids.get(k)).n == last.leaf) {
                    kids.remove(k);
                    found[0] = true;
                    return;
                }
            }
        });
        if (!found[0]) throw new IOException("page tree unreadable");
        recount(p, last.path, changed, -1);
        return PdfRotate.writeUpdate(pdf, p, changed);
    }

    // ---- page tree ----

    private static Parser open(byte[] pdf) throws IOException {
        Parser p = new Parser(pdf);
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) throw new IOException("document catalog not found");
        if (!p.trailer.map.containsKey("/Encrypt")) p.unpackObjectStreams();
        return p;
    }

    /** The last page in reading order: the page-tree nodes down to it (object numbers), their dictionaries and its own. */
    private static final class Last {
        final List<Integer> path = new ArrayList<>();
        final List<Dict> chain = new ArrayList<>();
        int leaf = -1;
    }

    private static Last last(Parser p) throws IOException {
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) throw new IOException("document catalog not found");
        Last l = new Last();
        if (!find(p, catalog.map.get("/Pages"), l, new HashSet<>()) || l.path.isEmpty()) {
            throw new IOException("page tree unreadable (maybe in an encrypted object stream)");
        }
        return l;
    }

    private static boolean find(Parser p, Obj node, Last l, HashSet<Integer> seen) {
        if (!(node instanceof Ref)) return false;
        int num = ((Ref) node).n;
        if (!seen.add(num)) return false;
        Indirect io = p.objects.get(num);
        if (io == null || !(io.value instanceof Dict)) return false;
        Dict d = (Dict) io.value;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            l.path.add(num);
            l.chain.add(d);
            List<Obj> items = ((Arr) kids).items;
            for (int k = items.size() - 1; k >= 0; k--) if (find(p, items.get(k), l, seen)) return true;
            l.path.remove(l.path.size() - 1);
            l.chain.remove(l.chain.size() - 1);
            return false;
        }
        l.leaf = num;
        l.chain.add(d);
        return true;
    }

    private static int countPages(Parser p) {
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        int[] n = {0};
        if (catalog != null) count(p, catalog.map.get("/Pages"), n, new HashSet<>());
        return n[0];
    }

    private static void count(Parser p, Obj node, int[] n, HashSet<Integer> seen) {
        if (!(node instanceof Ref) || !seen.add(((Ref) node).n)) return;
        Indirect io = p.objects.get(((Ref) node).n);
        if (io == null || !(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) count(p, k, n, seen);
        } else n[0]++;
    }

    private interface KidsEdit { void apply(List<Obj> kids); }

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

    /** Edits the /Kids of [node], held in the node or in an array object of its own. */
    private static void editKids(Parser p, Indirect node, TreeMap<Integer, Indirect> changed, KidsEdit edit) throws IOException {
        Dict d = (Dict) editable(node, changed).value;
        Obj kids = d.map.get("/Kids");
        if (kids instanceof Ref) {
            Indirect ko = p.objects.get(((Ref) kids).n);
            if (ko == null || !(ko.value instanceof Arr)) throw new IOException("page tree unreadable");
            edit.apply(((Arr) editable(ko, changed).value).items);
        } else if (kids instanceof Arr) {
            Arr a = new Arr();
            a.items.addAll(((Arr) kids).items);
            edit.apply(a.items);
            d.map.put("/Kids", a);
        } else throw new IOException("page tree unreadable");
    }

    /** Adds [delta] to /Count on every node in [path]. */
    private static void recount(Parser p, List<Integer> path, TreeMap<Integer, Indirect> changed, int delta) {
        for (int num : path) {
            Indirect io = p.objects.get(num);
            Dict d = (Dict) editable(io, changed).value;
            Obj c = PdfRotate.resolve(p, d.map.get("/Count"));
            int n = 0;
            if (c instanceof Num) {
                try { n = (int) Math.round(Double.parseDouble(((Num) c).raw)); } catch (NumberFormatException ignored) {}
            }
            d.map.put("/Count", new Num(Integer.toString(Math.max(0, n + delta))));
        }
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
