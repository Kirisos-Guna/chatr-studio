// Host-side mock harness for DuckLimitRecoveryInstrumentedTest (run on the machine hosting the emulator).
//
//   node test_harness/duck_mock_server.mjs
//
// Emulator reaches these through 10.0.2.2:
//   :8791  mock duck.ai origin — identity "direct"
//            - GET  /                         → minimal page (sets __DDG_BE_VERSION__ / __DDG_FE_CHAT_HASH__)
//            - GET  /duckchat/v1/status       → issues x-vqd-hash-1 JSA challenge + {statusV2:0}
//                                               (after the limit: statusV2:1 + blocked fixed-cost window)
//            - POST /duckchat/v1/chat         → verifies the solved X-Vqd-Hash-1 proof
//                                               → HTTP 429 {action:"error",type:"ERR_USER_LIMIT",fixedCostWindowUsage:{...}}
//   :8792  minimal HTTP forward proxy — identity "fresh"
//            - receives absolute-form requests (GET http://10.0.2.2:8791/duckchat/v1/status HTTP/1.1)
//            - same page / status / chat endpoints, but available → 200 SSE "Recovered after limit."
//   /__stats and /__reset on both ports for test assertions.
import http from "node:http";
import crypto from "node:crypto";

const DIRECT_PORT = 8791;
const PROXY_PORT = 8792;
// Emulator reaches the host as 10.0.2.2. Overridable to pre-verify the bridge from a real browser on the host
// (e.g. DUCK_MOCK_ORIGIN=http://192.168.1.50:8791 node test_harness/duck_mock_server.mjs).
const ORIGIN = process.env.DUCK_MOCK_ORIGIN || `http://10.0.2.2:${DIRECT_PORT}`;

let challengeSeq = 0;

function makeChallenge() {
  challengeSeq++;
  const id = "mock-challenge-" + challengeSeq + "-" + Math.random().toString(36).slice(2, 8);
  const rawHashes = ["mock-ua-signal-" + challengeSeq, String(1000 + challengeSeq), String(2000 + challengeSeq)];
  const js =
    `(async function(){return {server_hashes:["server-hash-a-${challengeSeq}","server-hash-b-${challengeSeq}"],` +
    `client_hashes:${JSON.stringify(rawHashes)},signals:{},` +
    `meta:{v:"4",challenge_id:${JSON.stringify(id)},timestamp:${JSON.stringify(String(Date.now()))},debug:"M"}}})()`;
  return { id, rawHashes, b64: Buffer.from(js, "utf8").toString("base64") };
}

function expectedClientHashes(rawHashes) {
  return rawHashes.map((s) => crypto.createHash("sha256").update(s).digest("base64"));
}

function createIdentity(name) {
  return {
    name,
    lastChallenge: null,
    limited: false,
    chatCount: 0,
    issueChallenge() {
      this.lastChallenge = makeChallenge();
      return this.lastChallenge.b64;
    },
    verifyProof(headerValue) {
      const chal = this.lastChallenge;
      if (!chal) return { ok: false, reason: "no challenge issued yet" };
      let obj;
      try {
        obj = JSON.parse(Buffer.from(String(headerValue || ""), "base64").toString("utf8"));
      } catch (e) {
        return { ok: false, reason: "bad base64/json: " + e.message };
      }
      if (!obj || !obj.meta || obj.meta.challenge_id !== chal.id) return { ok: false, reason: "challenge_id mismatch" };
      const exp = expectedClientHashes(chal.rawHashes);
      const got = obj.client_hashes;
      if (!Array.isArray(got) || got.length !== exp.length) return { ok: false, reason: "client_hashes length" };
      for (let i = 0; i < exp.length; i++) {
        if (got[i] !== exp[i]) return { ok: false, reason: "client_hash[" + i + "] mismatch" };
      }
      if (obj.meta.origin !== ORIGIN) return { ok: false, reason: "origin mismatch: " + obj.meta.origin };
      if (typeof obj.meta.duration !== "string") return { ok: false, reason: "missing meta.duration" };
      return { ok: true };
    }
  };
}

const PAGE_HTML = `<!doctype html><html><head><meta charset="utf-8"><title>Duck.ai mock</title>
<script>window.__DDG_BE_VERSION__="mock_be_1";window.__DDG_FE_CHAT_HASH__="mock_fe_hash";</script>
</head><body><h1>duck.ai mock origin</h1><textarea placeholder="mock duck.ai"></textarea></body></html>`;

function statusBody(ident) {
  if (ident.limited) {
    return JSON.stringify({
      status: "0",
      secondaryStatus: "0",
      statusV2: 1, // Chat bit set → chat unavailable on this identity (ERR_USER_LIMIT)
      grant: null,
      fixedCostWindowUsage: {
        windows: [
          { id: "six_hours", percentUsed: 55, resetAt: new Date(Date.now() + 3 * 3600_000).toISOString(), isBlocked: false },
          { id: "day", percentUsed: 100, resetAt: new Date(Date.now() + 3600_000).toISOString(), isBlocked: true }
        ]
      }
    });
  }
  return JSON.stringify({ status: "0", secondaryStatus: "0", statusV2: 0, grant: null });
}

function writeJson(res, status, body, extraHeaders) {
  res.writeHead(status, Object.assign({ "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" }, extraHeaders || {}));
  res.end(body);
}

function stats(ident, log, kind) {
  return JSON.stringify({ kind, identity: ident.name, limited: ident.limited, chatCount: ident.chatCount, counters: log });
}

function handle(streamKind, ident, counters) {
  return (req, res) => {
    let url;
    try {
      url = new URL(req.url, ORIGIN);
    } catch {
      res.writeHead(400);
      res.end("bad url");
      return;
    }
    const path = url.pathname;

    if (req.method === "GET" && path === "/__stats") {
      writeJson(res, 200, stats(ident, counters, streamKind));
      return;
    }
    if (req.method === "GET" && path === "/__reset") {
      ident.limited = false;
      ident.chatCount = 0;
      ident.lastChallenge = null;
      for (const k of Object.keys(counters)) counters[k] = 0;
      writeJson(res, 200, JSON.stringify({ reset: true }));
      return;
    }

    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      const bodyText = Buffer.concat(chunks).toString("utf8");
      const prefix = `[${streamKind}]`;

      if (req.method === "GET" && (path === "/" || path === "/index.html")) {
        counters.pageLoads++;
        console.log(`${prefix} GET / (page) -> 200 html`);
        res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" });
        res.end(PAGE_HTML);
        return;
      }

      if (req.method === "GET" && path === "/duckchat/v1/status") {
        counters.statusCalls++;
        const challenge = ident.issueChallenge();
        console.log(`${prefix} GET /duckchat/v1/status -> 200 ${ident.limited ? "statusV2=1 (blocked)" : "statusV2=0 (available)"}`);
        writeJson(res, 200, statusBody(ident), { "x-vqd-hash-1": challenge });
        return;
      }

      if (req.method === "POST" && path === "/duckchat/v1/chat") {
        counters.chatAttempts++;
        // Record what the bridge sent so the test can assert the live chat schema (history + current prompt).
        try {
          const jb = JSON.parse(bodyText);
          counters.lastModel = jb.model || "";
          counters.lastMessageCount = Array.isArray(jb.messages) ? jb.messages.length : -1;
          const assistantTurns = (jb.messages || []).filter((m) => m && m.role === "assistant");
          counters.lastAssistantPartsText = assistantTurns.length && Array.isArray(assistantTurns[assistantTurns.length - 1].parts)
            ? (assistantTurns[assistantTurns.length - 1].parts[0]?.text || "")
            : "";
          counters.lastRequestHasFeVersion = !!req.headers["x-fe-version"];
          counters.lastRequestHasSignals = !!req.headers["x-fe-signals"];
        } catch {}
        const ver = ident.verifyProof(req.headers["x-vqd-hash-1"]);
        if (!ver.ok) {
          counters.chat418++;
          console.log(`${prefix} POST /duckchat/v1/chat -> 418 ERR_CHALLENGE (${ver.reason})`);
          writeJson(res, 418, JSON.stringify({ action: "error", status: 418, type: "ERR_CHALLENGE", overrideCode: "mock" }));
          return;
        }
        ident.chatCount++;

        // Direct identity: the limit is reached on the very first chat → ERR_USER_LIMIT, then blocked forever.
        // (DUCK_MOCK_ALWAYS_FRESH=1 turns the direct origin into a normal streaming identity for host-side
        //  bridge pre-verification with a real browser.)
        if (ident.limited || (ident.name === "direct" && !process.env.DUCK_MOCK_ALWAYS_FRESH)) {
          ident.limited = true;
          counters.chat429++;
          console.log(`${prefix} POST /duckchat/v1/chat -> 429 ERR_USER_LIMIT (limit reached on this route)`);
          writeJson(res, 429, JSON.stringify({
            action: "error",
            status: 429,
            type: "ERR_USER_LIMIT",
            message: "You've reached your daily chat limit.",
            fixedCostWindowUsage: {
              windows: [
                { id: "day", percentUsed: 100, resetAt: new Date(Date.now() + 3600_000).toISOString(), isBlocked: true }
              ]
            }
          }));
          return;
        }

        // Fresh identity (reached through the mock proxy): normal SSE stream.
        counters.chat200++;
        console.log(`${prefix} POST /duckchat/v1/chat -> 200 SSE "Recovered after limit."`);
        let model = "gpt-6-luna";
        try {
          const j = JSON.parse(bodyText);
          if (j && j.model) model = j.model;
        } catch {}
        const nextChallenge = ident.issueChallenge();
        res.writeHead(200, {
          "Content-Type": "text/event-stream; charset=utf-8",
          "Cache-Control": "no-store",
          "x-vqd-hash-1": nextChallenge
        });
        const base = { id: "msg_mock_1", action: "success", created: Date.now(), model, role: "assistant" };
        const frames = ["Recovered", " after", " limit."];
        let i = 0;
        const push = () => {
          if (i < frames.length) {
            res.write("data: " + JSON.stringify(Object.assign({}, base, { message: frames[i] })) + "\n\n");
            i++;
            setTimeout(push, 70);
          } else {
            res.write("data: [CHAT_TITLE:Limit recovery]\n\n");
            res.write("data: [DONE]\n\n");
            res.end();
          }
        };
        push();
        return;
      }

      counters.other++;
      res.writeHead(404, { "Content-Type": "text/plain" });
      res.end("not found");
    });
  };
}

function newCounters() {
  return {
    pageLoads: 0, statusCalls: 0, chatAttempts: 0, chat429: 0, chat418: 0, chat200: 0, other: 0,
    lastModel: "", lastMessageCount: -1, lastAssistantPartsText: "",
    lastRequestHasFeVersion: false, lastRequestHasSignals: false
  };
}
const directCounters = newCounters();
const proxyCounters = newCounters();

const directIdentity = createIdentity("direct");
const freshIdentity = createIdentity("fresh");

http.createServer(handle("direct", directIdentity, directCounters)).listen(DIRECT_PORT, "0.0.0.0", () => {
  console.log(`duck mock direct origin listening on 0.0.0.0:${DIRECT_PORT}`);
});

// HTTP forward proxy: Node's http server already parses absolute-form request targets (proxy style).
const proxyServer = http.createServer(handle("proxy", freshIdentity, proxyCounters));
proxyServer.on("connect", (req, socket) => {
  // Plain-HTTP targets never need CONNECT; refuse HTTPS tunneling loudly.
  console.log(`[proxy] CONNECT ${req.url} -> 405`);
  socket.write("HTTP/1.1 405 Method Not Allowed\r\nConnection: close\r\n\r\n");
  socket.destroy();
});
proxyServer.listen(PROXY_PORT, "0.0.0.0", () => {
  console.log(`duck mock fresh proxy listening on 0.0.0.0:${PROXY_PORT}`);
});
