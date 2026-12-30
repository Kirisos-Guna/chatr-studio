/*
 * Chatr Studio — in-page WebView bridge for the Duck.ai backend (https://duck.ai/duckchat/v1/*).
 * Runs inside the duck.ai page (same origin) so all cookies, CSP and DOM signals are the real thing:
 *  - GET  /duckchat/v1/status  → x-vqd-hash-1 JSA challenge + {status, statusV2, fixedCostWindowUsage}
 *  - evaluates the challenge the same way the site does (sandboxed same-origin iframe),
 *    SHA-256s the client_hashes and base64s the proof (X-Vqd-Hash-1)
 *  - POST /duckchat/v1/chat    → SSE stream; role:"assistant" message fields are incremental deltas
 *  - every chat response carries the next x-vqd-hash-1 challenge in its response headers
 *  - HTTP 429/418 (ERR_USER_LIMIT, ERR_CHALLENGE, …) and in-stream action:"error" frames are
 *    reported raw to native; native classifies them (DuckProtocol) and rotates the route.
 * Native owns all chat history; nothing here persists.
 */
(function () {
  "use strict";

  var boot = window.__DUCK_BOOTSTRAP__ || {};
  var activeJobs = {};        // jobId -> { cancelled, controller, answer, reasoning, title, ... }
  var jsaSeq = 0;
  var state = { challenge: "", proof: "" };

  // ───────────────────────────── native plumbing ─────────────────────────────

  function nativeReady() {
    return typeof window.DuckBridge !== "undefined" && window.DuckBridge !== null;
  }

  function reply(callId, ok, payloadObj) {
    if (!callId) return;
    var str = typeof payloadObj === "string" ? payloadObj : JSON.stringify(payloadObj == null ? {} : payloadObj);
    var tries = 0;
    function attempt() {
      if (nativeReady()) {
        try { window.DuckBridge.onBridgeResult(String(callId), !!ok, str || "{}"); return; } catch (e) {}
      }
      if (tries++ < 30) setTimeout(attempt, 100);
    }
    attempt();
  }

  function emitJob(jobId, type, dataObj) {
    var str = JSON.stringify(dataObj || {});
    var tries = 0;
    function attempt() {
      if (nativeReady()) {
        try { window.DuckBridge.onJobEvent(String(boot.token || ""), String(jobId), String(type), str); return; } catch (e) {}
      }
      if (tries++ < 30) setTimeout(attempt, 100);
    }
    attempt();
  }

  function notifyReady() {
    var tries = 0;
    function attempt() {
      if (nativeReady()) {
        try { window.DuckBridge.onBridgeReady(String(boot.token || "")); return; } catch (e) {}
      }
      if (tries++ < 50) setTimeout(attempt, 100);
    }
    attempt();
  }

  // ───────────────────────────── encodings / hashing ─────────────────────────────

  function bytesToB64(bytes) {
    var s = "";
    for (var i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
    return btoa(s);
  }

  function b64Json(obj) {
    var json = JSON.stringify(obj);
    try { return btoa(json); } catch (e) {}
    // non-latin1 content (rare): encode UTF-8 bytes then base64
    return btoa(unescape(encodeURIComponent(json)));
  }

  // Compact SHA-256 (returns 32-byte array). Used when crypto.subtle is unavailable
  // (e.g. plain-http test origins — crypto.subtle only exists in secure contexts).
  var SHA_K = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
  ];

  function utf8Bytes(str) {
    var s = unescape(encodeURIComponent(String(str)));
    var out = new Array(s.length);
    for (var i = 0; i < s.length; i++) out[i] = s.charCodeAt(i) & 0xff;
    return out;
  }

  function sha256Bytes(bytes) {
    function rotr(x, n) { return (x >>> n) | (x << (32 - n)); }
    var data = bytes.slice(0);
    var bitLen = data.length * 8;
    data.push(0x80);
    while ((data.length % 64) !== 56) data.push(0);
    // 64-bit big-endian length (high 32 bits are 0 for our sizes)
    data.push(0, 0, 0, 0);
    data.push((bitLen >>> 24) & 0xff, (bitLen >>> 16) & 0xff, (bitLen >>> 8) & 0xff, bitLen & 0xff);

    var H0 = 0x6a09e667, H1 = 0xbb67ae85, H2 = 0x3c6ef372, H3 = 0xa54ff53a;
    var H4 = 0x510e527f, H5 = 0x9b05688c, H6 = 0x1f83d9ab, H7 = 0x5be0cd19;
    var w = new Array(64);

    for (var block = 0; block < data.length; block += 64) {
      for (var t = 0; t < 16; t++) {
        var j = block + t * 4;
        w[t] = ((data[j] << 24) | (data[j + 1] << 16) | (data[j + 2] << 8) | data[j + 3]) >>> 0;
      }
      for (var t2 = 16; t2 < 64; t2++) {
        var x = w[t2 - 15], y = w[t2 - 2];
        var s0 = (rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3)) >>> 0;
        var s1 = (rotr(y, 17) ^ rotr(y, 19) ^ (y >>> 10)) >>> 0;
        w[t2] = (w[t2 - 16] + s0 + w[t2 - 7] + s1) >>> 0;
      }
      var a = H0, b = H1, c = H2, d = H3, e = H4, f = H5, g = H6, h = H7;
      for (var r = 0; r < 64; r++) {
        var S1 = (rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)) >>> 0;
        var ch = ((e & f) ^ ((~e >>> 0) & g)) >>> 0;
        var temp1 = (h + S1 + ch + SHA_K[r] + w[r]) >>> 0;
        var S0 = (rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) >>> 0;
        var maj = ((a & b) ^ (a & c) ^ (b & c)) >>> 0;
        var temp2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + temp1) >>> 0;
        d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
      }
      H0 = (H0 + a) >>> 0; H1 = (H1 + b) >>> 0; H2 = (H2 + c) >>> 0; H3 = (H3 + d) >>> 0;
      H4 = (H4 + e) >>> 0; H5 = (H5 + f) >>> 0; H6 = (H6 + g) >>> 0; H7 = (H7 + h) >>> 0;
    }
    var out = [];
    [H0, H1, H2, H3, H4, H5, H6, H7].forEach(function (n) {
      out.push((n >>> 24) & 0xff, (n >>> 16) & 0xff, (n >>> 8) & 0xff, n & 0xff);
    });
    return out;
  }

  // SHA-256 → base64, matching the dum.ai bundle's client_hashes digest exactly.
  function sha256B64(str) {
    try {
      if (window.crypto && crypto.subtle && crypto.subtle.digest && typeof TextEncoder !== "undefined") {
        var data = new TextEncoder().encode(String(str));
        return crypto.subtle.digest("SHA-256", data).then(function (digest) {
          return bytesToB64(new Uint8Array(digest));
        });
      }
    } catch (e) {}
    return Promise.resolve(bytesToB64(sha256Bytes(utf8Bytes(str))));
  }

  // ───────────────────────────── JSA challenge (x-vqd-hash-1) ─────────────────────────────

  // Mirrors the live site's module 61916: eval the decoded challenge inside a hidden
  // sandboxed same-origin iframe and hand the resulting Promise back through a callback.
  function evalChallengeInIframe(code) {
    return new Promise(function (resolve, reject) {
      var iframe = null;
      try {
        iframe = document.createElement("iframe");
        iframe.setAttribute("sandbox", "allow-scripts allow-same-origin");
        iframe.style.display = "none";
        var host = document.body || document.documentElement;
        if (!host) throw new Error("No document host for challenge iframe");
        host.appendChild(iframe);
        var idoc = iframe.contentDocument || (iframe.contentWindow && iframe.contentWindow.document);
        if (!idoc) throw new Error("Iframe not initialized.");
        var cbId = ++jsaSeq;
        window.__duckBridgeJsaCallbacks = window.__duckBridgeJsaCallbacks || {};
        var settled = false;
        window.__duckBridgeJsaCallbacks[cbId] = function (err, val) {
          if (settled) return;
          settled = true;
          try { delete window.__duckBridgeJsaCallbacks[cbId]; } catch (e) {}
          try { if (iframe && iframe.parentNode) iframe.parentNode.removeChild(iframe); } catch (e) {}
          if (err) reject(err); else resolve(val);
        };
        var s = idoc.createElement("script");
        s.textContent = "\n          try {\n            window.parent.__duckBridgeJsaCallbacks[" + cbId + "](null, " + code + ");\n          } catch (e) {\n            window.parent.__duckBridgeJsaCallbacks[" + cbId + "](e, null);\n          }";
        (idoc.body || idoc.documentElement).appendChild(s);
      } catch (e) {
        try { if (iframe && iframe.parentNode) iframe.parentNode.removeChild(iframe); } catch (e2) {}
        reject(e);
      }
    });
  }

  function evalChallengeDirect(code) {
    return new Promise(function (resolve, reject) {
      try { resolve((0, eval)("(" + code + ")")); } catch (e) { reject(e); }
    });
  }

  function solveChallenge(challengeB64) {
    var started = Date.now();
    var code;
    try { code = atob(challengeB64); } catch (e) { return Promise.reject(new Error("Invalid challenge base64")); }
    return evalChallengeInIframe(code)
      .catch(function () { return evalChallengeDirect(code); })
      .then(function (result) { return Promise.resolve(result); })
      .then(function (obj) {
        if (!obj || !obj.client_hashes || !obj.client_hashes.length) throw new Error("Unexpected challenge result");
        return Promise.all(obj.client_hashes.map(function (s) { return sha256B64(s); })).then(function (hashed) {
          var payload = {};
          Object.keys(obj).forEach(function (k) { payload[k] = obj[k]; });
          payload.client_hashes = hashed;
          var meta = {};
          if (obj.meta && typeof obj.meta === "object") {
            Object.keys(obj.meta).forEach(function (k) { meta[k] = obj.meta[k]; });
          }
          meta.origin = location.origin;
          meta.stack = "Error\n    at async dispatchServiceInitialVQD (https://duck.ai/dist/duckai-dist/entry.duckai.js:1:1)";
          meta.duration = String(Date.now() - started);
          payload.meta = meta;
          return b64Json(payload);
        });
      });
  }

  function fetchStatusRaw() {
    // A dead/stalled proxy must never leave the status call hanging forever (15s cap).
    var ctrl = null;
    try { if (typeof AbortController !== "undefined") ctrl = new AbortController(); } catch (e) {}
    var timer = null;
    if (ctrl) {
      timer = setTimeout(function () { try { ctrl.abort(); } catch (e) {} }, 15000);
    }
    var opts = {
      method: "GET",
      headers: {
        "x-vqd-accept": "1",
        "accept": "application/json, text/plain, */*",
        "cache-control": "no-store"
      },
      credentials: "include",
      cache: "no-store"
    };
    if (ctrl) opts.signal = ctrl.signal;
    return fetch("/duckchat/v1/status", opts).then(function (res) {
      if (timer) { clearTimeout(timer); timer = null; }
      var ch = null;
      try { ch = res.headers.get("x-vqd-hash-1"); } catch (e) {}
      if (ch) { state.challenge = ch; state.proof = ""; }
      return res.text().then(function (txt) {
        return { httpStatus: res.status, body: txt };
      });
    }, function (err) {
      if (timer) { clearTimeout(timer); timer = null; }
      throw new Error("status request failed: " + String((err && err.message) || err));
    });
  }

  function ensureProof() {
    if (state.proof) return Promise.resolve(state.proof);
    var challengePromise;
    if (state.challenge) {
      challengePromise = Promise.resolve(state.challenge);
    } else {
      challengePromise = fetchStatusRaw().then(function (r) {
        if (!state.challenge) throw new Error("Duck.ai issued no challenge (HTTP " + r.httpStatus + ")");
        return state.challenge;
      });
    }
    return challengePromise.then(function (ch) {
      return solveChallenge(ch);
    }).then(function (proof) {
      state.proof = proof;
      return proof;
    });
  }

  // ───────────────────────────── chat streaming ─────────────────────────────

  function failJob(jobId, st, status, body, streamError, network) {
    // Idempotent: only the job that is still registered may transition to an error.
    if (activeJobs[jobId] !== st) return;
    delete activeJobs[jobId];
    try { if (st.stallTimer) clearTimeout(st.stallTimer); } catch (e) {}
    if (st.cancelled) return;
    emitJob(jobId, "error", {
      status: status,
      body: String(body == null ? "" : body).slice(0, 4000),
      streamError: !!streamError,
      network: !!network
    });
  }

  function readStream(jobId, res, st) {
    var reader = res.body.getReader();
    var decoder = typeof TextDecoder !== "undefined" ? new TextDecoder() : null;
    var buf = "";
    var STALL_MS = 45000;

    // A proxy that accepts the connection and then stops sending must not hang the turn:
    // if no chunk arrives for 45s the reader is cancelled and the turn fails as retryable network.
    function armStall() {
      try { if (st.stallTimer) clearTimeout(st.stallTimer); } catch (e) {}
      st.stallTimer = setTimeout(function () {
        if (activeJobs[jobId] !== st) return;
        try { reader.cancel(); } catch (e) {}
        failJob(jobId, st, 0, JSON.stringify({ type: "ERR_STREAM_NETWORK", message: "Stream stalled for 45s" }), false, true);
      }, STALL_MS);
    }
    armStall();

    function emitDelta(force) {
      var now = Date.now();
      if (!force && now - st.lastDeltaAt < 120) { st.pendingDelta = true; return; }
      st.lastDeltaAt = now;
      st.pendingDelta = false;
      emitJob(jobId, "delta", { text: st.answer, reasoning: st.reasoning });
    }

    function finishCompleted() {
      if (activeJobs[jobId] !== st || st.cancelled) return;
      try { if (st.stallTimer) clearTimeout(st.stallTimer); } catch (e) {}
      delete activeJobs[jobId];
      if (!st.answer && !st.image) {
        emitJob(jobId, "error", {
          status: 200,
          body: JSON.stringify({ type: "ERR_EMPTY_ANSWER", message: "Duck.ai returned an empty answer" }),
          streamError: true,
          network: false
        });
        return;
      }
      emitJob(jobId, "delta", { text: st.answer, reasoning: st.reasoning });
      var completed = { text: st.answer, title: st.title, reasoning: st.reasoning };
      if (st.image) completed.image = st.image; // Create Image tool → generate-image ui-component payload
      emitJob(jobId, "completed", completed);
    }

    // returns true when this data frame terminates the stream (DONE or error frame)
    function handleData(payload) {
      var trimmed = String(payload || "").trim();
      if (!trimmed) return false;
      if (trimmed === "[DONE]") return true;
      if (trimmed === "[PING]") return false;
      if (trimmed.indexOf("[CHAT_TITLE:") === 0) {
        st.title = trimmed.slice(12, trimmed.length - 1);
        return false;
      }
      var frame;
      try { frame = JSON.parse(trimmed); } catch (e) { return false; }
      if (!frame || typeof frame !== "object") return false;
      if (frame.action === "error") {
        failJob(jobId, st, typeof frame.status === "number" ? frame.status : 200, JSON.stringify(frame), true, false);
        return true;
      }
      if (frame.role === "assistant" && typeof frame.message === "string" && frame.message.length) {
        st.answer += frame.message;
        emitDelta(false);
      } else if (frame.role === "reasoning" && typeof frame.text === "string" && frame.text.length) {
        // Reasoning mode (reasoningEffort low/medium): role:"reasoning" text-delta frames
        st.reasoning += frame.text;
        emitDelta(false);
      } else if (frame.role === "ui-component" && frame.name === "generate-image" &&
                 frame.data && typeof frame.data === "object") {
        // Create Image tool: final frame carries the generated image as base64 (status:"success")
        if (frame.data.status === "success" && typeof frame.data.b64Image === "string" && frame.data.b64Image.length) {
          st.image = {
            b64: frame.data.b64Image,
            format: String(frame.data.format || "jpeg"),
            width: Number(frame.data.width) || 0,
            height: Number(frame.data.height) || 0,
            model: String(frame.data.imageModelDisplayName || "")
          };
        }
      }
      return false;
    }

    function pump() {
      return reader.read().then(function (chunk) {
        if (st.cancelled) {
          try { if (st.stallTimer) clearTimeout(st.stallTimer); } catch (e) {}
          try { reader.cancel(); } catch (e) {}
          delete activeJobs[jobId];
          return;
        }
        if (chunk.done) {
          try { if (st.stallTimer) clearTimeout(st.stallTimer); } catch (e) {}
          // Stream closed. Trailing text without a final newline is not a complete frame.
          if (activeJobs[jobId] === st) {
            failJob(jobId, st, 0, JSON.stringify({ type: "ERR_STREAM_NETWORK", message: "Stream closed before [DONE]" }), false, true);
          }
          return;
        }
        armStall();
        if (decoder) buf += decoder.decode(chunk.value, { stream: true });
        else {
          var s = "";
          var bytes = chunk.value;
          for (var b = 0; b < bytes.length; b++) s += String.fromCharCode(bytes[b]);
          buf += s;
        }
        var idx;
        while ((idx = buf.indexOf("\n")) >= 0) {
          var line = buf.slice(0, idx);
          buf = buf.slice(idx + 1);
          if (line.charAt(line.length - 1) === "\r") line = line.slice(0, -1);
          if (line.indexOf("data:") !== 0) continue;
          var payload = line.slice(5);
          if (payload.charAt(0) === " ") payload = payload.slice(1);
          var terminal = handleData(payload);
          if (terminal) {
            try { reader.cancel(); } catch (e) {}
            finishCompleted();
            return;
          }
        }
        return pump();
      });
    }

    return pump().catch(function (e) {
      if (st.cancelled) { delete activeJobs[jobId]; return; }
      failJob(jobId, st, 0, JSON.stringify({ type: "ERR_STREAM_NETWORK", message: String((e && e.message) || e) }), false, true);
    });
  }

  function runChat(jobId, args, st) {
    emitJob(jobId, "submitting", {});
    ensureProof().then(function (proof) {
      if (st.cancelled) { delete activeJobs[jobId]; return; }
      var feVer = (window.__DDG_BE_VERSION__ || "dev") + "-" + (window.__DDG_FE_CHAT_HASH__ || "hash");
      var signals = b64Json({ start: Date.now(), events: [], end: 0 });
      var body = {
        model: args.model,
        messages: args.messages,
        canUseTools: false,
        canUseApproxLocation: false,
        canDelegateImageGeneration: !!args.createImage,
        canUseWebSearch: !!args.canUseWebSearch,
        canUploadFiles: false,
        canShowGreeting: false,
        canShowQuestionCards: false
      };
      // Reasoning mode: Fast → "none", Reasoning → "low"/"medium" (omitted for general models like Mistral)
      if (typeof args.reasoningEffort === "string" && args.reasoningEffort) {
        body.reasoningEffort = args.reasoningEffort;
      }
      // Tools menu (live-verified request shapes):
      //   Create Image  → metadata.toolChoice = {GenerateImage:true} + canDelegateImageGeneration:true
      //   Web Search    → canUseWebSearch:true + metadata.canUseWebSearch:true
      //   Customize     → metadata.customization = flat {tone?, length?, additionalInstructions?}
      var meta = {};
      if (args.createImage) meta.toolChoice = { GenerateImage: true };
      if (args.canUseWebSearch) meta.canUseWebSearch = true;
      if (args.customization && typeof args.customization === "object") meta.customization = args.customization;
      if (Object.keys(meta).length) body.metadata = meta;
      var opts = {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "accept": "text/event-stream",
          "x-fe-version": feVer,
          "x-fe-signals": signals,
          "X-Vqd-Hash-1": proof
        },
        body: JSON.stringify(body),
        credentials: "include",
        cache: "no-store"
      };
      if (st.controller) opts.signal = st.controller.signal;

      // Response-headers timeout: a stalled proxy must fail the turn (retryable) instead of
      // leaving the chat bubble on "Thinking…" for minutes.
      var headerTimer = null;
      if (st.controller) {
        headerTimer = setTimeout(function () {
          if (activeJobs[jobId] !== st) return;
          st.abortReason = "Duck.ai sent no response within 30s";
          try { st.controller.abort(); } catch (e) {}
        }, 30000);
      }
      function clearHeaderTimer() {
        if (headerTimer) { clearTimeout(headerTimer); headerTimer = null; }
      }

      return fetch("/duckchat/v1/chat", opts).then(function (res) {
        clearHeaderTimer();
        var nextCh = null;
        try { nextCh = res.headers.get("x-vqd-hash-1"); } catch (e) {}
        if (nextCh) state.challenge = nextCh; else state.challenge = "";
        state.proof = "";
        if (res.status !== 200) {
          return res.text().then(function (txt) { failJob(jobId, st, res.status, txt, false, false); });
        }
        var ctype = "";
        try { ctype = res.headers.get("content-type") || ""; } catch (e) {}
        if (ctype.indexOf("text/event-stream") === -1) {
          return res.text().then(function (txt) { failJob(jobId, st, res.status, txt, false, false); });
        }
        emitJob(jobId, "accepted", { model: args.model });
        return readStream(jobId, res, st);
      }, function (err) {
        clearHeaderTimer();
        throw err;
      });
    }).catch(function (e) {
      if (st.cancelled) { delete activeJobs[jobId]; return; }
      if (activeJobs[jobId] !== st) return;
      var msg = st.abortReason || String((e && e.message) || e);
      failJob(jobId, st, 0, JSON.stringify({ type: "ERR_STREAM_NETWORK", message: msg }), false, true);
    });
  }

  // ───────────────────────────── bridge surface ─────────────────────────────

  window.__DuckBridge = {
    __installed: true,
    configure: function (jsonCfg) {
      try {
        var c = typeof jsonCfg === "string" ? JSON.parse(jsonCfg) : jsonCfg;
        if (c && c.token) boot.token = c.token;
      } catch (e) {}
      notifyReady();
    },
    initSession: function (callId) {
      fetchStatusRaw().then(function (r) {
        reply(callId, true, { httpStatus: r.httpStatus, body: r.body });
      }).catch(function (e) {
        reply(callId, false, { message: String((e && e.message) || e) });
      });
    },
    refreshStatus: function (callId) {
      fetchStatusRaw().then(function (r) {
        reply(callId, true, { httpStatus: r.httpStatus, body: r.body });
      }).catch(function (e) {
        reply(callId, false, { message: String((e && e.message) || e) });
      });
    },
    startChat: function (argsJson, callId) {
      var args;
      try { args = typeof argsJson === "string" ? JSON.parse(argsJson) : argsJson; } catch (e) {
        reply(callId, false, { message: "Bad startChat args" });
        return;
      }
      if (!args || !args.jobId || !args.model || !Array.isArray(args.messages) || !args.messages.length) {
        reply(callId, false, { message: "Missing jobId, model or messages" });
        return;
      }
      if (activeJobs[args.jobId] && !activeJobs[args.jobId].cancelled) {
        reply(callId, true, { started: true, duplicate: true });
        return;
      }
      var st = {
        cancelled: false,
        controller: null,
        answer: "",
        reasoning: "",
        title: "",
        image: null,
        lastDeltaAt: 0,
        pendingDelta: false,
        stallTimer: null,
        abortReason: ""
      };
      try { if (typeof AbortController !== "undefined") st.controller = new AbortController(); } catch (e) {}
      activeJobs[args.jobId] = st;
      reply(callId, true, { started: true });
      runChat(args.jobId, args, st);
    },
    cancelJob: function (jobId, callId) {
      var st = activeJobs[jobId];
      if (st) {
        st.cancelled = true;
        try { if (st.stallTimer) clearTimeout(st.stallTimer); } catch (e) {}
        try { if (st.controller) st.controller.abort(); } catch (e) {}
        delete activeJobs[jobId];
      }
      reply(callId, true, { cancelled: !!st });
    },
    fetchPublicIp: function (callId) {
      fetch("https://api.ipify.org?format=json", { mode: "cors", cache: "no-store" })
        .then(function (r) { return r.json(); })
        .then(function (j) { reply(callId, true, { ip: j.ip || "" }); })
        .catch(function (e) { reply(callId, false, { message: String(e), ip: "" }); });
    }
  };

  notifyReady();
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", notifyReady, { once: true });
  }
})();
