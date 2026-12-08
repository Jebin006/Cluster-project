import json
import threading
import time
import urllib.request
import spidev
from gpiozero import LED
from gi.repository import GLib

from ui.dashboard import VistaDisplay
from ble_server import VistaBleServer

# --- Hardware & Mode Configuration ---
SERIAL_PORT = "/dev/ttyUSB0"
BAUDRATE = 115200
SIMULATE_SENSORS = False

FUEL_CHANNEL = 0       # MCP3008 CH0 -> 0..100%
BATTERY_CHANNEL = 1    # MCP3008 CH1 -> 0..100%
DEFAULT_SPEED_LIMIT = 80

LEFT_LED_PIN = 17      # Physical Pin 11
RIGHT_LED_PIN = 27     # Physical Pin 13

WEATHER_URL = (
    "https://api.open-meteo.com/v1/forecast"
    "?latitude=11.0168&longitude=76.9558&current=temperature_2m"
)

NAV_ICONS = {
    "X": 0, "S": 14, "L": 15, "R": 16,
    "SL": 17, "SR": 18, "U": 19, "A": 20,
}


class Mcp3008Reader:
    def __init__(self, bus=0, device=0):
        self.spi = spidev.SpiDev()
        self.spi.open(bus, device)
        self.spi.max_speed_hz = 1_000_000

    def read_raw(self, channel: int, samples: int = 5) -> float:
        total = 0
        for _ in range(samples):
            r = self.spi.xfer2([1, (8 + channel) << 4, 0])
            total += ((r[1] & 3) << 8) + r[2]
        return total / samples

    def read_fuel_percent(self) -> float:
        return round((self.read_raw(FUEL_CHANNEL) / 1023.0) * 100.0, 1)

    def read_battery_percent(self) -> float:
        return round((self.read_raw(BATTERY_CHANNEL) / 1023.0) * 100.0, 1)

    def close(self):
        self.spi.close()


def battery_status_label(percent: float) -> str:
    if percent <= 20.0:
        return "LOW BATTERY"
    if percent >= 90.0:
        return "CHARGING"
    return "HEALTHY"


def fetch_ambient_temp(state):
    while True:
        try:
            with urllib.request.urlopen(WEATHER_URL, timeout=5) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                state["temp_c"] = float(data["current"]["temperature_2m"])
                print(f"[WEATHER] Ambient temp updated: {state['temp_c']:.1f} C")
        except Exception:
            pass
        time.sleep(120)


def main():
    dash = VistaDisplay(SERIAL_PORT, BAUDRATE)
    adc = Mcp3008Reader(0, 0)
    left_led = LED(LEFT_LED_PIN)
    right_led = LED(RIGHT_LED_PIN)

    state = {
        "mode": "ECO",
        "speed": 0,
        "speed_limit": DEFAULT_SPEED_LIMIT,
        "distance": 0.0,
        "avg_speed": 0,
        "fuel": 76.0,
        "batt": 82.0,
        "left": False,
        "right": False,
        "phone_left": False,
        "phone_right": False,
        "blink_on": False,
        "ble_connected": False,
        "sim_fuel": 76.0,
        "sim_batt": 82.0,
        "temp_c": 29.0,
        "last_clock": "",
        "last_temp": None,
        "last_alert": None,
    }

    threading.Thread(target=fetch_ambient_temp, args=(state,), daemon=True).start()

    def apply_indicator_outputs():
        l_on = state["left"] and state["blink_on"]
        r_on = state["right"] and state["blink_on"]
        dash.update_arrows(l_on, r_on)
        left_led.value = 1 if l_on else 0
        right_led.value = 1 if r_on else 0

    def set_indicators(left: bool, right: bool, source: str):
        state["left"] = left
        state["right"] = right
        state["blink_on"] = left or right
        apply_indicator_outputs()
        print(f"[INDICATOR:{source}] L={'ON' if left else 'OFF'} R={'ON' if right else 'OFF'}")

    def update_alert_banner():
        if state["speed"] > state["speed_limit"]:
            alert = "OVERSPEED WARNING"
        elif state["fuel"] <= 20.0:
            alert = "LOW FUEL WARNING"
        elif state["batt"] <= 20.0:
            alert = "LOW BATTERY"
        else:
            alert = ""

        state["last_alert"] = alert
        dash.update_alert(alert)
        return alert

    def on_connection(connected: bool):
        if state["ble_connected"] != connected:
            state["ble_connected"] = connected
            dash.update_ble(connected)
            if not connected:
                state["phone_left"] = False
                state["phone_right"] = False
                dash.update_navigation(0, "", "")
            print(f"[BLE] Indicator dot -> {'ON' if connected else 'OFF'}")

    def on_theme(mode_text: str):
        mode = mode_text.upper()
        if mode in ("ECO", "SPORT"):
            on_connection(True)
            state["mode"] = mode
            dash.set_theme(mode)
            print(f"[THEME] Switched to {mode}")

    def on_telemetry(payload: str):
        try:
            on_connection(True)
            parts = payload.split("|")
            if parts[0] == "N":
                code = parts[1].upper() if len(parts) > 1 else "X"
                dist = parts[2] if len(parts) > 2 else ""
                road = parts[3] if len(parts) > 3 else ""
                dash.update_navigation(NAV_ICONS.get(code, 0), dist, road)
                print(f"[NAV] code={code} dist='{dist}' road='{road}'")
                return

            data = parts[1:] if parts[0] == "T" else parts
            state["speed"] = int(float(data[0]))
            state["distance"] = float(data[1])
            state["avg_speed"] = int(float(data[2]))
            new_phone_left = data[3] == "1"
            new_phone_right = data[4] == "1"
            if len(data) >= 6:
                state["speed_limit"] = int(float(data[5]))

            if new_phone_left != state["phone_left"] or new_phone_right != state["phone_right"]:
                state["phone_left"] = new_phone_left
                state["phone_right"] = new_phone_right
                set_indicators(new_phone_left, new_phone_right, "PHONE")

            base_range = 420 if state["mode"] == "ECO" else 320
            est_range = int(round(base_range * (state["fuel"] / 100.0)))
            dash.update_speed(state["speed"])
            dash.update_trip(state["distance"], est_range, state["avg_speed"])
            update_alert_banner()
            print(
                f"[APP->PI] spd={state['speed']} dist={state['distance']:.1f} "
                f"avg={state['avg_speed']} limit={state['speed_limit']}"
            )
        except Exception as exc:
            print(f"[APP->PI] Ignored malformed payload '{payload}': {exc}")

    ble = VistaBleServer(
        on_telemetry=on_telemetry,
        on_theme=on_theme,
        on_connection=on_connection,
    )

    # Clean initial screen & LED state
    dash.set_theme("ECO")
    apply_indicator_outputs()
    dash.update_ble(False)
    dash.update_alert("")
    dash.update_navigation(0, "", "")
    dash.update_temperature(state["temp_c"])

    def poll_display_touch():
        for vp, val in dash.read_touch_events():
            if vp == VistaDisplay.VP_TOUCH_KEY:
                if val == 1:
                    set_indicators(not state["left"], False, "DISPLAY")
                elif val == 2:
                    set_indicators(False, not state["right"], "DISPLAY")
        return True

    def blink_indicators():
        if state["left"] or state["right"]:
            state["blink_on"] = not state["blink_on"]
            apply_indicator_outputs()
        elif state["blink_on"]:
            state["blink_on"] = False
            apply_indicator_outputs()
        return True

    def poll_sensors_and_clock():
        if SIMULATE_SENSORS:
            state["sim_fuel"] = state["sim_fuel"] - 0.1 if state["sim_fuel"] > 15.0 else 76.0
            state["sim_batt"] = state["sim_batt"] - 0.1 if state["sim_batt"] > 15.0 else 82.0
            fuel = round(state["sim_fuel"], 1)
            batt = round(state["sim_batt"], 1)
        else:
            fuel = adc.read_fuel_percent()
            batt = adc.read_battery_percent()

        state["fuel"] = fuel
        state["batt"] = batt
        status = battery_status_label(batt)
        base_range = 420 if state["mode"] == "ECO" else 320
        est_range = int(round(base_range * (fuel / 100.0)))

        dash.update_ble(state["ble_connected"])
        dash.update_fuel(fuel)
        dash.update_battery(batt)
        dash.update_trip(state["distance"], est_range, state["avg_speed"])

        now_str = time.strftime("%I:%M %p %a %b %d")
        if now_str != state["last_clock"]:
            state["last_clock"] = now_str
            dash.update_clock(now_str)

        temp_rounded = round(state["temp_c"], 1)
        if temp_rounded != state["last_temp"]:
            state["last_temp"] = temp_rounded
            dash.update_temperature(temp_rounded)

        alert = update_alert_banner()
        ble.send_fuel(fuel)
        ble.send_battery(batt, status)
        print(
            f"[VISTA] Fuel={fuel:5.1f}% Batt={batt:5.1f}% ({status}) Temp={temp_rounded:.1f}C "
            f"BLE={'ON' if state['ble_connected'] else 'OFF'} Alert='{alert}'"
        )
        return True

    GLib.timeout_add(50, poll_display_touch)
    GLib.timeout_add(500, blink_indicators)
    GLib.timeout_add(500, poll_sensors_and_clock)

    loop = GLib.MainLoop()
    print("[VISTA] System running. Press Ctrl+C to stop.")
    try:
        loop.run()
    except KeyboardInterrupt:
        print("\n[VISTA] Shutting down...")
    finally:
        left_led.off()
        right_led.off()
        left_led.close()
        right_led.close()
        adc.close()
        dash.close()


if __name__ == "__main__":
    main()
