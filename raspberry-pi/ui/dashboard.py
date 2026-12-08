import struct
import serial


class VistaDisplay:
    HEADER = b"\x5A\xA5"

    VP_FUEL = 0x5000
    VP_FUEL_BAR = 0x5002
    VP_RANGE = 0x5010
    VP_SPEED = 0x5020
    VP_DISTANCE = 0x5030
    VP_AVG_SPEED = 0x5040
    VP_BATTERY = 0x5100
    VP_BATTERY_BAR = 0x5102
    VP_LEFT_ARROW = 0x5210
    VP_RIGHT_ARROW = 0x5212
    VP_BLE_DOT = 0x5220
    VP_NAV_ICON = 0x5230
    VP_CLOCK = 0x5310
    VP_TEMP = 0x5320
    VP_ALERT = 0x5330
    VP_NAV_DIST = 0x5340
    VP_NAV_TEXT = 0x5350
    VP_TOUCH_KEY = 0x5400

    THEMES = {"ECO": 0, "SPORT": 1}

    def __init__(self, port="/dev/ttyUSB0", baudrate=115200):
        self.ser = serial.Serial(port, baudrate=baudrate, timeout=0.05)
        self._rx_buf = bytearray()

    def write_int(self, vp: int, value: int):
        val = max(0, min(65535, int(round(value))))
        payload = struct.pack(">BHH", 0x82, vp, val)
        frame = self.HEADER + bytes([len(payload)]) + payload
        self.ser.write(frame)

    def write_text(self, vp: int, text: str, max_len: int = 24):
        raw = text[:max_len].ljust(max_len).encode("ascii", errors="ignore")
        payload = struct.pack(">BH", 0x82, vp) + raw
        frame = self.HEADER + bytes([len(payload)]) + payload
        self.ser.write(frame)

    def set_theme(self, mode: str):
        page = self.THEMES.get(mode.upper(), 0)
        payload = struct.pack(">BHHH", 0x82, 0x0084, 0x5A01, page)
        frame = self.HEADER + bytes([len(payload)]) + payload
        self.ser.write(frame)

    def read_touch_events(self):
        """Return a list of (vp, value) tuples uploaded by DWIN touch widgets."""
        events = []
        waiting = self.ser.in_waiting
        if waiting:
            self._rx_buf.extend(self.ser.read(waiting))

        while True:
            idx = self._rx_buf.find(self.HEADER)
            if idx == -1:
                if len(self._rx_buf) > 1:
                    del self._rx_buf[:-1]
                break
            if idx > 0:
                del self._rx_buf[:idx]
            if len(self._rx_buf) < 3:
                break

            frame_len = self._rx_buf[2]
            total_len = 3 + frame_len
            if len(self._rx_buf) < total_len:
                break

            payload = bytes(self._rx_buf[3:total_len])
            del self._rx_buf[:total_len]

            if len(payload) >= 6 and payload[0] == 0x83:
                vp = (payload[1] << 8) | payload[2]
                val = (payload[4] << 8) | payload[5]
                events.append((vp, val))

        return events

    def update_speed(self, kmh: float):
        self.write_int(self.VP_SPEED, max(0, min(200, kmh)))

    def update_fuel(self, percent: float):
        pct = max(0, min(100, percent))
        self.write_int(self.VP_FUEL, pct)
        self.write_int(self.VP_FUEL_BAR, round(pct / 10))

    def update_battery(self, percent: float):
        pct = max(0, min(100, percent))
        self.write_int(self.VP_BATTERY, pct)
        self.write_int(self.VP_BATTERY_BAR, round(pct / 10))

    def update_trip(self, distance_km: float, range_km: int, avg_speed: int):
        self.write_int(self.VP_DISTANCE, round(max(0.0, distance_km) * 10))
        self.write_int(self.VP_RANGE, max(0, range_km))
        self.write_int(self.VP_AVG_SPEED, max(0, avg_speed))

    def update_arrows(self, left: bool, right: bool):
        self.write_int(self.VP_LEFT_ARROW, 1 if left else 0)
        self.write_int(self.VP_RIGHT_ARROW, 1 if right else 0)

    def update_ble(self, connected: bool):
        self.write_int(self.VP_BLE_DOT, 1 if connected else 0)

    def update_clock(self, clock_str: str):
        self.write_text(self.VP_CLOCK, clock_str, max_len=24)

    def update_temperature(self, temp_c: float):
        self.write_text(self.VP_TEMP, f"TEMP {temp_c:.1f} C", max_len=12)

    def update_alert(self, alert_text: str):
        self.write_text(self.VP_ALERT, alert_text, max_len=20)

    def update_navigation(self, icon_id: int, dist_text: str, road_text: str):
        self.write_int(self.VP_NAV_ICON, icon_id)
        self.write_text(self.VP_NAV_DIST, dist_text, max_len=12)
        self.write_text(self.VP_NAV_TEXT, road_text, max_len=16)

    def close(self):
        if self.ser and self.ser.is_open:
            self.ser.close()
