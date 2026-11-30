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
            {"id": 1, "name": "Idli", "aliases": ["idli", "idly", "italy", "இட்லி", "इडली", "ಇಡ್ಲಿ"], "cost": 10, "sell": 20, "stock": 60},
            {"id": 2, "name": "Vada", "aliases": ["vada", "wada", "medu vada", "வடை", "वड़ा", "वडा", "ವಡೆ"], "cost": 8, "sell": 15, "stock": 45},
            {"id": 3, "name": "Dosa", "aliases": ["dosa", "dosai", "dhosa", "தோசை", "डोसा", "ದೋಸೆ"], "cost": 22, "sell": 50, "stock": 40},
            {"id": 4, "name": "Poori", "aliases": ["poori", "puri", "பூரி", "पूरी", "ಪೂರಿ"], "cost": 20, "sell": 45, "stock": 30},
            {"id": 5, "name": "Pongal", "aliases": ["pongal", "ven pongal", "பொங்கல்", "पोंगल", "ಪೊಂಗಲ್"], "cost": 25, "sell": 50, "stock": 25},
            {"id": 6, "name": "Tea", "aliases": ["tea", "chai", "chaha", "டீ", "தேநீர்", "சாய்", "चाय", "टी", "ಟೀ", "ಚಹಾ"], "cost": 5, "sell": 15, "stock": 100},
            {"id": 7, "name": "Coffee", "aliases": ["coffee", "filter coffee", "kaapi", "kapi", "காபி", "காப்பி", "कॉफी", "कॉफ़ी", "ಕಾಫಿ"], "cost": 8, "sell": 20, "stock": 80},
            {"id": 8, "name": "Samosa", "aliases": ["samosa", "சமோசா", "समोसा", "ಸಮೋಸ"], "cost": 8, "sell": 20, "stock": 40},
            {"id": 9, "name": "Meals", "aliases": ["meals", "thali", "சாப்பாடு", "மீல்ஸ்", "थाली", "मील्स", "ಊಟ", "ಮೀಲ್ಸ್"], "cost": 55, "sell": 110, "stock": 35},
            {"id": 10, "name": "Biryani", "aliases": ["biryani", "biriyani", "பிரியாணி", "बिरयानी", "ಬಿರಿಯಾನಿ"], "cost": 70, "sell": 140, "stock": 25},
        ]
        self.transactions: list[dict[str, Any]] = [
            {"id": 1, "summary": "4 Tea, 2 Vada", "total": 90, "profit": 54, "mode": "CASH", "time": "09:15"},
            {"id": 2, "summary": "2 Dosa, 2 Coffee", "total": 140, "profit": 80, "mode": "UPI", "time": "10:05"},
        ]
        self.pending_sale: dict[str, Any] | None = None
        self.next_id = 3
        self.next_item_id = 11
        self._last_sale_cmd: str = ""
        self._last_sale_ts: float = 0.0
        self._last_sale_reply: str = ""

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
            if mode and not any(k in lower for k in ("to bill", "in bill", "to the bill", "in the bill", "last bill")):
                draft = self.pending_sale
                self.pending_sale = None
                return self._commit_sale(draft["summary"], draft["total"], draft["profit"], draft["lines"], mode, lang)

        if any(k in lower for k in ("to bill", "in bill", "to the bill", "in the bill", "last bill")) or (
            lower.startswith("add ") and self._extract_lines(lower)
        ):
            add_lines = self._extract_lines(lower)
            if not add_lines:
                return {
                    "handled": False,
                    "reply": "Specify an item from Stock Catalog, e.g. 'add 1 tea to bill'.",
                    "snapshot": self.snapshot(),
                }
            return self.add_items_to_bill(add_lines, lang=lang)

        if any(
            k in lower
            for k in (
                "total sales", "today sales", "how much", "revenue", "profit", "moththa", "bikri",
                "மொத்த", "விற்பனை", "லாபம்", "कुल", "बिक्री", "मुनाफा", "ಒಟ್ಟು", "ಮಾರಾಟ", "ಲಾಭ",
            )
        ):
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
        rupees_match = re.search(r"(\d+)\s*(?:rupees?|rs|rooba|ரூபாய்|रुपये|रुपए|ರೂಪಾಯಿ)", lower)
        explicit_rupees = int(rupees_match.group(1)) if rupees_match else None
        lines = self._extract_lines(lower)

        if lines or explicit_rupees:
            now = time.monotonic()
            if lower == self._last_sale_cmd and (now - self._last_sale_ts) < 2.5:
                return {"handled": True, "reply": self._last_sale_reply, "snapshot": self.snapshot()}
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
            res = self._commit_sale(summary, total, profit, lines, mode, lang)
            self._last_sale_cmd = lower
            self._last_sale_ts = now
            self._last_sale_reply = res["reply"]
            return res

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

    def add_items_to_bill(
        self, add_lines: list[dict[str, Any]], bill_id: int | None = None, lang: str = "en"
    ) -> dict[str, Any]:
        added_summary = ", ".join(f"{l['qty']} {l['name']}" for l in add_lines)
        added_total = sum(l["qty"] * l["sell"] for l in add_lines)
        added_profit = sum(l["qty"] * (l["sell"] - l["cost"]) for l in add_lines)

        if bill_id is None and self.pending_sale is not None:
            draft = self.pending_sale
            draft["lines"].extend(add_lines)
            draft["total"] += added_total
            draft["profit"] += added_profit
            draft["summary"] = f"{draft['summary']}, {added_summary}" if draft["summary"] else added_summary
            return {
                "handled": True,
                "reply": f"Added {added_summary} to pending bill. New total: {draft['total']} rupees. Cash or UPI?",
                "awaitingClarification": True,
                "snapshot": self.snapshot(),
            }

        target = None
        if bill_id is not None:
            target = next((t for t in self.transactions if t["id"] == bill_id), None)
        elif self.transactions:
            target = self.transactions[-1]

        if target is None:
            return {"handled": False, "reply": "No bill found to update.", "snapshot": self.snapshot()}

        for line in add_lines:
            for item in self.inventory:
                if item["name"] == line["name"]:
                    item["stock"] = max(0, item["stock"] - line["qty"])

        target["summary"] = f"{target['summary']}, {added_summary}" if target["summary"] else added_summary
        target["total"] += added_total
        target["profit"] += added_profit
        reply = {
            "ta": f"Bill #{target['id']}-la {added_summary} serthachu. Pudhu total: {target['total']} rooba.",
            "hi": f"बिल #{target['id']} में {added_summary} जोड़ दिया गया। नया कुल: {target['total']} रुपये।",
            "kn": f"ಬಿಲ್ #{target['id']} ಗೆ {added_summary} ಸೇರಿಸಲಾಗಿದೆ. ಹೊಸ ಒಟ್ಟು: {target['total']} ರೂಪಾಯಿ.",
        }.get(lang, f"Added {added_summary} to bill #{target['id']}. New total: {target['total']} rupees.")
        return {"handled": True, "reply": reply, "snapshot": self.snapshot()}

    def update_bill(self, bill_id: int, summary: str, mode: str, total: int) -> dict[str, Any]:
        target = next((t for t in self.transactions if t["id"] == bill_id), None)
        if target is None:
            return self.snapshot()
        clean_mode = "UPI" if mode.upper() == "UPI" else "CASH"
        old_total = max(1, int(target["total"]))
        new_total = max(0, int(total))
        if summary.strip():
            target["summary"] = summary.strip()
        target["mode"] = clean_mode
        target["profit"] = round(target["profit"] * (new_total / old_total)) if target["total"] > 0 else round(new_total * 0.4)
        target["total"] = new_total
        return self.snapshot()

    def delete_bill(self, bill_id: int) -> dict[str, Any]:
        self.transactions = [t for t in self.transactions if t["id"] != bill_id]
        return self.snapshot()

    def _detect_payment_mode(self, s: str) -> str | None:
        if any(k in s for k in ("upi", "gpay", "phonepe", "paytm", "online", "யுபிஐ", "ஜிபே", "यूपीआई", "जीपे", "ಯುಪಿಐ", "ಜಿಪೇ")):
            return "UPI"
        if any(k in s for k in ("cash", "கேஷ்", "பணம்", "कैश", "नकद", "ನಗದು", "ಕ್ಯಾಶ್")):
            return "CASH"
        return None

    def _extract_lines(self, s: str) -> list[dict[str, Any]]:
        tokens = re.findall(r"[^\s,.:;!?-]+", s)
        word_nums = {
            "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9, "ten": 10,
            "oru": 1, "rendu": 2, "moonu": 3, "naalu": 4, "anju": 5,
            "ஒரு": 1, "இரண்டு": 2, "ரெண்டு": 2, "மூன்று": 3, "மூணு": 3, "நான்கு": 4, "நாலு": 4, "ஐந்து": 5, "அஞ்சு": 5,
            "ek": 1, "do": 2, "teen": 3, "char": 4, "paanch": 5,
            "एक": 1, "दो": 2, "तीन": 3, "चार": 4, "पांच": 5, "पाँच": 5,
            "ondu": 1, "eradu": 2, "mooru": 3, "naalku": 4, "aidu": 5,
            "ಒಂದು": 1, "ಎರಡು": 2, "ಮೂರು": 3, "ನಾಲ್ಕು": 4, "ಐದು": 5,
        }
        found: list[dict[str, Any]] = []
        i = 0
        while i < len(tokens):
            tok = tokens[i]
            qty = int(tok) if tok.isascii() and tok.isdigit() else word_nums.get(tok)
            if qty and i + 1 < len(tokens) and tokens[i + 1] not in ("rupee", "rupees", "rs", "rooba", "ரூபாய்", "रुपये", "रुपए", "ರೂಪಾಯಿ"):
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
    .btn-sm { padding:4px 10px; font-size:12px; border-radius:6px; background:#18261f; border:1px solid var(--border); color:var(--mint); }
    .btn-del { background:#3b1219; border:1px solid #7f1d1d; color:#fca5a5; }
    .modal-bg { display:none; position:fixed; inset:0; background:rgba(0,0,0,0.72); align-items:center; justify-content:center; z-index:50; padding:16px; }
    .modal-bg.open { display:flex; }
    .modal { background:var(--card); border:1px solid var(--border); border-radius:16px; padding:20px; width:100%; max-width:440px; }
    .modal h3 { margin:0 0 12px; color:var(--mint); font-size:18px; }
    .field { margin-bottom:10px; }
    .field label { display:block; font-size:12px; color:var(--muted); margin-bottom:4px; }
    .field input, .field select { width:100%; min-width:0; }
    .modal-actions { display:flex; gap:8px; justify-content:flex-end; margin-top:14px; flex-wrap:wrap; }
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
        <span class="chip" onclick="quick('Add 1 tea to bill')">"Add 1 tea to bill"</span>
        <span class="chip" onclick="quick('Today total sales')">"Today total sales"</span>
        <span class="chip" onclick="quick('Which product has more sales?')">"Which product has more sales?"</span>
      </div>
      <div id="replyBox" class="reply">Ready — try any command above. Works without API keys.</div>
    </div>

    <div class="cols">
      <div class="card">
        <strong>Ledger (Recent Bills)</strong>
        <table>
          <thead><tr><th>Bill</th><th>Mode</th><th>Amount</th><th>Action</th></tr></thead>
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
  <div id="editModal" class="modal-bg">
    <div class="modal">
      <h3>Edit Bill #<span id="editBillId"></span></h3>
      <div class="field">
        <label>Bill Items / Summary</label>
        <input id="editSummary" />
      </div>
      <div class="field" style="display:flex; gap:10px;">
        <div style="flex:1;">
          <label>Mode</label>
          <select id="editMode">
            <option value="CASH">CASH</option>
            <option value="UPI">UPI</option>
          </select>
        </div>
        <div style="flex:1;">
          <label>Amount (₹)</label>
          <input id="editTotal" type="number" />
        </div>
      </div>
      <div class="field" style="border-top:1px solid var(--border); padding-top:10px; margin-top:10px;">
        <label>Add Another Item to This Bill</label>
        <div class="cmd-box" style="margin-top:4px;">
          <select id="editAddItem" style="min-width:120px;"></select>
          <input id="editAddQty" type="number" value="1" min="1" style="max-width:75px; min-width:60px;" />
          <button class="sec" onclick="addItemToEditedBill()">+ Add Item</button>
        </div>
      </div>
      <div class="modal-actions">
        <button class="btn-del" onclick="deleteEditedBill()">Delete Bill</button>
        <button class="sec" onclick="closeEditModal()">Cancel</button>
        <button onclick="saveBillEdit()">Save Changes</button>
      </div>
    </div>
  </div>
  <script>
    let lastSnap = null;
    let editingBillId = null;
    function esc(s) {
      return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
    }
    function render(snap) {
      lastSnap = snap;
      document.getElementById('kRev').textContent = '₹' + snap.metrics.todayRevenue;
      document.getElementById('kProf').textContent = '₹' + snap.metrics.todayProfit;
      document.getElementById('kCash').textContent = '₹' + snap.metrics.cashTotal;
      document.getElementById('kUpi').textContent = '₹' + snap.metrics.upiTotal;
      const badge = document.getElementById('aiBadge');
      badge.textContent = snap.aiStatus.message;
      badge.className = 'badge' + (snap.aiStatus.configured ? '' : ' warn');
      document.getElementById('txBody').innerHTML = snap.transactions
        .map(t => `<tr><td>${esc(t.summary)}</td><td>${esc(t.mode)}</td><td>₹${t.total}</td><td><button class="btn-sm" onclick="openEditBill(${t.id})">Edit</button></td></tr>`).join('');
      document.getElementById('stockBody').innerHTML = snap.inventory
        .map(i => `<tr><td>${esc(i.name)}</td><td>₹${i.sell}</td><td>${i.stock}</td></tr>`).join('');
      document.getElementById('editAddItem').innerHTML = snap.inventory
        .map(i => `<option value="${esc(i.name)}">${esc(i.name)} (₹${i.sell})</option>`).join('');
    }
    function openEditBill(id) {
      const t = (lastSnap?.transactions || []).find(x => x.id === id);
      if (!t) return;
      editingBillId = id;
      document.getElementById('editBillId').textContent = id;
      document.getElementById('editSummary').value = t.summary;
      document.getElementById('editMode').value = t.mode;
      document.getElementById('editTotal').value = t.total;
      document.getElementById('editModal').classList.add('open');
    }
    function closeEditModal() {
      document.getElementById('editModal').classList.remove('open');
      editingBillId = null;
    }
    async function saveBillEdit() {
      if (!editingBillId) return;
      const r = await fetch('/api/bill/update', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({
          id: editingBillId,
          summary: document.getElementById('editSummary').value,
          mode: document.getElementById('editMode').value,
          total: parseInt(document.getElementById('editTotal').value || '0', 10)
        })
      });
      render(await r.json());
      closeEditModal();
    }
    async function addItemToEditedBill() {
      if (!editingBillId) return;
      const item = document.getElementById('editAddItem').value;
      const qty = Math.max(1, parseInt(document.getElementById('editAddQty').value || '1', 10));
      const r = await fetch('/api/bill/add-item', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({id: editingBillId, item, qty})
      });
      const data = await r.json();
      render(data.snapshot);
      document.getElementById('replyBox').textContent = data.reply;
      openEditBill(editingBillId);
    }
    async function deleteEditedBill() {
      if (!editingBillId) return;
      const r = await fetch('/api/bill/delete', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({id: editingBillId})
      });
      render(await r.json());
      closeEditModal();
    }
    async function refresh() {
      const r = await fetch('/api/snapshot');
      render(await r.json());
    }
    async function quick(text) {
      document.getElementById('cmdInput').value = text;
      await sendCmd();
    }
    let sendingCmd = false;
    let activeRec = null;
    async function sendCmd() {
      if (sendingCmd) return;
      const text = document.getElementById('cmdInput').value.trim();
      const lang = document.getElementById('lang').value;
      if (!text) return;
      sendingCmd = true;
      try {
        const r = await fetch('/api/command', {
          method: 'POST',
          headers: {'Content-Type': 'application/json'},
          body: JSON.stringify({text, lang})
        });
        const data = await r.json();
        document.getElementById('replyBox').textContent = data.reply;
        render(data.snapshot);
      } finally {
        sendingCmd = false;
      }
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
      if (activeRec) {
        try { activeRec.abort(); } catch (_) {}
        activeRec = null;
      }
      const lang = document.getElementById('lang').value;
      const langMap = { en: 'en-IN', ta: 'ta-IN', hi: 'hi-IN', kn: 'kn-IN' };
      const rec = new SR();
      rec.lang = langMap[lang] || 'en-IN';
      rec.continuous = false;
      rec.interimResults = false;
      rec.maxAlternatives = 1;
      let handled = false;
      activeRec = rec;
      document.getElementById('replyBox').textContent = 'Listening (' + rec.lang + ')...';
      rec.onresult = (e) => {
        if (handled) return;
        const lastIdx = e.results.length - 1;
        const res = e.results[lastIdx];
        if (!res || res.isFinal === false) return;
        handled = true;
        try { rec.stop(); } catch (_) {}
        activeRec = null;
        document.getElementById('cmdInput').value = res[0].transcript;
        sendCmd();
      };
      rec.onend = () => { if (activeRec === rec) activeRec = null; };
      rec.onerror = (err) => {
        if (activeRec === rec) activeRec = null;
        document.getElementById('replyBox').textContent = 'Mic error: ' + (err.error || 'try again');
      };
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


async def handle_bill_update(request: web.Request) -> web.Response:
    body = await request.json()
    snap = pos_state.update_bill(
        bill_id=int(body.get("id", 0)),
        summary=body.get("summary", ""),
        mode=body.get("mode", "CASH"),
        total=int(body.get("total", 0)),
    )
    return web.json_response(snap)


async def handle_bill_add_item(request: web.Request) -> web.Response:
    body = await request.json()
    bill_id = int(body.get("id", 0))
    item_name = str(body.get("item", "")).strip()
    qty = max(1, int(body.get("qty", 1)))
    matched = pos_state._match_item(item_name.lower())
    if not matched:
        return web.json_response({"handled": False, "reply": "Item not found.", "snapshot": pos_state.snapshot()})
    res = pos_state.add_items_to_bill(
        [{"name": matched["name"], "qty": qty, "sell": matched["sell"], "cost": matched["cost"]}],
        bill_id=bill_id,
    )
    return web.json_response(res)


async def handle_bill_delete(request: web.Request) -> web.Response:
    body = await request.json()
    snap = pos_state.delete_bill(bill_id=int(body.get("id", 0)))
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
        web.post("/api/bill/update", handle_bill_update),
        web.post("/api/bill/add-item", handle_bill_add_item),
        web.post("/api/bill/delete", handle_bill_delete),
        web.get("/assets/nammahisab_logo.png", handle_logo),
    ])
    return app


if __name__ == "__main__":
    port = int(os.getenv("PORT", "8000"))
    web.run_app(create_app(), host="0.0.0.0", port=port)
