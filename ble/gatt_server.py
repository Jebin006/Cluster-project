from bluezero import adapter, async_tools, peripheral
import config
from sensors.adc_reader import SensorReader


class ClusterGATTServer:
    """BLE GATT peripheral exposing fuel, battery, navigation, and UI theme."""

    def __init__(self, sensor_reader, on_nav_update=None, on_theme_update=None):
        self.sensors = sensor_reader
        self.on_nav_update = on_nav_update
        self.on_theme_update = on_theme_update

        self.latest_nav = "READY|0m|Awaiting Route"
        self.current_theme = "ECO"
        self._fuel_notifying = False
        self._battery_notifying = False

        adapters = list(adapter.Adapter.available())
        adapter_addr = adapters[0].address if adapters else config.BLE_ADAPTER_ADDRESS

        self.ble = peripheral.Peripheral(
            adapter_address=adapter_addr,
            local_name=config.BLE_DEVICE_NAME,
        )
        self.ble.on_connect = self._on_connect
        self.ble.on_disconnect = self._on_disconnect
        self._setup_gatt_profile()

    @staticmethod
    def _str_to_bytes(text):
        return list(text.encode("utf-8"))

    def _on_connect(self, *args):
        print("[BLE] Phone connected to ClusterPi!")

    def _on_disconnect(self, *args):
        self._fuel_notifying = False
        self._battery_notifying = False
        print("[BLE] Phone disconnected. Still advertising...")

    # --- Characteristic 1: Fuel Level (Read + Notify) ---
    def _read_fuel(self):
        fuel = self.sensors.get_fuel_percent()
        text = f"{fuel:.1f}%"
        print(f"[BLE -> PHONE] Fuel: {text}")
        return self._str_to_bytes(text)

    def _notify_fuel(self, notifying, characteristic):
        self._fuel_notifying = notifying
        print(f"[BLE NOTIFY] Fuel notifications: {'ON' if notifying else 'OFF'}")
        if notifying:
            async_tools.add_timer_seconds(2, self._push_fuel, characteristic)

    def _push_fuel(self, characteristic):
        if not self._fuel_notifying:
            return False
        characteristic.set_value(self._read_fuel())
        return True

    # --- Characteristic 2: Battery Voltage & Status (Read + Notify) ---
    def _read_battery(self):
        volts = self.sensors.get_battery_voltage()
        status = self.sensors.get_battery_status(volts)
        text = f"{volts:.2f}V|{status}"
        print(f"[BLE -> PHONE] Battery: {text}")
        return self._str_to_bytes(text)

    def _notify_battery(self, notifying, characteristic):
        self._battery_notifying = notifying
        print(f"[BLE NOTIFY] Battery notifications: {'ON' if notifying else 'OFF'}")
        if notifying:
            async_tools.add_timer_seconds(2, self._push_battery, characteristic)

    def _push_battery(self, characteristic):
        if not self._battery_notifying:
            return False
        characteristic.set_value(self._read_battery())
        return True

    # --- Characteristic 3: Turn-by-Turn Navigation (Read + Write) ---
    def _read_nav(self):
        return self._str_to_bytes(self.latest_nav)

    def _write_nav(self, value, options):
        self.latest_nav = bytes(value).decode("utf-8", errors="ignore").strip()
        print(f"[PHONE -> BLE] Navigation: {self.latest_nav}")
        if self.on_nav_update:
            self.on_nav_update(self.latest_nav)

    # --- Characteristic 4: Cluster Theme (Read + Write) ---
    def _read_theme(self):
        return self._str_to_bytes(self.current_theme)

    def _write_theme(self, value, options):
        theme = bytes(value).decode("utf-8", errors="ignore").strip().upper()
        if theme in ("ECO", "SPORT", "NIGHT"):
            self.current_theme = theme
            print(f"[PHONE -> BLE] Theme switched to: {self.current_theme}")
            if self.on_theme_update:
                self.on_theme_update(self.current_theme)
        else:
            print(f"[PHONE -> BLE] Ignored unknown theme: '{theme}'")

    def _setup_gatt_profile(self):
        self.ble.add_service(srv_id=1, uuid=config.CLUSTER_SERVICE_UUID, primary=True)

        self.ble.add_characteristic(
            srv_id=1,
            chr_id=1,
            uuid=config.FUEL_CHAR_UUID,
            value=self._str_to_bytes("0.0%"),
            notifying=False,
            flags=["read", "notify"],
            read_callback=self._read_fuel,
            notify_callback=self._notify_fuel,
        )

        self.ble.add_characteristic(
            srv_id=1,
            chr_id=2,
            uuid=config.BATTERY_CHAR_UUID,
            value=self._str_to_bytes("0.00V|HEALTHY"),
            notifying=False,
            flags=["read", "notify"],
            read_callback=self._read_battery,
            notify_callback=self._notify_battery,
        )

        self.ble.add_characteristic(
            srv_id=1,
            chr_id=3,
            uuid=config.NAV_CHAR_UUID,
            value=self._str_to_bytes(self.latest_nav),
            notifying=False,
            flags=["read", "write", "write-without-response"],
            read_callback=self._read_nav,
            write_callback=self._write_nav,
        )

        self.ble.add_characteristic(
            srv_id=1,
            chr_id=4,
            uuid=config.THEME_CHAR_UUID,
            value=self._str_to_bytes(self.current_theme),
            notifying=False,
            flags=["read", "write", "write-without-response"],
            read_callback=self._read_theme,
            write_callback=self._write_theme,
        )

    def start(self):
        print(f"Advertising BLE GATT Server as '{config.BLE_DEVICE_NAME}'...")
        print("Open nRF Connect on your phone and connect. Press Ctrl+C to stop.")
        self.ble.publish()


if __name__ == "__main__":
    reader = SensorReader(simulate=config.SIMULATION_MODE)
    server = ClusterGATTServer(reader)
    server.start()
