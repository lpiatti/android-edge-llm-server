// M1 Prefill Benchmark and M4 Tool Calling 4/4 Self-Test for Edge LLM Server Web UI

const BENCH_RESULTS = [];

function syntheticText(targetTokens) {
  const unit = "The quick brown fox jumps over the lazy dog in Piacenza edge server benchmark test. ";
  const repeats = Math.max(1, Math.ceil((targetTokens * 4) / unit.length));
  return unit.repeat(repeats);
}

async function runChatOnce({ messages, tools = null, stream = true, maxTokens = 48 }) {
  const t0 = performance.now();
  let ttft = null;
  let text = "";
  let toolCalls = [];
  let usage = null;

  const body = { model: "active", messages, stream, max_tokens: maxTokens, temperature: 0.2 };
  if (tools) body.tools = tools;
  if (stream) body.stream_options = { include_usage: true };

  const res = await apiFetch("/v1/chat/completions", { method: "POST", body: JSON.stringify(body) });
  if (!res.ok) {
    const err = await res.json().catch(() => ({}));
    throw new Error(err.error?.message || ("HTTP " + res.status));
  }

  if (!stream) {
    const data = await res.json();
    const totalMs = Math.round(performance.now() - t0);
    const msg = data.choices?.[0]?.message || {};
    return {
      text: msg.content || "",
      toolCalls: msg.tool_calls || [],
      ttftMs: totalMs,
      totalMs,
      usage: data.usage || { prompt_tokens: 0, completion_tokens: 0 }
    };
  }

  const reader = res.body.getReader();
  const dec = new TextDecoder();
  let buf = "";
  let chunks = 0;
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buf += dec.decode(value, { stream: true });
    const lines = buf.split("\n");
    buf = lines.pop() || "";
    for (const line of lines) {
      const tr = line.trim();
      if (!tr.startsWith("data:")) continue;
      const payload = tr.slice(5).trim();
      if (payload === "[DONE]") continue;
      const obj = JSON.parse(payload);
      if (obj.error) throw new Error(obj.error.message || JSON.stringify(obj.error));
      if (obj.usage) usage = obj.usage;
      const delta = obj.choices?.[0]?.delta;
      if (delta?.content) {
        if (ttft === null) ttft = Math.round(performance.now() - t0);
        text += delta.content;
        chunks++;
      }
      if (delta?.tool_calls) {
        if (ttft === null) ttft = Math.round(performance.now() - t0);
        toolCalls.push(...delta.tool_calls);
      }
    }
  }
  const totalMs = Math.round(performance.now() - t0);
  return {
    text,
    toolCalls,
    ttftMs: ttft ?? totalMs,
    totalMs,
    usage: usage || { prompt_tokens: 0, completion_tokens: chunks }
  };
}

async function runBenchmark() {
  const btn = document.getElementById("benchBtn");
  const st = document.getElementById("benchStatus");
  const body = document.getElementById("benchBody");
  btn.disabled = true;
  BENCH_RESULTS.length = 0;
  body.innerHTML = "";

  const base2k = syntheticText(1900);
  const steps = [
    { label: "~500 tok (cold)", messages: [{ role: "user", content: syntheticText(500) + "\nReply with just: OK" }] },
    { label: "~2000 tok (cold)", messages: [{ role: "user", content: base2k + "\nReply with just: OK" }] },
    {
      label: "~2000 tok (warm KV)",
      messages: [
        { role: "user", content: base2k + "\nReply with just: OK" },
        { role: "assistant", content: "OK" },
        { role: "user", content: "Say OK again." }
      ]
    },
    { label: "~4000 tok (cold)", messages: [{ role: "user", content: syntheticText(3900) + "\nReply with just: OK" }] }
  ];

  try {
    for (const s of steps) {
      st.textContent = "Running " + s.label + "...";
      try {
        const r = await runChatOnce({ messages: s.messages, stream: true, maxTokens: 24 });
        const comp = r.usage?.completion_tokens || 1;
        const decodeSec = Math.max(0.01, (r.totalMs - r.ttftMs) / 1000);
        const tps = comp > 1 ? ((comp - 1) / decodeSec).toFixed(1) : (comp / decodeSec).toFixed(1);
        const cached = r.usage?.prompt_tokens_details?.cached_tokens || 0;
        const row = { label: s.label, promptTok: r.usage?.prompt_tokens || 0, cached, ttftMs: r.ttftMs, tps, status: "OK" };
        BENCH_RESULTS.push(row);
        body.innerHTML += `<tr><td>${row.label}</td><td>${row.promptTok}</td><td>${row.cached}</td><td>${row.ttftMs}</td><td>${row.tps}</td><td style="color:var(--green)">OK</td></tr>`;
      } catch (e) {
        const row = { label: s.label, promptTok: "-", cached: "-", ttftMs: "-", tps: "-", status: "ERR: " + e.message };
        BENCH_RESULTS.push(row);
        body.innerHTML += `<tr><td>${row.label}</td><td>-</td><td>-</td><td>-</td><td>-</td><td style="color:var(--red)">${e.message}</td></tr>`;
      }
    }
    st.textContent = "Benchmark finished.";
  } finally {
    btn.disabled = false;
  }
}

function copyBenchmarkMd() {
  if (!BENCH_RESULTS.length) return;
  const lines = [
    "| Context | Prompt Tok | Cached Tok | TTFT (ms) | Decode tok/s | Status |",
    "|---|---|---|---|---|---|",
    ...BENCH_RESULTS.map(r => `| ${r.label} | ${r.promptTok} | ${r.cached} | ${r.ttftMs} | ${r.tps} | ${r.status} |`)
  ];
  navigator.clipboard?.writeText(lines.join("\n"));
  document.getElementById("benchStatus").textContent = "Markdown copied.";
}

async function runToolSelfTest() {
  const btn = document.getElementById("toolTestBtn");
  const out = document.getElementById("toolTestOut");
  const sum = document.getElementById("toolTestSummary");
  btn.disabled = true;
  out.textContent = "Running 4 tool-calling tests...";
  sum.textContent = "";

  const oaiTool = [{
    type: "function",
    function: {
      name: "get_device_time",
      description: "Returns the current device time as HH:MM.",
      parameters: { type: "object", properties: {}, required: [] }
    }
  }];
  const report = [];
  let passed = 0;

  async function check(name, fn) {
    try {
      const detail = await fn();
      passed++;
      report.push("[PASS] " + name + " -> " + detail);
    } catch (e) {
      report.push("[FAIL] " + name + " -> " + e.message);
    }
  }

  await check("1. OpenAI non-stream tool round-trip", async () => {
    const r1 = await runChatOnce({
      messages: [{ role: "user", content: "What time is it? Call get_device_time." }],
      tools: oaiTool, stream: false, maxTokens: 96
    });
    if (!r1.toolCalls.length) throw new Error("No tool_calls returned");
    const call = r1.toolCalls[0];
    const r2 = await runChatOnce({
      messages: [
        { role: "user", content: "What time is it? Call get_device_time." },
        { role: "assistant", content: null, tool_calls: [call] },
        { role: "tool", tool_call_id: call.id, content: '{"time":"09:30"}' }
      ],
      tools: oaiTool, stream: false, maxTokens: 64
    });
    return "call=" + call.function.name + ", final=" + r2.text.slice(0, 60);
  });

  await check("2. OpenAI streaming tool call", async () => {
    const r1 = await runChatOnce({
      messages: [{ role: "user", content: "Use get_device_time to check the time." }],
      tools: oaiTool, stream: true, maxTokens: 96
    });
    if (!r1.toolCalls.length) throw new Error("No streamed tool_calls");
    return "call=" + r1.toolCalls[0].function.name;
  });

  await check("3. Ollama /api/chat non-stream tool", async () => {
    const res = await apiFetch("/api/chat", {
      method: "POST",
      body: JSON.stringify({
        model: "active", stream: false, tools: oaiTool,
        messages: [{ role: "user", content: "Check the time with get_device_time." }]
      })
    });
    const d = await res.json();
    if (!res.ok) throw new Error(d.error || ("HTTP " + res.status));
    const tc = d.message?.tool_calls || [];
    if (!tc.length) throw new Error("No Ollama tool_calls");
    return "call=" + tc[0].function.name;
  });

  await check("4. Ollama /api/chat NDJSON stream tool", async () => {
    const res = await apiFetch("/api/chat", {
      method: "POST",
      body: JSON.stringify({
        model: "active", stream: true, tools: oaiTool,
        messages: [{ role: "user", content: "Check the time using get_device_time." }]
      })
    });
    if (!res.ok) throw new Error("HTTP " + res.status);
    const txt = await res.text();
    const calls = txt.trim().split("\n").map(l => JSON.parse(l)).flatMap(o => o.message?.tool_calls || []);
    if (!calls.length) throw new Error("No NDJSON tool_calls");
    return "call=" + calls[0].function.name;
  });

  sum.textContent = passed + "/4 PASSED";
  sum.style.color = passed === 4 ? "var(--green)" : "var(--amber)";
  out.textContent = report.join("\n");
  btn.disabled = false;
}
