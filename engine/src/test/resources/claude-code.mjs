// Stands in for the AI: walks Claude Code through writing, reading, editing and running a file. No AI is used.
import http from "node:http";
const dir = process.argv[2];
const steps = [
  { name: "Write", input: { file_path: `${dir}/made.py`, content: "print('one')\n" } },
  { name: "Read", input: { file_path: `${dir}/made.py` } },
  { name: "Edit", input: { file_path: `${dir}/made.py`, old_string: "one", new_string: "two" } },
  { name: "Bash", input: { command: `cd ${dir} && ls -la && python3 made.py && pwd`, description: "run it" } },
];
http.createServer((q, r) => {
  let b = ""; q.on("data", (d) => (b += d)); q.on("end", () => {
    let m = {}; try { m = JSON.parse(b); } catch {}
    if (!q.url.includes("/messages") || q.url.includes("count_tokens")) { r.writeHead(200, { "content-type": "application/json" }); return r.end(JSON.stringify({ input_tokens: 10 })); }
    const results = (m.messages ?? []).flatMap((x) => (Array.isArray(x.content) ? x.content : [])).filter((c) => c.type === "tool_result");
    if (results.length) console.error("RESULT", results.length, JSON.stringify(results.at(-1)).slice(0, 700));
    const has = (m.tools ?? []).length > 0, s = has ? steps[results.length] : null;
    const block = s ? { type: "tool_use", id: `toolu_${results.length}`, name: s.name, input: {} } : { type: "text", text: "" };
    r.writeHead(200, { "content-type": "text/event-stream" });
    const say = (t, d) => r.write(`event: ${t}\ndata: ${JSON.stringify({ type: t, ...d })}\n\n`);
    say("message_start", { message: { id: "msg_1", type: "message", role: "assistant", model: m.model, content: [], stop_reason: null, stop_sequence: null, usage: { input_tokens: 10, output_tokens: 1 } } });
    say("content_block_start", { index: 0, content_block: block });
    say("content_block_delta", { index: 0, delta: s ? { type: "input_json_delta", partial_json: JSON.stringify(s.input) } : { type: "text_delta", text: "ALL DONE" } });
    say("content_block_stop", { index: 0 });
    say("message_delta", { delta: { stop_reason: s ? "tool_use" : "end_turn", stop_sequence: null }, usage: { output_tokens: 5 } });
    say("message_stop", {}); r.end();
  });
}).listen(8199, "127.0.0.1");
