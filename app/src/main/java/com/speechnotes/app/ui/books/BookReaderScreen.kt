package com.speechnotes.app.ui.books

import android.media.MediaPlayer
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import com.speechnotes.app.speech.SpeechState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import coil3.compose.AsyncImage
import com.speechnotes.app.data.LogStore
import com.speechnotes.app.data.SpeechnotesViewModel
import com.speechnotes.app.ui.theme.Haptics
import com.speechnotes.app.logic.AppFiles
import com.speechnotes.app.model.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Scroll mode's bitmap cache cap — pages kept rendered around the window. */
private const val PDF_SCROLL_BITMAP_CAP = 8

/**
 * The book reading surfaces, one per format (mirrors the iOS BookWebView /
 * BookPDFReaderView / BookAudioReaderView trio):
 *
 *  - EPUB → epub.js in a WebView served through WebViewAssetLoader (assets +
 *    the stored original file under one https origin, so epub.js's fetch
 *    works), paginated flow with tap-zone/swipe page turns, TOC + theme +
 *    font controls, and "listen" starting AT the visible spot.
 *  - PDF → lazily rendered page bitmaps (PdfBox) with a jump slider, and
 *    "listen" starting at the visible page.
 *  - Audio → its own MediaPlayer player: chapter track, seek, resume —
 *    deliberately NOT routed through SpeechPlayer, same as the iOS app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookReaderScreen(vm: SpeechnotesViewModel, bookId: String, onBack: () -> Unit) {
    val books by vm.books.books.collectAsState()
    val book = books.firstOrNull { it.id == bookId } ?: run {
        // Deleted while open (or an unknown id) — just leave.
        androidx.compose.runtime.LaunchedEffect(bookId) { onBack() }
        return
    }

    // Every reader carries its own transport — the global mini-player must
    // not stack on top of it (miniPlayerSuppressed parity). Releasing on
    // dispose brings the bar (and the lock screen) back.
    DisposableEffect(bookId) {
        vm.miniPlayerSuppressed = true
        onDispose { vm.miniPlayerSuppressed = false }
    }

    // The PDF Contents sheet opens from the TITLE ROW (iOS BookPDFReaderView
    // toolbar parity — topBarTrailing "Contents" in both orientations), so
    // the flag lives above the format dispatch and the PDF reader owns the
    // sheet itself.
    val showPdfContents = remember(book.id) { mutableStateOf(false) }

    // The immersive chrome toggle, hoisted ABOVE the title row (Unit CHROME-1,
    // iOS immersiveBars parity): the readers' tap already hid the chapter bar
    // and bottom bar, but this TopAppBar sat outside that state and persisted
    // in both orientations — the title row now hides and reappears with the
    // rest of the chrome. The WebView readers flip it via "chromeTap"; the
    // PDF surface toggles it with its own tap gesture (iOS's onTapGesture).
    val chromeHidden = remember(book.id) { mutableStateOf(false) }

    Scaffold(
        topBar = {
            AnimatedVisibility(
                visible = !chromeHidden.value,
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                TopAppBar(
                    title = {
                        Column {
                            Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            book.author?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        // iOS carries the PDF's TOC in the navigation bar's
                        // trailing slot — the same row as the title — because the
                        // landscape bottom band is gone and portrait's chapter
                        // bar has no room to spare. The EPUB/audiobook surfaces
                        // keep their TOC in their own chrome (their iOS twins do
                        // the same).
                        if (book.format == Book.FORMAT_PDF) {
                            IconButton(onClick = { showPdfContents.value = true }) {
                                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Contents")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
                )
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                book.format == Book.FORMAT_EPUB -> {
                    com.speechnotes.app.ui.playback.KeepScreenOnSurface(
                        com.speechnotes.app.logic.ScreenAwakeSurface.EPUB_READER,
                    )
                    EpubReader(vm, book, chromeHidden)
                }
                book.format == Book.FORMAT_PDF -> {
                    com.speechnotes.app.ui.playback.KeepScreenOnSurface(
                        com.speechnotes.app.logic.ScreenAwakeSurface.PDF_READER,
                    )
                    PdfReader(vm, book, showPdfContents, chromeHidden)
                }
                // The headless doc formats' own reader — NOT the epub.js one
                // and NOT an EPUB conversion: the parsed BookDoc's chapters
                // are served as virtual pages over the /docs/ scheme.
                com.speechnotes.app.logic.DocFamily.isDocumentExtension(book.format) -> {
                    com.speechnotes.app.ui.playback.KeepScreenOnSurface(
                        com.speechnotes.app.logic.ScreenAwakeSurface.DOC_READER,
                    )
                    DocReader(vm, book, chromeHidden)
                }
                else -> {
                    com.speechnotes.app.ui.playback.KeepScreenOnSurface(
                        com.speechnotes.app.logic.ScreenAwakeSurface.AUDIOBOOK_READER,
                    )
                    AudioReader(vm, book, chromeHidden)
                }
            }
        }
    }
}

// MARK: - EPUB

internal class ReaderBridge(val onMessage: (String) -> Unit) {
    @JavascriptInterface
    fun post(json: String) = onMessage(json)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EpubReader(
    vm: SpeechnotesViewModel,
    book: Book,
    // Hoisted above the title row (Unit CHROME-1): the WebView's chromeTap
    // toggles the WHOLE reader chrome, title bar included.
    chromeHidden: androidx.compose.runtime.MutableState<Boolean>,
) {
    val context = LocalContext.current
    val appearance by vm.readerAppearance.collectAsState()
    var showToc by remember { mutableStateOf(false) }
    var showAppearance by remember { mutableStateOf(false) }
    // Landscape moves the transport to the trailing rail (iOS PlaybackRail):
    // the bottom bar keeps only reader chrome (contents/appearance/fonts).
    val landscape = com.speechnotes.app.ui.playback.isLandscape()
    val playProgress by vm.player.progress.collectAsState()
    val playRate by vm.player.rateMultiplier.collectAsState()
    val playState by vm.player.state.collectAsState()
    val nowPlayingBookId by vm.player.nowPlayingBookId.collectAsState()
    val narratingThis = nowPlayingBookId == book.id && playState.isActive
    // Unit RAL-1 (iOS BookReaderView readerSurface parity): while THIS book
    // speaks with read-along on, the book surface is covered by the native
    // read-along view — the exact spoken text with the sounding sentence
    // highlighted and kept centered. The WebView stays composed UNDERNEATH:
    // removing it from composition would destroy and reload the whole
    // rendition on exit (iOS deliberately keeps its WKWebView alive for the
    // same reason).
    val readAlongOn by vm.readAlongEnabledFlow.collectAsState()
    val activeSpeechText by vm.player.activeSpeechText.collectAsState()
    val readAlongRange by vm.player.readAlongRange.collectAsState()
    val showReadAlong = readAlongOn && narratingThis && activeSpeechText != null
    var showVoicePicker by remember { mutableStateOf(false) }
    // Fallback TOC (label + href) from epub.js, used only when the manifest
    // has no saved toc rows.
    var hrefToc by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var currentChapter by remember(book.id) { mutableStateOf(book.position - 1) }
    // Total spine items, reported by reader.js on relocation. Drives the
    // chapter-stepper's disabled ends and the progress label.
    var spineCount by remember(book.id) { mutableStateOf(book.spineCount ?: 0) }
    // epub.js fixes flow at rendition creation, so a flow switch rebuilds the
    // shell webview (iOS reloadToken parity). The veil covers the rebuild.
    var reloadToken by remember(book.id) { mutableStateOf(0) }
    var lastCfi by remember(book.id) { mutableStateOf(book.cfi) }
    // iOS bookBarMinimized parity: the portrait transport collapses to the
    // shared pill (MinimizedBookTransport), and the chapter bar goes with it
    // — its steppers ride the pill, so the chapter text gets the space back.
    val barMinimized = com.speechnotes.app.ui.playback.rememberBookBarMinimized(vm)

    // E1: reading-time tracking while THIS reader is on screen
    // (BookReaderView.swift's readingRecorder parity).
    DisposableEffect(book.id) {
        vm.readingRecorder.begin(book.id)
        onDispose { vm.readingRecorder.end() }
    }

    // Bridge messages are EVENTS, not state: a MutableStateFlow here DROPPED
    // any message equal to the previous one, so a second identical "chromeTap"
    // (tap again to restore the chrome) or a consecutive "pageTurn" never
    // reached the handler — the chrome would hide but never come back by
    // tapping. A Channel delivers every message (Unit CHROME-1 device round).
    val messageFlow = remember { kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED) }
    val webViewRef = remember { mutableStateOf<WebView?>(null) }
    // SELECTION-READFROM: the passage the reader selected in the page (the
    // JS probe reports it over the bridge). The action bar offers "Read
    // from here" while a selection is live.
    var readerSelection by remember { mutableStateOf<ReaderSelection?>(null) }
    LaunchedEffect(Unit) {
        // Reader.js messages are handled on a JS thread; hop through the channel.
        for (json in messageFlow) {
            val obj = runCatching { org.json.JSONObject(json) }.getOrNull() ?: continue
            when (obj.optString("type")) {
                "relocated" -> {
                    val index = obj.optInt("index", 0)
                    val fraction = obj.optDouble("fraction", 0.0)
                    val cfi: String? = obj.optString("cfi").takeIf { it != "null" && it.isNotBlank() }
                    val total = obj.optInt("total", 0)
                    // A selection belongs to the chapter it was made in.
                    if (index != currentChapter) readerSelection = null
                    currentChapter = index
                    if (total > 0) spineCount = total
                    // One relocation fresher than the manifest value — exactly
                    // what a flow-switch reload needs to land back in place.
                    if (cfi != null) lastCfi = cfi
                    vm.saveBookPosition(book.id, index + 1, fraction, cfi)
                }
                "toc" -> {
                    val items = ArrayList<Pair<String, String>>()
                    val arr = obj.optJSONArray("items") ?: continue
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val href = item.optString("href").takeIf { it.isNotBlank() } ?: continue
                        items.add(item.optString("label") to href)
                    }
                    hrefToc = items
                }
                "chromeTap" -> {
                    // iOS onChromeTap fires Haptics.tap() with the toggle;
                    // the native-side toggle was silent here.
                    Haptics.tap(context)
                    chromeHidden.value = !chromeHidden.value
                }
                "pageTurn" -> {
                    val fn = if (obj.optString("dir") == "prev") "readerPrev" else "readerNext"
                    webViewRef.value?.evaluateJavascript("window.$fn && window.$fn();", null)
                }
                "error" -> {
                    val message = obj.optString("message")
                    LogStore.error("EpubReader: ${message}")
                    vm.showToast("EPUB reader error — see Logs")
                }
                // SELECTION-READFROM: the reader selected a passage in the
                // page (the JS probe reports the passage, its block and the
                // passage's offset inside that block).
                "selection" -> {
                    val data = obj.optJSONObject("data") ?: continue
                    val selected = data.optString("selectedText")
                    if (selected.isBlank()) continue
                    readerSelection = ReaderSelection(
                        selectedText = selected,
                        blockText = data.optString("blockText"),
                        blockOffset = data.optInt("blockOffset"),
                    )
                }
                "selectionEnd" -> {
                    readerSelection = null
                }
            }
        }
    }

    // Live appearance push: one merged JSON command, debounced so a slider
    // drag doesn't fire a bridge call per step (iOS applyAppearanceDebounced).
    LaunchedEffect(appearance) {
        webViewRef.value?.let { view ->
            kotlinx.coroutines.delay(150)
            view.evaluateJavascript(appearance.jsCommand(), null)
        }
    }

    // A fresh webview (first open or flow-switch reload) resumes auto-scroll
    // when the persisted toggle says so — the JS loop never survives the
    // reload itself. Paginated flow has nothing to scroll.
    LaunchedEffect(reloadToken) {
        if (appearance.autoScroll && !appearance.flowIsPaginated) {
            webViewRef.value?.let { view ->
                kotlinx.coroutines.delay(400)
                view.evaluateJavascript(appearance.autoScrollCommand(), null)
            }
        }
    }

    Scaffold(
        // The outer reader Scaffold owns the status/navigation insets. The
        // inner EPUB chrome is nested inside that safe area, so applying the
        // defaults here added a second top and bottom system inset.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            AnimatedVisibility(
                visible = !chromeHidden.value && !barMinimized.value,
                enter = expandVertically(),
                exit = shrinkVertically(),
            ) {
                EpubChapterBar(
                    chapterIndex = currentChapter,
                    totalChapters = spineCount,
                    label = currentChapterLabel(book, currentChapter, spineCount),
                    onPrev = { goChapter(webViewRef, currentChapter - 1) },
                    onNext = { goChapter(webViewRef, currentChapter + 1) },
                )
            }
        },
        bottomBar = {
            Column {
                // SELECTION-READFROM: the app's own selection action bar.
                // Android cannot extend the WebView's own selection menu
                // (the hook is a hidden platform API), so the action rides
                // the reader's bottom chrome instead.
                AnimatedVisibility(
                    visible = readerSelection != null,
                    enter = expandVertically(),
                    exit = shrinkVertically(),
                ) {
                    val selection = readerSelection
                    if (selection != null) {
                        ReaderSelectionBar(
                            selection = selection,
                            onReadFromHere = {
                                readerSelection = null
                                Haptics.tap(context)
                                vm.narrateFromSelection(
                                    book = book,
                                    chapterIndex = currentChapter,
                                    selectedText = selection.selectedText,
                                    blockText = selection.blockText,
                                    blockOffset = selection.blockOffset,
                                )
                            },
                            onCopy = { copySelectionToClipboard(context, selection.selectedText) },
                        )
                    }
                }
                AnimatedVisibility(
                    visible = !chromeHidden.value,
                    enter = expandVertically(),
                    exit = shrinkVertically(),
                ) {
                if (barMinimized.value) {
                    // The collapsed transport (iOS MinimizedBookTransport):
                    // play, the chapter steppers the hidden chapter bar
                    // carried, the progress readout and the expand chevron.
                    com.speechnotes.app.ui.playback.MinimizedPlaybackPill(
                        isPlaying = narratingThis && playState == SpeechState.SPEAKING,
                        isGenerating = narratingThis && playState == SpeechState.GENERATING,
                        isPlayEnabled = true,
                        progressText = compactProgressLabel(playProgress, narratingThis && playState == SpeechState.GENERATING),
                        onTogglePlay = {
                            if (narratingThis) vm.player.toggle()
                            else vm.toggleBookChapter(book, currentChapter, fraction = book.positionFraction)
                        },
                        onExpand = { com.speechnotes.app.ui.playback.setBookBarMinimized(vm, false) },
                        onStepBack = { goChapter(webViewRef, currentChapter - 1) },
                        onStepForward = { goChapter(webViewRef, currentChapter + 1) },
                        stepBackEnabled = currentChapter > 0,
                        stepForwardEnabled = spineCount <= 0 || currentChapter < spineCount - 1,
                    )
                } else {
                    EpubReaderBottomBar(
                        vm = vm,
                        book = book,
                        currentChapter = currentChapter,
                        playControlsVisible = !landscape,
                        onMinimize = { com.speechnotes.app.ui.playback.setBookBarMinimized(vm, true) },
                        onShowToc = { showToc = true },
                        onShowAppearance = { showAppearance = true },
                        onFontDown = { vm.setReaderFontSize((appearance.fontSize - 10).coerceAtLeast(70)) },
                        onFontUp = { vm.setReaderFontSize((appearance.fontSize + 10).coerceAtMost(200)) },
                    )
                }
                }
            }
        },
    ) { padding ->
        Row(Modifier.padding(padding).fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            // Keyed on the flow token: a flow switch drops the old WebView and
            // builds a fresh one whose URL carries the new flow, exactly like
            // iOS's .id(reloadToken) on BookWebView.
            key(reloadToken) {
                AndroidView(
                    factory = { ctx ->
                    val assetLoader = WebViewAssetLoader.Builder()
                        .setDomain("appassets.androidplatform.net")
                        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx))
                        .addPathHandler("/books/", WebViewAssetLoader.InternalStoragePathHandler(ctx, AppFiles.booksDir))
                        .build()
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: android.webkit.WebResourceRequest,
                            ) = assetLoader.shouldInterceptRequest(request.url)

                            override fun onPageFinished(view: WebView, url: String) {
                                // Theme must follow the app; reader.js applies the
                                // query param at load, this keeps it in sync.
                                view.evaluateJavascript(
                                    "window.readerTheme && window.readerTheme('${appearance.theme}');",
                                    null,
                                )
                            }
                        }
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage): Boolean {
                                // The reader's JS errors must land somewhere reachable —
                                // a blank reader with nothing in Logs was undebuggable.
                                LogStore.info(
                                    "EpubReader JS ${consoleMessage?.messageLevel()}: ${consoleMessage?.message()} " +
                                        "(${consoleMessage?.sourceId()}:${consoleMessage?.lineNumber()})"
                                )
                                return true
                            }
                        }
                        addJavascriptInterface(ReaderBridge { json -> messageFlow.trySend(json) }, "AndroidReaderBridge")
                        webViewRef.value = this
                        val chapterParam = (book.position - 1).coerceAtLeast(0)
                        // lastCfi, not book.cfi: one relocation fresher, so a
                        // flow switch lands back where the reader was.
                        val cfiSource = lastCfi ?: book.cfi
                        val cfiParam = cfiSource?.let { "&cfi=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""
                        val extension = AppFiles.bookDirectory(book.id).listFiles()
                            ?.firstOrNull { it.name.startsWith("original.") }?.name?.removePrefix("original.") ?: "epub"
                        val query = appearance.queryItems().entries.joinToString("&") { (k, v) ->
                            "$k=" + java.net.URLEncoder.encode(v, "UTF-8")
                        }
                        loadUrl(
                            "https://appassets.androidplatform.net/assets/index-android.html" +
                                "?bookPath=/books/${book.id}/original.$extension&chapter=$chapterParam&$query$cfiParam"
                        )
                    }
                },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (showReadAlong) {
                com.speechnotes.app.ui.readalong.ReadAlongScreen(
                    vm = vm,
                    text = activeSpeechText ?: "",
                    range = readAlongRange,
                    onExit = { vm.readAlongEnabled = false },
                )
            }
        }
        if (landscape) {
            com.speechnotes.app.ui.playback.PlaybackRail(
                vm = vm,
                progress = playProgress,
                isGenerating = playState == SpeechState.GENERATING,
                isSpeaking = playState == SpeechState.SPEAKING,
                isPlayEnabled = true,
                onTogglePlay = {
                    if (narratingThis) vm.player.toggle()
                    else vm.toggleBookChapter(book, currentChapter, fraction = book.positionFraction)
                },
                onStop = if (narratingThis && playState != SpeechState.GENERATING) {
                    { vm.player.stop() }
                } else null,
                voiceLabel = vm.player.currentVoiceDescription,
                onChangeVoice = { showVoicePicker = true },
                stepLabel = "Ch ${currentChapter + 1}${if (spineCount > 0) "/$spineCount" else ""}",
                onStepBack = { goChapter(webViewRef, currentChapter - 1) },
                onStepForward = { goChapter(webViewRef, currentChapter + 1) },
                stepBackEnabled = currentChapter > 0,
                stepForwardEnabled = spineCount <= 0 || currentChapter < spineCount - 1,
                rate = playRate,
                onRateChange = { vm.player.setRateMultiplier(it) },
            )
        }
        }

        if (showToc) {
            ModalBottomSheet(onDismissRequest = { showToc = false }) {
                Text(
                    "Contents",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                // The manifest's toc rows (label + SPINE index, resolved at
                // import) are the source of truth. The epub.js nav list is a
                // fallback for books whose manifest predates the toc field.
                LazyColumn(Modifier.padding(bottom = 24.dp)) {
                    if (book.toc.isNotEmpty()) {
                        itemsIndexed(book.toc, key = { i, _ -> "m$i" }) { _, entry ->
                            ListItem(
                                headlineContent = { Text(entry.label) },
                                modifier = Modifier.clickable {
                                    showToc = false
                                    currentChapter = entry.chapterIndex
                                    vm.saveBookPosition(book.id, entry.chapterIndex + 1, 0.0, null)
                                    // An anchored TOC row jumps by its own href —
                                    // epub.js's display(href) resolves spine AND
                                    // anchor, which the chapter-index jump could
                                    // never reach (the fragment was the one thing
                                    // the spine match had to strip). Plain rows
                                    // keep the chapter-index jump.
                                    if (entry.href != null) {
                                        // URLEncoder is FORM encoding — a space
                                        // becomes '+' and the href misses its
                                        // file; decode-safe percent form instead.
                                        val encoded = java.net.URLEncoder
                                            .encode(entry.href, "UTF-8")
                                            .replace("+", "%20")
                                        webViewRef.value?.evaluateJavascript(
                                            "window.readerGoToHref && window.readerGoToHref(\"$encoded\");", null,
                                        )
                                    } else {
                                        webViewRef.value?.evaluateJavascript(
                                            "window.readerGoChapter && window.readerGoChapter(${entry.chapterIndex});", null,
                                        )
                                    }
                                    // R3 (iOS 583acdb): a Contents jump during
                                    // read-along MOVES the speech.
                                    if (vm.isBookNarrating(book)) {
                                        vm.narrateFromSpot(book, entry.chapterIndex)
                                    }
                                },
                            )
                        }
                    } else {
                        itemsIndexed(hrefToc, key = { i, _ -> "h$i" }) { _, (label, href) ->
                            ListItem(
                                headlineContent = { Text(label) },
                                modifier = Modifier.clickable {
                                    showToc = false
                                    // URLEncoder is FORM encoding — a space
                                    // becomes '+' and epub.js misses the file.
                                    val encoded = java.net.URLEncoder
                                        .encode(href, "UTF-8")
                                        .replace("+", "%20")
                                    webViewRef.value?.evaluateJavascript(
                                        "window.readerGoToHref && window.readerGoToHref(\"$encoded\");", null,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showAppearance) {
            ReaderAppearanceSheet(
                appearance = appearance,
                onDismiss = { showAppearance = false },
                onTheme = { jsTheme ->
                    // The shelf's segmented control writes readerTheme; keep
                    // both paths writing the same value.
                    vm.setReaderTheme(
                        when (jsTheme) {
                            "sepia" -> com.speechnotes.app.ui.theme.ReaderTheme.SEPIA
                            "dark" -> com.speechnotes.app.ui.theme.ReaderTheme.DARK
                            "trueBlack" -> com.speechnotes.app.ui.theme.ReaderTheme.TRUE_BLACK
                            else -> com.speechnotes.app.ui.theme.ReaderTheme.WHITE
                        }
                    )
                },
                onFontSize = { vm.setReaderFontSize(it) },
                onFlow = { flow ->
                    val changed = flow != appearance.flow
                    vm.setReaderFlow(flow)
                    if (changed) reloadToken++
                },
                onFont = { vm.setReaderFont(it) },
                onLineHeight = { vm.setReaderLineHeight(it) },
                onParaSpacing = { vm.setReaderParaSpacing(it) },
                onLetterSpacing = { vm.setReaderLetterSpacing(it) },
                onMargin = { vm.setReaderMargin(it) },
                onRespectStyles = { vm.setReaderRespectStyles(it) },
                onAutoScroll = { vm.setReaderAutoScroll(it) },
                onAutoScrollSpeed = { vm.setReaderAutoScrollSpeed(it) },
                onTapTurn = { vm.setReaderTapTurn(it) },
                onSwipeTurn = { vm.setReaderSwipeTurn(it) },
                onTapInverted = { vm.setReaderTapInverted(it) },
            )
        }

        // The landscape rail's voice chip (the PDF reader had the sheet; the
        // EPUB reader had the state but no sheet — the chip opened nothing).
        if (showVoicePicker) {
            com.speechnotes.app.ui.voice.VoicePickerSheet(vm = vm, onDismiss = { showVoicePicker = false })
        }
    }
}

internal fun goChapter(webViewRef: androidx.compose.runtime.MutableState<WebView?>, index: Int) {
    webViewRef.value?.evaluateJavascript(
        "window.readerGoChapter && window.readerGoChapter($index);", null,
    )
}

/** "Chapter 3 of 41 · 12%", iOS chapterBar parity. */
internal fun currentChapterLabel(book: Book, index: Int, total: Int): String {
    val label = book.toc.firstOrNull { it.chapterIndex == index }?.label
        ?: book.chapters.getOrNull(index)?.label
    return when {
        total > 0 && label != null -> "$label · ${index + 1}/$total"
        total > 0 -> "Chapter ${index + 1} of $total"
        label != null -> label
        else -> "Chapter ${index + 1}"
    }
}

/**
 * Chapter stepper above the reader (iOS chapterBar). epub.js crosses spine
 * boundaries on its own in paginated flow, but the explicit arrows are how
 * iOS navigates and they read at a glance.
 */
@Composable
internal fun EpubChapterBar(
    chapterIndex: Int,
    totalChapters: Int,
    label: String,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrev, enabled = chapterIndex > 0) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous chapter")
            }
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onNext,
                enabled = totalChapters <= 0 || chapterIndex < totalChapters - 1,
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next chapter")
            }
        }
    }
}

/**
 * The collapsed pill's readout — the bare percentage, iOS
 * `BookPlayerBar.compactProgressLabel` parity. "Preparing…" while the
 * engine renders, "Paused" when a session exists but nothing is sounding.
 */
internal fun compactProgressLabel(progress: Double?, isGenerating: Boolean): String = when {
    isGenerating -> "Preparing…"
    progress != null -> "${(progress * 100).toInt()}%"
    else -> "Paused"
}

/**
 * The reader's transport row. The listen button mirrors the SpeechPlayer
 * state for THIS book — pause/resume/stop while narrating, play otherwise —
 * instead of a static Play icon that silently re-narrated the chapter.
 */
@Composable
internal fun EpubReaderBottomBar(
    vm: SpeechnotesViewModel,
    book: Book,
    currentChapter: Int,
    playControlsVisible: Boolean,
    onMinimize: () -> Unit,
    onShowToc: () -> Unit,
    onShowAppearance: () -> Unit,
    onFontDown: () -> Unit,
    onFontUp: () -> Unit,
) {
    val playState by vm.player.state.collectAsState()
    // Compose-visible narration state: both flows are collected here, so the
    // icon flips the moment the engine starts — the old isBookNarrating()
    // call read the StateFlows OUTSIDE composition and the button froze on
    // PlayArrow (the "play/pause doesn't change" report).
    val nowPlayingBookId by vm.player.nowPlayingBookId.collectAsState()
    val narratingThis = nowPlayingBookId == book.id && playState.isActive

    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 40dp targets: seven controls (contents, appearance, A-, A+,
            // play, stop, minimise) at the stock 48dp overflowed a 360dp
            // screen once the Stop button joined during narration and pushed
            // the minimise chevron off the right edge.
            IconButton(onClick = onShowToc, modifier = Modifier.size(40.dp)) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Contents", modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onShowAppearance, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.FormatSize, contentDescription = "Appearance", modifier = Modifier.size(20.dp))
            }
            IconButton(onClick = onFontDown, modifier = Modifier.size(40.dp)) {
                Text("A-", style = MaterialTheme.typography.titleSmall)
            }
            IconButton(onClick = onFontUp, modifier = Modifier.size(40.dp)) {
                Text("A+", style = MaterialTheme.typography.titleSmall)
            }
            if (playControlsVisible) {
            FilledIconButton(onClick = {
                if (narratingThis) vm.player.toggle()
                else vm.toggleBookChapter(book, currentChapter, fraction = book.positionFraction)
            }, modifier = Modifier.size(40.dp)) {
                Icon(
                    when {
                        narratingThis && playState == SpeechState.SPEAKING -> Icons.Default.Pause
                        narratingThis -> Icons.Default.Stop
                        else -> Icons.Default.PlayArrow
                    },
                    contentDescription = when {
                        narratingThis && playState == SpeechState.SPEAKING -> "Pause narration"
                        narratingThis -> "Cancel narration"
                        else -> "Listen from here"
                    },
                    modifier = Modifier.size(20.dp),
                )
            }
            if (narratingThis && playState != SpeechState.GENERATING) {
                IconButton(onClick = { vm.player.stop() }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop narration", modifier = Modifier.size(20.dp))
                }
            }
            // Collapse the transport to the slim pill — iOS
            // BookPlayerBar's chevron.down (bookBarMinimized).
            IconButton(onClick = onMinimize, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    contentDescription = "Minimize playback controls",
                    modifier = Modifier.size(20.dp),
                )
            }
            }
        }
    }
}

/**
 * The reader's appearance sheet — the whole iOS appearanceForm: theme (incl.
 * True Black), page view (scroll/pages), page-turn switches, typography
 * (font, size, line height, paragraph/letter spacing, respect book styling)
 * and margins. Every row writes straight through the ViewModel; the sheet
 * itself only reads the shared state, so there is no local copy to sync.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun ReaderAppearanceSheet(
    appearance: com.speechnotes.app.model.ReaderAppearance,
    /** The doc reader is scrolled-only: the Page-view switch and the
     *  paginated page-turn rows do not apply there. */
    showPagination: Boolean = true,
    onDismiss: () -> Unit,
    onTheme: (String) -> Unit,
    onFontSize: (Int) -> Unit,
    onFlow: (String) -> Unit,
    onFont: (String) -> Unit,
    onLineHeight: (Double) -> Unit,
    onParaSpacing: (Double) -> Unit,
    onLetterSpacing: (Double) -> Unit,
    onMargin: (Int) -> Unit,
    onRespectStyles: (Boolean) -> Unit,
    onAutoScroll: (Boolean) -> Unit,
    onAutoScrollSpeed: (Double) -> Unit,
    onTapTurn: (Boolean) -> Unit,
    onSwipeTurn: (Boolean) -> Unit,
    onTapInverted: (Boolean) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Appearance", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))

            Text("Theme", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Light" to "light", "Sepia" to "sepia", "Dark" to "dark", "True Black" to "trueBlack")
                    .forEachIndexed { index, (label, key) ->
                        SegmentedButton(
                            selected = appearance.theme == key,
                            onClick = { onTheme(key) },
                            shape = SegmentedButtonDefaults.itemShape(index, 4),
                            label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
            }

            Spacer(Modifier.height(16.dp))
            if (showPagination) {
                Text("Page view", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !appearance.flowIsPaginated,
                        onClick = { onFlow("scrolled") },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        label = { Text("Scroll") },
                    )
                    SegmentedButton(
                        selected = appearance.flowIsPaginated,
                        onClick = { onFlow("paginated") },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        label = { Text("Pages") },
                    )
                }
                Spacer(Modifier.height(8.dp))
            } else {
                Text("Page view", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Scroll — these books read in one continuous page.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
            }
            SwitchRow(
                label = "Auto-scroll",
                checked = appearance.autoScroll,
                enabled = showPagination && !appearance.flowIsPaginated || !showPagination,
                onChange = onAutoScroll,
            )
            if (appearance.autoScroll && (!showPagination || !appearance.flowIsPaginated)) {
                SliderRow(
                    label = "Speed · ${appearance.autoScrollSpeed.toInt()} px/s",
                    value = appearance.autoScrollSpeed.toFloat(),
                    range = 10f..200f,
                    steps = 37,
                    onChange = { onAutoScrollSpeed(it.toDouble()) },
                )
            }
            Text(
                when {
                    !showPagination ->
                        "Auto-scroll turns the pages for you and advances to the next chapter at the bottom."
                    appearance.flowIsPaginated -> "Auto-scroll works in Scroll mode."
                    else ->
                        "Auto-scroll turns the pages for you and advances to the next chapter at the bottom."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (showPagination) {
                Spacer(Modifier.height(16.dp))
                Text("Page turning", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                SwitchRow(
                    label = "Tap page edges to turn",
                    checked = appearance.tapTurn,
                    enabled = appearance.flowIsPaginated,
                    onChange = onTapTurn,
                )
                if (appearance.tapTurn && appearance.flowIsPaginated) {
                    SwitchRow(
                        label = "Swap left and right",
                        checked = appearance.tapInverted,
                        enabled = true,
                        onChange = onTapInverted,
                    )
                }
                SwitchRow(
                    label = "Swipe to turn",
                    checked = appearance.swipeTurn,
                    enabled = appearance.flowIsPaginated,
                    onChange = onSwipeTurn,
                )
                Text(
                    if (appearance.flowIsPaginated) {
                        "Tap the left or right third of the page to turn it; the middle toggles the bars. Scroll mode turns pages by swiping."
                    } else {
                        "Tap zones and page-turn swipes apply in Pages mode."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(16.dp))
            Text("Typography", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text("Font", style = MaterialTheme.typography.labelMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Book" to "book", "Serif" to "serif", "Sans" to "sans", "Mono" to "mono")
                    .forEachIndexed { index, (label, key) ->
                        SegmentedButton(
                            selected = appearance.font == key,
                            onClick = { onFont(key) },
                            shape = SegmentedButtonDefaults.itemShape(index, 4),
                            label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
            }
            SliderRow(
                label = "Text size · ${appearance.fontSize}%",
                value = appearance.fontSize.toFloat(),
                range = 70f..200f,
                steps = 12,
                onChange = { onFontSize(it.toInt()) },
            )
            SliderRow(
                label = "Line height · ${"%.1f".format(appearance.lineHeight)}×",
                value = appearance.lineHeight.toFloat(),
                range = 1.2f..2.4f,
                steps = 11,
                onChange = { onLineHeight(it.toDouble()) },
            )
            SliderRow(
                label = "Paragraph spacing · ${"%.1f".format(appearance.paraSpacing)} em",
                value = appearance.paraSpacing.toFloat(),
                range = 0f..2f,
                steps = 19,
                onChange = { onParaSpacing(it.toDouble()) },
            )
            SliderRow(
                label = "Letter spacing · ${"%.1f".format(appearance.letterSpacing)} pt",
                value = appearance.letterSpacing.toFloat(),
                range = 0f..3f,
                steps = 5,
                onChange = { onLetterSpacing(it.toDouble()) },
            )
            SwitchRow(
                label = "Respect book styling",
                checked = appearance.respectStyles,
                enabled = true,
                onChange = onRespectStyles,
            )
            Text(
                if (appearance.respectStyles) {
                    "The publisher's own fonts and spacing are kept; only colors apply."
                } else {
                    "Applies to the book pages."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(16.dp))
            Text("Margins", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            SliderRow(
                label = "Page margin · ${appearance.margin} px",
                value = appearance.margin.toFloat(),
                range = 0f..48f,
                steps = 11,
                enabled = !appearance.flowIsPaginated,
                onChange = { onMargin(it.toInt()) },
            )
            Text(
                if (appearance.flowIsPaginated) "Margins follow the book in Pages mode." else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
internal fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            enabled = enabled,
        )
    }
}

// MARK: - PDF

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun PdfReader(
    vm: SpeechnotesViewModel,
    book: Book,
    // Hoisted into the reader wrapper: the Contents sheet opens from the
    // title row's action (iOS toolbar parity), which lives above this screen.
    showOutline: androidx.compose.runtime.MutableState<Boolean>,
    // Hoisted above the title row (Unit CHROME-1): a tap on the page surface
    // toggles the whole reader chrome — title bar included (iOS
    // BookPDFReaderView's immersiveBars.pdf onTapGesture parity).
    chromeHidden: androidx.compose.runtime.MutableState<Boolean>,
) {
    val context = LocalContext.current
    var pageCount by remember(book.id) { mutableStateOf(0) }
    var pageIndex by remember(book.id) { mutableStateOf((book.position - 1).coerceAtLeast(0)) }
    val playState by vm.player.state.collectAsState()
    val nowPlayingBookId by vm.player.nowPlayingBookId.collectAsState()
    val narratingThis = nowPlayingBookId == book.id && playState.isActive
    // Unit RAL-1 (iOS BookPDFReaderView's ReadAlongView swap parity): the
    // native read-along view covers the page while THIS book speaks with
    // read-along on. Same WebView-preservation reasoning as the EPUB reader.
    val readAlongOn by vm.readAlongEnabledFlow.collectAsState()
    val activeSpeechText by vm.player.activeSpeechText.collectAsState()
    val readAlongRange by vm.player.readAlongRange.collectAsState()
    val showReadAlong = readAlongOn && narratingThis && activeSpeechText != null
    // Landscape is the iOS round-6 layout: the bottom band is GONE — it
    // covered the page it named — and the trailing rail is the one place
    // playback and page stepping live (the rail's own
    // landscapeRailMinimized collapse is the landscape minimizer; the
    // portrait pill/bookBarMinimized never applies here on iOS either).
    val landscape = com.speechnotes.app.ui.playback.isLandscape()
    val playProgress by vm.player.progress.collectAsState()
    val playRate by vm.player.rateMultiplier.collectAsState()
    // The recognition run's progress — the reader shows where it is and
    // offers a Stop, because a book of scans is minutes of work.
    val ocrProgress by vm.bookOcrProgress.collectAsState()
    var showVoicePickerPdf by remember { mutableStateOf(false) }
    // iOS bookBarMinimized parity: the portrait page/transport bar collapses
    // to the shared pill and the page gets the space back.
    val barMinimized = com.speechnotes.app.ui.playback.rememberBookBarMinimized(vm)
    val bitmaps = remember(book.id) { mutableStateMapOf<Int, android.graphics.Bitmap>() }
    // PDDocument.load OFF the main thread (P0-5): parsing a large or scanned
    // PDF can take seconds — this used to run inside remember{} synchronously,
    // freezing the whole app the moment the reader opened. The render area
    // shows its spinner until the first bitmap lands.
    var pdf by remember(book.id) {
        mutableStateOf<com.tom_roush.pdfbox.pdmodel.PDDocument?>(null)
    }

    LaunchedEffect(book.id) {
        val doc = withContext(Dispatchers.IO) {
            runCatching {
                val file = AppFiles.bookDirectory(book.id).listFiles()?.firstOrNull { it.name.startsWith("original.") }
                file?.let { com.tom_roush.pdfbox.pdmodel.PDDocument.load(it) }
            }.getOrNull()
        }
        pdf = doc
    }

    DisposableEffect(book.id) {
        onDispose { runCatching { pdf?.close() } }
    }

    LaunchedEffect(pdf) {
        val doc = pdf ?: return@LaunchedEffect
        pageCount = withContext(Dispatchers.IO) { doc.numberOfPages }
    }

    // Scroll mode (user request 2026-11-15). iOS's PDFView is ALWAYS
    // singlePageContinuous — continuous scroll is its only reading mode — so
    // scroll is the DEFAULT here too, and the switch restores the old
    // one-page-at-a-time reader (the only one that carries pinch-zoom, which
    // a LazyColumn of pages cannot host). Global pref "pdfScrollMode"
    // (Android-only key: iOS has no toggle, so there is nothing to share).
    val scrollMode = remember {
        mutableStateOf(
            vm.context.getSharedPreferences("speechnotes", android.content.Context.MODE_PRIVATE)
                .getBoolean("pdfScrollMode", true)
        )
    }
    fun setScrollMode(on: Boolean) {
        scrollMode.value = on
        vm.context.getSharedPreferences("speechnotes", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("pdfScrollMode", on).apply()
    }

    // Scroll-mode plumbing: the list state, the surface width the width-fit
    // render scale derives from, and a one-shot jump channel. The slider,
    // steppers and Contents all land in jumpRequest so a jump scrolls the
    // column; the scroll TRACKER below writes pageIndex without a jump —
    // otherwise the reader would chase its own tail.
    val listState = rememberLazyListState()
    var surfaceWidthPx by remember { mutableStateOf(0) }
    var jumpRequest by remember { mutableStateOf<Int?>(null) }

    fun stepPage(delta: Int) {
        val target = (pageIndex + delta).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        if (target != pageIndex) {
            pageIndex = target
            jumpRequest = target
        }
    }

    fun scrollToPage(page: Int) {
        val target = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        pageIndex = target
        jumpRequest = target
    }

    // Render the visible page (plus one ahead) off the main thread —
    // SINGLE-PAGE MODE ONLY: in scroll mode the window renderer below owns
    // the bitmap cache (two writers with different scales would fight, and
    // position saving there happens in the scroll tracker).
    LaunchedEffect(pageIndex, pageCount, scrollMode) {
        if (scrollMode.value) return@LaunchedEffect
        val doc = pdf ?: return@LaunchedEffect
        for (page in listOf(pageIndex, pageIndex + 1)) {
            if (page !in bitmaps && page in 0 until pageCount) {
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching {
                        val w = context.resources.displayMetrics.widthPixels
                        val scale = (w / 612f).coerceIn(1f, 2.2f)
                        com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImage(page, scale)
                    }.getOrNull()
                }
                if (bitmap != null) {
                    if (bitmaps.size > 6) {
                        bitmaps.keys.firstOrNull { it < page - 1 }?.let { stale ->
                            bitmaps.remove(stale)?.recycle()
                        }
                    }
                    bitmaps[page] = bitmap
                }
            }
        }
        vm.saveBookPosition(book.id, pageIndex + 1, 0.0, null)
    }

    // Scroll mode — three coroutines, all no-ops unless scrollMode:
    // (1) INITIAL POSITION: when the page count lands (or the mode switches
    //     on), open the column at the saved/current page.
    // (2) the WIDTH-FIT WINDOW RENDERER: pages around the visible window,
    //     rendered off main at the surface width, LRU-capped — the cap is
    //     what keeps a 400-page scan from allocating its whole page tree as
    //     bitmaps.
    // (3) the PAGE TRACKER: the page whose bounds cross the viewport center
    //     is the reader's pageIndex — the rail stepper label, the portrait
    //     slider and the narration start all follow the scroll, and the
    //     position persists as it moves (iOS PDFViewPageChanged parity).
    LaunchedEffect(scrollMode, pageCount) {
        if (!scrollMode.value || pageCount <= 0) return@LaunchedEffect
        listState.scrollToItem(pageIndex.coerceIn(0, pageCount - 1))
    }
    LaunchedEffect(pdf, scrollMode, surfaceWidthPx) {
        if (!scrollMode.value) return@LaunchedEffect
        val doc = pdf ?: return@LaunchedEffect
        snapshotFlow {
            val items = listState.layoutInfo.visibleItemsInfo
            (items.firstOrNull()?.index ?: 0) to (items.lastOrNull()?.index ?: 0)
        }.collectLatest { (first, last) ->
            for (page in (first - 1)..(last + 1)) {
                if (page < 0 || page >= pageCount || bitmaps.containsKey(page)) continue
                val scale = (surfaceWidthPx / 612f).coerceIn(1f, 2.2f)
                val bitmap = withContext(Dispatchers.IO) {
                    runCatching {
                        com.tom_roush.pdfbox.rendering.PDFRenderer(doc).renderImage(page, scale)
                    }.getOrNull()
                } ?: continue
                bitmaps[page] = bitmap
                // Evict the farthest-from-window pages first; recycling a
                // page still in the window would hit a composed Image.
                while (bitmaps.size > PDF_SCROLL_BITMAP_CAP) {
                    val pivot = (first + last) / 2
                    val victim = bitmaps.keys
                        .filter { it < first - 2 || it > last + 2 }
                        .maxByOrNull { kotlin.math.abs(it - pivot) }
                        ?: break
                    bitmaps.remove(victim)?.recycle()
                }
            }
        }
    }
    LaunchedEffect(scrollMode, pageCount) {
        if (!scrollMode.value || pageCount <= 0) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val items = info.visibleItemsInfo
            if (items.isEmpty()) -1
            else {
                val center = info.viewportStartOffset + info.viewportSize.height / 2
                items.firstOrNull { center >= it.offset && center < it.offset + it.size }?.index
                    ?: items.first().index
            }
        }.collect { page ->
            if (page >= 0 && page < pageCount && page != pageIndex) {
                pageIndex = page
                vm.saveBookPosition(book.id, page + 1, 0.0, null)
            }
        }
    }
    // One-shot jumps (slider drags, steppers, Contents rows): land the
    // column on the requested page. Instant, not animated — iOS PDFKit's
    // go(to:) is instant too, and a slider drag re-fires this per tick.
    LaunchedEffect(jumpRequest) {
        val target = jumpRequest ?: return@LaunchedEffect
        if (scrollMode.value && pageCount > 0) {
            listState.scrollToItem(target.coerceIn(0, pageCount - 1))
        }
        jumpRequest = null
    }

    // Outline navigation (iOS BookPDFReaderView parity): the PDF's outline
    // tree with DEPTH (C4: collapsible subtrees), current entry highlighted,
    // scroll-to-current, chapters fallback for outline-less documents. The
    // open flag (`showOutline`) is hoisted — the title row's action opens it.

    // E1: reading-time tracking while the PDF reader is on screen.
    DisposableEffect(book.id) {
        vm.readingRecorder.begin(book.id)
        onDispose { vm.readingRecorder.end() }
    }
    val outlineRows = remember(book.id, pdf) {
        val doc = pdf ?: return@remember emptyList<Triple<String, Int, Int>>()
        runCatching {
            // (label, page, depth) — depth drives the indent and the fold.
            val result = ArrayList<Triple<String, Int, Int>>()
            fun walk(node: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode?, depth: Int) {
                var current = node?.firstChild
                while (current != null) {
                    if (current is com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem) {
                        val title = current.title ?: "Untitled"
                        val dest = runCatching { current.destination }.getOrNull()
                        val page = (dest as? com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination)?.findPageNumber()
                        if (page != null && page >= 0) result.add(Triple(title, page, depth))
                        walk(current, depth + 1)
                    } else {
                        walk(current, depth)
                    }
                    current = current.nextSibling
                }
            }
            walk(doc.documentCatalog.documentOutline, 0)
            if (result.isEmpty()) {
                // Fallback: the resolved chapters, navigated by start page.
                book.chapters.forEach { chapter ->
                    result.add(Triple(chapter.label, chapter.startPage, 0))
                }
            }
            result
        }.getOrDefault(emptyList())
    }
    val currentOutlineId = outlineRows.indexOfLast { it.second <= pageIndex }

    // C3: pinch-zoom + pan around the page bitmap (iOS fit-width parity):
    // transformable scale/offset clamped 1×–4×, double-tap resets.
    var zoom by remember(book.id) { mutableStateOf(1f) }
    var zoomOffset by remember(book.id) { mutableStateOf(Offset.Zero) }

    // C4: collapsible subtrees — collapsed set holds indices whose CHILDREN
    // are hidden; a row is hidden when any ANCESTOR index is collapsed.
    val collapsedOutlineRows = remember(book.id) { androidx.compose.runtime.mutableStateMapOf<Int, Boolean>() }
    val visibleOutlineRows = if (collapsedOutlineRows.isEmpty()) outlineRows.withIndex().toList()
    else outlineRows.withIndex().filter { (index, _) ->
        var hidden = false
        for (a in 0 until index) {
            if (collapsedOutlineRows.containsKey(a) &&
                outlineRows[a].third < outlineRows[index].third
            ) {
                // a is an ancestor candidate: hidden if every row between a
                // and index is at least as deep as a's child depth.
                var allDeeper = true
                for (m in a + 1..index) {
                    if (outlineRows[m].third <= outlineRows[a].third) {
                        allDeeper = false
                        break
                    }
                }
                if (allDeeper) {
                    hidden = true
                    break
                }
            }
        }
        !hidden
    }

    // The page surface — ONE identity shared by both orientation branches
    // (iOS's single readerSurface). In scroll mode a LazyColumn of width-fit
    // pages — the iOS PDFView singlePageContinuous twin (BookPDFReaderView
    // pins .singlePageContinuous); otherwise the pinch-zoom/pan single page,
    // or the loading spinner until the first bitmap lands.
    val pdfSurface: @Composable () -> Unit = {
        // The chrome toggle (Unit CHROME-1): a plain tap hides/restores the
        // reader chrome. Drags still scroll (the tap detector only fires on
        // an un-consumed up), pinch-zoom lives on the image itself below.
        fun toggleChrome() {
            Haptics.tap(context)
            chromeHidden.value = !chromeHidden.value
        }
        if (scrollMode.value && pageCount > 0) {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { surfaceWidthPx = it.width }
                    .pointerInput(book.id) { detectTapGestures { toggleChrome() } },
            ) {
                items(count = pageCount, key = { it }) { index ->
                    val bmp = bitmaps[index]
                    if (bmp != null) {
                        androidx.compose.foundation.Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Page ${index + 1}",
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        // Placeholder at the common page aspect until the
                        // render lands — every item reserves its height up
                        // front so the scroll position never jumps as
                        // bitmaps arrive.
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(612f / 792f)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "${index + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        } else {
            val transformState = androidx.compose.foundation.gestures.TransformableState { zoomChange, panChange, _ ->
                zoom = (zoom * zoomChange).coerceIn(1f, 4f)
                zoomOffset += panChange
                // At 1× snap the pan home so the page always starts framed;
                // above 1× the user pans freely.
                if (zoom <= 1.01f) zoomOffset = Offset.Zero
            }

            bitmaps[pageIndex]?.let { bitmap ->
                androidx.compose.foundation.Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Page ${pageIndex + 1}",
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(pageIndex) {
                            detectTapGestures(
                                onTap = { toggleChrome() },
                                onDoubleTap = {
                                    zoom = 1f
                                    zoomOffset = Offset.Zero
                                },
                            )
                        }
                        .transformable(transformState)
                        .graphicsLayer(
                            scaleX = zoom,
                            scaleY = zoom,
                            translationX = zoomOffset.x,
                            translationY = zoomOffset.y,
                        ),
                )
            } ?: Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(book.id) { detectTapGestures { toggleChrome() } },
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.CircularProgressIndicator()
            }
        }
    }

    // The page surface + the read-along overlay (Unit RAL-1): one identity
    // for both orientation branches, exactly like pdfSurface itself.
    val pdfSurfaceWithReadAlong: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize()) {
            pdfSurface()
            if (showReadAlong) {
                com.speechnotes.app.ui.readalong.ReadAlongScreen(
                    vm = vm,
                    text = activeSpeechText ?: "",
                    range = readAlongRange,
                    onExit = { vm.readAlongEnabled = false },
                )
            }
        }
    }

    Row(Modifier.fillMaxSize()) {
        if (landscape) {
            // iOS BookPDFReaderView round 6: "the bottom page-number band is
            // GONE in landscape — it covered the page it named." The page
            // takes every dp leading of the rail; playback and page stepping
            // ride the rail, the title row carries Contents, and the rail's
            // own landscapeRailMinimized collapse is the landscape minimizer
            // — the portrait pill/bookBarMinimized never applies here on
            // iOS either.
            //
            // Recorded divergences: the rail steps PAGES here (iOS's stepper
            // steps chapters because PDFKit's own scroll/swipe turns pages;
            // Android renders single-page bitmaps with no swipe-turn
            // gesture, so this rail is the only page stepper in landscape),
            // and it shows for chapter-less PDFs too (iOS gates the branch
            // on hasChapters) — it is their only play affordance.
            Column(Modifier.weight(1f)) {
                Box(Modifier.weight(1f)) { pdfSurfaceWithReadAlong() }
                // Only while it runs. The run's own end is announced
                // (a toast, and the Contents sheet's row keeps the count
                // and turns into Resume) — a live strip over the page that
                // outlived its run was a second, lying "Stop" and the
                // finished count of one book leaking into another's reader.
                ocrProgress?.takeIf { it.running }?.let {
                    OcrProgressStrip(it) { vm.stopBookOcr() }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().weight(1f)) {
                Box(Modifier.weight(1f)) { pdfSurfaceWithReadAlong() }
                // Two rows on purpose. Everything shared one row before —
                // prev, page label, a weighted Slider, play, next — and at
                // 360 dp the fixed 48 dp icon buttons plus the label left
                // the Slider at its own minimum, so the LAST children (play,
                // next-page) were measured off the right edge and never
                // drawn. That is why page turning was only reachable through
                // the slider. (Contents moved to the title row — iOS toolbar
                // parity — so the row is one button lighter everywhere.)
                //
                // Collapsed (iOS bookBarMinimized): the page bar goes away
                // and the slim pill takes over — its steppers are the page
                // steppers, so page turning stays one tap away while the
                // page gets the space back. PORTRAIT ONLY: in landscape this
                // whole band is gone (iOS round 6) and the rail owns the
                // collapse. The page-surface tap also hides it (Unit CHROME-1,
                // iOS immersiveBars parity) — one tap restores it.
                androidx.compose.animation.AnimatedVisibility(
                    visible = !chromeHidden.value,
                    enter = expandVertically(),
                    exit = shrinkVertically(),
                ) {
                    if (barMinimized.value) {
                        com.speechnotes.app.ui.playback.MinimizedPlaybackPill(
                            isPlaying = narratingThis && playState == SpeechState.SPEAKING,
                            isGenerating = narratingThis && playState == SpeechState.GENERATING,
                            isPlayEnabled = true,
                            progressText = compactProgressLabel(playProgress, narratingThis && playState == SpeechState.GENERATING),
                            onTogglePlay = {
                                if (narratingThis) vm.player.toggle()
                                else {
                                    val chapter = book.chapters.indexOfFirst { pageIndex in it.startPage..it.endPage }
                                    vm.toggleBookChapter(book, if (chapter >= 0) chapter else 0, page = pageIndex)
                                }
                            },
                            onExpand = { com.speechnotes.app.ui.playback.setBookBarMinimized(vm, false) },
                            onStepBack = { stepPage(-1) },
                            onStepForward = { stepPage(1) },
                            stepBackEnabled = pageIndex > 0,
                            stepForwardEnabled = pageCount > 0 && pageIndex < pageCount - 1,
                        )
                    } else {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerLow),
                        ) {
                            // The recognition run's line — above the page
                            // slider, always visible while it runs, with
                            // the Stop that ends it.
                            ocrProgress?.takeIf { it.running }?.let {
                                OcrProgressStrip(it) { vm.stopBookOcr() }
                            }
                            Slider(
                                value = if (pageCount > 1) pageIndex.toFloat() / (pageCount - 1) else 0f,
                                onValueChange = {
                                    scrollToPage((it * (pageCount - 1).coerceAtLeast(0)).toInt())
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                            )
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilledTonalIconButton(
                                    onClick = { stepPage(-1) },
                                    enabled = pageIndex > 0,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page", modifier = Modifier.size(20.dp))
                                }
                                Text(
                                    "Page ${pageIndex + 1} of $pageCount",
                                    style = MaterialTheme.typography.labelLarge,
                                    textAlign = TextAlign.Center,
                                    // Weighted, not min-width: a fixed 104dp label
                                    // plus six 48dp buttons overflowed 360dp
                                    // screens when the Stop button joined during
                                    // narration and pushed it (and the next
                                    // buttons) off the right edge.
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 4.dp),
                                )
                                FilledTonalIconButton(
                                    onClick = { stepPage(1) },
                                    enabled = pageIndex < pageCount - 1,
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page", modifier = Modifier.size(20.dp))
                                }
                                // Pause/resume the ongoing narration; start the
                                // chain for the chapter containing the CURRENT
                                // page — the text pick is pinned to that page
                                // (SpeechPlayer honors the offset), not to
                                // wherever the chapter's bookmark last landed.
                                FilledIconButton(onClick = {
                                    if (narratingThis) vm.player.toggle()
                                    else {
                                        val chapter = book.chapters.indexOfFirst { pageIndex in it.startPage..it.endPage }
                                        vm.toggleBookChapter(book, if (chapter >= 0) chapter else 0, page = pageIndex)
                                    }
                                }, modifier = Modifier.size(40.dp)) {
                                    Icon(
                                        when {
                                            narratingThis && playState == SpeechState.SPEAKING -> Icons.Default.Pause
                                            narratingThis -> Icons.Default.Stop
                                            else -> Icons.Default.PlayArrow
                                        },
                                        contentDescription = when {
                                            narratingThis && playState == SpeechState.SPEAKING -> "Pause narration"
                                            narratingThis -> "Cancel narration"
                                            else -> "Listen from this page"
                                        },
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                // The thin in-button spinner was near-invisible
                                // on device; the Stop glyph during GENERATING
                                // (tap = cancel) reads clearly.
                                if (narratingThis && playState != SpeechState.GENERATING) {
                                    IconButton(onClick = { vm.player.stop() }, modifier = Modifier.size(40.dp)) {
                                        Icon(Icons.Default.Stop, contentDescription = "Stop narration", modifier = Modifier.size(20.dp))
                                    }
                                }
                                // Collapse the transport to the slim pill — iOS
                                // BookPlayerBar's chevron.down
                                // (bookBarMinimized). Portrait only: in landscape
                                // the trailing rail owns the collapse.
                                IconButton(
                                    onClick = { com.speechnotes.app.ui.playback.setBookBarMinimized(vm, true) },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        Icons.Default.KeyboardArrowDown,
                                        contentDescription = "Minimize playback controls",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (landscape) {
            com.speechnotes.app.ui.playback.PlaybackRail(
                vm = vm,
                progress = playProgress,
                isGenerating = playState == SpeechState.GENERATING,
                isSpeaking = playState == SpeechState.SPEAKING,
                isPlayEnabled = true,
                onTogglePlay = {
                    if (narratingThis) vm.player.toggle()
                    else {
                        val chapter = book.chapters.indexOfFirst { pageIndex in it.startPage..it.endPage }
                        vm.toggleBookChapter(book, if (chapter >= 0) chapter else 0, page = pageIndex)
                    }
                },
                onStop = if (narratingThis && playState != SpeechState.GENERATING) {
                    { vm.player.stop() }
                } else null,
                voiceLabel = vm.player.currentVoiceDescription,
                onChangeVoice = { showVoicePickerPdf = true },
                stepLabel = "Page ${pageIndex + 1}/$pageCount",
                onStepBack = { stepPage(-1) },
                onStepForward = { stepPage(1) },
                stepBackEnabled = pageIndex > 0,
                stepForwardEnabled = pageIndex < pageCount - 1,
                rate = playRate,
                onRateChange = { vm.player.setRateMultiplier(it) },
            )
        }
    }

    if (showVoicePickerPdf) {
        com.speechnotes.app.ui.voice.VoicePickerSheet(vm = vm, onDismiss = { showVoicePickerPdf = false })
    }

    // The sheet's own state lives OUTSIDE the sheet's scrolling list, so a
    // row that scrolls out of view and back keeps what it was showing.
    var forceOcr by remember(book.id) { mutableStateOf(book.forceOCR) }
    var copyStatus by remember(book.id) { mutableStateOf<String?>(null) }
    val copyScope = androidx.compose.runtime.rememberCoroutineScope()

    if (showOutline.value) {
        ModalBottomSheet(onDismissRequest = { showOutline.value = false }) {
            // ONE scroll for the whole sheet. The outline used to be a list
            // with the settings rows (Force OCR, the models row, "Recognize
            // pages now") stacked UNDER it in a plain Column, so on a short
            // screen the OCR rows sat below the fold with no way to reach
            // them: the swipe that should scroll simply closed the sheet.
            // Every row is an item of one list now, and the sheet scrolls.
            LazyColumn(Modifier.padding(bottom = 24.dp)) {
                item {
                    Text(
                        "Contents",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
                itemsIndexed(visibleOutlineRows, key = { _, (index, _) -> index }) { _, (index, row) ->
                    val (label, page, depth) = row
                    val hasChildren = index + 1 < outlineRows.size && outlineRows[index + 1].third > depth
                    val collapsed = collapsedOutlineRows.containsKey(index)
                    ListItem(
                        headlineContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Spacer(Modifier.width((12 * depth).dp))
                                if (hasChildren) {
                                    Icon(
                                        if (collapsed) Icons.Filled.KeyboardArrowRight else Icons.Filled.KeyboardArrowDown,
                                        contentDescription = if (collapsed) "Expand" else "Collapse",
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clickable {
                                                if (collapsed) collapsedOutlineRows.remove(index)
                                                else collapsedOutlineRows[index] = true
                                            },
                                    )
                                } else {
                                    Spacer(Modifier.width(18.dp))
                                }
                                Text(
                                    label,
                                    fontWeight = if (index == currentOutlineId) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (index == currentOutlineId) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        },
                        supportingContent = { Text("Page ${page + 1}") },
                        modifier = Modifier.clickable {
                            scrollToPage(page)
                            vm.saveBookPosition(book.id, page + 1, 0.0, null)
                            showOutline.value = false
                            // R3 (iOS 583acdb): a Contents jump during
                            // read-along MOVES the speech to the jumped-to
                            // spot, not just the view.
                            if (vm.isBookNarrating(book)) {
                                val chapter = book.chapters.indexOfFirst { page in it.startPage..it.endPage }
                                vm.narrateFromSpot(book, if (chapter >= 0) chapter else 0, page = page)
                            }
                        },
                    )
                }
                item {
                    // Reading mode (user request 2026-11-15): scroll is the DEFAULT —
                    // iOS's PDFView is .singlePageContinuous always, so continuous
                    // scroll is its only native mode — and the switch restores the
                    // one-page reader (the one that carries pinch-zoom).
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    ListItem(
                        headlineContent = { Text("Continuous scroll") },
                        supportingContent = {
                            Text(
                                "Pages flow in one column — the iOS reader's native mode. " +
                                    "Off: one page at a time, with pinch-zoom."
                            )
                        },
                        trailingContent = {
                            Switch(checked = scrollMode.value, onCheckedChange = { setScrollMode(it) })
                        },
                    )
                }
            // R5: the per-book Force-OCR toggle (iOS Book.forceOCR) lives in
            // the PDF Contents sheet — the one surface where it is readable
            // next to the page map it changes. Flipping it invalidates the
            // cached chapter text (the VM owns that).
            if (book.format == Book.FORMAT_PDF) {
                item {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    ListItem(
                        headlineContent = { Text("Force OCR") },
                        supportingContent = {
                            Text(
                                if (book.pdfIsScanned) "Scanned — text is recognized from page images"
                                else "Recognize every page, even where a text layer exists"
                            )
                        },
                        trailingContent = {
                            Switch(
                                checked = forceOcr,
                                onCheckedChange = {
                                    forceOcr = it
                                    vm.setBookForceOcr(book.id, it)
                                },
                            )
                        },
                    )
                }
                // The OCR models' row lives HERE as well as in Settings:
                // this is where "is this document a scan?" is asked, and the
                // answer is "yes" only if a recogniser is installed.
                item {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    com.speechnotes.app.ui.settings.OcrModelRow(vm)
                }
                // Run the recognition NOW — for a book whose pages already
                // have a text layer too. Twelve pages at a time, stoppable,
                // and each page's text is cached so the speech path never
                // pays for it again. Turning Force OCR on starts the same
                // run by itself.
                item {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    val runProgress = ocrProgress
                    ListItem(
                        headlineContent = { Text("Recognize pages now") },
                        supportingContent = {
                            Text(
                                if (runProgress != null) {
                                    runProgress.label()
                                } else {
                                    "Reads every page in batches of " +
                                        "${com.speechnotes.app.ocr.OcrJob.BATCH_PAGES}" +
                                        " — the text is kept for every future read"
                                }
                            )
                        },
                        trailingContent = {
                            when (com.speechnotes.app.ocr.OcrJob.actionFor(runProgress)) {
                                com.speechnotes.app.ocr.OcrJob.Action.START -> Button(
                                    onClick = { vm.startBookOcr(book) },
                                ) { Text("Start") }
                                com.speechnotes.app.ocr.OcrJob.Action.RESUME -> Button(
                                    onClick = { vm.startBookOcr(book) },
                                ) { Text("Resume") }
                                com.speechnotes.app.ocr.OcrJob.Action.RERUN -> Button(
                                    onClick = { vm.rerunBookOcr(book) },
                                ) { Text("Re-run") }
                                com.speechnotes.app.ocr.OcrJob.Action.STOP -> TextButton(
                                    onClick = { vm.stopBookOcr() },
                                ) { Text("Stop") }
                            }
                        },
                    )
                }
            }
            // PDF-COPY (audit A3): a PDF's pages are bitmaps — the page
            // surface has no selectable text, so the reader offers no way
            // to copy a PDF's words. This row copies the current chapter's
            // text instead (the embedded text layer, or OCR when there is
            // none) — the same extraction the speech path uses.
            item {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                ListItem(
                    headlineContent = { Text("Copy chapter text") },
                    supportingContent = {
                        Text(
                            copyStatus ?: "Copies the words of the chapter you're on — PDF pages are images.",
                            color = if (copyStatus != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier.clickable {
                        val chapter = book.chapters.indexOfFirst { pageIndex in it.startPage..it.endPage }
                        copyStatus = "Copying…"
                        copyScope.launch {
                            copyStatus = vm.copyChapterText(book, if (chapter >= 0) chapter else 0)
                        }
                    },
                )
                }
            }
        }
    }
}

// MARK: - Audio


/**
 * The audiobook reader BINDS to the app-level [com.speechnotes.app.speech.AudioBookPlayer]
 * — it owns no MediaPlayer. Playback lives in the ViewModel scope, so audio
 * survives leaving the reader (tab switches, back to the shelf), the mini
 * bar and the lock screen take over when it's closed, and position
 * persistence/auto-advance run app-wide.
 */
@Composable
private fun AudioReader(
    vm: SpeechnotesViewModel,
    book: Book,
    // Unit CHROME-2 (iOS immersiveBars.audio parity): the audiobook surface is
    // the ONE reader that never hid its title bar — the EPUB/DOC/PDF readers
    // all toggle the hoisted chromeHidden from a surface tap, so their title
    // rows leave with the chapter bar and bottom chrome in both orientations,
    // while this one's persisted in both. iOS toggles the same key from a
    // plain tap anywhere on the view (BookAudioReaderView.swift:191
    // `.onTapGesture { immersiveBarsHidden.toggle() }`), so the gesture lands
    // on the whole surface here too — a tap on a control or the chapter list
    // does its own job instead of toggling.
    chromeHidden: androidx.compose.runtime.MutableState<Boolean>,
) {
    val context = LocalContext.current
    val audio = vm.audioBooks
    val activeBook by audio.activeBook.collectAsState()
    val playing by audio.isPlaying.collectAsState()
    val liveChapterIndex by audio.chapterIndex.collectAsState()
    val liveChapterTitle by audio.chapterTitle.collectAsState()
    val elapsedMs by audio.elapsedMs.collectAsState()
    val durationMs by audio.durationMs.collectAsState()
    val speed by audio.speed.collectAsState()
    val chapters = book.audioChapters
    val listState = rememberLazyListState()
    val isActive = activeBook?.id == book.id

    // When THIS book is the live player, follow it; otherwise show the saved
    // position as the resume thumb.
    val chapterIndex = if (isActive) liveChapterIndex else vm.savedAudioChapter(book)
    val positionMs = if (isActive) elapsedMs else 0L
    val shownDuration = if (isActive) durationMs else 0L

    fun startPlayback(index: Int, offsetMs: Long) = audio.play(book, index, offsetMs)

    // iOS bookBarMinimized parity: the portrait transport collapses to the
    // shared pill and the cover gets its space back.
    val barMinimized = com.speechnotes.app.ui.playback.rememberBookBarMinimized(vm)

    // Landscape: the rail carries the transport (iOS PlaybackRail).
    val landscape = com.speechnotes.app.ui.playback.isLandscape()

    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
            // The immersive toggle: iOS's `.onTapGesture { immersiveBarsHidden
            // .toggle() }` on the whole view. A tap on a control (slider,
            // buttons, the rail) is consumed by that control and never reaches
            // here; a tap on the surface hides the title bar with the rail's
            // minimize state left alone (iOS keeps the rail too).
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        Haptics.tap(context)
                        chromeHidden.value = !chromeHidden.value
                    },
                )
            },
    ) {
    Column(Modifier.weight(1f)) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (book.hasCover) {
                    AsyncImage(
                        model = AppFiles.bookCoverFile(book.id),
                        contentDescription = book.title,
                        // In landscape the Surface shares the (short) window
                        // height with the trailing rail — an intrinsic-height
                        // cover pushed the rail below the fold entirely.
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .then(
                                if (landscape) Modifier.heightIn(max = 180.dp) else Modifier
                            ),
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Text(
                    (if (isActive) liveChapterTitle else null)
                        ?: chapters.getOrNull(chapterIndex)?.title ?: book.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                if (barMinimized.value) {
                    // Collapsed transport (iOS MinimizedBookTransport): the
                    // cover gets its space back while the book plays, and the
                    // chapter steppers ride the pill — the same preference
                    // the EPUB and PDF readers use.
                    com.speechnotes.app.ui.playback.MinimizedPlaybackPill(
                        isPlaying = isActive && playing,
                        isGenerating = false,
                        isPlayEnabled = true,
                        progressText = compactProgressLabel(
                            if (shownDuration > 0) positionMs.toDouble() / shownDuration else null,
                            false,
                        ),
                        onTogglePlay = {
                            if (isActive) audio.togglePlay()
                            else startPlayback(chapterIndex, vm.savedAudioOffsetMs(book))
                        },
                        onExpand = { com.speechnotes.app.ui.playback.setBookBarMinimized(vm, false) },
                        onStepBack = {
                            val prev = (chapterIndex - 1).coerceAtLeast(0)
                            startPlayback(prev, 0)
                        },
                        onStepForward = {
                            val next = (chapterIndex + 1).coerceAtMost((chapters.size - 1).coerceAtLeast(0))
                            startPlayback(next, 0)
                        },
                        stepBackEnabled = chapterIndex > 0,
                        stepForwardEnabled = chapters.isEmpty() || chapterIndex < chapters.size - 1,
                    )
                } else {
                Slider(
                    value = if (shownDuration > 0) (positionMs.toFloat() / shownDuration).coerceIn(0f, 1f) else 0f,
                    onValueChange = { fraction ->
                        if (shownDuration > 0) {
                            audio.seekToMs((fraction * shownDuration).toLong())
                        }
                    },
                    enabled = isActive,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatClock(positionMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatClock(shownDuration), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
                // Seven controls at the stock 48dp (14dp gaps) needed 358dp
                // of a 328dp-wide row: the sleep timer was measured off the
                // right edge and never drawn. 40dp targets and 4dp gaps fit
                // all seven on a 360dp screen.
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { if (isActive) audio.seekByMs(-15_000L) else startPlayback(chapterIndex, 0) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        com.speechnotes.app.ui.playback.SkipSecondsIcon(seconds = 15, forward = false)
                    }
                    IconButton(onClick = {
                        val prev = (chapterIndex - 1).coerceAtLeast(0)
                        startPlayback(prev, 0)
                    }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous chapter", modifier = Modifier.size(20.dp))
                    }
                    FilledIconButton(onClick = {
                        if (isActive) audio.togglePlay()
                        else startPlayback(chapterIndex, vm.savedAudioOffsetMs(book))
                    }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            if (isActive && playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isActive && playing) "Pause" else "Play",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    IconButton(onClick = {
                        val next = (chapterIndex + 1).coerceAtMost((chapters.size - 1).coerceAtLeast(0))
                        startPlayback(next, 0)
                    }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next chapter", modifier = Modifier.size(20.dp))
                    }
                    IconButton(
                        onClick = { if (isActive) audio.seekByMs(15_000L) },
                        modifier = Modifier.size(40.dp),
                    ) {
                        com.speechnotes.app.ui.playback.SkipSecondsIcon(seconds = 15, forward = true)
                    }
                    Box {
                        var sleepMenu by remember { mutableStateOf(false) }
                        IconButton(onClick = { sleepMenu = true }, modifier = Modifier.size(40.dp)) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Sleep timer", modifier = Modifier.size(20.dp))
                        }
                        DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                            listOf(0, 5, 15, 30, 60).forEach { minutes ->
                                DropdownMenuItem(
                                    text = { Text(if (minutes == 0) "Sleep timer off" else "Sleep in $minutes min") },
                                    onClick = {
                                        if (minutes == 0) audio.clearSleepTimer()
                                        else audio.setSleepTimerMs(minutes * 60_000L)
                                        sleepMenu = false
                                    },
                                )
                            }
                        }
                    }
                    // Collapse the transport to the slim pill — iOS
                    // BookAudioReaderView's chevron.down (bookBarMinimized).
                    if (!landscape) {
                        IconButton(
                            onClick = { com.speechnotes.app.ui.playback.setBookBarMinimized(vm, true) },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = "Minimize playback controls",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Speed", style = MaterialTheme.typography.labelMedium)
                    Slider(
                        value = speed,
                        onValueChange = { audio.setSpeed(it) },
                        valueRange = 0.5f..2.0f,
                        steps = 29,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                    )
                    Text("%.2f×".format(speed), style = MaterialTheme.typography.labelMedium)
                }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            if (chapters.isEmpty()) "No chapter metadata in this file" else "Chapters · ${chapters.size}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            itemsIndexed(chapters) { index, chapter ->
                val active = index == chapterIndex
                ListItem(
                    headlineContent = {
                        Text(
                            chapter.title,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    supportingContent = { Text(formatClock(chapter.endMs - chapter.startMs)) },
                    leadingContent = {
                        Icon(
                            if (active && isActive && playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play chapter ${index + 1}",
                            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                },
                    // Unit CHROME-2: the rows were inert — iOS's chapter sheet
                    // plays a chapter on tap (BookAudioReaderView's
                    // chapterSheet Button { playChapter(index) }), and this
                    // list is the same surface.
                    modifier = Modifier.fillMaxSize().clickable {
                        Haptics.tap(context)
                        startPlayback(index, 0)
                    },
                )
            }
        }
        }
        if (landscape) {
            com.speechnotes.app.ui.playback.PlaybackRail(
                vm = vm,
                progress = if (shownDuration > 0) positionMs.toDouble() / shownDuration else null,
                isGenerating = false,
                isSpeaking = isActive && playing,
                isPlayEnabled = true,
                onTogglePlay = {
                    if (isActive) audio.togglePlay()
                    else startPlayback(chapterIndex, vm.savedAudioOffsetMs(book))
                },
                onStop = if (isActive) {
                    { audio.stop() }
                } else null,
                stepLabel = "Ch ${chapterIndex + 1}/${chapters.size.coerceAtLeast(0)}",
                onStepBack = { startPlayback((chapterIndex - 1).coerceAtLeast(0), 0) },
                onStepForward = {
                    startPlayback((chapterIndex + 1).coerceAtMost((chapters.size - 1).coerceAtLeast(0)), 0)
                },
                stepBackEnabled = chapterIndex > 0,
                stepForwardEnabled = chapterIndex < chapters.size - 1,
                rate = speed.toDouble(),
                onRateChange = { audio.setSpeed(it.toFloat()) },
            )
        }
    }
}

private fun formatClock(ms: Long): String {
    val totalSeconds = ms / 1000
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * The recognition run's line: where it is, and the Stop that ends it.
 *
 * A book of scans is minutes of work, so the run has to be VISIBLE and
 * STOPPABLE — a silent minute-long wait is indistinguishable from a hang.
 * The pages already read stay cached, so a Stop loses nothing.
 */
@Composable
private fun OcrProgressStrip(
    progress: com.speechnotes.app.ocr.OcrJob.Progress,
    onStop: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                progress.label(),
                style = MaterialTheme.typography.labelLarge,
            )
            LinearProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            )
        }
        TextButton(onClick = onStop) { Text("Stop") }
    }
}
