from fastapi.testclient import TestClient

from main import app

client = TestClient(app)


def test_health():
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json()["status"] == "ok"


def test_parse_12h_schedule():
    r = client.post(
        "/api/ai/parse-schedule",
        json={"prompt": "Turn off Wi-Fi, Bluetooth and Mobile Data at 11:45 PM every night"},
    )
    assert r.status_code == 200
    data = r.json()
    assert data["hour_12"] == 11
    assert data["minute"] == 45
    assert data["period"] == "PM"
    assert data["repeat_daily"] is True
    assert set(["wifi", "bluetooth", "mobile_data"]).issubset(set(data["targets"]))


def test_parse_relative_schedule():
    r = client.post(
        "/api/ai/parse-schedule",
        json={"prompt": "Disable bluetooth in 30 minutes", "current_hour_24": 9, "current_minute": 15},
    )
    assert r.status_code == 200
    data = r.json()
    assert data["hour_12"] == 9
    assert data["minute"] == 45
    assert data["period"] == "AM"
    assert "bluetooth" in data["targets"]


def test_insights_and_schedule_crud():
    r = client.post(
        "/api/ai/insights",
        json={
            "battery_level": 28,
            "wifi_on": True,
            "bluetooth_on": True,
            "mobile_data_on": True,
            "current_hour_24": 23,
        },
    )
    assert r.status_code == 200
    assert r.json()["estimated_overnight_mah_drain"] > 0

    upsert = client.post(
        "/api/schedules/test-dev-1",
        json={
            "id": "sched-1",
            "label": "Bedtime",
            "hour_12": 11,
            "minute": 30,
            "period": "PM",
            "targets": ["wifi", "bluetooth", "mobile_data"],
            "action": "turn_off",
            "repeat_daily": True,
            "enabled": True,
        },
    )
    assert upsert.status_code == 200

    listed = client.get("/api/schedules/test-dev-1")
    assert listed.status_code == 200
    assert len(listed.json()) >= 1

    deleted = client.delete("/api/schedules/test-dev-1/sched-1")
    assert deleted.status_code == 200


def test_parse_cut_off_all_radios_immediate():
    r = client.post(
        "/api/ai/parse-schedule",
        json={"prompt": "cut off all radios"},
    )
    assert r.status_code == 200
    data = r.json()
    assert data["execute_now"] is True
    assert data["action"] == "turn_off"
    assert set(["wifi", "bluetooth", "mobile_data", "location", "nfc"]).issubset(set(data["targets"]))

