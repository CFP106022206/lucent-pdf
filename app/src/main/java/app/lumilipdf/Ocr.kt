package app.lumilipdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One recognised word (for Chinese often a run of characters), box in page points. [chars]: each
 * character's own box (left, top, right, bottom for every index of [text]) when the recogniser
 * gave them, else null.
 */
class OcrWord(val text: String, val box: RectF, val chars: FloatArray? = null) {
    /**
     * The box of the character at [i]: its own where known; else its share of the word's box by
     * width (a Chinese character or full-width mark counts 1, a digit or Latin letter about half,
     * a space or narrow mark a third), not an equal share: "1. 挑料" would put 挑 over the dot.
     */
    fun charBox(i: Int): RectF {
        chars?.let { c -> if (c.size == text.length * 4) return RectF(c[i * 4], c[i * 4 + 1], c[i * 4 + 2], c[i * 4 + 3]) }
        var before = 0f
        var total = 0f
        text.forEachIndexed { k, ch -> val w = widthOf(ch); if (k < i) before += w; total += w }
        if (total <= 0f) return RectF(box)
        val x0 = box.left + box.width() * before / total
        return RectF(x0, box.top, x0 + box.width() * widthOf(text[i]) / total, box.bottom)
    }

    private fun widthOf(ch: Char): Float = when {
        ch.code >= 0x2E80 -> 1f
        ch.isLetterOrDigit() -> 0.55f
        else -> 0.33f
    }
}

class OcrLine(val text: String, val words: List<OcrWord>)

/** Text recognised on one page: what search and "copy page text" use when the page has no text layer. */
class OcrPage(val lines: List<OcrLine>) {

    val text: String get() = lines.joinToString("\n") { it.text }

    /**
     * Matches of [query] within single lines, whitespace ignored (recognisers put spaces between
     * Chinese characters unpredictably). Each character has its own box ([OcrWord.charBox]).
     */
    fun search(query: String): List<List<RectF>> {
        val needle = query.filterNot { it.isWhitespace() }.map { it.lowercaseChar() }.joinToString("")
        if (needle.isEmpty()) return emptyList()
        val out = ArrayList<List<RectF>>()
        for (line in lines) {
            val sb = StringBuilder()
            val owner = ArrayList<Int>()
            val pos = ArrayList<Int>()
            line.words.forEachIndexed { wi, w ->
                w.text.forEachIndexed { ci, ch ->
                    if (!ch.isWhitespace()) { sb.append(ch.lowercaseChar()); owner.add(wi); pos.add(ci) }
                }
            }
            var from = 0
            while (true) {
                val at = sb.indexOf(needle, from)
                if (at < 0) break
                val byWord = LinkedHashMap<Int, RectF>()
                for (k in at until at + needle.length) {
                    val r = line.words[owner[k]].charBox(pos[k])
                    byWord.getOrPut(owner[k]) { r }.union(r)
                }
                out.add(byWord.values.toList())
                from = at + needle.length
            }
        }
        return out
    }
}

/**
 * A text recogniser for one rendered page. The app only talks to this, so the engine can be
 * swapped (ML Kit today; e.g. a PP-OCR model later for a finer "careful recognition").
 */
interface OcrEngine : AutoCloseable {
    /** Render scale (px per point) this engine wants for a page of [wPt]×[hPt] points. */
    fun scaleFor(wPt: Float, hPt: Float): Float

    /**
     * Recognises [bmp], rendered at [scale] px per point; boxes come back in page points.
     * [onWaiting] is told while the engine is still getting its model ready.
     */
    suspend fun recognize(bmp: Bitmap, scale: Float, onWaiting: (Boolean) -> Unit): OcrPage
}

/**
 * On-device text recognition (ML Kit, Chinese + Latin script). The "play" build uses the model in
 * Google Play services (downloaded once, shared between apps, nothing in the APK); the "full" build
 * bundles it. Same API either way.
 */
class MlKitEngine : OcrEngine {
    private val client: TextRecognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    /** Small text needs ~20 px per line. */
    override fun scaleFor(wPt: Float, hPt: Float) = (LONG_SIDE_PX / maxOf(wPt, hPt)).coerceIn(1f, 4f)

    /** While Play services is still fetching the model it reports UNAVAILABLE: retried for up to ~2 min. */
    override suspend fun recognize(bmp: Bitmap, scale: Float, onWaiting: (Boolean) -> Unit): OcrPage {
        val image = InputImage.fromBitmap(bmp, 0)
        var tries = 0
        while (true) {
            try {
                val result = suspendCancellableCoroutine { cont ->
                    client.process(image)
                        .addOnSuccessListener { cont.resume(it) }
                        .addOnFailureListener { cont.resumeWithException(it) }
                }
                onWaiting(false)
                val lines = ArrayList<OcrLine>()
                for (block in result.textBlocks) for (line in block.lines) {
                    val words = line.elements.mapNotNull { e ->
                        val b = e.boundingBox ?: return@mapNotNull null
                        OcrWord(e.text, RectF(b.left / scale, b.top / scale, b.right / scale, b.bottom / scale), symbolBoxes(e, scale))
                    }
                    if (words.isNotEmpty()) lines.add(OcrLine(line.text, words))
                }
                return OcrPage(lines)
            } catch (e: MlKitException) {
                if (e.errorCode != MlKitException.UNAVAILABLE || ++tries > 60) throw e
                onWaiting(true)
                delay(2000)
            }
        }
    }

    override fun close() = client.close()

    /**
     * Each character's own box from the recogniser's symbols, by index of the element's text
     * (spaces get the gap between their neighbours); null when the symbols don't line up with it.
     */
    private fun symbolBoxes(e: com.google.mlkit.vision.text.Text.Element, scale: Float): FloatArray? {
        val syms = runCatching { e.symbols }.getOrNull() ?: return null
        val text = e.text
        val idx = text.indices.filter { !text[it].isWhitespace() }
        if (syms.size != idx.size || syms.isEmpty()) return null
        val out = FloatArray(text.length * 4) { Float.NaN }
        for ((k, s) in syms.withIndex()) {
            val b = s.boundingBox ?: return null
            if (s.text.trim().length != 1 || s.text.trim()[0] != text[idx[k]]) return null
            val i = idx[k]
            out[i * 4] = b.left / scale; out[i * 4 + 1] = b.top / scale
            out[i * 4 + 2] = b.right / scale; out[i * 4 + 3] = b.bottom / scale
        }
        for (i in text.indices) if (out[i * 4].isNaN()) {
            // a space: from the end of the character before to the start of the next
            val prev = (i - 1 downTo 0).firstOrNull { !out[it * 4].isNaN() }
            val next = (i + 1 until text.length).firstOrNull { !out[it * 4].isNaN() }
            val l = prev?.let { out[it * 4 + 2] } ?: next?.let { out[it * 4] } ?: return null
            val r = next?.let { out[it * 4] } ?: l
            val p = prev ?: next!!
            out[i * 4] = l; out[i * 4 + 1] = out[p * 4 + 1]; out[i * 4 + 2] = maxOf(l, r); out[i * 4 + 3] = out[p * 4 + 3]
        }
        return out
    }

    private companion object {
        const val LONG_SIDE_PX = 2400f
    }
}

/** What a page needs from recognition. */
enum class OcrKind {
    /** Has its own text and no pictures: nothing to do. */
    None,
    /** No text layer: a scan or a picture of a page. */
    Scan,
    /** Has text, but also pictures, which may hold text of their own (screenshots, scanned figures). */
    Mixed,
}

object Ocr {

    /** The engine used for automatic and menu recognition. */
    fun engine(): OcrEngine = MlKitEngine()

    /**
     * Lines of [page] that the page's own text layer ([native]) does not already have, for a page
     * with both text and pictures: what is left is the text inside the pictures. A line counts as
     * already there when it appears in the text layer, or most of its character pairs do (the
     * recogniser may get a character wrong).
     */
    fun withoutText(page: OcrPage, native: String): OcrPage {
        val nat = native.filterNot { it.isWhitespace() }.lowercase()
        if (nat.isEmpty()) return page
        val pairs = HashSet<Int>()
        for (k in 0 until nat.length - 1) pairs.add(nat[k].code shl 16 or nat[k + 1].code)
        val keep = page.lines.filter { l ->
            val t = l.text.filterNot { it.isWhitespace() }.lowercase()
            if (t.isEmpty() || nat.contains(t)) return@filter false
            if (t.length < 2) return@filter true
            val n = t.length - 1
            val hit = (0 until n).count { pairs.contains(t[it].code shl 16 or t[it + 1].code) }
            hit < 0.6f * n
        }
        return OcrPage(keep)
    }

    // ---- per-document store: filesDir/ocr/<sha1(name|size)>.json ----

    private fun file(context: Context, name: String, size: Long): File {
        val h = MessageDigest.getInstance("SHA-1").digest("$name|$size".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, "ocr"), "$h.json")
    }

    suspend fun load(context: Context, name: String, size: Long): Map<Int, OcrPage> = withContext(Dispatchers.IO) {
        val f = file(context, name, size)
        if (!f.exists()) return@withContext emptyMap()
        runCatching {
            val root = JSONObject(f.readText())
            // version 1 had no character boxes: recognised again
            if (root.optInt("v") < 2) return@runCatching emptyMap()
            val pages = root.getJSONObject("pages")
            val out = HashMap<Int, OcrPage>()
            for (key in pages.keys()) {
                val la = pages.getJSONArray(key)
                out[key.toInt()] = OcrPage(List(la.length()) { i ->
                    val lo = la.getJSONObject(i)
                    val wa = lo.getJSONArray("w")
                    OcrLine(lo.getString("t"), List(wa.length()) { j ->
                        val w = wa.getJSONArray(j)
                        val ca = w.optJSONArray(5)
                        OcrWord(
                            w.getString(0), RectF(w.getDouble(1).toFloat(), w.getDouble(2).toFloat(), w.getDouble(3).toFloat(), w.getDouble(4).toFloat()),
                            ca?.let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } },
                        )
                    })
                })
            }
            f.setLastModified(System.currentTimeMillis())
            out
        }.getOrDefault(emptyMap())
    }

    /** What was recognised follows the file to its new name or size (renamed, saved again). */
    suspend fun move(context: Context, name: String, size: Long, newName: String, newSize: Long) = withContext(Dispatchers.IO) {
        val from = file(context, name, size)
        val to = file(context, newName, newSize)
        if (from == to || !from.exists()) return@withContext
        to.delete()
        from.renameTo(to)
    }

    suspend fun save(context: Context, name: String, size: Long, pages: Map<Int, OcrPage>) = withContext(Dispatchers.IO) {
        val f = file(context, name, size)
        f.parentFile?.mkdirs()
        val po = JSONObject()
        for ((i, p) in pages) {
            po.put(i.toString(), JSONArray().apply {
                p.lines.forEach { l ->
                    put(JSONObject().put("t", l.text).put("w", JSONArray().apply {
                        l.words.forEach { w ->
                            val a = JSONArray().put(w.text).put(r1(w.box.left)).put(r1(w.box.top)).put(r1(w.box.right)).put(r1(w.box.bottom))
                            w.chars?.let { c -> a.put(JSONArray().apply { c.forEach { put(r1(it)) } }) }
                            put(a)
                        }
                    }))
                }
            })
        }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(JSONObject().put("v", 2).put("pages", po).toString())
        tmp.renameTo(f)
        // keep the store small: the 40 most recently used documents
        f.parentFile?.listFiles { x -> x.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(40)
            ?.forEach { it.delete() }
    }

    private fun r1(v: Float) = Math.round(v * 10) / 10.0
}
