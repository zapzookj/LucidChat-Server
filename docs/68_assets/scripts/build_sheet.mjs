// docs/68 — 러너 meta JSON → results.json + 비교 시트 HTML.
// 사용: node build_sheet.mjs <rawDir> <assetsDir>
//   assetsDir/img/*.jpg 가 to_jpeg.ps1로 만들어져 있어야 한다. observations.json(장면별 관찰)은 assetsDir에 둔다.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const [rawDir, assetsDir] = process.argv.slice(2);
const argv = process.argv.slice(2);
const opt = (n, d) => { const i = argv.indexOf("--" + n); return i >= 0 ? argv[i + 1] : d; };
const OUT = opt("out", "");            // 예: latency → latency_sheet.html / results_latency.json
const sceneFilter = opt("scenes", "");
const cfg = JSON.parse(fs.readFileSync(path.join(here, "scenes.json"), "utf8"));
const obsPath = path.join(assetsDir, "observations.json");
const obs = fs.existsSync(obsPath) ? JSON.parse(fs.readFileSync(obsPath, "utf8")) : {};
const ALL_MODELS = [
  { key: "gpt25", label: "GPT Image 2.5 edit", sub: "fal openai/gpt-image-2.5/sunburst/edit · high · 1536×864" },
  { key: "gpt26", label: "GPT Image 2.6 edit", sub: "fal openai/gpt-image-2.6/sunburst/edit · high · reasoning high(기본) · 1536×864" },
  { key: "nb3", label: "Nano Banana 3", sub: "gemini-nano-banana-3 · 16:9 · 1K · thinking 기본(medium)" },
  { key: "gpt25flare", label: "GPT Image 2.5 Flare edit", sub: "fal openai/gpt-image-2.5/flare/edit · high · 1536×864" },
  { key: "gpt25med", label: "GPT Image 2.5 edit (medium)", sub: "fal openai/gpt-image-2.5/sunburst/edit · medium · 1536×864" },
];
const MODELS = ALL_MODELS.filter((m) => opt("models", "gpt25,gpt26,nb3").split(",").includes(m.key));
cfg.scenes = cfg.scenes.filter((s) => !sceneFilter || sceneFilter.split(",").includes(s.id));

// ── 비용 환산 ─────────────────────────────────────────────
// NB3: usage 필드 × 공식 단가(aistudio.google.com/docs/models/gemini-nano-banana-3, Standard):
//   입력 $1.50/M(텍스트·이미지), 출력 이미지 $30/M, 출력 텍스트·사고 $7.50/M. → 실측 토큰 기반 "환산"(실청구 아님).
function nb3Cost(u) {
  if (!u) return null;
  const outImg = (u.output_tokens_by_modality || []).filter((m) => m.modality === "image").reduce((a, m) => a + m.tokens, 0);
  const outText = (u.output_tokens_by_modality || []).filter((m) => m.modality !== "image").reduce((a, m) => a + m.tokens, 0);
  const thought = u.total_thought_tokens || 0;
  const usd = (u.total_input_tokens * 1.5 + outImg * 30 + (outText + thought) * 7.5) / 1e6;
  return { usd, basis: `in ${u.total_input_tokens}·img-out ${outImg}·thought ${thought}${outText ? "·text-out " + outText : ""}` };
}
// GPT(fal): 응답에 usage가 없다(fal 스키마에 없음, 실측 동일). fal 공식 표(gpt-image-2.6/sunburst/edit 가격 섹션)로 추정:
//   출력 1536×864 high = 1024×768 $0.03612 ~ 1920×1072 $0.03945 사이 → $0.036~0.040.
//   참조 이미지 입력 $8/M — 장당 토큰 수 미공개. fal 예시의 1,000토큰(=$0.008)을 참조 1장당 가정.
//   2.6은 reasoning 텍스트 출력($10/M)이 추가되나 토큰 수 미보고 → 미포함(하한).
function gptCost(nRefs, model) {
  // 2.5 medium: fal 2.6 표 medium(1024×768 $0.02979 ~ 1920×1072 $0.03138) ÷ 3.3(“medium is about 3.3×” 2.5 대비) ≈ $0.009~0.010.
  // Flare: fal 원문 “share one API surface and the same token rates” — 토큰 수가 같다는 보장은 없어 high 표를 그대로 쓴다(추정).
  if (model === "gpt25med") return { lo: 0.009 + 0.008 * nRefs, hi: 0.010 + 0.008 * nRefs };
  return { lo: 0.036 + 0.008 * nRefs, hi: 0.040 + 0.008 * nRefs };
}

const rows = [];
for (const s of cfg.scenes) {
  for (const m of MODELS) {
    const p = path.join(rawDir, `${s.id}__${m.key}.json`);
    if (!fs.existsSync(p)) { rows.push({ scene: s.id, model: m.key, missing: true }); continue; }
    const meta = JSON.parse(fs.readFileSync(p, "utf8"));
    const okAttempt = meta.attempts.find((a) => a.ok);
    const r = {
      scene: s.id, model: m.key, ok: !!meta.ok, attempts: meta.attempts.length,
      failures: meta.attempts.filter((a) => !a.ok).map((a) => a.error?.slice(0, 160)),
      elapsedSec: okAttempt?.elapsedSec ?? null,
      inferenceSec: meta.providerMetrics?.inference_time ?? null,
      usage: meta.usage ?? null, nRefs: s.refs.length,
    };
    if (m.key === "nb3") r.cost = nb3Cost(meta.usage);
    else { const c = gptCost(s.refs.length, m.key); r.costEst = c; }
    rows.push(r);
  }
}
fs.writeFileSync(path.join(assetsDir, OUT ? `results_${OUT}.json` : "results.json"), JSON.stringify(rows, null, 2));

// ── 모델별 요약 ───────────────────────────────────────────
const summary = MODELS.map((m) => {
  const rs = rows.filter((r) => r.model === m.key && !r.missing);
  const lat = rs.filter((r) => r.ok).map((r) => r.elapsedSec).sort((a, b) => a - b);
  const med = !lat.length ? null : lat.length % 2 ? lat[(lat.length - 1) / 2] : (lat[lat.length / 2 - 1] + lat[lat.length / 2]) / 2;
  const costs = rs.filter((r) => r.ok).map((r) => r.cost?.usd ?? (r.costEst.lo + r.costEst.hi) / 2);
  return {
    model: m.key, n: rs.length, ok: rs.filter((r) => r.ok).length,
    failedAttempts: rs.reduce((a, r) => a + r.failures.length, 0),
    latMin: lat[0], latMed: med, latMax: lat[lat.length - 1],
    costAvg: costs.length ? costs.reduce((a, b) => a + b, 0) / costs.length : null,
    costKind: m.key === "nb3" ? "usage 실측 토큰 × 공식 단가"
      : m.key === "gpt26" ? "fal 공식 표 기반 추정(usage 미제공) · 추론 텍스트 토큰($10/M) 미포함 하한"
      : m.key === "gpt25med" ? "fal 공식 표 기반 추정(2.6 medium ÷ 3.3, usage 미제공)"
      : "fal 공식 표 기반 추정(usage 미제공)",
  };
});
fs.writeFileSync(path.join(assetsDir, OUT ? `summary_${OUT}.json` : "summary.json"), JSON.stringify(summary, null, 2));

// ── HTML ─────────────────────────────────────────────────
const esc = (t) => String(t ?? "").replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
const fmt$ = (r) => r.cost ? `$${r.cost.usd.toFixed(4)} <span class=muted>(${esc(r.cost.basis)})</span>`
  : r.costEst ? `≈$${r.costEst.lo.toFixed(3)}~${r.costEst.hi.toFixed(3)} <span class=muted>(추정${r.model === "gpt26" ? "·추론 토큰 제외" : ""})</span>` : "";
const cell = (s, m) => {
  const r = rows.find((x) => x.scene === s.id && x.model === m.key);
  const img = `img/${s.id}__${m.key}.jpg`;
  const o = obs[s.id]?.[m.key] ?? "";
  const body = r && r.ok
    ? `<a href="${img}" target="_blank"><img src="${img}" alt="${esc(s.id + " " + m.label)}"></a>`
    : `<div class="fail">실패/거절${r?.failures?.length ? ": " + esc(r.failures.join(" / ")) : ""}</div>`;
  return `<figure class="cell">${body}
    <figcaption><b>${esc(m.label)}</b><br>
      ${r?.ok ? `지연 ${r.elapsedSec.toFixed(1)}s${r.inferenceSec ? ` (추론 ${r.inferenceSec.toFixed(1)}s)` : ""} · 시도 ${r.attempts}회 · ${fmt$(r)}` : ""}
      ${o ? `<div class="obs"><span class="tag">관찰</span> ${esc(o)}</div>` : ""}
      <label class="pick"><input type="radio" name="best_${s.id}" value="${m.key}"> 이 장면 최고</label>
    </figcaption></figure>`;
};
const refThumbs = (s) => s.refs.map((r) => `<img class="ref" src="img/ref_${r}.jpg" alt="참조 ${r}"><div class="muted small">${esc(cfg.refs[r])}</div>`).join("");

const baseline = JSON.parse(fs.readFileSync(path.join(assetsDir, "baseline.json"), "utf8"));
const html = `<!DOCTYPE html><html lang="ko"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>docs/68 씬 일러 i2i PoC — ${OUT === "medium" ? "2.5 high vs medium 시트" : OUT ? "지연 재시험 시트" : "모델 비교 시트"}</title>
<style>
:root{--bg:#f6f5f2;--fg:#1d1d1f;--muted:#6b6b70;--card:#fff;--line:#e3e1dc;--accent:#3b5bdb;--warn:#c92a2a}
@media (prefers-color-scheme:dark){:root{--bg:#141416;--fg:#ececef;--muted:#9a9aa2;--card:#1e1e22;--line:#2e2e34;--accent:#7c93ff;--warn:#ff8787}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:14px/1.55 system-ui,-apple-system,"Segoe UI","Malgun Gothic",sans-serif}
header{padding:24px 28px 8px;max-width:1700px;margin:auto}h1{font-size:22px;margin:0 0 6px}h2{font-size:17px;margin:0 0 4px}
.muted{color:var(--muted)}.small{font-size:12px}main{max-width:1700px;margin:auto;padding:0 28px 60px}
table.sum{border-collapse:collapse;margin:12px 0 4px;background:var(--card)}table.sum td,table.sum th{border:1px solid var(--line);padding:6px 10px;text-align:right}table.sum th:first-child,table.sum td:first-child{text-align:left}
section.scene{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:16px;margin:18px 0}
.grid{display:grid;grid-template-columns:150px repeat(${MODELS.length},1fr);gap:12px;align-items:start}
.refs img.ref{width:100%;border-radius:6px;border:1px solid var(--line);background:#fff}
.cell{margin:0}.cell img{width:100%;border-radius:6px;display:block;border:1px solid var(--line)}
figcaption{font-size:12.5px;margin-top:6px}.obs{margin-top:4px}.tag{display:inline-block;font-size:11px;padding:0 6px;border-radius:8px;background:var(--line)}
.fail{aspect-ratio:16/9;display:flex;align-items:center;justify-content:center;border:1px dashed var(--warn);color:var(--warn);border-radius:6px;padding:10px;text-align:center}
.prompt{font-size:12.5px;color:var(--muted);margin:4px 0 12px;white-space:pre-wrap}
.pick{display:block;margin-top:6px;cursor:pointer}textarea{width:100%;min-height:44px;margin-top:10px;font:inherit;background:var(--bg);color:var(--fg);border:1px solid var(--line);border-radius:6px;padding:6px}
.base{display:grid;grid-template-columns:repeat(2,1fr);gap:12px}.base img{width:100%;border-radius:6px}
button{font:inherit;padding:8px 14px;border-radius:8px;border:1px solid var(--accent);background:var(--accent);color:#fff;cursor:pointer}
@media (max-width:900px){.grid{grid-template-columns:1fr}.base{grid-template-columns:1fr}}
</style></head><body>
<header>
<h1>씬 일러 i2i PoC — ${OUT === "medium" ? "GPT Image 2.5 high vs medium (8장면)" : OUT ? "GPT Image 2.5 지연 재시험 (Sunburst high · Flare high · Sunburst medium)" : "모델 비교 시트"} (2026-12-10)</h1>
<p class="muted">같은 자연어 프롬프트 + 공식 스프라이트 참조로 3개 모델을 비교합니다. 아래 "관찰"은 Claude가 정지 화면에서 본 사실이며 <b>품질 판정이 아닙니다. 최종 판정은 종원님 몫</b>입니다.
각 장면에서 "이 장면 최고"를 고르고 메모를 남긴 뒤 맨 아래 <b>판정 복사</b>로 결과를 가져가 주세요(브라우저에 자동 저장).</p>
<table class="sum"><tr><th>모델</th><th>성공/요청</th><th>실패 시도</th><th>지연 최소·중앙·최대(s)</th><th>장당 비용(평균)</th><th>비용 근거</th></tr>
${summary.map((s) => `<tr><td>${esc(MODELS.find((m) => m.key === s.model).label)}</td><td>${s.ok}/${s.n}</td><td>${s.failedAttempts}</td><td>${s.latMin?.toFixed(1)} · ${s.latMed?.toFixed(1)} · ${s.latMax?.toFixed(1)}</td><td>$${s.costAvg?.toFixed(4)}</td><td>${esc(s.costKind)}</td></tr>`).join("")}
<tr><td>현행 RunPod(기준선)</td><td colspan="2" class="muted">이번에 렌더 안 함</td><td>웜 30~90(원가 가정, 실측 아님) · 콜드 8분+</td><td>$0.021~0.032</td><td>docs/14_assets/bm_cost_table.md §3-3(추정)</td></tr>
</table>
<p class="small muted">이미지는 시트 용량을 위해 긴 변 1280px JPEG로 줄였습니다(원본 PNG는 커밋하지 않음). 이미지를 누르면 새 탭에서 크게 봅니다.</p>
</header><main>
<section class="scene"><h2>기준선 — 현행 RunPod 태그 방식 (아이리, 로컬 dev 기록 2장)</h2>
<p class="muted small">이번 시험 장면과 <b>같은 장면이 아닙니다</b>. 2026-08 로컬 dev DB(scene_illustrations id 3·4)에 남은 실제 운영 경로 결과물로, 화풍·외형 재현의 기준선으로만 봅니다. 로제타 기준선은 없습니다.</p>
<div class="base">${baseline.map((b) => `<figure class="cell"><a href="${b.img}" target="_blank"><img src="${b.img}" alt="기준선 ${b.id}"></a><figcaption><b>scene_illustrations #${b.id}</b><div class="prompt">${esc(b.prompt)}</div>${b.obs ? `<div class="obs"><span class="tag">관찰</span> ${esc(b.obs)}</div>` : ""}</figcaption></figure>`).join("")}</div>
</section>
${cfg.scenes.map((s) => `<section class="scene" data-scene="${s.id}"><h2>${esc(s.id)} — ${esc(s.type)}</h2>
<div class="prompt">${esc(s.prompt)}</div>
<div class="grid"><div class="refs"><div class="small muted">참조</div>${refThumbs(s)}</div>${MODELS.map((m) => cell(s, m)).join("")}</div>
<textarea name="note_${s.id}" placeholder="종원 메모 (이 장면)"></textarea></section>`).join("")}
<section class="scene"><h2>공통 프롬프트</h2><div class="prompt">${esc(cfg.common_prefix)}[장면]${esc(cfg.common_suffix)}</div></section>
<p><button id="copy">판정 복사</button> <span id="copied" class="muted"></span></p>
</main>
<script>
const KEY='docs68-judgement${OUT ? "-" + OUT : ""}';
const st=JSON.parse(localStorage.getItem(KEY)||'{}');
document.querySelectorAll('input[type=radio],textarea').forEach(el=>{
  if(el.type==='radio'){if(st[el.name]===el.value)el.checked=true;}else if(st[el.name])el.value=st[el.name];
  el.addEventListener('change',()=>{st[el.name]=el.value;localStorage.setItem(KEY,JSON.stringify(st));});
  el.addEventListener('input',()=>{st[el.name]=el.value;localStorage.setItem(KEY,JSON.stringify(st));});
});
document.getElementById('copy').onclick=async()=>{
  const lines=[...document.querySelectorAll('section[data-scene]')].map(s=>{const id=s.dataset.scene;return id+': 최고='+(st['best_'+id]||'-')+' / 메모='+(st['note_'+id]||'');});
  const t='docs/68 비교 시트 판정\\n'+lines.join('\\n');
  try{await navigator.clipboard.writeText(t);document.getElementById('copied').textContent='복사됨';}catch(e){prompt('복사해 주세요',t);}
};
</script></body></html>`;
fs.writeFileSync(path.join(assetsDir, OUT ? `${OUT}_sheet.html` : "comparison_sheet.html"), html);
console.log(JSON.stringify(summary, null, 1));
