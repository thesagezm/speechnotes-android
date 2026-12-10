package com.speechnotes.app.speech

import com.speechnotes.app.logic.AppFiles
import com.speechnotes.app.model.VoiceCatalog
import java.io.File

/**
 * The model files each neural engine needs, and their download URLs.
 * Ported from ModelManager.swift (speechnotes-ios).
 */
object ModelFiles {

    data class Entry(
        val name: String,
        val url: String,
        /** Minimum byte count for the file to count as complete. */
        val minBytes: Long,
        /** Optional upper bound — rejects superseded builds of the same file. */
        val maxBytes: Long? = null,
    )

    data class ModelSet(
        /** The speech engine this set belongs to — null for a non-speech set (OCR). */
        val engine: EngineKind?,
        val directory: File,
        val files: List<Entry>,
    )

    val kokoroKnownVoices: List<String> = VoiceCatalog.kokoroVoices
    val supertonicVoices: List<String> = VoiceCatalog.supertonicVoiceIds
    val phononVoices: List<String> = VoiceCatalog.phononVoiceIds

    /** iOS ModelManager.phononBaseURL parity — the hub's resolve root. */
    private const val phononBaseURL =
        "https://huggingface.co/onnx-community/phonon-31m-en-ONNX/resolve/main"

    // nano-edge-tts: the two graphs ride in the project's model repo (the
    // ONNX export of drmhse's distilled Kokoro decoder — the published
    // weights are PyTorch); tokenizer + voice banks are kokoro's own files
    // fetched from kokoro's repo, exactly as sn-tts manager.rs wires them.
    private const val nanoEdgeBaseURL =
        "https://huggingface.co/thesagezm/speechnotes-models/resolve/main/nano-edge-tts"
    private const val kokoroBaseURL =
        "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/main"

    // MARK: Kokoro (fp32 + uint8 share the graph)

    val kokoro: ModelSet = ModelSet(
        engine = EngineKind.KOKORO,
        directory = AppFiles.kokoroDir,
        files = listOf(
            Entry(
                "model.onnx",
                "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/main/onnx/model.onnx",
                300_000_000L,
            ),
            Entry(
                "tokenizer.json",
                "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/main/tokenizer.json",
                1_000L,
            ),
            Entry(
                "voices.npz",
                "https://raw.githubusercontent.com/mlalma/KokoroTestApp/main/Resources/voices.npz",
                10_000_000L,
            ),
        ),
    )

    val kokoroSmall: ModelSet = ModelSet(
        engine = EngineKind.KOKORO_SMALL,
        directory = AppFiles.kokoroDir,
        files = listOf(
            Entry(
                // iOS parity (ModelManager.swift smallModelURL): the small
                // tier moved off the weight-only uint8 build (~177 MB) to
                // onnxruntime's dynamic-quantized int8 export (~92 MB) —
                // equal-or-better spectral fidelity in the four-way spike,
                // half the download. fp16 is banned (NaN on ORT CPU).
                "model_quantized.onnx",
                "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/main/onnx/model_quantized.onnx",
                // Window (iOS smallFilesAreValid): rejects the old uint8
                // file (~177 MB) so it re-downloads as the quantized build,
                // and rejects a truncated download.
                80_000_000L,
                maxBytes = 100_000_000L,
            ),
            Entry(
                "tokenizer.json",
                "https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/resolve/main/tokenizer.json",
                1_000L,
            ),
            Entry(
                "voices.npz",
                "https://raw.githubusercontent.com/mlalma/KokoroTestApp/main/Resources/voices.npz",
                10_000_000L,
            ),
        ),
    )

    val supertonic: ModelSet = ModelSet(
        engine = EngineKind.SUPERTONIC,
        directory = AppFiles.supertonicDir,
        files = listOf(
            Entry("onnx/duration_predictor.onnx", "https://huggingface.co/Supertone/supertonic-3/resolve/main/onnx/duration_predictor.onnx", 3_000_000L),
            Entry("onnx/text_encoder.onnx", "https://huggingface.co/Supertone/supertonic-3/resolve/main/onnx/text_encoder.onnx", 30_000_000L),
            Entry("onnx/vector_estimator.onnx", "https://huggingface.co/Supertone/supertonic-3/resolve/main/onnx/vector_estimator.onnx", 200_000_000L),
            Entry("onnx/vocoder.onnx", "https://huggingface.co/Supertone/supertonic-3/resolve/main/onnx/vocoder.onnx", 90_000_000L),
            Entry("onnx/tts.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/onnx/tts.json", 1_000L),
            Entry("onnx/unicode_indexer.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/onnx/unicode_indexer.json", 100_000L),
            Entry("voice_styles/M1.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/M1.json", 100_000L),
            Entry("voice_styles/M2.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/M2.json", 100_000L),
            Entry("voice_styles/M3.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/M3.json", 100_000L),
            Entry("voice_styles/M4.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/M4.json", 100_000L),
            Entry("voice_styles/M5.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/M5.json", 100_000L),
            Entry("voice_styles/F1.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/F1.json", 100_000L),
            Entry("voice_styles/F2.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/F2.json", 100_000L),
            Entry("voice_styles/F3.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/F3.json", 100_000L),
            Entry("voice_styles/F4.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/F4.json", 100_000L),
            Entry("voice_styles/F5.json", "https://huggingface.co/Supertone/supertonic-3/resolve/main/voice_styles/F5.json", 100_000L),
        ),
    )

    /**
     * Gradium Phonon — 31M-param English streaming TTS (Apache-2.0) via the
     * ONNX conversion `onnx-community/phonon-31m-en-ONNX`. Two fp32 graphs
     * (flow transformer + stateless Mimi decoder) with external weight
     * files, the Unigram tokenizer and 26 precomputed voice bins (~192 MB
     * total). Byte gates mirror iOS ModelManager.phononFilesAreValid();
     * the voice bins are gated EXACTLY at 256,000 bytes (min=max) so a
     * truncated transfer can never count as complete. fp16/q4 are
     * deliberately NOT shipped (the Kokoro fp16 NaN lesson; iOS
     * PHONON-PORT.md).
     */
    val phonon: ModelSet = ModelSet(
        engine = EngineKind.PHONON,
        directory = AppFiles.phononDir,
        files = buildList {
            add(Entry(
                "onnx/model.onnx",
                "$phononBaseURL/onnx/model.onnx",
                100_000L,
            ))
            add(Entry(
                "onnx/model.onnx_data",
                "$phononBaseURL/onnx/model.onnx_data",
                100_000_000L,
            ))
            add(Entry(
                "onnx/mimi_decoder.onnx",
                "$phononBaseURL/onnx/mimi_decoder.onnx",
                10_000L,
            ))
            add(Entry(
                "onnx/mimi_decoder.onnx_data",
                "$phononBaseURL/onnx/mimi_decoder.onnx_data",
                40_000_000L,
            ))
            // iOS layout parity: EVERY non-voice file lands under onnx/
            // (ModelManager.startPhononDownload maps each subpath's last
            // component into phononOnnxDirectory) — the engine reads the
            // tokenizer from there too.
            add(Entry(
                "onnx/tokenizer.json",
                "$phononBaseURL/tokenizer.json",
                100_000L,
            ))
            for (voice in VoiceCatalog.phononVoiceIds) {
                add(Entry(
                    "voices/$voice.bin",
                    "$phononBaseURL/voices/$voice.bin",
                    256_000L,
                    maxBytes = 256_000L,
                ))
            }
        },
    )

    /**
     * nano-edge-tts (speechnotes-linux sn-tts manager.rs parity): Kokoro's
     * text side (`text-side.onnx`, ~112 MB) with the 53.3M waveform decoder
     * replaced by drmhse's distilled 1.75M harmonic-plus-noise decoder
     * (`nano-decoder.onnx`, ~30 MB — the exporter's external-data blob
     * inlined into the one file), plus kokoro's own tokenizer.json and the
     * 28 English voice banks the distilled decoder was trained on (af_/am_/
     * bf_/bm_ — kokoro's `af.bin` aggregate row is not a voice and is
     * excluded, other languages run but are untested, so they are not
     * offered). The banks are the same published files at the same remote
     * paths as kokoro's set, fetched from kokoro's repo; each is exactly
     * 522,240 bytes (510 rows × 256 × f32), so the gate is min=max — a
     * truncated transfer can never count as complete (Phonon voice-bin
     * gating precedent).
     */
    val nanoEdge: ModelSet = ModelSet(
        engine = EngineKind.NANO_EDGE,
        directory = AppFiles.nanoEdgeDir,
        files = buildList {
            add(Entry("text-side.onnx", "$nanoEdgeBaseURL/text-side.onnx", 110_000_000L))
            add(Entry("nano-decoder.onnx", "$nanoEdgeBaseURL/nano-decoder.onnx", 30_000_000L))
            // Kokoro's own tokenizer.json — the same file the Kokoro tiers
            // download into their directory; the nano set carries its own
            // copy so the sets install independently (Linux set parity).
            add(Entry("tokenizer.json", "$kokoroBaseURL/tokenizer.json", 3_000L))
            for (voice in VoiceCatalog.kokoroVoices) {
                add(Entry(
                    "voices/$voice.bin",
                    "$kokoroBaseURL/voices/$voice.bin",
                    522_240L,
                    maxBytes = 522_240L,
                ))
            }
        },
    )

    fun setFor(engine: EngineKind): ModelSet? = when (engine) {
        EngineKind.KOKORO -> kokoro
        EngineKind.KOKORO_SMALL -> kokoroSmall
        EngineKind.PHONON -> phonon
        EngineKind.SUPERTONIC -> supertonic
        EngineKind.NANO_EDGE -> nanoEdge
        EngineKind.SYSTEM -> null
    }

    /**
     * RapidOCR's model set — the OCR graphs behind the PDF/note readers,
     * ported file for file from speechnotes-linux's OCR ModelSet
     * (crates/sn-tts/src/manager.rs, engine "ocr").
     *
     * The English recogniser is the point of the set: PP-OCRv4's Chinese
     * graph reads a line of English welded into one run
     * ("Growthrateisnearlyequalinmales") because it has no English
     * word-spacing behaviour, so the English pages were read by
     * PP-OCRv5's own mobile recogniser, whose class list rides in the
     * official deployment config. The Chinese graph stays as the CJK
     * fallback — it carries its own class list in the graph's `character`
     * metadata.
     *
     * Not a speech engine: the set hangs off the Models page like every
     * other downloadable model, but it never appears in the speech picker.
     */
    val ocr: ModelSet = ModelSet(
        engine = null,
        directory = AppFiles.ocrDir,
        files = listOf(
            Entry(
                "ch_PP-OCRv4_det_infer.onnx",
                "https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx",
                4_000_000L,
            ),
            Entry(
                "ch_PP-OCRv4_rec_infer.onnx",
                "https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx",
                10_000_000L,
            ),
            Entry(
                "en_PP-OCRv5_mobile_rec_infer.onnx",
                "https://huggingface.co/PaddlePaddle/en_PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx",
                7_000_000L,
            ),
            Entry(
                "en_PP-OCRv5_mobile_rec_config.json",
                "https://huggingface.co/PaddlePaddle/en_PP-OCRv5_mobile_rec/resolve/main/config.json",
                9_000L,
            ),
        ),
    )

    fun isValid(engine: EngineKind): Boolean {
        val set = setFor(engine) ?: return false
        return isValid(set)
    }

    /** Whether every file of a set exists at min size. */
    fun isValid(set: ModelSet): Boolean = set.files.all { entry ->
        val file = File(set.directory, entry.name)
        file.isFile && file.length() >= entry.minBytes &&
            (entry.maxBytes == null || file.length() <= entry.maxBytes)
    }

    /**
     * Reclaims the superseded small-tier build (model_uint8.onnx, ~177 MB).
     * iOS removes stale quantized variants on launch; the quantized set's
     * validity window no longer accepts this file, so it is dead weight.
     */
    fun removeLegacySmallModel() {
        runCatching {
            val stale = File(AppFiles.kokoroDir, "model_uint8.onnx")
            if (stale.isFile) {
                val mb = stale.length() / 1_000_000
                if (stale.delete()) com.speechnotes.app.data.LogStore.info(
                    "ModelFiles: removed superseded uint8 Kokoro model ($mb MB)"
                )
            }
        }
    }
}