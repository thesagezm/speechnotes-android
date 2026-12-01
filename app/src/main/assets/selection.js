// selection.js — the shared "the reader selected a passage" probe for both
// readers (the epub.js one and the headless doc one). Ours, see
// LICENSE-NOTES.md; the shape follows speechnotes-ios's selection script
// (BookWebView.swift's `selectionScript`) so the native side gets the same
// three facts on both platforms: the passage itself, the text of the block
// it sits in, and the passage's start offset inside that block.
//
// Why the BLOCK matters: the engine does not read the page's bytes — it
// reads the chapter's extracted (and sanitised) text — so a byte offset
// copied across would land in the wrong place. The block is the unit the
// extraction keeps as one paragraph, so "the passage starts N characters
// into this block" is mappable onto the speech text (see
// logic/SelectionOffsetMapper.kt, the iOS parity port).
//
// The probe REPORTS: every selection change is pushed to the native side,
// which then offers "Read from here" (Android cannot extend the WebView's
// own selection menu — `setCustomSelectionActionModeCallback` is a hidden
// API — so the app shows its own action bar instead; iOS puts the item in
// the native edit menu).
(function () {
  if (window.SnSelection) return;

  // The last selection we saw — the fallback when the native side asks
  // after the live selection is already gone.
  var cached = null;

  function postToNative(msg) {
    try {
      if (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.reader) {
        window.webkit.messageHandlers.reader.postMessage(msg);
      }
    } catch (e) { /* no native side */ }
  }

  // The nearest block-level ancestor of a node — the same tag list the
  // iOS script uses (a paragraph, a list item, a heading, a table cell…).
  function blockOf(node) {
    var n = node;
    while (n && n.nodeType === 3) { n = n.parentNode; }
    while (n && n.nodeType === 1) {
      var tag = n.tagName ? n.tagName.toLowerCase() : "";
      if (tag === "p" || tag === "div" || tag === "li" || tag === "blockquote" ||
          tag === "h1" || tag === "h2" || tag === "h3" || tag === "h4" ||
          tag === "h5" || tag === "h6" || tag === "td" || tag === "th" ||
          tag === "pre" || tag === "section" || tag === "article") {
        return n;
      }
      n = n.parentNode;
    }
    return null;
  }

  // The tags that separate two paragraphs of text. The speech extraction
  // keeps one paragraph per block and joins them with a blank line, so the
  // block's own text needs the SAME separators — a raw `textContent` runs
  // two paragraphs together ("onetwo") and never matches the speech text.
  var SEPARATED = ["p", "div", "li", "blockquote", "h1", "h2", "h3", "h4", "h5",
                    "h6", "td", "th", "tr", "pre", "section", "article", "br",
                    "figcaption", "dd", "dt"];

  function isSeparated(element) {
    var tag = element && element.tagName ? element.tagName.toLowerCase() : "";
    return SEPARATED.indexOf(tag) >= 0;
  }

  // The block's text AND the selection's offset inside it — both from the
  // SAME walk, so the offset really indexes the text that is reported.
  function blockFacts(block, startContainer, startOffset) {
    var text = "";
    var offset = 0;
    var found = false;
    function walk(node) {
      for (var i = 0; i < node.childNodes.length; i++) {
        var child = node.childNodes[i];
        if (child.nodeType === 3) {
          if (!found && child === startContainer) {
            offset = text.length + startOffset;
            found = true;
          }
          text += child.nodeValue;
        } else if (child.nodeType === 1) {
          var separated = isSeparated(child);
          if (separated) text += "\n";
          if (!found && child === startContainer) {
            offset = text.length + startOffset;
            found = true;
          }
          walk(child);
          if (separated) text += "\n";
        }
      }
    }
    walk(block);
    return { text: text, offset: found ? offset : 0 };
  }

  // The selection facts of ONE document, or null when it holds none.
  function dataIn(doc) {
    if (!doc || !doc.getSelection) return null;
    var sel = doc.getSelection();
    if (!sel || sel.isCollapsed || sel.rangeCount === 0) return null;
    var text = String(sel);
    if (!text || !text.trim()) return null;
    var range = sel.getRangeAt(0);
    var block = blockOf(range.startContainer);
    var blockText = "";
    var blockOffset = 0;
    if (block) {
      var facts = blockFacts(block, range.startContainer, range.startOffset);
      blockText = facts.text;
      blockOffset = facts.offset;
    }
    return {
      selectedText: text,
      blockText: blockText,
      blockOffset: blockOffset
    };
  }

  // Report a selection (or its end) to the native side. A frame inside the
  // book (epub.js renders the chapter in an IFRAME) cannot reach the
  // native channel itself — it relays through the shell's window, which
  // forwards it (the same route the chrome taps use).
  function report(data) {
    if (!data) return;
    cached = data;
    try {
      if (window.parent && window.parent !== window) {
        window.parent.postMessage({ speechnotes: "selection", data: data }, "*");
        return;
      }
    } catch (e) { /* cross-origin */ }
    postToNative({ type: "selection", data: data });
  }

  function reportEnd() {
    cached = null;
    try {
      if (window.parent && window.parent !== window) {
        window.parent.postMessage({ speechnotes: "selectionEnd" }, "*");
        return;
      }
    } catch (e) { /* cross-origin */ }
    postToNative({ type: "selectionEnd" });
  }

  // Watch a document for selection changes. The eager report is what the
  // native action bar reacts to; the cached copy backs the pull.
  //
  // Every watched document is scanned on every event: the epub.js reader
  // keeps several section frames alive, and a frame that has NO selection
  // must not hide a selection that lives in another frame.
  var watched = [];

  function currentData() {
    for (var i = 0; i < watched.length; i++) {
      var data = dataIn(watched[i]);
      if (data) return data;
    }
    return null;
  }

  function watch(doc) {
    if (!doc || doc.__snSelectionWatched) return;
    doc.__snSelectionWatched = true;
    watched.push(doc);
    var grab = function () {
      var data = currentData();
      if (data) report(data);
      else reportEnd();
    };
    try {
      doc.addEventListener("selectionchange", grab, false);
      doc.addEventListener("mouseup", grab, false);
      doc.addEventListener("touchend", grab, false);
    } catch (e) { /* blocked */ }
  }

  // The shell forwards the frames' reports to the native channel.
  window.addEventListener("message", function (event) {
    if (!event.data || event.data.speechnotes !== "selection") return;
    postToNative({ type: "selection", data: event.data.data });
  }, false);
  window.addEventListener("message", function (event) {
    if (!event.data || event.data.speechnotes !== "selectionEnd") return;
    postToNative({ type: "selectionEnd" });
  }, false);

  window.SnSelection = {
    current: function () { return currentData() || cached; },
    watch: watch,
    dataIn: dataIn
  };
})();
