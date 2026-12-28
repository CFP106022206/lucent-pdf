package app.lucentpdf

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

/** One recognised word (for Chinese often a run of characters), box in page points. */
class OcrWord(val text: String, val box: RectF)

class OcrLine(val text: String, val words: List<OcrWord>)

/** Text recognised on one page: what search and "copy page text" use when the page has no text layer. */
class OcrPage(val lines: List<OcrLine>) {

    val text: String get() = lines.joinToString("\n") { it.text }

    /**
     * Matches of [query] within single lines, whitespace ignored (recognisers put spaces between
     * Chinese characters unpredictably). A character's box is its share of its word's box.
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
                    val w = line.words[owner[k]]
                    val n = w.text.length.coerceAtLeast(1)
                    val b = w.box
                    val r = RectF(b.left + b.width() * pos[k] / n, b.top, b.left + b.width() * (pos[k] + 1) / n, b.bottom)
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
                        OcrWord(e.text, RectF(b.left / scale, b.top / scale, b.right / scale, b.bottom / scale))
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
            val pages = JSONObject(f.readText()).getJSONObject("pages")
            val out = HashMap<Int, OcrPage>()
            for (key in pages.keys()) {
                val la = pages.getJSONArray(key)
                out[key.toInt()] = OcrPage(List(la.length()) { i ->
                    val lo = la.getJSONObject(i)
                    val wa = lo.getJSONArray("w")
                    OcrLine(lo.getString("t"), List(wa.length()) { j ->
                        val w = wa.getJSONArray(j)
                        OcrWord(w.getString(0), RectF(w.getDouble(1).toFloat(), w.getDouble(2).toFloat(), w.getDouble(3).toFloat(), w.getDouble(4).toFloat()))
                    })
                })
            }
            f.setLastModified(System.currentTimeMillis())
            out
        }.getOrDefault(emptyMap())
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
                            put(JSONArray().put(w.text).put(r1(w.box.left)).put(r1(w.box.top)).put(r1(w.box.right)).put(r1(w.box.bottom)))
                        }
                    }))
                }
            })
        }
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(JSONObject().put("v", 1).put("pages", po).toString())
        tmp.renameTo(f)
        // keep the store small: the 40 most recently used documents
        f.parentFile?.listFiles { x -> x.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(40)
            ?.forEach { it.delete() }
    }

    private fun r1(v: Float) = Math.round(v * 10) / 10.0
}
