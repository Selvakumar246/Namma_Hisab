import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

from aiohttp import web
from dotenv import load_dotenv

BASE_DIR = Path(__file__).resolve().parent.parent
LOGO_PATH = BASE_DIR / "assets" / "images" / "nammahisab_logo.png"

# Load optional .env files if present; app starts cleanly without any .env file.
load_dotenv(BASE_DIR / ".env")
load_dotenv(BASE_DIR / "backend" / ".env")


class OfflinePosState:
    """In-memory offline POS state mirroring NammaHisab's mobile catalog and ledger."""

    def __init__(self) -> None:
        self.inventory: list[dict[str, Any]] = [
            {"id": 1, "name": "Idli", "aliases": ["idli", "idly", "italy"], "cost": 10, "sell": 20, "stock": 60},
            {"id": 2, "name": "Vada", "aliases": ["vada", "wada", "medu vada"], "cost": 8, "sell": 15, "stock": 45},
            {"id": 3, "name": "Dosa", "aliases": ["dosa", "dosai", "dhosa"], "cost": 22, "sell": 50, "stock": 40},
            {"id": 4, "name": "Poori", "aliases": ["poori", "puri"], "cost": 20, "sell": 45, "stock": 30},
            {"id": 5, "name": "Pongal", "aliases": ["pongal", "ven pongal"], "cost": 25, "sell": 50, "stock": 25},
            {"id": 6, "name": "Tea", "aliases": ["tea", "chai", "chaha"], "cost": 5, "sell": 15, "stock": 100},
            {"id": 7, "name": "Coffee", "aliases": ["coffee", "filter coffee", "kaapi", "kapi"], "cost": 8, "sell": 20, "stock": 80},
            {"id": 8, "name": "Samosa", "aliases": ["samosa"], "cost": 8, "sell": 20, "stock": 40},
            {"id": 9, "name": "Meals", "aliases": ["meals", "thali"], "cost": 55, "sell": 110, "stock": 35},
            {"id": 10, "name": "Biryani", "aliases": ["biryani", "biriyani"], "cost": 70, "sell": 140, "stock": 25},
        ]
        self.transactions: list[dict[str, Any]] = [
            {"id": 1, "summary": "4 Tea, 2 Vada", "total": 90, "profit": 54, "mode": "CASH", "time": "09:15"},
            {"id": 2, "summary": "2 Dosa, 2 Coffee", "total": 140, "profit": 80, "mode": "UPI", "time": "10:05"},
        ]
        self.pending_sale: dict[str, Any] | None = None
        self.next_id = 3
        self.next_item_id = 11

    def snapshot(self) -> dict[str, Any]:
        revenue = sum(t["total"] for t in self.transactions)
        profit = sum(t["profit"] for t in self.transactions)
        cash = sum(t["total"] for t in self.transactions if t["mode"] == "CASH")
        upi = sum(t["total"] for t in self.transactions if t["mode"] == "UPI")
        return {
            "metrics": {
                "todayRevenue": revenue,
                "todayProfit": profit,
                "cashTotal": cash,
                "upiTotal": upi,
            },
            "inventory": self.inventory,
            "transactions": list(reversed(self.transactions)),
            "aiStatus": get_ai_key_status(),
        }

    def process_command(self, raw_text: str, lang: str = "en") -> dict[str, Any]:
        text = re.sub(r"^\s*(?:(?:hey|hi|hello)[\s,.:;!?-]+hisaa?b|hisaa?b)[\s,.:;!?-]*", "", raw_text.strip(), flags=re.I)
        lower = text.lower().strip()
        if not lower:
            return {"handled": True, "reply": "Yes?", "snapshot": self.snapshot()}

        if self.pending_sale is not None:
            mode = self._detect_payment_mode(lower)
            if mode:
                draft = self.pending_sale
                self.pending_sale = None
                return self._commit_sale(draft["summary"], draft["total"], draft["profit"], draft["lines"], mode, lang)

        if any(k in lower for k in ("total sales", "today sales", "how much", "revenue", "profit", "moththa", "bikri")):
            snap = self.snapshot()["metrics"]
            reply = {
                "ta": f"Innaiku moththa sales {snap['todayRevenue']} rooba, laabam {snap['todayProfit']} rooba.",
                "hi": f"आज की कुल बिक्री {snap['todayRevenue']} रुपये और मुनाफा {snap['todayProfit']} रुपये है।",
                "kn": f"ಇಂದಿನ ಒಟ್ಟು ಮಾರಾಟ {snap['todayRevenue']} ರೂಪಾಯಿ, ಲಾಭ {snap['todayProfit']} ರೂಪಾಯಿ.",
            }.get(lang, f"Today's total sales is {snap['todayRevenue']} rupees with {snap['todayProfit']} rupees profit.")
            return {"handled": True, "reply": reply, "snapshot": self.snapshot()}

        if any(k in lower for k in ("more sales", "top", "most", "best")):
            return {
                "handled": True,
                "reply": "Tea and Dosa are leading today's sales.",
                "snapshot": self.snapshot(),
            }

        mode = self._detect_payment_mode(lower)
        rupees_match = re.search(r"\b(\d+)\s*(?:rupees?|rs|rooba)\b", lower)
        explicit_rupees = int(rupees_match.group(1)) if rupees_match else None
        lines = self._extract_lines(lower)

        if lines or explicit_rupees:
            total = explicit_rupees if explicit_rupees is not None else sum(l["qty"] * l["sell"] for l in lines)
            profit = sum(l["qty"] * (l["sell"] - l["cost"]) for l in lines) if lines else int(total * 0.4)
            summary = ", ".join(f"{l['qty']} {l['name']}" for l in lines) if lines else "Quick Sale"
            if not mode:
                self.pending_sale = {"summary": summary, "total": total, "profit": profit, "lines": lines}
                ask = {
                    "ta": f"Moththam {total} rooba. Cash ah UPI ah?",
                    "hi": f"कुल {total} रुपये। कैश या यूपीआई?",
                    "kn": f"ಒಟ್ಟು {total} ರೂಪಾಯಿ. ಕ್ಯಾಶ್ ಅಥವಾ ಯುಪಿಐ?",
                }.get(lang, f"Total is {total} rupees. Cash or UPI?")
                return {"handled": True, "reply": ask, "awaitingClarification": True, "snapshot": self.snapshot()}
            return self._commit_sale(summary, total, profit, lines, mode, lang)

        return {
            "handled": False,
            "reply": "Try saying: '2 coffee cash' or 'today total sales'.",
            "snapshot": self.snapshot(),
        }

    def add_stock_item(self, name: str, cost: int, sell: int, stock: int) -> dict[str, Any]:
        clean = name.strip().title()
        for item in self.inventory:
            if item["name"].lower() == clean.lower():
                item["cost"] = cost
                item["sell"] = sell
                item["stock"] += stock
                return self.snapshot()
        self.inventory.append({
            "id": self.next_item_id,
            "name": clean,
            "aliases": [clean.lower()],
            "cost": cost,
            "sell": sell,
            "stock": stock,
        })
        self.next_item_id += 1
        return self.snapshot()

    def _detect_payment_mode(self, s: str) -> str | None:
        if any(k in s for k in ("upi", "gpay", "phonepe", "paytm", "online")):
            return "UPI"
        if "cash" in s:
            return "CASH"
        return None

    def _extract_lines(self, s: str) -> list[dict[str, Any]]:
        tokens = re.findall(r"[a-z0-9]+", s)
        word_nums = {"one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "oru": 1, "ek": 1, "ondu": 1}
        found: list[dict[str, Any]] = []
        i = 0
        while i < len(tokens):
            tok = tokens[i]
            qty = int(tok) if tok.isdigit() else word_nums.get(tok)
            if qty and i + 1 < len(tokens) and tokens[i + 1] not in ("rupee", "rupees", "rs", "rooba"):
                nxt = tokens[i + 1]
                item = self._match_item(nxt)
                if item:
                    found.append({"name": item["name"], "qty": qty, "sell": item["sell"], "cost": item["cost"]})
                    i += 2
                    continue
            item = self._match_item(tok)
            if item and not any(f["name"] == item["name"] for f in found):
                found.append({"name": item["name"], "qty": 1, "sell": item["sell"], "cost": item["cost"]})
            i += 1
        return found

    def _match_item(self, tok: str) -> dict[str, Any] | None:
        for item in self.inventory:
            if tok in item["aliases"] or tok == item["name"].lower():
                return item
        return None

    def _commit_sale(
        self, summary: str, total: int, profit: int, lines: list[dict[str, Any]], mode: str, lang: str
    ) -> dict[str, Any]:
        for line in lines:
            for item in self.inventory:
                if item["name"] == line["name"]:
                    item["stock"] = max(0, item["stock"] - line["qty"])
        self.transactions.append({
            "id": self.next_id,
            "summary": summary,
            "total": total,
            "profit": profit,
            "mode": mode,
            "time": time.strftime("%H:%M"),
        })
        self.next_id += 1
        reply = {
            "ta": f"{summary}, {total} rooba {mode.lower()} added.",
            "hi": f"{summary}, {total} रुपये {mode.lower()} में जोड़ दिया गया।",
            "kn": f"{summary}, {total} ರೂಪಾಯಿ {mode.lower()} ಸೇರಿಸಲಾಗಿದೆ.",
        }.get(lang, f"{summary}, {total} rupees {mode.lower()} added.")
        return {"handled": True, "reply": reply, "snapshot": self.snapshot()}


def get_ai_key_status() -> dict[str, Any]:
    livekit_ready = all(
        bool(os.getenv(k, "").strip())
        for k in ("LIVEKIT_URL", "LIVEKIT_API_KEY", "LIVEKIT_API_SECRET")
    )
    llm_key_ready = bool(os.getenv("GROQ_API_KEY", "").strip() or os.getenv("OPENAI_API_KEY", "").strip())
    if livekit_ready and llm_key_ready:
        return {"configured": True, "message": "LiveKit & AI keys configured"}
    if not livekit_ready and not llm_key_ready:
        return {"configured": False, "message": "Key not set — running in Offline POS Mode (add keys in .env for cloud voice AI)"}
    return {"configured": False, "message": "Optional cloud AI key not set — Offline POS Mode active"}


pos_state = OfflinePosState()
worker_proc: subprocess.Popen[bytes] | None = None


INDEX_HTML = """<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>NammaHisab — Speak to Bill. Track Stock.</title>
  <style>
    :root { --bg:#0a0f0d; --card:#121a17; --border:#1e3a2a; --green:#22c55e; --mint:#4ade80; --muted:#9ca3af; }
    * { box-sizing: border-box; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; }
    body { margin:0; background:var(--bg); color:#f3f4f6; }
    .wrap { max-width:960px; margin:0 auto; padding:24px 16px 48px; }
    .top { display:flex; align-items:center; justify-content:space-between; gap:12px; flex-wrap:wrap; margin-bottom:20px; }
    .brand { display:flex; align-items:center; gap:12px; }
    .brand img { width:48px; height:48px; border-radius:12px; object-fit:cover; }
    .brand h1 { margin:0; font-size:22px; color:var(--mint); }
    .brand p { margin:2px 0 0; font-size:13px; color:var(--muted); }
    .badge { padding:6px 12px; border-radius:999px; font-size:12px; background:#12281c; border:1px solid var(--border); color:var(--mint); }
    .badge.warn { background:#1f1910; border-color:#78350f; color:#fbbf24; }
    .grid { display:grid; grid-template-columns:repeat(auto-fit, minmax(170px,1fr)); gap:12px; margin-bottom:20px; }
    .card { background:var(--card); border:1px solid var(--border); border-radius:14px; padding:16px; }
    .kpi-label { font-size:12px; color:var(--muted); }
    .kpi-val { font-size:24px; font-weight:700; color:var(--mint); margin-top:6px; }
    .cmd-box { display:flex; gap:10px; margin-top:10px; flex-wrap:wrap; }
    input, select, button { border-radius:10px; border:1px solid var(--border); padding:10px 14px; font-size:14px; }
    input, select { background:#0d1411; color:#fff; flex:1; min-width:180px; }
    button { background:#16a34a; color:#fff; font-weight:600; cursor:pointer; border:none; }
    button.sec { background:#18261f; border:1px solid var(--border); color:var(--mint); }
    .chips { display:flex; gap:8px; flex-wrap:wrap; margin-top:10px; }
    .chip { background:#16241d; color:#d1fae5; border:1px solid var(--border); border-radius:999px; padding:6px 12px; font-size:12px; cursor:pointer; }
    .reply { margin-top:12px; padding:12px; border-radius:10px; background:#10241a; border:1px solid #1f4d34; color:#bbf7d0; min-height:42px; }
    .cols { display:grid; grid-template-columns:repeat(auto-fit, minmax(300px,1fr)); gap:16px; margin-top:20px; }
    table { width:100%; border-collapse:collapse; font-size:13px; margin-top:8px; }
    th, td { text-align:left; padding:8px 6px; border-bottom:1px solid #1a2a22; }
    th { color:var(--muted); font-weight:600; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="top">
      <div class="brand">
        <img src="/assets/nammahisab_logo.png" alt="NammaHisab Logo" />
        <div>
          <h1>NammaHisab</h1>
          <p>Speak to Bill. Track Stock. • Offline-First Voice POS</p>
        </div>
      </div>
      <div id="aiBadge" class="badge">Checking backend status...</div>
    </div>

    <div class="grid">
      <div class="card"><div class="kpi-label">Today Revenue</div><div id="kRev" class="kpi-val">₹0</div></div>
      <div class="card"><div class="kpi-label">Estimated Profit</div><div id="kProf" class="kpi-val">₹0</div></div>
      <div class="card"><div class="kpi-label">Cash</div><div id="kCash" class="kpi-val">₹0</div></div>
      <div class="card"><div class="kpi-label">UPI</div><div id="kUpi" class="kpi-val">₹0</div></div>
    </div>

    <div class="card">
      <strong>Voice / Quick POS Command</strong>
      <div class="cmd-box">
        <select id="lang" style="flex:0 0 170px;">
          <option value="en">English</option>
          <option value="ta">Tamil (Tanglish)</option>
          <option value="hi">Hindi</option>
          <option value="kn">Kannada</option>
        </select>
        <input id="cmdInput" placeholder="Say or type: Hey Hisab, 2 coffee cash" />
        <button onclick="sendCmd()">Run Command</button>
        <button class="sec" onclick="startMic()">🎤 Speak</button>
      </div>
      <div class="chips">
        <span class="chip" onclick="quick('Hey Hisab, 2 coffee cash')">"Hey Hisab, 2 coffee cash"</span>
        <span class="chip" onclick="quick('2 idli')">"2 idli" (asks Cash/UPI)</span>
        <span class="chip" onclick="quick('Cash')">"Cash"</span>
        <span class="chip" onclick="quick('Today total sales')">"Today total sales"</span>
        <span class="chip" onclick="quick('Which product has more sales?')">"Which product has more sales?"</span>
      </div>
      <div id="replyBox" class="reply">Ready — try any command above. Works without API keys.</div>
    </div>

    <div class="cols">
      <div class="card">
        <strong>Ledger (Recent Bills)</strong>
        <table>
          <thead><tr><th>Bill</th><th>Mode</th><th>Amount</th></tr></thead>
          <tbody id="txBody"></tbody>
        </table>
      </div>
      <div class="card">
        <strong>Stock Catalog</strong>
        <div class="cmd-box" style="margin-bottom:8px;">
          <input id="itemName" placeholder="Item (e.g. Appam)" style="min-width:110px;" />
          <input id="itemSell" type="number" placeholder="Sell ₹" style="min-width:70px; max-width:90px;" />
          <button onclick="addStock()">+ Add</button>
        </div>
        <table>
          <thead><tr><th>Item</th><th>Sell</th><th>Stock</th></tr></thead>
          <tbody id="stockBody"></tbody>
        </table>
      </div>
    </div>
  </div>
  <script>
    function render(snap) {
      document.getElementById('kRev').textContent = '₹' + snap.metrics.todayRevenue;
      document.getElementById('kProf').textContent = '₹' + snap.metrics.todayProfit;
      document.getElementById('kCash').textContent = '₹' + snap.metrics.cashTotal;
      document.getElementById('kUpi').textContent = '₹' + snap.metrics.upiTotal;
      const badge = document.getElementById('aiBadge');
      badge.textContent = snap.aiStatus.message;
      badge.className = 'badge' + (snap.aiStatus.configured ? '' : ' warn');
      document.getElementById('txBody').innerHTML = snap.transactions
        .map(t => `<tr><td>${t.summary}</td><td>${t.mode}</td><td>₹${t.total}</td></tr>`).join('');
      document.getElementById('stockBody').innerHTML = snap.inventory
        .map(i => `<tr><td>${i.name}</td><td>₹${i.sell}</td><td>${i.stock}</td></tr>`).join('');
    }
    async function refresh() {
      const r = await fetch('/api/snapshot');
      render(await r.json());
    }
    async function quick(text) {
      document.getElementById('cmdInput').value = text;
      await sendCmd();
    }
    async function sendCmd() {
      const text = document.getElementById('cmdInput').value.trim();
      const lang = document.getElementById('lang').value;
      if (!text) return;
      const r = await fetch('/api/command', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({text, lang})
      });
      const data = await r.json();
      document.getElementById('replyBox').textContent = data.reply;
      render(data.snapshot);
    }
    async function addStock() {
      const name = document.getElementById('itemName').value.trim();
      const sell = parseInt(document.getElementById('itemSell').value || '20', 10);
      if (!name) return;
      const r = await fetch('/api/stock', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({name, cost: Math.max(1, Math.round(sell * 0.5)), sell, stock: 25})
      });
      render(await r.json());
      document.getElementById('itemName').value = '';
      document.getElementById('itemSell').value = '';
    }
    function startMic() {
      const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
      if (!SR) { document.getElementById('replyBox').textContent = 'Browser mic API unavailable here — type a command above.'; return; }
      const rec = new SR();
      rec.onresult = (e) => { document.getElementById('cmdInput').value = e.results[0][0].transcript; sendCmd(); };
      rec.start();
    }
    refresh();
  </script>
</body>
</html>
"""


async def handle_index(_request: web.Request) -> web.Response:
    return web.Response(text=INDEX_HTML, content_type="text/html")


async def handle_health(_request: web.Request) -> web.Response:
    return web.json_response({"status": "ok", "app": "NammaHisab", "ai": get_ai_key_status()})


async def handle_snapshot(_request: web.Request) -> web.Response:
    return web.json_response(pos_state.snapshot())


async def handle_command(request: web.Request) -> web.Response:
    body = await request.json()
    res = pos_state.process_command(body.get("text", ""), body.get("lang", "en"))
    return web.json_response(res)


async def handle_stock(request: web.Request) -> web.Response:
    body = await request.json()
    snap = pos_state.add_stock_item(
        name=body.get("name", ""),
        cost=int(body.get("cost", 10)),
        sell=int(body.get("sell", 20)),
        stock=int(body.get("stock", 25)),
    )
    return web.json_response(snap)


async def handle_logo(_request: web.Request) -> web.StreamResponse:
    if LOGO_PATH.exists():
        return web.FileResponse(LOGO_PATH)
    raise web.HTTPNotFound()


async def on_startup(_app: web.Application) -> None:
    global worker_proc
    if get_ai_key_status()["configured"]:
        agent_script = BASE_DIR / "backend" / "agent.py"
        worker_proc = subprocess.Popen([sys.executable, str(agent_script), "start"])


async def on_cleanup(_app: web.Application) -> None:
    if worker_proc and worker_proc.poll() is None:
        worker_proc.terminate()


def create_app() -> web.Application:
    app = web.Application()
    app.on_startup.append(on_startup)
    app.on_cleanup.append(on_cleanup)
    app.add_routes([
        web.get("/", handle_index),
        web.get("/health", handle_health),
        web.get("/api/snapshot", handle_snapshot),
        web.post("/api/command", handle_command),
        web.post("/api/stock", handle_stock),
        web.get("/assets/nammahisab_logo.png", handle_logo),
    ])
    return app


if __name__ == "__main__":
    port = int(os.getenv("PORT", "8000"))
    web.run_app(create_app(), host="0.0.0.0", port=port)
