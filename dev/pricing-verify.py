# -*- coding: utf-8 -*-
"""阶段十 · AI 智能定价端到端验收脚本（仅依赖 Python 标准库）。

用法（后端已启动，且 dev/pricing-demo.sql 已导入）：
    python dev/pricing-verify.py

说明：
- 默认连接 http://127.0.0.1:18081，管理员账号 local-admin（可被环境变量 MALL_BASE / MALL_ADMIN_USER / MALL_ADMIN_PASS 覆盖）。
- 脚本假设定价策略处于初始状态（auto_enabled=0、backtest_passed=0、当日无调价单）。若同一数据库重复执行，
  请先用 mysql 重置：UPDATE pricing_policy SET auto_enabled=0, backtest_passed=0 WHERE id=1;
  DELETE FROM price_adjust_task; DELETE FROM price_change_log; DELETE FROM pricing_report;
  DELETE FROM price_factor_snapshot WHERE business_date >= CURDATE() - INTERVAL 1 DAY;
- 演示数据 ID 以 dev/pricing-demo.sql 最后一次导入的 SELECT 结果为准（脚本自动从 /api/admin/pricing/orders 的 productId 识别）。
"""
import json
import os
import sys
import urllib.error
import urllib.request
from datetime import date, timedelta

BASE = os.environ.get("MALL_BASE", "http://127.0.0.1:18081").rstrip("/")
ADMIN_USER = os.environ.get("MALL_ADMIN_USER", "local-admin")
ADMIN_PASS = os.environ.get("MALL_ADMIN_PASS", "7421d602f7d141f3a56f1decba445f9d")

# dev/pricing-demo.sql 当前一次导入产生的演示对象（productId, skuId）；可用环境变量覆盖。
DEMO = {
    "SLOW": (int(os.environ.get("DEMO_SLOW", "43")), int(os.environ.get("DEMO_SLOW_SKU", "64"))),
    "HOT": (int(os.environ.get("DEMO_HOT", "44")), int(os.environ.get("DEMO_HOT_SKU", "65"))),
    "L2": (int(os.environ.get("DEMO_L2", "45")), int(os.environ.get("DEMO_L2_SKU", "66"))),
    "DEV": (int(os.environ.get("DEMO_DEV", "46")), int(os.environ.get("DEMO_DEV_SKU", "67"))),
    "LOWM": (int(os.environ.get("DEMO_LOWM", "47")), int(os.environ.get("DEMO_LOWM_SKU", "68"))),
    "AI": (int(os.environ.get("DEMO_AI", "48")), int(os.environ.get("DEMO_AI_SKU", "69"))),
    "CLOTH": (int(os.environ.get("DEMO_CLOTH", "49")), None),
    "OVER": (int(os.environ.get("DEMO_OVER", "50")), int(os.environ.get("DEMO_OVER_SKU", "70"))),
}

TOKEN = None
passed = 0
failed = 0


def http(method, path, body=None, auth=True):
    url = BASE + path if path.startswith(("/api", "/v3", "/actuator")) else BASE + "/api/" + path
    data = None if body is None else json.dumps(body).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if auth and TOKEN:
        headers["Authorization"] = "Bearer " + TOKEN
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"raw": raw}


def admin(method, path, body=None):
    code, res = http(method, "/api/admin/pricing/" + path, body)
    if code != 200 or res.get("code") != 0:
        raise RuntimeError("调用失败 %s %s -> HTTP %s %s" % (method, path, code, res))
    return res.get("data")


def link_preview(query):
    code, res = http("GET", "/api/admin/recycle/link-preview?" + query)
    if code != 200 or res.get("code") != 0:
        raise RuntimeError("回收联动预览失败 -> %s %s" % (code, res))
    return res.get("data")


def public(path):
    code, res = http("GET", "/api/" + path, auth=False)
    if code != 200 or res.get("code") != 0:
        raise RuntimeError("公开接口失败 %s -> %s %s" % (path, code, res))
    return res.get("data")


def check(name, cond, detail=""):
    global passed, failed
    if cond:
        passed += 1
        print("  PASS  " + name + (("  [" + detail + "]") if detail else ""))
    else:
        failed += 1
        print("  FAIL  " + name + (("  [" + detail + "]") if detail else ""))


def section(title):
    print("\n== " + title)


def sale_price(product_id, sku_id=None):
    d = public("product/%d" % product_id)
    if sku_id:
        for s in d.get("skus") or []:
            if str(s.get("skuId")) == str(sku_id):
                return float(s.get("salePrice"))
    return float(d.get("salePrice"))


def task_of(items, product_id):
    for it in items:
        if str(it.get("productId")) == str(product_id):
            return it
    return None


def main():
    global TOKEN
    section("0. 登录与策略初始状态")
    code, res = http("POST", "/api/admin/login", {"username": ADMIN_USER, "password": ADMIN_PASS}, auth=False)
    assert code == 200 and res.get("code") == 0, "管理员登录失败：%s" % res
    TOKEN = res["data"]["token"]
    policy = admin("GET", "policy")
    check("策略初始为仅试算（自动开关关闭）", policy["autoEnabled"] is False)
    check("策略参数默认值", policy["fulfillCost"] == "5" and policy["targetMargin"] == "0.2" and policy["minMargin"] == "0.08"
          and policy["deviationLimit"] == "0.3" and policy["dailyLimit"] == "0.15" and policy["hotLimit"] == "0.1", str(policy)[:80])
    if policy.get("backtestPassed"):
        print("  WARN  数据库回测标记已为通过；下方“未回测不得开启自动执行”将被跳过，请按脚本头部说明重置。")

    section("1. 价格试算接口（只读，三层明细可解释）")
    pv = {}
    for name, (pid, sku) in DEMO.items():
        body = {"productId": pid}
        if sku:
            body["skuId"] = sku
        pv[name] = admin("POST", "preview", body)
    x = pv["SLOW"]
    check("滞销：#43 基准 106.25 × 库龄 0.9（2 档）= 95.63，cold_start 纯规则",
          x["l1"]["basePrice"] == "106.25" and x["l1"]["ageSteps"] == 2 and x["l1"]["ageFactor"] == "0.9000"
          and x["suggestedPrice"] == "95.63" and x["l2"]["coldStart"] is True and x["reasonCode"] == "SLOW_MOVING",
          "suggested=%s ageF=%s budget=%s" % (x["suggestedPrice"], x["l1"]["ageFactor"], x["l1"]["basePrice"]))
    check("滞销：未触发偏差/毛利人工复核，L3 模板 PRICE_ANOMALY@v1 仅标记",
          x["manual"] is False and x["l3"]["ok"] is True and x["l3"]["anomaly"] is False
          and x["l3"]["templateVersion"] == "PRICE_ANOMALY@v1")
    x = pv["HOT"]
    check("热销：L1 116.88（+10%）被热销另限 10% 压至 116.87，涨幅 ≤10%",
          x["l1"]["hotFactor"] == "1.1000" and x["l1"]["price"] == "116.88" and x["suggestedPrice"] == "116.87"
          and x["smoothing"]["limitedBy"] == "HOT_UP_LIMIT" and abs(float(x["smoothing"]["changeRate"]) - 0.1) < 1e-9
          and x["reasonCode"] == "HOT_SALE", "suggested=%s limitedBy=%s rate=%s" % (x["suggestedPrice"], x["smoothing"]["limitedBy"], x["smoothing"]["changeRate"]))
    check("热销：样本 11 < 阈值 12 仍 cold_start", x["l2"]["coldStart"] is True and x["l2"]["sampleCount"] == 11)
    x = pv["L2"]
    check("统计层：17 样本分位 P25/P50/P75=96/104/110，L1 100 与 P50 加权 = 102",
          x["l2"]["applied"] is True and x["l2"]["p25"] == "96.00" and x["l2"]["p50"] == "104.00"
          and x["l2"]["p75"] == "110.00" and x["l2"]["blended"] == "102.00" and x["suggestedPrice"] == "102.00"
          and x["deterministic"]["source"] == "L2_BLEND", "blended=%s" % x["l2"]["blended"])
    x = pv["DEV"]
    check("偏差挂起：未限幅确定性价 140（相对 100 偏差 40%>30%）→ 转人工，即使 L3 判断正常",
          x["deterministic"]["price"] == "140.00" and x["deterministic"]["deviationExceeded"] is True
          and x["manual"] is True and x["reasonCode"] == "DEVIATION_LIMIT" and x["l3"]["anomaly"] is False
          and x["suggestedPrice"] == "115.00", "det=%s reason=%s" % (x["deterministic"]["price"], x["reasonCode"]))
    x = pv["LOWM"]
    check("最低毛利：ACCEPTABLE 0.85 折后 111.56，毛利率 5.88% < 8% → 转人工",
          x["l1"]["price"] == "111.56" and abs(float(x["l1"]["marginAtL1"]) - 0.0588) < 1e-9
          and x["manual"] is True and x["reasonCode"] == "LOW_MARGIN")
    x = pv["AI"]
    check("AI 异常书：正常试算 108.75 可执行", x["suggestedPrice"] == "108.75" and x["manual"] is False)
    x = admin("POST", "preview", {"productId": DEMO["AI"][0], "skuId": DEMO["AI"][1], "mockAnomaly": True})
    check("AI 异常书：注入 L3 异常 → 转人工，建议价仍来自确定性规则 108.75（模型不改价）",
          x["manual"] is True and x["reasonCode"] == "AI_ANOMALY" and x["suggestedPrice"] == "108.75"
          and x["l3"]["anomaly"] is True and x["l3"]["severity"] == "HIGH")
    x = pv["CLOTH"]
    check("服装一物一品：成本 50 + 履约 5 → 68.75", x["suggestedPrice"] == "68.75" and x["manual"] is False and x["productType"] == "CLOTHING")
    x = pv["OVER"]
    check("积压书：规则价 68.75 触及每日累计降幅 15% 下限 → 76.50",
          x["l1"]["price"] == "68.75" and x["smoothing"]["limitedBy"] == "DAILY_DOWN_LIMIT"
          and x["suggestedPrice"] == "76.50" and abs(float(x["smoothing"]["changeRate"]) + 0.15) < 1e-9)
    check("试算不写价、不落单：公开详情价为原价 100.00",
          sale_price(DEMO["SLOW"][0], DEMO["SLOW"][1]) == 100.0 and sale_price(DEMO["HOT"][0], DEMO["HOT"][1]) == 106.25
          and sale_price(DEMO["L2"][0], DEMO["L2"][1]) == 100.0)

    section("2. 因子快照与每日建议单（默认只试算）")
    snap = admin("POST", "snapshot", {})
    check("快照生成：34 个对象，33 个冷启动纯规则，1 个统计层生效",
          snap["objects"] == 34 and snap["coldStart"] == 33 and snap["ruleObjects"] == 1, str(snap))
    run1 = admin("POST", "run", {"mockAnomalyProductIds": [DEMO["AI"][0]]})
    items1 = run1["items"]
    check("首次生成建议单：34 个对象新建 34 单，试算 5、转人工 29、已生效 0（自动关闭）",
          run1["created"] == 34 and run1["pending"] == 5 and run1["manualReview"] == 29 and run1["applied"] == 0
          and run1["autoEnabled"] is False, json.dumps({k: run1[k] for k in ["created", "pending", "manualReview", "applied"]}))
    t_slow, t_hot, t_l2 = task_of(items1, DEMO["SLOW"][0]), task_of(items1, DEMO["HOT"][0]), task_of(items1, DEMO["L2"][0])
    t_dev, t_lowm, t_ai = task_of(items1, DEMO["DEV"][0]), task_of(items1, DEMO["LOWM"][0]), task_of(items1, DEMO["AI"][0])
    t_cloth, t_over = task_of(items1, DEMO["CLOTH"][0]), task_of(items1, DEMO["OVER"][0])
    check("滞销/热销/统计/积压/服装均为 PENDING 试算单",
          all(t and t["status"] == "PENDING" for t in [t_slow, t_hot, t_l2, t_cloth, t_over]))
    check("偏差/低毛利/AI 异常单为 MANUAL_REVIEW",
          t_dev and t_dev["status"] == "MANUAL_REVIEW" and t_dev["reasonCode"] == "DEVIATION_LIMIT"
          and t_lowm and t_lowm["status"] == "MANUAL_REVIEW" and t_lowm["reasonCode"] == "LOW_MARGIN"
          and t_ai and t_ai["status"] == "MANUAL_REVIEW" and t_ai["reasonCode"] == "AI_ANOMALY" and t_ai["aiAnomaly"] is True)
    check("试算/落单后实际价格仍未变化（未启用不写价）",
          sale_price(DEMO["SLOW"][0], DEMO["SLOW"][1]) == 100.0 and sale_price(DEMO["HOT"][0], DEMO["HOT"][1]) == 106.25)

    section("3. 同日重跑幂等")
    run2 = admin("POST", "run", {})
    orders = admin("GET", "orders?page=1&size=100")
    check("同日重跑：不新建、全部刷新，调价单总数仍为 34",
          run2["created"] == 0 and run2["refreshed"] == 34 and orders["total"] == 34,
          "created=%s refreshed=%s total=%s" % (run2["created"], run2["refreshed"], orders["total"]))
    t_ai2 = task_of(orders["items"], DEMO["AI"][0])
    check("同日重跑：演示注入的 AI 异常单保持 MANUAL_REVIEW（不被旧任务覆盖回试算）",
          t_ai2["status"] == "MANUAL_REVIEW" and t_ai2["reasonCode"] == "AI_ANOMALY")
    check("同日重跑后仍无任何价格变更日志",
          len(admin("GET", "history?productId=%d&skuId=%d" % DEMO["SLOW"])["points"]) == 0)

    section("4. 显式启用试算单（滞销降价 / 热销上浮）")
    r = admin("POST", "orders/%s/apply" % t_slow["id"], None)
    check("滞销单显式启用：100.00 → 95.63，状态 APPLIED", r["status"] == "APPLIED" and r["appliedPrice"] == "95.63")
    check("滞销商品详情价与 SKU 价同步更新为 95.63",
          sale_price(DEMO["SLOW"][0], DEMO["SLOW"][1]) == 95.63 and sale_price(DEMO["SLOW"][0]) == 95.63)
    r2 = admin("POST", "orders/%s/apply" % t_hot["id"], None)
    check("热销单显式启用：106.25 → 116.87（+9.995%，未超 10%）", r2["status"] == "APPLIED" and r2["appliedPrice"] == "116.87"
          and sale_price(DEMO["HOT"][0], DEMO["HOT"][1]) == 116.87)
    code, res = http("POST", "/api/admin/pricing/orders/%s/apply" % t_slow["id"])
    check("已生效调价单重复执行被拒绝（不重复调价）", res.get("code") == 20001, "%s %s" % (res.get("code"), res.get("message")))
    code, res = http("POST", "/api/admin/pricing/orders/%s/apply" % t_hot["id"])
    check("已生效热销单重复执行被拒绝", res.get("code") == 20001)
    h = admin("GET", "history?productId=%d&skuId=%d" % DEMO["SLOW"])
    check("价格历史曲线记录滞销调价点（RULE 触发，关联调价单）",
          len(h["points"]) == 1 and h["points"][0]["oldPrice"] == "100.00" and h["points"][0]["newPrice"] == "95.63"
          and h["points"][0]["triggerType"] == "RULE" and str(h["points"][0]["adjustTaskId"]) == str(t_slow["id"]))

    section("5. 异常单处理：采纳 / 忽略 / 改价")
    code, res = http("POST", "/api/admin/pricing/orders/%s/resolve" % t_lowm["id"], {"action": "REPRICE", "price": 0})
    check("异常单改价必须大于 0", res.get("code") == 10001)
    r = admin("POST", "orders/%s/resolve" % t_ai["id"], {"action": "ADOPT", "note": "AI 标记后人工复核通过"})
    check("AI 异常单采纳：108.75 生效，resolution=ADOPT 且记录处理人/时间",
          r["status"] == "APPLIED" and r["appliedPrice"] == "108.75" and r["resolution"] == "ADOPT"
          and r["resolvedBy"] and r["resolvedAt"] and sale_price(DEMO["AI"][0], DEMO["AI"][1]) == 108.75)
    r = admin("POST", "orders/%s/resolve" % t_lowm["id"], {"action": "IGNORE", "note": "低毛利维持现价"})
    check("低毛利异常单忽略：状态 IGNORED，价格保持 125.00",
          r["status"] == "IGNORED" and r["resolution"] == "IGNORE" and sale_price(DEMO["LOWM"][0], DEMO["LOWM"][1]) == 125.0)
    r = admin("POST", "orders/%s/resolve" % t_dev["id"], {"action": "REPRICE", "price": 104.5, "note": "偏差过大人工定价"})
    check("偏差挂起单人工改价：104.50 生效，resolution=REPRICE",
          r["status"] == "APPLIED" and r["appliedPrice"] == "104.50" and r["resolution"] == "REPRICE"
          and sale_price(DEMO["DEV"][0], DEMO["DEV"][1]) == 104.50)
    h = admin("GET", "history?productId=%d&skuId=%d" % DEMO["DEV"])
    check("人工改价日志 trigger_type=MANUAL", len(h["points"]) == 1 and h["points"][0]["triggerType"] == "MANUAL")

    section("6. 人工改价不被旧任务覆盖 + 冲突重算")
    lp, ls = DEMO["L2"]
    r = admin("POST", "manual-price", {"productId": lp, "skuId": ls, "price": 99, "reason": "人工改价（冲突演示）"})
    check("人工改价成功：100.00 → 99.00", r["oldPrice"] == "100.00" and r["newPrice"] == "99.00" and sale_price(lp, ls) == 99.0)
    code, res = http("POST", "/api/admin/pricing/orders/%s/apply" % t_l2["id"])
    check("旧调价单执行被乐观校验拦截（原价 100 ≠ 当前价 99），返回 20001 冲突",
          res.get("code") == 20001 and "不覆盖当前价" in res.get("message", ""), "%s %s" % (res.get("code"), res.get("message")))
    check("人工价 99.00 未被旧调价单覆盖", sale_price(lp, ls) == 99.0)
    d = admin("GET", "orders/%s" % t_l2["id"])
    check("旧调价单状态置为 CONFLICT（作废等待重算）", d["status"] == "CONFLICT")
    run3 = admin("POST", "run", {})
    t_l2b = task_of(run3["items"], lp)
    d = admin("GET", "orders/%s" % t_l2["id"])
    check("重算：同日冲突单原位重算（CONFLICT_RECALC），按当前价 99 重新给出 102.00",
          run3.get("conflictRecalculated") == 1 and t_l2b["outcome"] == "CONFLICT_RECALC"
          and d["status"] == "PENDING" and d["originalPrice"] == "99.00" and d["suggestedPrice"] == "102.00"
          and sale_price(lp, ls) == 99.0, "outcome=%s status=%s orig=%s sugg=%s" % (t_l2b["outcome"], d["status"], d["originalPrice"], d["suggestedPrice"]))

    section("7. 回测门禁、自动执行开关与自动生效")
    if not policy.get("backtestPassed"):
        code, res = http("POST", "/api/admin/pricing/auto", {"enabled": True})
        check("回测未通过时禁止开启自动执行", res.get("code") == 10001 and "回测" in res.get("message", ""), "%s %s" % (res.get("code"), res.get("message")))
    bt = admin("POST", "backtest")
    check("回测按时间切分（前 60 天训练 / 后 30 天验证）并报告样本、误差、覆盖率",
          bt["trainDays"] == 60 and bt["validationDays"] == 30 and bt["deals90d"] > 0
          and bt["validationSamples"] > 0 and bt["coveredSamples"] > 0 and "coverage" in bt
          and bt["ruleMape"] is not None and bt["modelMape"] is not None and bt["passed"] is True,
          "samples=%s/%s coverage=%s ruleMAPE=%s modelMAPE=%s" % (bt["coveredSamples"], bt["validationSamples"], bt["coverage"], bt["ruleMape"], bt["modelMape"]))
    p = admin("POST", "auto", {"enabled": True})
    check("回测通过后可人工开启自动执行", p["autoEnabled"] is True and p["backtestPassed"] is True)
    run4 = admin("POST", "run", {})
    d = admin("GET", "orders/%s" % t_l2["id"])
    check("自动执行开启后：正常单自动生效 99.00 → 102.00（autoEnabled=True）",
          run4["autoEnabled"] is True and d["status"] == "APPLIED" and d["appliedPrice"] == "102.00"
          and sale_price(lp, ls) == 102.0, "status=%s applied=%s" % (d["status"], d["appliedPrice"]))
    h = admin("GET", "history?productId=%d&skuId=%d" % (lp, ls))
    check("自动生效日志 trigger_type=MODEL（统计层加权）且关联调价单",
          h["points"][-1]["triggerType"] == "MODEL" and h["points"][-1]["newPrice"] == "102.00"
          and h["points"][-1]["adjustTaskId"] == str(t_l2["id"]), str(h["points"][-1]))
    run5 = admin("POST", "run", {})
    item5 = task_of(run5["items"], lp)
    check("自动生效后同日再跑：已生效单跳过，不重复调价",
          item5["outcome"] == "SKIPPED" and admin("GET", "history?productId=%d&skuId=%d" % (lp, ls))["points"][-1]["newPrice"] == "102.00")

    section("8. 策略周报（SCENE=PRICE_REPORT，Markdown 存档）")
    end = date.today()
    start = end - timedelta(days=6)
    rep = admin("POST", "reports", {"start": start.isoformat(), "end": end.isoformat()})
    check("周报生成并落库：场景 PRICE_REPORT，模板 PRICE_REPORT@v1，含 Markdown 正文",
          rep["scene"] == "PRICE_REPORT" and rep.get("templateVersion") == "PRICE_REPORT@v1"
          and "# 定价策略周报" in rep["markdown"] and "## 调价执行分析" in rep["markdown"])
    lst = admin("GET", "reports?page=1&size=10")
    check("周报列表可查", any(str(r["id"]) == str(rep["id"]) for r in lst))
    det = admin("GET", "reports/%s" % rep["id"])
    check("周报详情可查且内容一致", det["markdown"] == rep["markdown"])

    section("9. 回收联动（读取上个已完成周期快照，冻结周期外不重算）")
    y = (end - timedelta(days=1)).isoformat()
    snap_y = admin("POST", "snapshot", {"businessDate": y})
    check("生成上一业务日快照（用于回收联动读取已完成周期）", snap_y["businessDate"] == y and snap_y["objects"] == 34)
    hot = link_preview("isbn=9789900000102")
    check("热销 ISBN 库存 3（<4）且近 30 天销量 11（≥3）→ 回收系数上浮 1.05",
          hot["applied"] is True and float(hot["factor"]) == 1.05 and hot["stock"] == 3 and hot["sales30"] == 11, str(hot))
    over = link_preview("isbn=9789900000107")
    check("积压 ISBN 库存 6（≥4）且近 30 天销量 0（<3）→ 回收系数下调 0.85",
          over["applied"] is True and float(over["factor"]) == 0.85 and over["stock"] == 6 and over["sales30"] == 0, str(over))
    slow = link_preview("isbn=9789900000101")
    check("库存与动销均正常的 ISBN → 系数维持 1.0", slow["applied"] is True and float(slow["factor"]) == 1.0, str(slow))

    section("10. Swagger / OpenAPI 可直接演示价格试算")
    code, docs = http("GET", "/v3/api-docs", auth=False)
    paths = docs.get("paths", {}) if isinstance(docs, dict) else {}
    op = paths.get("/api/admin/pricing/preview", {}).get("post", {})
    check("OpenAPI 文档包含 POST /api/admin/pricing/preview（带请求参数与三层返回）",
          code == 200 and bool(op) and "requestBody" in op and "responses" in op)
    code, docs = http("GET", "/v3/api-docs", auth=False)
    check("OpenAPI 文档覆盖定价主要接口（policy/run/orders/backtest/reports/history）",
          all(p in paths for p in ["/api/admin/pricing/policy", "/api/admin/pricing/run", "/api/admin/pricing/orders",
                                   "/api/admin/pricing/backtest", "/api/admin/pricing/reports", "/api/admin/pricing/history"]))

    print("\n================ 验收结果：PASS %d / FAIL %d ================" % (passed, failed))
    if failed:
        sys.exit(1)


if __name__ == "__main__":
    main()
