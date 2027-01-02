package app.lumilipdf;

import app.lumilipdf.PdfEncryptor.Arr;
import app.lumilipdf.PdfEncryptor.Dict;
import app.lumilipdf.PdfEncryptor.Indirect;
import app.lumilipdf.PdfEncryptor.Num;
import app.lumilipdf.PdfEncryptor.Obj;
import app.lumilipdf.PdfEncryptor.Parser;
import app.lumilipdf.PdfEncryptor.Ref;
import app.lumilipdf.PdfEncryptor.Writer;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Map;

/**
 * Leaves out of a PDF what nothing points at any more: pages taken out in 管理页面 (and their
 * pictures and markup), older versions of objects, emptied object streams. The system PDF engine
 * keeps every object when it writes a file, so a deleted page would still be in it, readable with
 * the right tool. Everything that stays is copied byte for byte (stream data is not touched); the
 * object numbers stay, so nothing inside needs rewriting.
 *
 * <p>Only for files without encryption.
 */
public final class PdfCompact {
    private PdfCompact() {}

    public static boolean compact(byte[] pdf, OutputStream out) throws IOException { return compact(PdfBytes.of(pdf), out); }

    /**
     * Writes [pdf] without its unreachable objects to [out] and returns true; returns false (and
     * writes nothing) when there is nothing to leave out.
     */
    public static boolean compact(PdfBytes pdf, OutputStream out) throws IOException { return compact(pdf, out, false); }

    /** A signed file: rewriting it would break its signatures ([clean] leaves it). */
    public static final class Signed extends IOException {
        Signed() { super("digitally signed"); }
    }

    /**
     * 清除旧版本: as [compact], and also when every object is still used but the file keeps
     * earlier versions of them (incremental updates: what markup was before it was changed or
     * deleted, readable with the right tool), all of it written once, the newest of each. Throws
     * [Signed] for a file with signatures (kept as it is then: an update after signing is how a
     * signed file stays valid).
     */
    public static boolean clean(PdfBytes pdf, OutputStream out) throws IOException { return compact(pdf, out, true); }

    private static boolean compact(PdfBytes pdf, OutputStream out, boolean older) throws IOException {
        Parser p = new Parser(pdf);
        p.keepStreams = false;
        p.parseFile();
        if (p.trailer == null || !(p.trailer.map.get("/Root") instanceof Ref)) throw new IOException("document catalog not found");
        if (p.trailer.map.containsKey("/Encrypt")) throw new IOException("encrypted");
        p.unpackObjectStreams();

        // the pages in the page tree: a page object outside it (left out in 管理页面) is not
        // followed even where something still names it (a named destination, the structure tree);
        // those references then go to a missing object, which counts as null
        BitSet live = new BitSet();
        Dict catalog = PdfRotate.dict(p, p.trailer.map.get("/Root"));
        if (catalog == null) throw new IOException("document catalog not found");
        if (older && signed(p, catalog)) throw new Signed();
        tree(p, catalog.map.get("/Pages"), live, new BitSet(), 0);
        if (live.isEmpty()) throw new IOException("no pages found");

        // what the trailer leads to
        BitSet seen = new BitSet();
        ArrayDeque<Obj> todo = new ArrayDeque<>();
        todo.add(p.trailer.map.get("/Root"));
        Obj info = p.trailer.map.get("/Info");
        if (info != null) todo.add(info);
        while (!todo.isEmpty()) {
            Obj o = todo.poll();
            if (o instanceof Ref) {
                int n = ((Ref) o).n;
                if (n < 0 || seen.get(n)) continue;
                Indirect io = p.objects.get(n);
                if (io == null || io.value == null) continue;
                if (io.value instanceof Dict && Parser.isType((Dict) io.value, "/Page") && !live.get(n)) continue;
                seen.set(n);
                todo.add(io.value);
            } else if (o instanceof Dict) {
                todo.addAll(((Dict) o).map.values());
            } else if (o instanceof Arr) {
                todo.addAll(((Arr) o).items);
            }
        }
        boolean drop = false;
        for (Indirect io : p.objects.values()) {
            if (!seen.get(io.num) && !(io.value instanceof Dict && Parser.isType((Dict) io.value, "/ObjStm"))) { drop = true; break; }
        }
        // earlier versions: more than one cross-reference section
        if (!drop && !(older && p.trailer.map.containsKey("/Prev"))) return false;

        int size = p.objects.isEmpty() ? 1 : p.objects.lastKey() + 1;
        long[] offsets = new long[size];
        int[] gens = new int[size];
        Writer w = new Writer(out);
        w.ascii("%PDF-" + version(pdf) + "\n");
        w.raw(new byte[] {'%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});
        for (Indirect io : p.objects.values()) {
            if (!seen.get(io.num) || io.value == null) continue;
            if (io.value instanceof Dict && Parser.isType((Dict) io.value, "/ObjStm")) continue;
            offsets[io.num] = w.pos;
            gens[io.num] = io.gen;
            w.ascii(io.num + " " + io.gen + " obj\n");
            if (io.hasStream && io.value instanceof Dict) {
                if (io.streamStart < 0 || io.streamEnd > pdf.length) throw new IOException("stream unreadable");
                int len = io.streamEnd - io.streamStart;
                Dict d = new Dict();
                d.map.putAll(((Dict) io.value).map);
                d.map.put("/Length", new Num(Integer.toString(len)));
                w.obj(d, null);
                w.ascii("\nstream\n");
                pdf.writeTo(out, io.streamStart, io.streamEnd);
                w.pos += len;
                w.ascii("\nendstream");
            } else {
                w.obj(io.value, null);
            }
            w.ascii("\nendobj\n");
        }
        long xref = w.pos;
        StringBuilder sb = new StringBuilder("xref\n0 ").append(size).append('\n');
        // free entries chained from 0 through every number not written
        int[] nextFree = new int[size];
        int last = 0;
        for (int n = size - 1; n >= 1; n--) {
            if (offsets[n] == 0) { nextFree[n] = last; last = n; }
        }
        sb.append(String.format("%010d 65535 f \n", last));
        for (int n = 1; n < size; n++) {
            if (offsets[n] != 0) sb.append(String.format("%010d %05d n \n", offsets[n], gens[n]));
            else sb.append(String.format("%010d %05d f \n", nextFree[n], Math.min(65535, gens[n] + 1)));
            if (sb.length() > 1 << 16) { w.ascii(sb.toString()); sb.setLength(0); }
        }
        w.ascii(sb.toString());
        Dict t = new Dict();
        t.map.put("/Size", new Num(Integer.toString(size)));
        for (Map.Entry<String, Obj> e : p.trailer.map.entrySet()) {
            String k = e.getKey();
            if (k.equals("/Root") || k.equals("/Info") || k.equals("/ID")) t.map.put(k, e.getValue());
        }
        w.ascii("trailer\n");
        w.obj(t, null);
        w.ascii("\nstartxref\n" + xref + "\n%%EOF\n");
        w.flush();
        return true;
    }

    /** Whether the form says the file has signatures (/SigFlags bit 1), or it has /Perms (DocMDP). */
    private static boolean signed(Parser p, Dict catalog) {
        if (catalog.map.containsKey("/Perms")) return true;
        Dict form = PdfRotate.dict(p, catalog.map.get("/AcroForm"));
        if (form == null) return false;
        Obj f = PdfRotate.resolve(p, form.map.get("/SigFlags"));
        if (!(f instanceof Num)) return false;
        try {
            return (Integer.parseInt(((Num) f).raw.trim()) & 1) != 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Every page and page-tree node under [node], into [out]. */
    private static void tree(Parser p, Obj node, BitSet out, BitSet nodes, int depth) {
        if (!(node instanceof Ref) || depth > 64) return;
        int n = ((Ref) node).n;
        if (n < 0 || nodes.get(n)) return;
        nodes.set(n);
        Indirect io = p.objects.get(n);
        if (io == null || !(io.value instanceof Dict)) return;
        Dict d = (Dict) io.value;
        Obj kids = PdfRotate.resolve(p, d.map.get("/Kids"));
        if (kids instanceof Arr && !Parser.isType(d, "/Page")) {
            for (Obj k : ((Arr) kids).items) tree(p, k, out, nodes, depth + 1);
        } else {
            out.set(n);
        }
    }

    /** The header's version, e.g. 1.7 (the catalog's /Version, if any, stays in the catalog). */
    private static String version(PdfBytes pdf) {
        if (pdf.length > 8 && pdf.at(0) == '%' && pdf.at(1) == 'P' && pdf.at(2) == 'D' && pdf.at(3) == 'F' && pdf.at(4) == '-') {
            StringBuilder v = new StringBuilder();
            for (int k = 5; k < Math.min(pdf.length, 12); k++) {
                char c = (char) pdf.at(k);
                if ((c >= '0' && c <= '9') || c == '.') v.append(c); else break;
            }
            if (v.length() >= 3) return v.toString();
        }
        return "1.7";
    }
}
