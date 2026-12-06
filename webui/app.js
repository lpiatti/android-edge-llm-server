const LS_PIN = "edge_llm_admin_pin";
const LS_API_KEY = "edge_llm_api_key";

let selectedMock = false;
let selectedBackend = "GPU";
let selectedCtx = 2048;
let logCategory = "ALL";
let chatHistory = [];
let catalogData = { onnx_models: [], llm_models: [] };
let hubFilter = "all";
let pollTimer = null;

function getPin() { return localStorage.getItem(LS_PIN) || ""; }
function getApiKey() { return (document.getElementById("apiKeyInput")?.value || localStorage.getItem(LS_API_KEY) || "").trim(); }

async function adminFetch(url, opts = {}) {
  const headers = Object.assign({}, opts.headers || {}, { "X-Admin-Pin": getPin() });
  if (opts.body && typeof opts.body === "string" && !headers["Content-Type"]) {
    headers["Content-Type"] = "application/json";
  }
  const res = await fetch(url, Object.assign({}, opts, { headers }));
  if (res.status === 401) {
    showLock("Session locked or PIN changed");
    throw new Error("Unauthorized");
  }
  return res;
}

async function apiFetch(url, opts = {}) {
  const headers = Object.assign({}, opts.headers || {});
  const key = getApiKey();
  if (key) headers["Authorization"] = "Bearer " + key;
  if (opts.body && typeof opts.body === "string" && !headers["Content-Type"]) {
    headers["Content-Type"] = "application/json";
  }
  return fetch(url, Object.assign({}, opts, { headers }));
}

function showLock(msg = "") {
  if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
  document.getElementById("appShell").classList.add("hidden");
  document.getElementById("lockView").classList.remove("hidden");
  document.getElementById("pinErr").textContent = msg;
}

function showApp() {
  document.getElementById("lockView").classList.add("hidden");
  document.getElementById("appShell").classList.remove("hidden");
  document.getElementById("apiKeyInput").value = localStorage.getItem(LS_API_KEY) || "";
  document.getElementById("apiKeyInput").addEventListener("change", e => localStorage.setItem(LS_API_KEY, e.target.value.trim()));
  updateApiSnippets();
  loadCatalog();
  refreshAll();
  const initialPage = (location.hash || "#dashboard").replace("#", "");
  go(document.getElementById("page-" + initialPage) ? initialPage : "dashboard");
  if (!pollTimer) pollTimer = setInterval(refreshStatus, 2500);
}

async function verifyPin() {
  const pin = document.getElementById("pinInput").value.trim();
  if (!pin) return;
  localStorage.setItem(LS_PIN, pin);
  try {
    const r = await fetch("/admin/auth/verify", { method: "POST", headers: { "X-Admin-Pin": pin } });
    if (!r.ok) {
      localStorage.removeItem(LS_PIN);
      document.getElementById("pinErr").textContent = "Wrong PIN";
      return;
    }
    showApp();
  } catch (e) {
    document.getElementById("pinErr").textContent = e.message;
  }
}

document.getElementById("pinInput").addEventListener("keydown", e => { if (e.key === "Enter") verifyPin(); });

function logoutPin() {
  localStorage.removeItem(LS_PIN);
  document.getElementById("pinInput").value = "";
  showLock();
}

function go(page) {
  document.querySelectorAll(".page").forEach(p => p.classList.remove("active"));
  document.querySelectorAll(".nav-btn").forEach(b => b.classList.toggle("active", b.dataset.page === page));
  const el = document.getElementById("page-" + page);
  if (el) el.classList.add("active");
  if (location.hash !== "#" + page) history.replaceState(null, "", "#" + page);
  if (page === "logs") loadLogs();
  if (page === "settings") checkUiUpdates();
}

window.addEventListener("hashchange", () => {
  const p = (location.hash || "#dashboard").replace("#", "");
  if (document.getElementById("page-" + p)) go(p);
});

function setMode(mock) {
  selectedMock = mock;
  document.getElementById("modeRealBtn").classList.toggle("active", !mock);
  document.getElementById("modeMockBtn").classList.toggle("active", mock);
}

function setBackend(bk) {
  selectedBackend = bk;
  ["CPU", "GPU", "NPU"].forEach(b => document.getElementById("bk" + b[0] + b.slice(1).toLowerCase()).classList.toggle("active", b === bk));
}

function setCtx(ctx) {
  selectedCtx = ctx;
  [1024, 2048, 4096, 8192].forEach(c => document.getElementById("ctx" + c).classList.toggle("active", c === ctx));
}

async function refreshAll() {
  await Promise.all([refreshStatus(), refreshModels()]);
}

async function refreshStatus() {
  try {
    const res = await adminFetch("/admin/status");
    const s = await res.json();

    const uiVer = s.webui?.installed_version ? ("v" + s.webui.installed_version) : "bootstrap";
    document.getElementById("sbVer").textContent = "App v" + s.app_version + " · UI " + uiVer;
    document.getElementById("hdrDevice").textContent = s.hardware.manufacturer + " " + s.hardware.model;

    const hdrLlm = document.getElementById("hdrLlm");
    if (s.llm.loading) {
      hdrLlm.textContent = "LLM: LOADING...";
      hdrLlm.className = "pill warn";
    } else if (s.llm.loaded) {
      hdrLlm.textContent = "LLM: " + s.llm.model_id + " (" + s.llm.backend + ")";
      hdrLlm.className = "pill ok";
    } else {
      hdrLlm.textContent = "LLM: unloaded";
      hdrLlm.className = "pill err";
    }

    const freeGb = (s.ram.avail_mb / 1024).toFixed(1);
    const totGb = (s.ram.total_mb / 1024).toFixed(1);
    document.getElementById("hdrRam").textContent = "RAM: " + freeGb + "/" + totGb + " GB free";
    document.getElementById("hdrEdge").textContent = "Emb: " + (s.edge.embedding_loaded ? s.edge.embedding_model : "off") + " | NER: " + (s.edge.ner_loaded ? "on" : "off");

    // Dashboard cards
    const banner = document.getElementById("hwAdviceBanner");
    banner.classList.remove("hidden");
    banner.className = "notice" + (s.hardware.is_6gb_class ? " warn" : "");
    banner.textContent = `${s.hardware.manufacturer} ${s.hardware.model} (${s.hardware.soc}, ${s.hardware.cpu_cores} cores, OpenCL: ${s.hardware.opencl_available ? "yes" : "no"}) — ${s.hardware.advice}`;

    document.getElementById("dLlmName").textContent = s.llm.loaded ? s.llm.model_name : (s.llm.loading ? "Loading..." : "Unloaded");
    document.getElementById("dLlmMeta").textContent = `Backend: ${s.llm.backend} | CTX: ${s.llm.max_num_tokens || "default"} | Load: ${(s.llm.load_time_ms / 1000).toFixed(1)}s`;
    document.getElementById("dRamVal").textContent = `${freeGb} GB free / ${totGb} GB`;
    document.getElementById("dRamJvm").textContent = `JVM Heap: ${s.ram.jvm_used_mb} / ${s.ram.jvm_max_mb} MB`;
    const bar = document.getElementById("dRamBar");
    bar.style.width = s.ram.percent_used + "%";
    bar.style.background = s.ram.low_memory ? "var(--red)" : (s.ram.percent_used > 82 ? "var(--amber)" : "var(--green)");

    document.getElementById("dTps").textContent = s.stats.last_tps.toFixed(1) + " tok/s";
    document.getElementById("dTtft").textContent = `TTFT: ${s.stats.last_ttft_ms} ms | Queue: ${s.stats.queued_requests}/4 | Reqs: ${s.stats.total_requests}`;
    document.getElementById("dPii").textContent = "PII: " + s.edge.anonymizer_mode;
    document.getElementById("dEmb").textContent = "Embeddings: " + (s.edge.embedding_loaded ? `${s.edge.embedding_model} (${s.edge.embedding_dim}d)` : "Unloaded");
    const cacheMb = (s.ram.gpu_cache_bytes / (1024 * 1024)).toFixed(1);
    document.getElementById("dCache").textContent = "GPU Cache: " + cacheMb + " MB";
    document.getElementById("cacheMeta").textContent = `${cacheMb} MB used — preserved across restarts for the same model, cleared automatically when switching models.`;

    // Edge page labels
    document.getElementById("nerStatus").textContent = s.edge.ner_loaded
      ? `Mode: ${s.edge.anonymizer_mode} (${s.edge.ner_model})`
      : `Mode: ${s.edge.anonymizer_mode}`;
    document.getElementById("embStatus").textContent = s.edge.embedding_loaded
      ? `Loaded: ${s.edge.embedding_model} (dim=${s.edge.embedding_dim})`
      : "Unloaded" + (s.edge.embedding_error ? " — " + s.edge.embedding_error : "");

    document.getElementById("hubHfNote").textContent = s.hf_token_set ? "HF Token: configured" : "HF Token: not set (open models only)";

    // Download status across Dashboard & Model Hub
    updateDownloadUi(s.download);
  } catch (_) {}
}

function updateDownloadUi(dl) {
  const gCard = document.getElementById("globalDlBanner");
  const hCard = document.getElementById("hubDlCard");
  if (!dl || dl.status === "idle") {
    gCard.classList.add("hidden");
    hCard.classList.add("hidden");
    return;
  }
  const mbDone = (dl.bytes_downloaded / (1024 * 1024)).toFixed(1);
  const mbTot = dl.total_bytes > 0 ? (" / " + (dl.total_bytes / (1024 * 1024)).toFixed(1) + " MB") : " MB";
  const txt = `[${dl.status.toUpperCase()}] ${dl.label} — file ${dl.file_index}/${dl.total_files} (${dl.current_file}) · ${mbDone}${mbTot} (${dl.percent}%)${dl.error ? " · " + dl.error : ""}`;

  if (dl.active) {
    gCard.classList.remove("hidden");
    document.getElementById("globalDlLabel").textContent = txt;
    document.getElementById("globalDlBar").style.width = dl.percent + "%";
  } else {
    gCard.classList.add("hidden");
  }

  hCard.classList.remove("hidden");
  document.getElementById("hubDlText").textContent = txt;
  const hBar = document.getElementById("hubDlBar");
  hBar.style.width = dl.percent + "%";
  hBar.style.background = dl.status === "failed" ? "var(--red)" : "var(--green)";
  if (!dl.active && dl.status === "completed") {
    refreshModels();
  }
}

async function refreshModels() {
  try {
    const res = await adminFetch("/admin/models");
    const d = await res.json();
    document.getElementById("modelsDirLabel").textContent = d.models_dir;

    const llmSel = document.getElementById("llmSelect");
    const prevLlm = llmSel.value;
    llmSel.innerHTML = d.llm_models.length
      ? d.llm_models.map(m => `<option value="${esc(m.path)}">${esc(m.name)} (${m.size_mb} MB)</option>`).join("")
      : `<option value="">No .litertlm found — download from Model Hub or use MOCK</option>`;
    if (prevLlm && d.llm_models.some(m => m.path === prevLlm)) llmSel.value = prevLlm;

    const embSel = document.getElementById("embSelect");
    const nerSel = document.getElementById("nerSelect");
    const onnxHtml = d.onnx_models.length
      ? d.onnx_models.map(m => `<option value="${esc(m.dir_path)}">${esc(m.name)} [${m.inferred_kind}, ${(m.size_bytes / (1024 * 1024)).toFixed(1)} MB${m.has_tokenizer ? "" : ", NO TOKENIZER"}]</option>`).join("")
      : `<option value="">No ONNX folders in models/onnx/ — download from Model Hub</option>`;
    embSel.innerHTML = onnxHtml;
    nerSel.innerHTML = onnxHtml;
  } catch (_) {}
}

async function loadLlm() {
  const path = document.getElementById("llmSelect").value;
  const msg = document.getElementById("llmActionMsg");
  const btn = document.getElementById("loadLlmBtn");
  if (!selectedMock && !path) { msg.style.color = "var(--red)"; msg.textContent = "No .litertlm selected"; return; }
  btn.disabled = true;
  msg.style.color = "var(--amber)";
  msg.textContent = "Loading model (5–30s)...";
  try {
    const res = await adminFetch("/admin/model/load", {
      method: "POST",
      body: JSON.stringify({ path: path || null, use_mock: selectedMock, backend: selectedBackend, max_num_tokens: selectedCtx })
    });
    const data = await res.json();
    if (!res.ok) throw new Error(data.error?.message || "Load failed");
    msg.style.color = "var(--green)";
    msg.textContent = `Loaded ${data.model_name} in ${(data.load_time_ms / 1000).toFixed(1)}s`;
    refreshStatus();
  } catch (e) {
    msg.style.color = "var(--red)";
    msg.textContent = e.message;
  } finally {
    btn.disabled = false;
  }
}

async function unloadLlm() {
  const res = await adminFetch("/admin/model/unload", { method: "POST" });
  if (res.ok) {
    document.getElementById("llmActionMsg").style.color = "var(--green)";
    document.getElementById("llmActionMsg").textContent = "Unloaded (GPU cache preserved).";
    refreshStatus();
  }
}

async function clearGpuCache() {
  const res = await adminFetch("/admin/cache/clear", { method: "POST" });
  const d = await res.json();
  document.getElementById("llmActionMsg").style.color = "var(--green)";
  document.getElementById("llmActionMsg").textContent = `Cleared ${d.files_deleted} files (${(d.bytes_freed / (1024 * 1024)).toFixed(1)} MB).`;
  refreshStatus();
}

// --- Chat ---

function appendMsg(role, text) {
  const box = document.getElementById("chatBox");
  const div = document.createElement("div");
  div.className = "msg " + role;
  div.textContent = text;
  box.appendChild(div);
  box.scrollTop = box.scrollHeight;
  return div;
}

function clearChat() {
  chatHistory = [];
  document.getElementById("chatBox").innerHTML = "";
  document.getElementById("chatMetrics").textContent = "";
}

async function sendChat() {
  const input = document.getElementById("chatInput");
  const text = input.value.trim();
  if (!text) return;
  input.value = "";
  appendMsg("user", text);
  chatHistory.push({ role: "user", content: text });

  const sys = document.getElementById("sysPrompt").value.trim();
  const msgs = sys ? [{ role: "system", content: sys }, ...chatHistory] : [...chatHistory];
  const temp = parseFloat(document.getElementById("chatTemp").value || "0.7");
  const maxTok = parseInt(document.getElementById("chatMaxTok").value || "256", 10);

  const assistantDiv = appendMsg("assistant", "...");
  const btn = document.getElementById("chatSendBtn");
  btn.disabled = true;
  const t0 = performance.now();
  let ttft = null;
  let full = "";
  let tokens = 0;

  try {
    const res = await apiFetch("/v1/chat/completions", {
      method: "POST",
      body: JSON.stringify({ model: "active", messages: msgs, temperature: temp, max_tokens: maxTok, stream: true })
    });
    if (!res.ok) {
      const err = await res.json().catch(() => ({}));
      throw new Error(err.error?.message || ("HTTP " + res.status));
    }
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buf = "";
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buf += decoder.decode(value, { stream: true });
      const lines = buf.split("\n");
      buf = lines.pop() || "";
      for (const line of lines) {
        const trimmed = line.trim();
        if (!trimmed.startsWith("data:")) continue;
        const payload = trimmed.slice(5).trim();
        if (payload === "[DONE]") continue;
        const obj = JSON.parse(payload);
        if (obj.error) throw new Error(obj.error.message || JSON.stringify(obj.error));
        const delta = obj.choices?.[0]?.delta?.content;
        if (delta) {
          if (ttft === null) ttft = Math.round(performance.now() - t0);
          full += delta;
          tokens++;
          assistantDiv.textContent = full;
          document.getElementById("chatBox").scrollTop = document.getElementById("chatBox").scrollHeight;
        }
      }
    }
    chatHistory.push({ role: "assistant", content: full });
    const totalMs = Math.round(performance.now() - t0);
    const decodeSec = Math.max(0.01, (totalMs - (ttft || totalMs)) / 1000);
    document.getElementById("chatMetrics").textContent = `TTFT: ${ttft ?? totalMs} ms · Total: ${totalMs} ms · ~${(tokens / decodeSec).toFixed(1)} tok/s`;
  } catch (e) {
    assistantDiv.textContent = "ERROR: " + e.message;
    assistantDiv.style.color = "var(--red)";
  } finally {
    btn.disabled = false;
  }
}

// --- PII & Embeddings ---

async function loadOnnxNer() {
  const dir = document.getElementById("nerSelect").value;
  if (!dir) return;
  const res = await adminFetch("/admin/onnx/ner/load", { method: "POST", body: JSON.stringify({ dir_path: dir }) });
  const d = await res.json();
  document.getElementById("piiEngineMsg").textContent = res.ok ? d.message : (d.error?.message || "Error");
  refreshStatus();
}

async function unloadOnnxNer() { await adminFetch("/admin/onnx/ner/unload", { method: "POST" }); refreshStatus(); }

async function runAnonymize() {
  const text = document.getElementById("piiInput").value;
  const res = await apiFetch("/v1/anonymize", { method: "POST", body: JSON.stringify({ text, use_ner: true }) });
  const d = await res.json();
  if (!res.ok) { document.getElementById("piiOutput").value = "ERROR: " + (d.error?.message || res.status); return; }
  document.getElementById("piiOutput").value = d.anonymized_text;
  document.getElementById("piiMapping").value = JSON.stringify(d.mapping || {}, null, 2);
  document.getElementById("piiEngineMsg").textContent = `Engine: ${d.engine} · ${d.entities.length} entities`;
  const badges = document.getElementById("piiBadges");
  badges.innerHTML = "";
  d.entities.forEach(e => {
    const sp = document.createElement("span");
    sp.className = "badge";
    sp.textContent = `${e.label}: ${e.text} (${e.source})`;
    badges.appendChild(sp);
  });
}

async function runDeanonymize() {
  const text = document.getElementById("piiOutput").value;
  const mapping = JSON.parse(document.getElementById("piiMapping").value || "{}");
  const res = await apiFetch("/v1/deanonymize", { method: "POST", body: JSON.stringify({ text, mapping }) });
  const d = await res.json();
  document.getElementById("piiOutput").value = res.ok ? d.text : ("ERROR: " + (d.error?.message || res.status));
}

async function loadOnnxEmb() {
  const dir = document.getElementById("embSelect").value;
  if (!dir) return;
  const res = await adminFetch("/admin/onnx/embedding/load", { method: "POST", body: JSON.stringify({ dir_path: dir }) });
  const d = await res.json();
  document.getElementById("embResult").textContent = res.ok ? `Loaded ${d.model} (dim=${d.dimension})` : (d.error?.message || "Error");
  refreshStatus();
}

async function unloadOnnxEmb() { await adminFetch("/admin/onnx/embedding/unload", { method: "POST" }); refreshStatus(); }

async function testEmbeddings() {
  const a = document.getElementById("embTextA").value;
  const b = document.getElementById("embTextB").value;
  const out = document.getElementById("embResult");
  const t0 = performance.now();
  const res = await apiFetch("/v1/embeddings", { method: "POST", body: JSON.stringify({ input: [a, b] }) });
  const d = await res.json();
  if (!res.ok) { out.style.color = "var(--red)"; out.textContent = d.error?.message || ("HTTP " + res.status); return; }
  const v1 = d.data[0].embedding, v2 = d.data[1].embedding;
  let dot = 0, n1 = 0, n2 = 0;
  for (let i = 0; i < v1.length; i++) { dot += v1[i]*v2[i]; n1 += v1[i]*v1[i]; n2 += v2[i]*v2[i]; }
  const cos = dot / (Math.sqrt(n1) * Math.sqrt(n2));
  out.style.color = "var(--green)";
  out.textContent = `Model: ${d.model} | Dim: ${v1.length} | Cosine: ${cos.toFixed(4)} | ${Math.round(performance.now() - t0)} ms`;
}

// --- Model Hub ---

async function loadCatalog() {
  try {
    const res = await fetch("/ui/catalog.json");
    if (res.ok) catalogData = await res.json();
  } catch (_) {}
  renderHub();
}

function filterHub(f) {
  hubFilter = f;
  document.getElementById("hubAll").classList.toggle("active", f === "all");
  document.getElementById("hubEmb").classList.toggle("active", f === "embedding");
  document.getElementById("hubNer").classList.toggle("active", f === "ner");
  document.getElementById("hubLlm").classList.toggle("active", f === "llm");
  renderHub();
}

function renderHub() {
  const box = document.getElementById("hubCatalog");
  const items = [
    ...(catalogData.onnx_models || []).map(m => Object.assign({}, m, { group: "onnx" })),
    ...(catalogData.llm_models || []).map(m => Object.assign({}, m, { kind: "llm", group: "llm" }))
  ].filter(m => hubFilter === "all" || m.kind === hubFilter);

  box.innerHTML = items.map((m, idx) => `
    <div class="card">
      <h3>${esc(m.kind.toUpperCase())} · ${esc(m.ram_class)}</h3>
      <div style="font-weight:700;margin-bottom:6px;">${esc(m.name)}</div>
      <div class="sub" style="margin-bottom:10px;min-height:36px;">${esc(m.description)}</div>
      <button class="btn" onclick="startCatalogDownload('${esc(m.id)}')">${m.gated ? "Download (Needs HF Token)" : "Download"}</button>
    </div>
  `).join("");
}

async function startCatalogDownload(id) {
  const all = [...(catalogData.onnx_models || []).map(m => Object.assign({}, m, { dlKind: "onnx" })), ...(catalogData.llm_models || []).map(m => Object.assign({}, m, { dlKind: "llm" }))];
  const item = all.find(x => x.id === id);
  if (!item) return;
  const res = await adminFetch("/admin/downloads/start", {
    method: "POST",
    body: JSON.stringify({ kind: item.dlKind, label: item.name, folder_name: item.id, files: item.files })
  });
  const d = await res.json();
  if (!res.ok) { alert(d.error?.message || "Failed to start download"); return; }
  refreshStatus();
}

async function downloadCustom() {
  const kind = document.getElementById("custKind").value;
  const name = document.getElementById("custName").value.trim() || "custom-model";
  const urls = document.getElementById("custUrls").value.split("\n").map(s => s.trim()).filter(Boolean);
  if (!urls.length) return;
  const files = urls.map(u => ({ url: u, filename: u.split("/").pop().split("?")[0] }));
  const res = await adminFetch("/admin/downloads/start", {
    method: "POST",
    body: JSON.stringify({ kind, label: name, folder_name: name, files })
  });
  const d = await res.json();
  if (!res.ok) { alert(d.error?.message || "Failed to start custom download"); return; }
  refreshStatus();
}

async function cancelDownload() { await adminFetch("/admin/downloads/cancel", { method: "POST" }); refreshStatus(); }

// --- Logs & Settings ---

function setLogCat(cat) {
  logCategory = cat;
  ["ALL", "SERVER", "ENGINE", "UI"].forEach(c => document.getElementById("log" + c).classList.toggle("active", c === cat));
  loadLogs();
}

async function loadLogs() {
  try {
    const res = await adminFetch(`/admin/logs?category=${logCategory}&limit=200`);
    const d = await res.json();
    const box = document.getElementById("logBox");
    box.textContent = d.entries.map(e => `[${e.timestamp}] [${e.category}] ${e.message}`).join("\n");
    box.scrollTop = box.scrollHeight;
  } catch (_) {}
}

function copyLogs() { navigator.clipboard?.writeText(document.getElementById("logBox").textContent || ""); }
async function clearLogs() { await adminFetch("/admin/logs/clear", { method: "POST" }); loadLogs(); }

async function checkUiUpdates() {
  const meta = document.getElementById("uiVersionMeta");
  const r = await adminFetch("/admin/ui/info?check_remote=true");
  const d = await r.json();
  document.getElementById("uiBaseUrl").value = d.base_url || "";
  const inst = d.installed ? `v${d.installed.version}` : "Bootstrap";
  const rem = d.remote ? `v${d.remote.version} (${d.remote.notes || ""})` : `Unavailable (${d.remote_error || "offline"})`;
  meta.textContent = `App: v${d.app_version} | Installed Web UI: ${inst} | Remote: ${rem}`;
}

async function updateWebUi() {
  const msg = document.getElementById("uiUpdateMsg");
  msg.textContent = "Downloading Web UI update...";
  const r = await adminFetch("/admin/ui/update", {
    method: "POST",
    body: JSON.stringify({ base_url: document.getElementById("uiBaseUrl").value.trim() })
  });
  if (!r.ok) { const e = await r.json(); msg.style.color = "var(--red)"; msg.textContent = e.error?.message || "Failed"; return; }
  const t = setInterval(async () => {
    const sr = await adminFetch("/admin/downloads/status");
    const st = await sr.json();
    msg.textContent = `${st.status}: ${st.percent}%`;
    if (!st.active) {
      clearInterval(t);
      if (st.status === "completed") { msg.style.color = "var(--green)"; msg.textContent = "Updated! Reloading..."; setTimeout(() => location.reload(), 500); }
      else { msg.style.color = "var(--red)"; msg.textContent = st.error || st.status; }
    }
  }, 500);
}

async function resetWebUi() {
  await adminFetch("/admin/ui/reset", { method: "POST" });
  location.reload();
}

async function changePin() {
  const newPin = document.getElementById("newPinInput").value.trim();
  const msg = document.getElementById("secMsg");
  const res = await adminFetch("/admin/settings/pin", { method: "POST", body: JSON.stringify({ new_pin: newPin }) });
  const d = await res.json();
  if (!res.ok) { msg.style.color = "var(--red)"; msg.textContent = d.error?.message || "Invalid PIN"; return; }
  localStorage.setItem(LS_PIN, newPin);
  document.getElementById("newPinInput").value = "";
  msg.style.color = "var(--green)";
  msg.textContent = "PIN updated.";
}

async function saveHfToken() {
  const token = document.getElementById("hfTokenInput").value.trim();
  const msg = document.getElementById("secMsg");
  const res = await adminFetch("/admin/settings/hf-token", { method: "POST", body: JSON.stringify({ token: token || null }) });
  const d = await res.json();
  document.getElementById("hfTokenInput").value = "";
  msg.style.color = res.ok ? "var(--green)" : "var(--red)";
  msg.textContent = d.message || d.error?.message || "Done";
  refreshStatus();
}

function updateApiSnippets() {
  const base = location.origin;
  document.getElementById("piiCurl").textContent =
`curl -s ${base}/v1/anonymize -H "Content-Type: application/json" \\
  -d '{"text":"Mario Rossi CF RSSMRA85M01H501Z email mario@test.it"}'`;
  document.getElementById("embCurl").textContent =
`# OpenAI format\ncurl -s ${base}/v1/embeddings -H "Content-Type: application/json" \\\n  -d '{"input":["testo uno","testo due"]}'\n\n# Ollama format\ncurl -s ${base}/api/embed -H "Content-Type: application/json" \\\n  -d '{"model":"onnx","input":["testo uno"]}'`;
}

function esc(s) {
  return String(s || "").replace(/[&<>"']/g, c => ({ "&":"&amp;","<":"&lt;",">":"&gt;","\"":"&quot;","'":"&#39;" }[c]));
}

if (getPin()) {
  fetch("/admin/auth/verify", { method: "POST", headers: { "X-Admin-Pin": getPin() } })
    .then(r => r.ok ? showApp() : showLock())
    .catch(() => showLock());
} else {
  showLock();
}
