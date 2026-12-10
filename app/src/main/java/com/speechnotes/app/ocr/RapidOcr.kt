package com.speechnotes.app.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import com.speechnotes.app.data.LogStore
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.roundToInt

/**
 * RapidOCR — PaddleOCR's PP-OCRv4 detection + PP-OCRv5 English recognition
 * models through ONNX Runtime.
 *
 * A port of speechnotes-linux's `crates/sn-doc/src/rapidocr.rs`. The Linux
 * app runs the same three graphs: the page detector, the English recogniser
 * (the one that spaces English words — the Chinese graph welds a line of
 * English into one run), and the Chinese recogniser as the CJK fallback.
 * Android had no OCR model at all: ML Kit's bundled Latin recogniser was the
 * only reader, and it is both slow and poor on scans.
 *
 * The pipeline, unchanged from the reference:
 *  - detect: the page is scaled so its short side is at least 736 px and its
 *    long side at most 2000, normalised to ±1 in BGR order (the models are
 *    OpenCV-trained), and the network returns a probability map; the map is
 *    binarised, dilated by one pixel, and its connected components become
 *    minimum-area rectangles (convex hull, rotating calipers), each scored
 *    against the map and inflated by the unclip ratio so the crop keeps whole
 *    glyphs;
 *  - recognise: each rectangle is warped upright, resized to a 48-px strip,
 *    and the CTC head reads it against the character dictionary;
 *  - assemble: lines are ordered top-to-bottom, left-to-right.
 */
object RapidOcr {

    // MARK: - Detection thresholds (PaddleOCR's own — the RapidOCR config verbatim)

    private const val DET_THRESH = 0.3f
    private const val DET_BOX_THRESH = 0.5f
    private const val DET_UNCLIP = 1.6f

    /** A line the recogniser could not read is dropped. */
    private const val MIN_LINE_SCORE = 0.5f

    // MARK: - Model files (speechnotes-linux's OCR model set, file for file)

    /** The page detector. */
    const val DET_MODEL = "ch_PP-OCRv4_det_infer.onnx"
    /** The English recogniser — the one that spaces English words. */
    const val EN_REC_MODEL = "en_PP-OCRv5_mobile_rec_infer.onnx"
    /** The English recogniser's class list, in the official deployment config. */
    const val EN_REC_CONFIG = "en_PP-OCRv5_mobile_rec_config.json"
    /** The Chinese recogniser — the fallback for CJK pages. */
    const val ZH_REC_MODEL = "ch_PP-OCRv4_rec_infer.onnx"

    // MARK: - Runtime

    private val engineLock = ReentrantLock()

    private class RecModel(
        val session: OrtSession,
        val dict: List<String>,
        val name: String,
    ) {
        /**
         * One warped strip → CTC text and its confidence.
         *
         * The dictionary is fixed but the class count is the model's:
         * PaddleOCR's `use_space_char` appends one space class, which has no
         * dictionary line of its own.
         */
        fun recognize(strip: ByteArray, outW: Int): Pair<String, Float> {
            val input = FloatArray(48 * outW * 3)
            for (y in 0 until 48) {
                for (x in 0 until outW) {
                    val base = (y * outW + x) * 3
                    for (c in 0 until 3) {
                        // BGR planes, as the models were trained.
                        input[c * 48 * outW + y * outW + x] =
                            (((strip[base + (2 - c)].toInt() and 0xFF) / 255f) - 0.5f) / 0.5f
                    }
                }
            }
            val (steps, classes, logits) = runModel(
                session,
                floatArrayOf(1f, 3f, 48f, outW.toFloat()),
                input,
                "the ${name} recogniser",
            )
            return OcrText.decodeCtc(logits, steps, classes, dict)
        }
    }

    private class Runtime(
        val det: OrtSession,
        val en: RecModel?,
        val zh: RecModel?,
    )

    @Volatile
    private var runtime: Runtime? = null

    @Volatile
    private var runtimeKey: String? = null

    /**
     * Whether the RapidOCR models can run: the detector, and at least one
     * recogniser, are on disk. The caller falls back to ML Kit otherwise
     * (Linux falls back to tesseract the same way).
     */
    fun isAvailable(modelsDir: File): Boolean {
        if (!File(modelsDir, DET_MODEL).isFile) return false
        val en = File(modelsDir, EN_REC_MODEL).isFile
        val zh = File(modelsDir, ZH_REC_MODEL).isFile
        return en || zh
    }

    /** Whether the whole set — detector + English recogniser — is installed. */
    fun isFullyInstalled(modelsDir: File): Boolean =
        File(modelsDir, DET_MODEL).isFile &&
            File(modelsDir, EN_REC_MODEL).isFile &&
            File(modelsDir, EN_REC_CONFIG).isFile

    private fun runtime(modelsDir: File): Runtime? {
        val key = modelsDir.absolutePath
        runtime?.let { if (runtimeKey == key) return it }
        synchronized(this) {
            runtime?.let { if (runtimeKey == key) return it }
            val loaded = loadRuntime(modelsDir)
            if (loaded != null) {
                runtime = loaded
                runtimeKey = key
            }
            return loaded
        }
    }

    /**
     * Drops the loaded sessions — the models were deleted or replaced
     * under the app's feet. Without this the engine would keep reading the
     * graphs it loaded at the first page, and a deleted set would keep
     * costing memory.
     */
    fun reset() {
        synchronized(this) {
            val rt = runtime ?: return
            runCatching { rt.det.close() }
            runCatching { rt.en?.session?.close() }
            runCatching { rt.zh?.session?.close() }
            runtime = null
            runtimeKey = null
        }
    }

    private fun loadRuntime(modelsDir: File): Runtime? {
        val detPath = File(modelsDir, DET_MODEL)
        if (!detPath.isFile) {
            LogStore.info("RapidOcr: no detector under ${modelsDir.absolutePath}")
            return null
        }
        val env = OrtEnvironment.getEnvironment()
        val det = try {
            env.createSession(detPath.absolutePath, sessionOptions())
        } catch (e: Exception) {
            LogStore.error("RapidOcr: detector load failed — ${e.message}")
            return null
        }

        var en: RecModel? = null
        val enPath = File(modelsDir, EN_REC_MODEL)
        if (enPath.isFile) {
            en = try {
                val session = env.createSession(enPath.absolutePath, sessionOptions())
                val dict = englishDictionary(File(modelsDir, EN_REC_CONFIG))
                    ?: sessionMetadataDictionary(session)
                if (dict.isNullOrEmpty()) {
                    LogStore.warn("RapidOcr: the English recogniser has no class list")
                    null
                } else {
                    LogStore.info("RapidOcr: English recogniser, ${dict.size} classes")
                    RecModel(session, dict, "en")
                }
            } catch (e: Exception) {
                LogStore.error("RapidOcr: English recogniser load failed — ${e.message}")
                null
            }
        }

        var zh: RecModel? = null
        val zhPath = File(modelsDir, ZH_REC_MODEL)
        if (zhPath.isFile) {
            zh = try {
                val session = env.createSession(zhPath.absolutePath, sessionOptions())
                // The Chinese graph carries its own class list in its
                // `character` metadata — the model's own declaration.
                val dict = sessionMetadataDictionary(session)
                if (dict.isNullOrEmpty()) {
                    LogStore.warn("RapidOcr: the Chinese recogniser has no class list")
                    null
                } else {
                    LogStore.info("RapidOcr: Chinese recogniser, ${dict.size} classes")
                    RecModel(session, dict, "zh")
                }
            } catch (e: Exception) {
                LogStore.error("RapidOcr: Chinese recogniser load failed — ${e.message}")
                null
            }
        }

        if (en == null && zh == null) {
            LogStore.info("RapidOcr: no recogniser under ${modelsDir.absolutePath}")
            return null
        }
        LogStore.info(
            "RapidOcr ready: recognisers " + when {
                en != null && zh != null -> "English + Chinese"
                en != null -> "English"
                else -> "Chinese"
            }
        )
        return Runtime(det, en, zh)
    }

    private fun sessionOptions(): OrtSession.SessionOptions =
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }

    /**
     * The English model's class list: the official deployment config's
     * `PostProcess.character_dict`.
     */
    private fun englishDictionary(config: File): List<String>? {
        if (!config.isFile) return null
        return try {
            val text = config.readText()
            val json = org.json.JSONObject(text)
            val arr = json.optJSONObject("PostProcess")?.optJSONArray("character_dict")
            if (arr == null) null else buildList {
                for (i in 0 until arr.length()) add(arr.optString(i))
            }
        } catch (e: Exception) {
            LogStore.warn("RapidOcr: the English class list would not parse — ${e.message}")
            null
        }
    }

    /** The graph's own `character` metadata — the class list it was trained against. */
    private fun sessionMetadataDictionary(session: OrtSession): List<String>? = try {
        val text = session.metadata.getCustomMetadataValue("character").orElse(null)
        if (text.isNullOrEmpty()) null else text.split('\n').filter { it.isNotEmpty() }
    } catch (e: Exception) {
        LogStore.warn("RapidOcr: no class list in the graph's metadata — ${e.message}")
        null
    }

    // MARK: - The pipeline

    /**
     * Recognise one page image and return its lines in reading order.
     *
     * One recognition at a time, process-wide: the sessions are shared and
     * ONNX Runtime's Java API is not safe to drive from two threads at once.
     * The engine is the bottleneck anyway; serialising it costs nothing but
     * the queue a second caller was going to wait for regardless.
     */
    fun recognize(modelsDir: File, img: RgbImage): List<OcrText.Line> {
        engineLock.lock()
        try {
            val rt = runtime(modelsDir) ?: return emptyList()
            val quads = detect(rt, img)
            val lines = ArrayList<OcrText.Line>(quads.size)
            val page = OcrText.PageScript()
            for (quad in quads) {
                val (text, score) = recognizeLine(rt, img, quad, page)
                if (score < MIN_LINE_SCORE || text.isBlank()) continue
                val b = quad.bounds()
                lines.add(
                    OcrText.Line(
                        text = OcrText.restoreSentenceSpaces(text),
                        score = score,
                        x0 = b[0],
                        y0 = b[1],
                        x1 = b[2],
                        y1 = b[3],
                    )
                )
            }
            OcrText.orderLines(lines)
            return lines
        } finally {
            engineLock.unlock()
        }
    }

    /**
     * Read one line with the page's script's recogniser. While the page's
     * script is still undecided, both recognisers read the line — the English
     * graph has no CJK classes at all, and the Chinese graph reads English
     * welded into one run, so what each makes of the line is the tell.
     */
    private fun recognizeLine(
        rt: Runtime,
        img: RgbImage,
        quad: OcrGeometry.Quad,
        page: OcrText.PageScript,
    ): Pair<String, Float> {
        if (page.chosen == null) {
            val en = rt.en?.let { recognizeStrip(it, img, quad) }
            val zh = rt.zh?.let { recognizeStrip(it, img, quad) }
            val latin = en != null && en.second >= MIN_LINE_SCORE && OcrText.hasAsciiLetters(en.first)
            val cjk = zh != null && zh.second >= MIN_LINE_SCORE && OcrText.cjkMajority(zh.first)
            page.vote(latin, cjk)
            return OcrText.pick(en, zh, latin, cjk)
        }

        // The page's script is settled: one recogniser reads it, and the other
        // only steps in when that one could not read the line at all.
        val primary = if (page.current() == OcrText.Script.Latin) rt.en else rt.zh
        val secondary = if (page.current() == OcrText.Script.Latin) rt.zh else rt.en
        val first = primary?.let { recognizeStrip(it, img, quad) }
        if (first != null) {
            if (first.second >= MIN_LINE_SCORE) return first
            // The primary could not read it. The other recogniser only gets to
            // answer when it reads the line in the *other* script — the
            // Chinese graph's welded English must never displace the English
            // graph's own reading.
            val other = secondary?.let { recognizeStrip(it, img, quad) }
            if (other != null) {
                val usable = when (page.current()) {
                    OcrText.Script.Latin -> OcrText.cjkMajority(other.first)
                    OcrText.Script.Cjk -> OcrText.hasAsciiLetters(other.first)
                }
                if (usable && other.second >= MIN_LINE_SCORE) return other
            }
            return first
        }
        return secondary?.let { recognizeStrip(it, img, quad) } ?: Pair("", 0f)
    }

    /** One line's crop → the recogniser's reading. */
    private fun recognizeStrip(
        model: RecModel,
        img: RgbImage,
        quad: OcrGeometry.Quad,
    ): Pair<String, Float> {
        val b = quad.bounds()
        val ratio = maxOf(1f, b[2] - b[0]) / maxOf(1f, b[3] - b[1])
        val outW = (48f * ratio).roundToInt().coerceIn(8, 1000)
        val strip = OcrGeometry.warpQuad(img, quad, outW, 48)
        return model.recognize(strip, outW)
    }

    /**
     * The page image → text boxes.
     */
    private fun detect(rt: Runtime, img: RgbImage): List<OcrGeometry.Quad> {
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) return emptyList()

        // Short side to at least 736 (upscale a small page), long side capped
        // at 2000; the input itself rounds to a multiple of 32 by padding.
        var scale = 1f
        if (minOf(w, h) < OcrResize.DET_LIMIT_SIDE) {
            scale = OcrResize.DET_LIMIT_SIDE.toFloat() / minOf(w, h).toFloat()
        }
        if (maxOf(w, h) * scale > OcrResize.DET_MAX_SIDE) {
            scale = OcrResize.DET_MAX_SIDE.toFloat() / maxOf(w, h).toFloat()
        }
        val sw = maxOf(32, (w * scale).roundToInt())
        val sh = maxOf(32, (h * scale).roundToInt())
        val pw = (sw + 31) / 32 * 32
        val ph = (sh + 31) / 32 * 32

        val scaled = if (sw == w && sh == h) img else OcrResize.lanczos3(img, sw, sh)

        val input = FloatArray(pw * ph * 3) { 0.5f }
        for (y in 0 until sh) {
            for (x in 0 until sw) {
                val p = (y * scaled.width + x) * 3
                // PaddleOCR's models are OpenCV-trained: the planes go in BGR
                // order even though we hold RGB.
                val bgr = floatArrayOf(
                    (scaled.data[p + 2].toInt() and 0xFF) / 255f,
                    (scaled.data[p + 1].toInt() and 0xFF) / 255f,
                    (scaled.data[p].toInt() and 0xFF) / 255f,
                )
                for (c in 0 until 3) {
                    input[(c * ph + y) * pw + x] = (bgr[c] - 0.5f) / 0.5f
                }
            }
        }

        val (mh, mw, map) = runModel(
            rt.det,
            floatArrayOf(1f, 3f, ph.toFloat(), pw.toFloat()),
            input,
            "the page detector",
        )
        if (mh == 0 || mw == 0) return emptyList()

        // Binarise and dilate (one 3x3 pass), then find components.
        val bin = OcrGeometry.dilate(map, mw, mh, DET_THRESH)
        val comps = OcrGeometry.components(bin, mw, mh)

        val quads = ArrayList<Pair<OcrGeometry.Quad, Float>>()
        for (comp in comps) {
            val pts = comp.map { Pair((it % mw).toFloat(), (it / mw).toFloat()) }
            val hull = OcrGeometry.convexHull(pts)
            val quad = OcrGeometry.minAreaRect(hull)
            val score = OcrGeometry.compScore(map, mw, comp)
            if (score < DET_BOX_THRESH) continue
            val big = OcrGeometry.minAreaRect(OcrGeometry.convexHull(OcrGeometry.unclip(quad, DET_UNCLIP).pts))
            // Drop specks and one-dimensional slivers, then scale back to the
            // page image's own pixels.
            val b = big.bounds()
            if (b[2] - b[0] < 3f || b[3] - b[1] < 3f || comp.size < 10) continue
            val back = big.pts.map { Pair(it.first / scale, it.second / scale) }
            quads.add(OcrGeometry.Quad(back) to score)
        }

        // Same text twice at the same place is a double detection, never a
        // layout: suppress boxes that overlap an earlier, higher-scored one.
        quads.sortByDescending { it.second }
        val kept = ArrayList<OcrGeometry.Quad>()
        for ((q, _) in quads) {
            var overlaps = false
            for (k in kept) {
                if (OcrGeometry.iou(q.bounds(), k.bounds()) > 0.5f) {
                    overlaps = true
                    break
                }
            }
            if (!overlaps) kept.add(q)
        }
        return kept
    }

    /** Runs a graph and returns (rows, cols, the flattened float output). */
    private fun runModel(
        session: OrtSession,
        shape: FloatArray,
        input: FloatArray,
        what: String,
    ): Triple<Int, Int, FloatArray> {
        val env = OrtEnvironment.getEnvironment()
        val dims = LongArray(shape.size) { shape[it].toLong() }
        var tensor: OnnxTensor? = null
        try {
            tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), dims)
            val name = session.inputNames.firstOrNull() ?: "x"
            val results = session.run(mapOf(name to tensor))
            val out = results[0] as? OnnxTensor
                ?: throw OrtException("$what returned no tensor")
            val outShape = (out.info as? ai.onnxruntime.TensorInfo)?.shape ?: LongArray(0)
            // ORT Java 1.30 hands a float tensor back as a float[]; older
            // versions as a FloatBuffer. Both are read here — a cast to one
            // of them alone fails on the other version.
            val value = out.value
            val data = OcrText.tensorFloats(value)
                ?: throw OrtException(
                    "$what's output is not float (${value?.javaClass?.simpleName ?: "null"})"
                )
            val rows = if (outShape.size >= 3) outShape[outShape.size - 2].toInt() else 0
            val cols = if (outShape.size >= 1) outShape[outShape.size - 1].toInt() else 0
            return Triple(rows, cols, data)
        } catch (e: Exception) {
            LogStore.error("RapidOcr: $what failed — ${e.message}")
            throw e
        } finally {
            tensor?.close()
        }
    }
}
