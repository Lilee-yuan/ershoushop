#!/usr/bin/env node
/**
 * 阶段十一压测工具（无第三方依赖；本机未安装 JMeter/wrk 时的等价替代，语义与 wrk 一致：
 * 固定并发 worker 持续压测指定时长，统计 QPS / P50 / P95 / P99 / 最大延迟 / 错误率）。
 *
 * 用法：
 *   node dev/bench.mjs --target list   --concurrency 50 --duration 10 --label before-c50 --out .local/bench/before-c50-list.json
 *   node dev/bench.mjs --target detail --path .local/perf-bench.json 中 detailPath 对应商品 --concurrency 100 ...
 *   node dev/bench.mjs --target order  --concurrency 50 --duration 10 ...
 *   node dev/bench.mjs --target orders --mode page|cursor --concurrency 20 --duration 10 ...（会员订单列表深分页）
 *
 * 目标：
 *   list    商品列表（GET listPath）
 *   search  商品搜索（GET searchPath）
 *   detail  商品详情（GET detailPath 或 --detail hot 使用 detailHotPath）
 *   order   下单（POST /api/cart 加购 + POST /api/order 下单，每个 worker 使用独立压测会员令牌）
 *   orders  会员订单列表（--mode page=深分页 offset，cursor=游标分页）
 *   admin-orders 管理端订单列表（需传入 --token 管理员令牌）
 */
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.dirname(path.dirname(fileURLToPath(import.meta.url)));
const args = {};
for (let i = 2; i < process.argv.length; i++) {
  const a = process.argv[i];
  if (a.startsWith('--')) {
    const k = a.slice(2);
    const next = process.argv[i + 1];
    if (next === undefined || next.startsWith('--')) args[k] = true;
    else { args[k] = next; i++; }
  }
}
const BASE = (args.base || 'http://127.0.0.1:18081').replace(/\/$/, '');
const TARGET = args.target || 'list';
const CONCURRENCY = parseInt(args.concurrency || '50', 10);
const DURATION = parseFloat(args.duration || '10');
const LABEL = args.label || `${TARGET}-c${CONCURRENCY}`;
const PREP = path.resolve(ROOT, args.prep || '.local/perf-bench.json');
const OUT = args.out ? path.resolve(ROOT, args.out) : null;

const prep = fs.existsSync(PREP) ? JSON.parse(fs.readFileSync(PREP, 'utf8')) : null;
const agent = new http.Agent({ keepAlive: true, maxSockets: CONCURRENCY + 10, maxFreeSockets: CONCURRENCY + 10 });

function request(method, urlPath, body, token) {
  return new Promise((resolve) => {
    const payload = body === undefined || body === null ? null : Buffer.from(JSON.stringify(body));
    const headers = { 'Accept': 'application/json' };
    if (payload) { headers['Content-Type'] = 'application/json'; headers['Content-Length'] = payload.length; }
    if (token) headers['Authorization'] = 'Bearer ' + token;
    const started = process.hrtime.bigint();
    const req = http.request(BASE + urlPath, { method, headers, agent }, (res) => {
      let raw = '';
      res.setEncoding('utf8');
      res.on('data', (c) => { raw += c; });
      res.on('end', () => {
        const ms = Number(process.hrtime.bigint() - started) / 1e6;
        let ok = res.statusCode >= 200 && res.statusCode < 300;
        let code = 0; let message = '';
        try { const j = JSON.parse(raw); code = j.code; message = j.message || ''; ok = ok && j.code === 0; }
        catch { ok = false; message = raw.slice(0, 80); }
        resolve({ ok, status: res.statusCode, code, message, ms });
      });
    });
    req.setTimeout(15000, () => req.destroy(new Error('timeout')));
    req.on('error', (e) => {
      const ms = Number(process.hrtime.bigint() - started) / 1e6;
      resolve({ ok: false, status: 0, code: -1, message: String(e.message || e), ms });
    });
    if (payload) req.write(payload);
    req.end();
  });
}

function targetOf(worker) {
  switch (TARGET) {
    case 'list': return { method: 'GET', path: prep ? prep.listPath : '/api/product/list?page=1&size=20' };
    case 'search': return { method: 'GET', path: prep ? prep.searchPath : '/api/product/search?keyword=%E7%AE%97%E6%B3%95%E5%AF%BC%E8%AE%BA&page=1&size=20' };
    case 'detail': return { method: 'GET', path: (args.detail === 'hot' ? prep.detailHotPath : prep.detailPath) || '/api/product/43' };
    case 'orders': return { method: 'GET', path: args.path || (args.mode === 'cursor' ? prep.history.cursorPath : prep.history.pagePath), token: prep.history.token };
    case 'admin-orders': return { method: 'GET', path: args.path || '/api/admin/order?page=1&size=20', token: args.token };
    default: return null;
  }
}

const runId = Date.now().toString(36);
async function worker(id) {
  const stats = { latencies: [], errors: 0, errorSamples: [], count: 0 };
  const deadline = Date.now() + DURATION * 1000;
  let seq = 0;
  if (TARGET === 'order') {
    const tk = prep.tokens[id % prep.tokens.length];
    while (Date.now() < deadline) {
      seq++;
      const c = await request('POST', '/api/cart', { productId: prep.order.productId, skuId: prep.order.skuId, quantity: 1 }, tk.token);
      if (!c.ok) { stats.errors++; stats.count++; if (stats.errorSamples.length < 3) stats.errorSamples.push('cart: ' + c.status + ' ' + c.message); continue; }
      const r = await request('POST', '/api/order', { requestKey: `bench-${runId}-${id}-${seq}`, addressId: tk.addressId }, tk.token);
      stats.count++;
      if (r.ok) stats.latencies.push(r.ms);
      else { stats.errors++; if (stats.errorSamples.length < 3) stats.errorSamples.push('order: ' + r.status + ' ' + r.message); }
    }
    return stats;
  }
  const t = targetOf(id);
  if (!t) throw new Error('未知 target: ' + TARGET);
  while (Date.now() < deadline) {
    stats.count++;
    const r = await request(t.method, t.path, undefined, t.token || (TARGET.startsWith('admin') ? args.token : (prep && prep.tokens[0].token)));
    if (r.ok) stats.latencies.push(r.ms);
    else { stats.errors++; if (stats.errorSamples.length < 3) stats.errorSamples.push(r.status + ' ' + r.code + ' ' + r.message); }
  }
  return stats;
}

function pct(sorted, p) {
  if (!sorted.length) return 0;
  const idx = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[Math.max(0, idx)];
}

const startedAt = Date.now();
const results = await Promise.all(Array.from({ length: CONCURRENCY }, (_, i) => worker(i)));
const elapsed = (Date.now() - startedAt) / 1000;
const lat = [];
let errors = 0, total = 0; const samples = [];
for (const r of results) {
  for (const v of r.latencies) lat.push(v);
  errors += r.errors; total += r.count;
  for (const s of r.errorSamples) if (samples.length < 6) samples.push(s);
}
lat.sort((a, b) => a - b);
const ok = lat.length;
const summary = {
  label: LABEL, target: TARGET, mode: args.mode || null, concurrency: CONCURRENCY, durationSec: Number(elapsed.toFixed(2)),
  requests: total, success: ok, errors, errorRate: total ? Number(((errors / total) * 100).toFixed(3)) : 0,
  qps: Number((total / elapsed).toFixed(1)), successQps: Number((ok / elapsed).toFixed(1)),
  avgMs: ok ? Number((lat.reduce((a, b) => a + b, 0) / ok).toFixed(2)) : 0,
  p50Ms: Number(pct(lat, 50).toFixed(2)), p95Ms: Number(pct(lat, 95).toFixed(2)), p99Ms: Number(pct(lat, 99).toFixed(2)),
  maxMs: ok ? Number(lat[ok - 1].toFixed(2)) : 0, errorSamples: samples, at: new Date().toISOString(),
};
if (OUT) { fs.mkdirSync(path.dirname(OUT), { recursive: true }); fs.writeFileSync(OUT, JSON.stringify(summary, null, 1)); }
console.log(JSON.stringify(summary));
agent.destroy();
