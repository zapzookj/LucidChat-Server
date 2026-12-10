// docs/68 씬 일러 i2i PoC 러너 — 3모델 × scenes.json.
// 사용: node run_poc.mjs <outDir> [--models gpt25,gpt26,nb3] [--scenes A1_cafe,...]
// - 재실행 시 이미 성공한 (모델, 장면)은 건너뛴다(meta JSON 존재 기준). 실패는 meta에 attempts로 누적.
// - 키: FAL_API_KEY / GEMINI_API_KEY 환경변수. FAL_API_KEY가 없으면 IntelliJ 실행 구성(.idea/workspace.xml)에서 읽는다.
//   키 값은 절대 출력하지 않는다.
// - 요청 형태는 공식 문서 확인분만 쓴다(docs/68 §3): fal 큐 API(운영 FalGptEmotionEditClient와 같은 계약),
//   Gemini Interactions API(Api-Revision 2026-05-20).
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const outDir = args[0];
if (!outDir) { console.error("usage: node run_poc.mjs <outDir> [--models ..] [--scenes ..]"); process.exit(1); }
const flag = (n, d) => { const i = args.indexOf("--" + n); return i >= 0 ? args[i + 1] : d; };
const cfg = JSON.parse(fs.readFileSync(path.join(here, "scenes.json"), "utf8"));
const modelsWanted = flag("models", "gpt25,gpt26,nb3").split(",");
const scenesWanted = flag("scenes", "");
const scenes = cfg.scenes.filter((s) => !scenesWanted || scenesWanted.split(",").includes(s.id));
fs.mkdirSync(outDir, { recursive: true });

function falKey() {
  if (process.env.FAL_API_KEY) return process.env.FAL_API_KEY;
  const ws = fs.readFileSync("C:/Users/zapza/Desktop/MuseLab/aichat/.idea/workspace.xml", "utf8");
  const m = ws.match(/<env name="FAL_API_KEY" value="([^"]+)"/);
  if (!m) throw new Error("FAL_API_KEY not found");
  return m[1];
}

// 출력 크기: 운영 RunPod 1344×768(16:9 근사)에 맞춘다.
//  GPT: 16의 배수 1536×864(16:9). NB3: aspect 16:9 + 1K(≈1376×768).
const GPT_SIZE = { width: 1536, height: 864 };
const MODELS = {
  gpt25: { kind: "fal", slug: "openai/gpt-image-2.5/sunburst/edit", extra: { quality: "high" } },
  gpt26: { kind: "fal", slug: "openai/gpt-image-2.6/sunburst/edit", extra: { quality: "high" } }, // reasoning_effort 기본(high)
  nb3: { kind: "nb3" },
  // [2026-12-10 지연 재시험 — docs/68 §9-2] 종원 채택 모델(2.5)의 빠른 변형
  gpt25flare: { kind: "fal", slug: "openai/gpt-image-2.5/flare/edit", extra: { quality: "high" } },
  gpt25med: { kind: "fal", slug: "openai/gpt-image-2.5/sunburst/edit", extra: { quality: "medium" } },
};

const promptOf = (s) => cfg.common_prefix + s.prompt + cfg.common_suffix;
const refPaths = (s) => s.refs.map((r) => path.join(cfg.sprite_root, cfg.refs[r]));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function runFal(model, scene) {
  const key = falKey();
  const body = {
    prompt: promptOf(scene),
    image_urls: refPaths(scene).map((p) => "data:image/png;base64," + fs.readFileSync(p).toString("base64")),
    image_size: GPT_SIZE, num_images: 1, output_format: "png", background: "opaque",
    ...model.extra,
  };
  const t0 = Date.now();
  const sub = await fetch("https://queue.fal.run/" + model.slug, {
    method: "POST", headers: { Authorization: "Key " + key, "Content-Type": "application/json" }, body: JSON.stringify(body),
  });
  const subText = await sub.text();
  if (!sub.ok) return { ok: false, httpStatus: sub.status, error: safeErr(subText), elapsedSec: (Date.now() - t0) / 1000 };
  const receipt = JSON.parse(subText);
  let status;
  for (let i = 0; i < 400; i++) {
    await sleep(1500);
    const r = await fetch(receipt.status_url + "?logs=0", { headers: { Authorization: "Key " + key } });
    status = await r.json();
    if (status.status === "COMPLETED") break;
    if (status.status === "FAILED") return { ok: false, error: "fal FAILED", elapsedSec: (Date.now() - t0) / 1000, requestId: receipt.request_id };
  }
  const res = await fetch(receipt.response_url, { headers: { Authorization: "Key " + key } });
  const resText = await res.text();
  const elapsedSec = (Date.now() - t0) / 1000;
  if (!res.ok) return { ok: false, httpStatus: res.status, error: safeErr(resText), elapsedSec, requestId: receipt.request_id };
  const data = JSON.parse(resText);
  const url = data.images?.[0]?.url;
  if (!url) return { ok: false, error: "no image", elapsedSec, requestId: receipt.request_id };
  const img = Buffer.from(await (await fetch(url)).arrayBuffer());
  return {
    ok: true, img, elapsedSec, requestId: receipt.request_id,
    providerMetrics: status?.metrics ?? null,
    outMeta: { width: data.images[0].width, height: data.images[0].height, extraKeys: Object.keys(data).filter((k) => k !== "images") },
    usage: data.usage ?? null,
  };
}

async function runNb3(scene) {
  const key = process.env.GEMINI_API_KEY;
  if (!key) throw new Error("GEMINI_API_KEY 없음");
  const body = {
    model: "gemini-nano-banana-3",
    input: [
      ...refPaths(scene).map((p) => ({ type: "image", mime_type: "image/png", data: fs.readFileSync(p).toString("base64") })),
      { type: "text", text: promptOf(scene) },
    ],
    response_format: { type: "image", mime_type: "image/png", aspect_ratio: "16:9", image_size: "1K" },
  };
  const t0 = Date.now();
  const res = await fetch("https://generativelanguage.googleapis.com/v1beta/interactions", {
    method: "POST",
    headers: { "x-goog-api-key": key, "Content-Type": "application/json", "Api-Revision": "2026-05-20" },
    body: JSON.stringify(body), signal: AbortSignal.timeout(600_000),
  });
  const text = await res.text();
  const elapsedSec = (Date.now() - t0) / 1000;
  if (!res.ok) return { ok: false, httpStatus: res.status, error: safeErr(text), elapsedSec };
  const json = JSON.parse(text);
  let img = null; const texts = [];
  for (const st of json.steps || []) {
    if (st.type !== "model_output") continue;
    for (const c of st.content || []) {
      if (c.type === "image" && c.data && !img) img = Buffer.from(c.data, "base64");
      else if (c.type === "text") texts.push(String(c.text).slice(0, 400));
    }
  }
  if (!img) return { ok: false, error: "no image: " + texts.join(" | ").slice(0, 400), elapsedSec, usage: json.usage ?? null, stepTypes: (json.steps || []).map((s) => s.type) };
  return { ok: true, img, elapsedSec, usage: json.usage ?? null, texts };
}

function safeErr(t) { return String(t).replace(/"prompt"\s*:\s*"[^"]*"/g, '"prompt":"<echo>"').slice(0, 600); }

async function one(mk, scene) {
  const metaPath = path.join(outDir, `${scene.id}__${mk}.json`);
  const prev = fs.existsSync(metaPath) ? JSON.parse(fs.readFileSync(metaPath, "utf8")) : null;
  if (prev?.ok) { console.log("skip", mk, scene.id); return; }
  const attempts = prev?.attempts ?? [];
  const m = MODELS[mk];
  let r;
  try { r = m.kind === "fal" ? await runFal(m, scene) : await runNb3(scene); }
  catch (e) { r = { ok: false, error: "exception: " + e.message }; }
  const { img, ...meta } = r;
  attempts.push({ at: new Date().toISOString(), ok: r.ok, elapsedSec: r.elapsedSec, httpStatus: r.httpStatus, error: r.error });
  if (img) fs.writeFileSync(path.join(outDir, `${scene.id}__${mk}.png`), img);
  fs.writeFileSync(metaPath, JSON.stringify({ model: mk, slug: m.slug ?? "gemini-nano-banana-3", scene: scene.id, ...meta, attempts }, null, 2));
  console.log(r.ok ? "ok  " : "FAIL", mk, scene.id, r.elapsedSec?.toFixed?.(1) + "s", r.ok ? JSON.stringify(r.usage ?? r.providerMetrics ?? {}) : r.error);
}

// 모델별 워커 1개씩 병렬(모델 간 지연이 서로 섞이지 않게 모델 안에서는 순차).
await Promise.all(modelsWanted.map(async (mk) => { for (const s of scenes) await one(mk, s); }));
console.log("done");
