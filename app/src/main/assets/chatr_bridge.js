/*
 * Chatr Studio — in-page WebView bridge for thechatr.ai Playground backend.
 * Runs inside https://thechatr.ai origin context:
 *  - Uses session cookies automatically (credentials: "include").
 *  - Signs requests exactly like the site's axios interceptor (module 73014 + 77319.gs).
 *  - Persists nothing secret; native app owns chat history and images.
 */
(function () {
  "use strict";

  var boot = window.__CHATR_BOOTSTRAP__ || {};
  var prev = window.__ChatrBridge;

  // Pre-seed dreampal_device_seed_v5 before the site's fingerprint module (60693) reads it.
  // Module 60693 checks localStorage then cookie first and returns an existing seed verbatim.
  // Disable Service Workers permanently for this WebView session so Chatr's Workbox PWA worker
  // never intercepts /api/playground requests with cached responses or stale no-response errors.
  try {
    if (window.navigator && navigator.serviceWorker) {
      try {
        navigator.serviceWorker.getRegistrations().then(function (regs) {
          var unreg = (regs || []).map(function (r) { try { return r.unregister(); } catch (e) { return Promise.resolve(false); } });
          return Promise.all(unreg);
        }).then(function () {
          if (window.caches && caches.keys) {
            return caches.keys().then(function (keys) {
              return Promise.all((keys || []).map(function (k) { return caches.delete(k); }));
            });
          }
        }).then(function () {
          if (navigator.serviceWorker.controller) {
            try {
              if (!window.sessionStorage.getItem("__chatr_sw_purged_once")) {
                window.sessionStorage.setItem("__chatr_sw_purged_once", "1");
                window.location.reload();
              }
            } catch (e) {}
          }
        });
      } catch (e) {}
      try {
        navigator.serviceWorker.register = function () {
          return Promise.resolve({ unregister: function () { return Promise.resolve(true); }, scope: location.origin + "/" });
        };
      } catch (e) {}
    }
  } catch (e) {}

  if (boot.clearSessionStorage) {
    try { window.sessionStorage.clear(); } catch (e) {}
  }

  if (boot.deviceSeed) {
    try { window.localStorage.setItem("dreampal_device_seed_v5", boot.deviceSeed); } catch (e) {}
    try {
      document.cookie = "dreampal_device_seed_v5=" + boot.deviceSeed + "; path=/; max-age=31536000; SameSite=Lax";
    } catch (e) {}
  }

  // Synchronous SHA-256 (verified against Node crypto) so signing never needs async crypto.subtle.
  function sha256Hex(ascii) {
    var K = [
      0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
      0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
      0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
      0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
      0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
      0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
      0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
      0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
    ];
    function rotr(x, n) { return (x >>> n) | (x << (32 - n)); }
    var bytes = [];
    var str = unescape(encodeURIComponent(String(ascii)));
    for (var i = 0; i < str.length; i++) bytes.push(str.charCodeAt(i) & 0xff);
    var bitLen = bytes.length * 8;
    bytes.push(0x80);
    while ((bytes.length % 64) !== 56) bytes.push(0);
    bytes.push(0, 0, 0, 0);
    bytes.push((bitLen >>> 24) & 0xff, (bitLen >>> 16) & 0xff, (bitLen >>> 8) & 0xff, bitLen & 0xff);

    var H0 = 0x6a09e667, H1 = 0xbb67ae85, H2 = 0x3c6ef372, H3 = 0xa54ff53a,
        H4 = 0x510e527f, H5 = 0x9b05688c, H6 = 0x1f83d9ab, H7 = 0x5be0cd19;
    var w = new Array(64);

    for (var block = 0; block < bytes.length; block += 64) {
      for (var t = 0; t < 16; t++) {
        var j = block + t * 4;
        w[t] = ((bytes[j] << 24) | (bytes[j + 1] << 16) | (bytes[j + 2] << 8) | bytes[j + 3]) >>> 0;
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
        var temp1 = (h + S1 + ch + K[r] + w[r]) >>> 0;
        var S0 = (rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) >>> 0;
        var maj = ((a & b) ^ (a & c) ^ (b & c)) >>> 0;
        var temp2 = (S0 + maj) >>> 0;
        h = g; g = f; f = e; e = (d + temp1) >>> 0;
        d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
      }
      H0 = (H0 + a) >>> 0; H1 = (H1 + b) >>> 0; H2 = (H2 + c) >>> 0; H3 = (H3 + d) >>> 0;
      H4 = (H4 + e) >>> 0; H5 = (H5 + f) >>> 0; H6 = (H6 + g) >>> 0; H7 = (H7 + h) >>> 0;
    }
    return [H0, H1, H2, H3, H4, H5, H6, H7].map(function (n) {
      return ("00000000" + n.toString(16)).slice(-8);
    }).join("");
  }

  var RESOURCE_PREFIXES = [
    "https://cdn.thechatr.ai",
    "https://cdn.lovery.ai",
    "https://fast-lovery.s3.us-west-2.amazonaws.com",
    "https://fast-lovery.s3.amazonaws.com"
  ];

  function normalizeOne(val) {
    if (typeof val === "string") {
      if (!val || val.indexOf("@resource/") === 0) return val;
      var out = val;
      for (var i = 0; i < RESOURCE_PREFIXES.length; i++) {
        var p = RESOURCE_PREFIXES[i];
        var idx = out.indexOf(p);
        if (idx !== -1) {
          var rest = out.slice(idx + p.length);
          var pathPart = rest;
          // Capture path segment like site regex (/[^\s"'<>]*)?)
          var m = rest.match(/^\/[^\s"'<>]*/);
          var tail = rest;
          if (m) {
            pathPart = m[0];
            tail = rest.slice(pathPart.length);
          } else {
            pathPart = "/";
            tail = "";
          }
          pathPart = pathPart.replace(/^\/+/, "");
          out = out.slice(0, idx) + "@resource/" + pathPart + tail;
          break;
        }
      }
      return out;
    }
    if (Array.isArray(val)) return val.map(normalizeOne);
    if (val && typeof val === "object") {
      var o = {};
      Object.keys(val).forEach(function (k) { o[k] = normalizeOne(val[k]); });
      return o;
    }
    return val;
  }

  function cleanUndefined(obj) {
    var o = {};
    Object.keys(obj).forEach(function (k) {
      if (obj[k] !== undefined) o[k] = obj[k];
    });
    return o;
  }

  function gs(obj) {
    var keys = Object.keys(obj).sort();
    var s = "x";
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      s = s + k + obj[k];
    }
    return sha256Hex(s + boot.salt).substr(3, 17);
  }

  function sleep(ms) {
    return new Promise(function (resolve) { setTimeout(resolve, ms); });
  }

  function newRequestId(len) {
    var n = len || 21;
    var arr = new Uint8Array(n);
    if (window.crypto && window.crypto.getRandomValues) {
      window.crypto.getRandomValues(arr);
    } else {
      for (var z = 0; z < n; z++) arr[z] = Math.floor(Math.random() * 256);
    }
    var out = "";
    for (var i = 0; i < n; i++) {
      var t = arr[i] & 63;
      if (t < 36) out += t.toString(36);
      else if (t < 62) out += (t - 26).toString(36).toUpperCase();
      else if (t > 62) out += "-";
      else out += "_";
    }
    return out;
  }

  function fullResourceUrl(u) {
    if (!u || typeof u !== "string") return "";
    var s = u.trim();
    if (!s) return "";
    if (s.indexOf("@resource/") === 0) {
      var rel = s.slice("@resource/".length).replace(/^\/+/, "");
      return (boot.cdnBase || "https://cdn.thechatr.ai").replace(/\/+$/, "") + "/" + rel;
    }
    if (s.indexOf("https://fast-lovery.s3") !== -1) {
      try {
        var parsed = new URL(s);
        return (boot.cdnBase || "https://cdn.thechatr.ai") + parsed.pathname;
      } catch (e) { return s; }
    }
    if (s.indexOf("http") !== 0 && s.indexOf("/") === 0) {
      return window.location.origin + s;
    }
    return s;
  }

  function nativeReady() {
    return typeof window.AndroidBridge !== "undefined" && window.AndroidBridge !== null;
  }

  function reply(callId, ok, payloadObj) {
    if (!callId) return;
    var str = typeof payloadObj === "string" ? payloadObj : JSON.stringify(payloadObj == null ? {} : payloadObj);
    var tries = 0;
    function attempt() {
      if (nativeReady()) {
        try {
          window.AndroidBridge.onBridgeResult(String(callId), !!ok, str || "{}");
          return;
        } catch (e) {}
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
        try {
          window.AndroidBridge.onJobEvent(String(boot.token || ""), String(jobId), String(type), str);
          return;
        } catch (e) {}
      }
      if (tries++ < 30) setTimeout(attempt, 100);
    }
    attempt();
  }

  function notifyReady() {
    var tries = 0;
    function attempt() {
      if (nativeReady()) {
        try {
          window.AndroidBridge.onBridgeReady(String(boot.token || ""));
          return;
        } catch (e) {}
      }
      if (tries++ < 50) setTimeout(attempt, 100);
    }
    attempt();
  }

  function signedFetch(method, path, params, body) {
    var m = String(method || "GET").toLowerCase();
    var url = path;
    var headers = {
      "Accept": "application/json, text/plain, */*",
      "timezone_offset": String(new Date().getTimezoneOffset())
    };
    var fetchOpts = {
      method: method,
      headers: headers,
      credentials: "include",
      cache: "no-store"
    };
    if (m === "get") {
      var p = {};
      if (params) {
        Object.keys(params).forEach(function (k) {
          if (params[k] !== undefined && params[k] !== null) p[k] = params[k];
        });
      }
      p.ts = Date.now();
      var cleanP = cleanUndefined(normalizeOne(p));
      // Ensure keys we sign are the exact keys we send.
      Object.keys(p).forEach(function (k) { delete p[k]; });
      Object.keys(cleanP).forEach(function (k) { p[k] = cleanP[k]; });
      p.s = gs(p);
      var qs = [];
      Object.keys(p).forEach(function (k) {
        var v = p[k];
        if (v === undefined || v === null) return;
        var vs = (typeof v === "object") ? JSON.stringify(v) : String(v);
        qs.push(encodeURIComponent(k) + "=" + encodeURIComponent(vs));
      });
      url = path + (path.indexOf("?") >= 0 ? "&" : "?") + qs.join("&");
    } else {
      var o = JSON.parse(JSON.stringify(body || {}));
      o.ts = Date.now();
      o = cleanUndefined(o);
      o = normalizeOne(o);
      o.s = gs(o);
      headers["Content-Type"] = "application/json";
      fetchOpts.body = JSON.stringify(o);
    }
    return fetch(url, fetchOpts).then(function (res) {
      return res.text().then(function (txt) {
        var parsed = null;
        try { parsed = JSON.parse(txt); } catch (e) { parsed = { raw: txt.slice(0, 500) }; }
        return { status: res.status, ok: res.ok, data: parsed };
      });
    });
  }

  function extractQuota(data, fallbackProjectId) {
    return {
      projectId: (data && data.project && data.project.id) || (fallbackProjectId || cfg.projectId || 0),
      remaining: (data && typeof data.remaining === "number") ? data.remaining : null,
      pendingTrials: (data && typeof data.pending_trials === "number") ? data.pending_trials : 0,
      trialResetAt: (data && typeof data.trial_reset_at === "number") ? data.trial_reset_at : null
    };
  }

  function notifyQuota(q) {
    if (q && q.remaining !== null && typeof q.remaining !== "undefined") {
      emitJob("__session__", "quota", q);
    }
  }

  var cfg = {
    projectId: Number(boot.projectId || 0)
  };

  var activeJobs = {}; // jobId -> { cancelled, creationId, projectId }

  function ensureProject(forceReload) {
    if (!forceReload && cfg.projectId) return Promise.resolve(cfg.projectId);
    return signedFetch("GET", "/api/playground/projects", { scope: "all", type: "image" }, null).then(function (r) {
      if (r.status !== 200 || !r.data) {
        throw new Error("Projects request failed (" + r.status + "): " + JSON.stringify(r.data).slice(0, 200));
      }
      var d = r.data;
      var pid = 0;
      var rows = Array.isArray(d.rows) ? d.rows : [];
      // Server-selected project is authoritative for the current session.
      if (d.selected && d.selected.id) {
        pid = Number(d.selected.id);
      }
      if (!pid && rows.length) {
        var preferred = rows.filter(function (row) { return row.is_default; })[0] || rows[0];
        pid = Number(preferred.id);
      }
      if (!pid) throw new Error("No guest playground project returned by server");
      cfg.projectId = pid;
      try { window.sessionStorage.setItem("chatr:playground:project:guest", String(pid)); } catch (e) {}
      return pid;
    });
  }

  function initSession() {
    // Strict sequential order: get_login binds/rotates session cookie FIRST, then projects are
    // read/created under that final session cookie so create_v3 never sees a foreign project_id.
    return signedFetch("GET", "/api/user/get_login", { device_uuid: boot.deviceSeed }, null)
      .catch(function () { return { status: 0, data: null }; })
      .then(function (loginRes) {
        return ensureProject(true).then(function (pid) {
          return signedFetch("GET", "/api/playground/creations", { project_id: pid }, null).then(function (cre) {
            var q = extractQuota(cre.data, pid);
            notifyQuota(q);
            var loginFlag = loginRes && loginRes.data ? loginRes.data.login : null;
            var signedIn = !!(loginFlag && typeof loginFlag === "object" && (loginFlag.id || loginFlag.user_id));
            return {
              ok: cre.status === 200,
              status: cre.status,
              projectId: pid,
              remaining: q.remaining,
              pendingTrials: q.pendingTrials,
              trialResetAt: q.trialResetAt,
              signedIn: signedIn,
              message: cre.status !== 200 ? (cre.data && cre.data.message) : null
            };
          });
        });
      });
  }

  function refreshQuota() {
    return ensureProject(false).then(function (pid) {
      return signedFetch("GET", "/api/playground/creations", { project_id: pid }, null).then(function (r) {
        var q = extractQuota(r.data, pid);
        notifyQuota(q);
        return { ok: r.status === 200, projectId: pid, remaining: q.remaining, pendingTrials: q.pendingTrials, trialResetAt: q.trialResetAt };
      });
    });
  }

  var ACTIVE_ROW_STATES = ["pending", "processing", "queued", "running", "starting", "in_progress"];

  function runJob(jobId, args, st) {
    ensureProject(false).then(function (pid) {
      st.projectId = pid;
      var rid = newRequestId(21);
      st.requestId = rid;
      if (st.cancelled) return;
      emitJob(jobId, "submitting", { requestId: rid });

      var imageUrls = Array.isArray(args.imageUrls) ? args.imageUrls : [];
      var srcIds = Array.isArray(args.referenceSourceIds) ? args.referenceSourceIds.map(Number).filter(function (n) { return n > 0; }) : [];
      var effMode = args.mode || (imageUrls.length ? "image_edit" : "txt2img");
      var body = {
        request_id: rid,
        project_id: pid,
        mode: effMode,
        model: args.model || "qwen_2.1_nsfw",
        prompt: args.prompt || "",
        resolution: args.resolution || "1k",
        aspect_ratio: args.aspectRatio || "1:1",
        image_urls: imageUrls,
        auto_optimize_prompt: !!args.autoOptimize
      };
      if (srcIds.length) body.reference_source_ids = srcIds;

      function handleCreateResponse(res, bodyObj, isRetry) {
        if (st.cancelled) return;
        var d = res.data || {};
        // If project_id was stale relative to the active session, re-resolve project once and retry inline (no route switch).
        if (res.status === 404 && !isRetry) {
          cfg.projectId = 0;
          try { window.sessionStorage.removeItem("chatr:playground:project:guest"); } catch (e) {}
          ensureProject(true).then(function (newPid) {
            var b2 = Object.assign({}, bodyObj, { project_id: newPid, request_id: newRequestId(21) });
            st.projectId = newPid;
            st.requestId = b2.request_id;
            signedFetch("POST", "/api/playground/image/create_v3", null, b2).then(function (res2) {
              handleCreateResponse(res2, b2, true);
            }).catch(function (e2) {
              handleCreateError(e2);
            });
          }).catch(function (e3) { handleCreateError(e3); });
          return;
        }
        if ((res.status === 200 || res.status === 202) && d.image && d.image.id) {
          st.creationId = Number(d.image.id);
          var q = extractQuota(d, bodyObj.project_id);
          notifyQuota(q);
          emitJob(jobId, "accepted", {
            creationId: st.creationId,
            projectId: bodyObj.project_id,
            requestId: bodyObj.request_id,
            remaining: q.remaining,
            pendingTrials: q.pendingTrials,
            trialResetAt: q.trialResetAt,
            status: d.image.status
          });
          pollLoop(jobId, st);
        } else {
          var code = d.code || null;
          var msg = d.message || ("Generation request failed (HTTP " + res.status + ")");
          var limitHit = false;
          if (typeof d.remaining === "number") {
            notifyQuota(extractQuota(d, bodyObj.project_id));
            if (d.remaining === 0) limitHit = true;
          }
          if (code === "REGISTRATION_REQUIRED" || code === "TRIAL_LIMIT_EXCEEDED" ||
              code === "LIMIT_EXCEEDED" || code === "DAILY_LIMIT_EXCEEDED" || code === "DAILY_FREE_LIMIT" || res.status === 429) {
            limitHit = true;
          }
          if (code === "INSUFFICIENT_CREDIT") limitHit = true;

          emitJob(jobId, "error", {
            status: res.status,
            code: code,
            message: msg,
            limitHit: limitHit,
            remaining: typeof d.remaining === "number" ? d.remaining : null,
            pendingTrials: typeof d.pending_trials === "number" ? d.pending_trials : null,
            trialResetAt: typeof d.trial_reset_at === "number" ? d.trial_reset_at : null
          });
          delete activeJobs[jobId];
        }
      }

      function handleCreateError(err) {
        if (st.cancelled) { delete activeJobs[jobId]; return; }
        emitJob(jobId, "error", {
          status: 0,
          code: "NETWORK_ERROR",
          message: String((err && err.message) || err),
          limitHit: false,
          retryable: true
        });
        delete activeJobs[jobId];
      }

      signedFetch("POST", "/api/playground/image/create_v3", null, body)
        .then(function (res) { handleCreateResponse(res, body, false); })
        .catch(handleCreateError);
    }).catch(function (err) {
      if (!st.cancelled) {
        emitJob(jobId, "error", {
          status: 0,
          code: "PROJECT_INIT_FAILED",
          message: String((err && err.message) || err),
          limitHit: false,
          retryable: true
        });
      }
      delete activeJobs[jobId];
    });
  }

  function pollLoop(jobId, st) {
    var startAt = Date.now();
    var maxMs = 8 * 60 * 1000;
    var lastStatus = "";
    var lastEmitAt = 0;

    function tick() {
      if (st.cancelled) { delete activeJobs[jobId]; return; }
      if (Date.now() - startAt > maxMs) {
        emitJob(jobId, "failed", { code: "POLL_TIMEOUT", message: "Timed out waiting for image result." });
        delete activeJobs[jobId];
        return;
      }
      signedFetch("GET", "/api/playground/creations", { ids: String(st.creationId), project_id: st.projectId }, null)
        .then(function (r) {
          if (st.cancelled) { delete activeJobs[jobId]; return; }
          if (r.status === 200 && r.data) {
            var d = r.data;
            if (typeof d.remaining === "number") notifyQuota(extractQuota(d, st.projectId));
            var rows = Array.isArray(d.rows) ? d.rows : [];
            var row = rows.filter(function (x) { return Number(x.id) === Number(st.creationId); })[0];
            if (row) {
              var now = Date.now();
              if (row.status !== lastStatus || now - lastEmitAt > 15000) {
                lastStatus = row.status;
                lastEmitAt = now;
                emitJob(jobId, "progress", {
                  creationId: st.creationId,
                  status: row.status,
                  progress: typeof row.progress === "number" ? row.progress : null,
                  queuePosition: row.queue_position || row.position || null
                });
              }
              if (row.status === "completed") {
                var imgs = [];
                if (typeof row.images === "string" && row.images) {
                  imgs = row.images.split(",").map(function (s) { return s.trim(); }).filter(Boolean);
                } else if (Array.isArray(row.images)) {
                  imgs = row.images.map(function (x) { return (typeof x === "string" ? x : (x && (x.url || x.src))) || ""; }).filter(Boolean);
                }
                if (!imgs.length && row.image_url && typeof row.image_url === "string") imgs = [row.image_url];
                var fullUrls = imgs.map(fullResourceUrl).filter(Boolean);
                emitJob(jobId, "completed", {
                  creationId: st.creationId,
                  urls: fullUrls,
                  remaining: typeof d.remaining === "number" ? d.remaining : null,
                  prompt: row.prompt || "",
                  model: row.model || "",
                  aspectRatio: row.aspect_ratio || "",
                  resolution: row.resolution || "",
                  generationRequest: row.generation_request || null
                });
                delete activeJobs[jobId];
                return;
              }
              if (ACTIVE_ROW_STATES.indexOf(row.status) === -1) {
                emitJob(jobId, "failed", {
                  code: row.failure_code || "GENERATION_FAILED",
                  message: row.failure_message || "Generation failed on server."
                });
                delete activeJobs[jobId];
                return;
              }
            }
          }
          setTimeout(tick, 5000); // Matches site QUEUE_POLL_MS = 5000
        })
        .catch(function () {
          if (!st.cancelled) setTimeout(tick, 6000);
        });
    }

    setTimeout(tick, 3500);
  }

  window.__ChatrBridge = {
    __installed: true,
    configure: function (jsonCfg) {
      try {
        var c = typeof jsonCfg === "string" ? JSON.parse(jsonCfg) : jsonCfg;
        if (c.deviceSeed) {
          boot.deviceSeed = c.deviceSeed;
          try { window.localStorage.setItem("dreampal_device_seed_v5", c.deviceSeed); } catch (e) {}
          try { document.cookie = "dreampal_device_seed_v5=" + c.deviceSeed + "; path=/; max-age=31536000; SameSite=Lax"; } catch (e) {}
        }
        if (c.token) boot.token = c.token;
        if (c.salt) boot.salt = c.salt;
        if (typeof c.projectId === "number") cfg.projectId = c.projectId;
      } catch (e) {}
      notifyReady();
    },
    initSession: function (callId) {
      initSession().then(function (r) { reply(callId, true, r); })
        .catch(function (e) { reply(callId, false, { message: String((e && e.message) || e) }); });
    },
    refreshQuota: function (callId) {
      refreshQuota().then(function (r) { reply(callId, true, r); })
        .catch(function (e) { reply(callId, false, { message: String((e && e.message) || e) }); });
    },
    startGeneration: function (argsJson, callId) {
      try {
        var args = typeof argsJson === "string" ? JSON.parse(argsJson) : argsJson;
        if (!args || !args.jobId || !args.prompt) {
          reply(callId, false, { message: "Missing jobId or prompt" });
          return;
        }
        if (activeJobs[args.jobId] && !activeJobs[args.jobId].cancelled) {
          reply(callId, true, { started: true, duplicate: true });
          return;
        }
        var st = { cancelled: false, creationId: 0, projectId: cfg.projectId, requestId: "" };
        activeJobs[args.jobId] = st;
        reply(callId, true, { started: true });
        runJob(args.jobId, args, st);
      } catch (e) {
        reply(callId, false, { message: String((e && e.message) || e) });
      }
    },
    prepareUpload: function (metaJson, callId) {
      var meta = {};
      try { meta = typeof metaJson === "string" ? JSON.parse(metaJson) : metaJson; } catch (e) {}
      var body = {
        content_type: meta.contentType || "image/jpeg",
        filename: meta.filename || "image.jpg",
        mode: meta.mode || "image_edit"
      };
      signedFetch("POST", "/api/playground/upload", null, body)
        .then(function (r) {
          var d = r.data || {};
          if ((r.status === 200 || r.status === 201) && d.upload_url && d.upload_id) {
            reply(callId, true, {
              ok: true,
              uploadUrl: d.upload_url,
              uploadId: d.upload_id,
              resourceUrl: d.resource_url || d.image_url || ""
            });
          } else {
            var rem = typeof d.remaining === "number" ? d.remaining : null;
            var limit = d.code === "DAILY_FREE_LIMIT" || d.code === "TRIAL_LIMIT_EXCEEDED" ||
              d.code === "LIMIT_EXCEEDED" || d.code === "REGISTRATION_REQUIRED" ||
              r.status === 429 || rem === 0;
            if (typeof d.remaining === "number") notifyQuota(extractQuota(d, cfg.projectId));
            reply(callId, true, {
              ok: false,
              status: r.status,
              code: d.code || "",
              message: d.message || ("Upload init failed (" + r.status + ")"),
              limitHit: limit,
              remaining: rem
            });
          }
        })
        .catch(function (e) {
          reply(callId, true, { ok: false, status: 0, code: "NETWORK_ERROR", message: String((e && e.message) || e), limitHit: false });
        });
    },
    completeUpload: function (uploadId, callId) {
      signedFetch("POST", "/api/playground/upload/complete", null, { id: Number(uploadId) })
        .then(function (r) {
          var d = r.data || {};
          if ((r.status === 200 || r.status === 201) && d.asset && d.asset.url) {
            reply(callId, true, { ok: true, asset: d.asset });
          } else {
            reply(callId, true, {
              ok: false,
              status: r.status,
              code: d.code || "",
              message: d.message || ("Upload processing failed (" + r.status + ")")
            });
          }
        })
        .catch(function (e) {
          reply(callId, true, { ok: false, status: 0, code: "NETWORK_ERROR", message: String((e && e.message) || e) });
        });
    },
    cancelJob: function (jobId, callId) {
      var st = activeJobs[jobId];
      if (st) {
        st.cancelled = true;
        delete activeJobs[jobId];
      }
      reply(callId, true, { cancelled: !!st });
    },
    signImageUrl: function (url, callId) {
      var clean = url;
      try {
        if (url.indexOf("@resource/") === 0) clean = fullResourceUrl(url);
        var u = new URL(clean, window.location.origin);
        clean = u.origin + u.pathname;
      } catch (e) {}
      signedFetch("GET", "/api/upload/get_signed_url", { url: clean }, null)
        .then(function (r) {
          var signed = (r.data && r.data.data && typeof r.data.data === "string") ? r.data.data : url;
          reply(callId, true, { url: signed });
        })
        .catch(function () { reply(callId, true, { url: url }); });
    },
    fetchPublicIp: function (callId) {
      fetch("https://api.ipify.org?format=json", { mode: "cors", cache: "no-store" })
        .then(function (r) { return r.json(); })
        .then(function (j) { reply(callId, true, { ip: j.ip || "" }); })
        .catch(function (e) { reply(callId, false, { message: String(e), ip: "" }); });
    },
    _testSign: function (obj) { return gs(obj); },
    _testSha256: function (s) { return sha256Hex(s); }
  };

  // Expose previous object compatibility if script re-evaluated on same document.
  if (prev && prev !== window.__ChatrBridge && prev.activeJobsRef) {
    // no-op safeguard
  }

  notifyReady();
  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", notifyReady, { once: true });
  }
})();
