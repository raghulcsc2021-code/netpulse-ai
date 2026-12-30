from __future__ import annotations

import json
import os
import re
import sqlite3
import uuid
from contextlib import contextmanager
from datetime import datetime, timedelta
from typing import Any, Literal

import httpx
from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field

DB_PATH = os.environ.get("NETPULSE_DB_PATH", "netpulse.db")
GEMINI_API_KEY = os.environ.get("GEMINI_API_KEY", "").strip()

app = FastAPI(
    title="NetPulse AI Backend",
    version="1.0.0",
    description="Fullstack AI scheduling, battery telemetry, and cloud sync API for NetPulse AI (Android 10-17).",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


def init_db() -> None:
    with sqlite3.connect(DB_PATH) as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS schedules (
                id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                label TEXT NOT NULL,
                hour_12 INTEGER NOT NULL,
                minute INTEGER NOT NULL,
                period TEXT NOT NULL,
                targets_json TEXT NOT NULL,
                action TEXT NOT NULL DEFAULT 'turn_off',
                repeat_daily INTEGER NOT NULL DEFAULT 1,
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS telemetry (
                id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                event_type TEXT NOT NULL,
                targets_json TEXT NOT NULL,
                battery_level INTEGER,
                estimated_mah_saved REAL NOT NULL DEFAULT 0.0,
                android_sdk INTEGER,
                created_at TEXT NOT NULL
            )
            """
        )
        conn.commit()


@contextmanager
def get_db():
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    try:
        yield conn
    finally:
        conn.close()


init_db()


class ScheduleCreate(BaseModel):
    id: str | None = None
    label: str = "Scheduled Radio Action"
    hour_12: int = Field(ge=1, le=12)
    minute: int = Field(ge=0, le=59)
    period: Literal["AM", "PM"]
    targets: list[str] = Field(min_length=1)
    action: Literal["turn_off", "turn_on"] = "turn_off"
    repeat_daily: bool = True
    enabled: bool = True


class ParseScheduleRequest(BaseModel):
    prompt: str = Field(min_length=2, max_length=500)
    current_hour_24: int | None = None
    current_minute: int | None = None


class ParseScheduleResponse(BaseModel):
    label: str
    hour_12: int
    minute: int
    period: Literal["AM", "PM"]
    targets: list[str]
    action: Literal["turn_off", "turn_on"]
    repeat_daily: bool
    confidence: float
    explanation: str
    source: str
    execute_now: bool = False


class InsightsRequest(BaseModel):
    battery_level: int = Field(default=75, ge=0, le=100)
    wifi_on: bool = True
    bluetooth_on: bool = True
    mobile_data_on: bool = True
    dnd_on: bool = False
    location_on: bool = True
    current_hour_24: int = Field(default=22, ge=0, le=23)
    schedules_count: int = 0
    total_executions: int = 0


class TelemetryCreate(BaseModel):
    event_type: str
    targets: list[str]
    battery_level: int | None = None
    estimated_mah_saved: float = 0.0
    android_sdk: int | None = None


TARGET_KEYWORDS: dict[str, list[str]] = {
    "wifi": ["wifi", "wi-fi", "wireless", "wlan", "internet"],
    "bluetooth": ["bluetooth", "bt", "ble", "earbuds", "headset"],
    "mobile_data": ["mobile data", "cellular", "5g", "4g", "lte", "data"],
    "dnd": ["dnd", "do not disturb", "silent", "mute", "focus"],
    "location": ["location", "gps"],
    "hotspot": ["hotspot", "tether", "tethering"],
    "nfc": ["nfc"],
    "airplane_mode": ["airplane", "flight mode"],
}


def _to_12h(hour_24: int, minute: int) -> tuple[int, int, Literal["AM", "PM"]]:
    period: Literal["AM", "PM"] = "AM" if hour_24 < 12 else "PM"
    hour_12 = hour_24 % 12
    if hour_12 == 0:
        hour_12 = 12
    return hour_12, minute, period


def deterministic_parse(
    prompt: str, current_hour_24: int | None = None, current_minute: int | None = None
) -> ParseScheduleResponse:
    text = prompt.lower().strip()
    now = datetime.now()
    base_h = current_hour_24 if current_hour_24 is not None else now.hour
    base_m = current_minute if current_minute is not None else now.minute

    # 1. Detect targets
    targets: list[str] = []
    for target, kws in TARGET_KEYWORDS.items():
        if any(kw in text for kw in kws):
            targets.append(target)

    if any(k in text for k in ["all radios", "everything", "all connections", "cut off all", "turn off all", "shut off all", "kill all"]):
        for t in ["wifi", "bluetooth", "mobile_data", "location", "nfc"]:
            if t not in targets:
                targets.append(t)
    elif any(k in text for k in ["sleep mode", "bedtime", "night mode"]):
        for t in ["wifi", "bluetooth", "mobile_data", "dnd"]:
            if t not in targets:
                targets.append(t)
    elif "battery saver" in text or "save battery" in text:
        for t in ["bluetooth", "location", "wifi"]:
            if t not in targets:
                targets.append(t)
    elif "commute" in text or "focus" in text:
        for t in ["wifi", "dnd"]:
            if t not in targets:
                targets.append(t)

    if not targets:
        targets = ["wifi", "bluetooth", "mobile_data"]

    # 2. Detect action
    action: Literal["turn_off", "turn_on"] = "turn_off"
    if any(w in text for w in ["turn on", "enable", "switch on", "activate", "resume"]) and not any(
        w in text for w in ["turn off", "disable", "cut", "stop", "kill", "shut off", "switch off"]
    ):
        action = "turn_on"

    # 3. Detect time (12h AM/PM, 24h, or relative minutes/hours)
    hour_12, minute, period = 11, 0, "PM"
    time_found = False

    # Relative time: "in 45 minutes", "after 2 hours", "in 1 hr 30 min"
    rel_match = re.search(r"(?:in|after)\s+(\d+)\s*(hours?|hrs?|h|minutes?|mins?|m)", text)
    if rel_match:
        val = int(rel_match.group(1))
        unit = rel_match.group(2)
        base_dt = now.replace(hour=base_h, minute=base_m, second=0, microsecond=0)
        delta = timedelta(hours=val) if unit.startswith("h") else timedelta(minutes=val)
        target_dt = base_dt + delta
        hour_12, minute, period = _to_12h(target_dt.hour, target_dt.minute)
        time_found = True

    # Explicit 12h AM/PM: "11:30 pm", "6 am", "12:15am"
    if not time_found:
        m12 = re.search(r"\b(1[0-2]|0?[1-9])(?::([0-5]\d))?\s*(am|pm)\b", text)
        if m12:
            hour_12 = int(m12.group(1))
            minute = int(m12.group(2) or 0)
            period = "AM" if m12.group(3) == "am" else "PM"
            time_found = True

    # Explicit 24h: "at 23:45"
    if not time_found:
        m24 = re.search(r"\b([01]?\d|2[0-3]):([0-5]\d)\b", text)
        if m24:
            h24 = int(m24.group(1))
            m_val = int(m24.group(2))
            hour_12, minute, period = _to_12h(h24, m_val)
            time_found = True

    # Semantic time keywords
    if not time_found:
        if "midnight" in text:
            hour_12, minute, period = 12, 0, "AM"
        elif "noon" in text:
            hour_12, minute, period = 12, 0, "PM"
        elif "morning" in text:
            hour_12, minute, period = 7, 30, "AM"
        elif "night" in text or "sleep" in text or "bed" in text:
            hour_12, minute, period = 11, 0, "PM"
        else:
            # Default: 30 mins from now
            base_dt = now.replace(hour=base_h, minute=base_m, second=0, microsecond=0) + timedelta(minutes=30)
            hour_12, minute, period = _to_12h(base_dt.hour, base_dt.minute)

    repeat_daily = any(w in text for w in ["every", "daily", "each night", "each day", "nightly", "routine"])
    has_explicit_schedule = time_found or any(
        w in text for w in ["every", "daily", "schedule", "timer", "tonight", "morning", "midnight", "noon", "night"]
    )
    execute_now = any(w in text for w in ["right now", "immediately"]) or bool(re.search(r"\bnow\b", text)) or not has_explicit_schedule

    label = "AI Sleep Guard" if ("sleep" in text or "bed" in text or "night" in text) else (
        "AI Focus Shield" if "focus" in text else f"AI {'Enable' if action == 'turn_on' else 'Shutoff'}"
    )

    pretty_targets = ", ".join(t.replace("_", " ").title() for t in targets)
    time_str = f"{hour_12:02d}:{minute:02d} {period}"
    explanation = (
        f"Immediate hardware-state execution to {action.replace('_', ' ')} {pretty_targets}."
        if execute_now
        else (
            f"Scheduled to {action.replace('_', ' ')} {pretty_targets} at {time_str}"
            + (" (repeats daily)." if repeat_daily else " (one-time timer).")
        )
    )

    return ParseScheduleResponse(
        label=label,
        hour_12=hour_12,
        minute=minute,
        period=period,
        targets=targets,
        action=action,
        repeat_daily=repeat_daily,
        confidence=0.94 if (time_found or execute_now) else 0.82,
        explanation=explanation,
        source="netpulse-nlp-engine",
        execute_now=execute_now,
    )


@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok", "service": "netpulse-ai-backend", "version": "1.0.0"}


@app.post("/api/ai/parse-schedule", response_model=ParseScheduleResponse)
async def parse_schedule(req: ParseScheduleRequest) -> ParseScheduleResponse:
    if GEMINI_API_KEY:
        try:
            system_prompt = (
                "Extract a radio-control schedule from the user request. "
                "Return strict JSON with keys: label (string), hour_12 (1..12), minute (0..59), "
                "period ('AM' or 'PM'), targets (array from wifi, bluetooth, mobile_data, dnd, location, hotspot, nfc, airplane_mode), "
                "action ('turn_off' or 'turn_on'), repeat_daily (boolean), explanation (string)."
            )
            url = f"https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent?key={GEMINI_API_KEY}"
            async with httpx.AsyncClient(timeout=8.0) as client:
                resp = await client.post(
                    url,
                    json={
                        "contents": [{"parts": [{"text": f"{system_prompt}\nUser: {req.prompt}"}]}],
                        "generationConfig": {"responseMimeType": "application/json"},
                    },
                )
            if resp.status_code == 200:
                raw = resp.json()["candidates"][0]["content"]["parts"][0]["text"]
                parsed = json.loads(raw)
                return ParseScheduleResponse(
                    label=str(parsed.get("label", "AI Schedule")),
                    hour_12=max(1, min(12, int(parsed.get("hour_12", 11)))),
                    minute=max(0, min(59, int(parsed.get("minute", 0)))),
                    period="AM" if str(parsed.get("period", "PM")).upper() == "AM" else "PM",
                    targets=[str(t) for t in parsed.get("targets", ["wifi", "bluetooth"])],
                    action="turn_on" if parsed.get("action") == "turn_on" else "turn_off",
                    repeat_daily=bool(parsed.get("repeat_daily", True)),
                    confidence=0.98,
                    explanation=str(parsed.get("explanation", "Parsed with Gemini 3.5 Flash.")),
                    source="gemini-3.5-flash",
                )
        except Exception:
            pass

    return deterministic_parse(req.prompt, req.current_hour_24, req.current_minute)


@app.post("/api/ai/insights")
def generate_insights(req: InsightsRequest) -> dict[str, Any]:
    active_radios = []
    drain_mah_per_hr = 0.0
    if req.wifi_on:
        active_radios.append("Wi-Fi")
        drain_mah_per_hr += 24.0
    if req.bluetooth_on:
        active_radios.append("Bluetooth")
        drain_mah_per_hr += 14.5
    if req.mobile_data_on:
        active_radios.append("Mobile Data")
        drain_mah_per_hr += 38.0
    if req.location_on:
        active_radios.append("Location")
        drain_mah_per_hr += 18.0

    overnight_mah = round(drain_mah_per_hr * 7.5, 1)
    battery_pct_saved = round(min(28.0, overnight_mah / 45.0), 1)

    recommendations: list[dict[str, Any]] = []
    if req.current_hour_24 >= 21 or req.current_hour_24 < 5:
        recommendations.append(
            {
                "title": "Nightly Deep-Sleep Radio Cut",
                "subtitle": f"Save ~{battery_pct_saved}% battery ({overnight_mah} mAh) overnight",
                "suggested_time_12h": "11:30 PM",
                "targets": ["wifi", "bluetooth", "mobile_data", "dnd"],
                "priority": "high",
            }
        )
    if req.bluetooth_on and req.battery_level < 35:
        recommendations.append(
            {
                "title": "Low-Battery Radio Guard",
                "subtitle": f"Battery at {req.battery_level}%. Cut Bluetooth & Mobile Data in 15 mins.",
                "suggested_time_12h": "Now + 15m",
                "targets": ["bluetooth", "mobile_data"],
                "priority": "critical",
            }
        )
    if req.schedules_count == 0:
        recommendations.append(
            {
                "title": "Create Your First 12h AM/PM Routine",
                "subtitle": "Users with 11:00 PM Wi-Fi + Data shutoffs extend battery lifespan by 18%.",
                "suggested_time_12h": "11:00 PM",
                "targets": ["wifi", "mobile_data"],
                "priority": "medium",
            }
        )

    score = max(15, min(100, 100 - len(active_radios) * 14 + (10 if req.dnd_on else 0)))
    return {
        "efficiency_score": score,
        "active_radios_count": len(active_radios),
        "estimated_overnight_mah_drain": overnight_mah,
        "estimated_battery_pct_saved": battery_pct_saved,
        "ai_summary": (
            f"{len(active_radios)} radios active ({', '.join(active_radios) or 'None'}). "
            f"Scheduled shutoff saves ~{overnight_mah} mAh per 7.5h sleep window."
        ),
        "recommendations": recommendations,
    }


@app.get("/api/schedules/{device_id}")
def list_schedules(device_id: str) -> list[dict[str, Any]]:
    with get_db() as conn:
        rows = conn.execute(
            "SELECT * FROM schedules WHERE device_id = ? ORDER BY created_at DESC", (device_id,)
        ).fetchall()
    return [
        {
            "id": r["id"],
            "device_id": r["device_id"],
            "label": r["label"],
            "hour_12": r["hour_12"],
            "minute": r["minute"],
            "period": r["period"],
            "targets": json.loads(r["targets_json"]),
            "action": r["action"],
            "repeat_daily": bool(r["repeat_daily"]),
            "enabled": bool(r["enabled"]),
            "created_at": r["created_at"],
        }
        for r in rows
    ]


@app.post("/api/schedules/{device_id}")
def upsert_schedule(device_id: str, body: ScheduleCreate) -> dict[str, Any]:
    sid = body.id or str(uuid.uuid4())
    now_iso = datetime.utcnow().isoformat() + "Z"
    with get_db() as conn:
        conn.execute(
            """
            INSERT INTO schedules (id, device_id, label, hour_12, minute, period, targets_json, action, repeat_daily, enabled, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                label=excluded.label,
                hour_12=excluded.hour_12,
                minute=excluded.minute,
                period=excluded.period,
                targets_json=excluded.targets_json,
                action=excluded.action,
                repeat_daily=excluded.repeat_daily,
                enabled=excluded.enabled
            """,
            (
                sid,
                device_id,
                body.label,
                body.hour_12,
                body.minute,
                body.period,
                json.dumps(body.targets),
                body.action,
                int(body.repeat_daily),
                int(body.enabled),
                now_iso,
            ),
        )
        conn.commit()
    return {"id": sid, "status": "saved", "device_id": device_id}


@app.delete("/api/schedules/{device_id}/{schedule_id}")
def delete_schedule(device_id: str, schedule_id: str) -> dict[str, str]:
    with get_db() as conn:
        cur = conn.execute(
            "DELETE FROM schedules WHERE device_id = ? AND id = ?", (device_id, schedule_id)
        )
        conn.commit()
    if cur.rowcount == 0:
        raise HTTPException(status_code=404, detail="Schedule not found")
    return {"status": "deleted", "id": schedule_id}


@app.post("/api/telemetry/{device_id}")
def log_telemetry(device_id: str, body: TelemetryCreate) -> dict[str, str]:
    tid = str(uuid.uuid4())
    now_iso = datetime.utcnow().isoformat() + "Z"
    with get_db() as conn:
        conn.execute(
            """
            INSERT INTO telemetry (id, device_id, event_type, targets_json, battery_level, estimated_mah_saved, android_sdk, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                tid,
                device_id,
                body.event_type,
                json.dumps(body.targets),
                body.battery_level,
                body.estimated_mah_saved,
                body.android_sdk,
                now_iso,
            ),
        )
        conn.commit()
    return {"id": tid, "status": "logged"}
