import dbus
import dbus.exceptions
import dbus.mainloop.glib
import dbus.service

BLUEZ_SERVICE = "org.bluez"
ADAPTER_IFACE = "org.bluez.Adapter1"
DEVICE_IFACE = "org.bluez.Device1"
GATT_MANAGER_IFACE = "org.bluez.GattManager1"
LE_ADV_MANAGER_IFACE = "org.bluez.LEAdvertisingManager1"
DBUS_OM_IFACE = "org.freedesktop.DBus.ObjectManager"
DBUS_PROP_IFACE = "org.freedesktop.DBus.Properties"
GATT_SERVICE_IFACE = "org.bluez.GattService1"
GATT_CHRC_IFACE = "org.bluez.GattCharacteristic1"
LE_ADV_IFACE = "org.bluez.LEAdvertisement1"

SERVICE_UUID = "12345678-1234-5678-1234-56789abcdef0"
FUEL_UUID = "12345678-1234-5678-1234-56789abcdef1"
BATTERY_UUID = "12345678-1234-5678-1234-56789abcdef2"
NAVIGATION_UUID = "12345678-1234-5678-1234-56789abcdef3"
THEME_UUID = "12345678-1234-5678-1234-56789abcdef4"


class Advertisement(dbus.service.Object):
    def __init__(self, bus, path, local_name, service_uuids):
        self.path = path
        self.local_name = local_name
        self.service_uuids = service_uuids
        super().__init__(bus, path)

    def get_properties(self):
        return {
            LE_ADV_IFACE: {
                "Type": "peripheral",
                "ServiceUUIDs": dbus.Array(self.service_uuids, signature="s"),
                "LocalName": dbus.String(self.local_name),
            }
        }

    def get_path(self):
        return dbus.ObjectPath(self.path)

    @dbus.service.method(DBUS_PROP_IFACE, in_signature="s", out_signature="a{sv}")
    def GetAll(self, interface):
        if interface != LE_ADV_IFACE:
            raise dbus.exceptions.DBusException("org.freedesktop.DBus.Error.InvalidArgs")
        return self.get_properties()[LE_ADV_IFACE]

    @dbus.service.method(LE_ADV_IFACE, in_signature="", out_signature="")
    def Release(self):
        print("[BLE] Advertisement released")


class Characteristic(dbus.service.Object):
    def __init__(self, bus, path, uuid, flags, service_path, on_write=None, on_activity=None):
        self.path = path
        self.uuid = uuid
        self.flags = flags
        self.service_path = service_path
        self.on_write = on_write
        self.on_activity = on_activity
        self.value = b""
        self.notifying = False
        super().__init__(bus, path)

    def get_properties(self):
        return {
            GATT_CHRC_IFACE: {
                "Service": dbus.ObjectPath(self.service_path),
                "UUID": self.uuid,
                "Flags": dbus.Array(self.flags, signature="s"),
                "Descriptors": dbus.Array([], signature="o"),
            }
        }

    def get_path(self):
        return dbus.ObjectPath(self.path)

    def notify_text(self, text: str):
        self.value = text.encode("utf-8")
        if self.notifying:
            arr = dbus.Array([dbus.Byte(b) for b in self.value], signature="y")
            self.PropertiesChanged(GATT_CHRC_IFACE, {"Value": arr}, [])

    @dbus.service.method(DBUS_PROP_IFACE, in_signature="s", out_signature="a{sv}")
    def GetAll(self, interface):
        if interface != GATT_CHRC_IFACE:
            raise dbus.exceptions.DBusException("org.freedesktop.DBus.Error.InvalidArgs")
        return self.get_properties()[GATT_CHRC_IFACE]

    @dbus.service.method(GATT_CHRC_IFACE, in_signature="a{sv}", out_signature="ay")
    def ReadValue(self, options):
        return dbus.Array([dbus.Byte(b) for b in self.value], signature="y")

    @dbus.service.method(GATT_CHRC_IFACE, in_signature="aya{sv}", out_signature="")
    def WriteValue(self, value, options):
        text = bytes(value).decode("utf-8", errors="ignore").strip()
        self.value = text.encode("utf-8")
        if self.on_activity:
            self.on_activity()
        if self.on_write:
            self.on_write(text)

    @dbus.service.method(GATT_CHRC_IFACE, in_signature="", out_signature="")
    def StartNotify(self):
        self.notifying = True
        if self.on_activity:
            self.on_activity()
        print(f"[BLE] Notifications enabled for {self.uuid[-4:]}")

    @dbus.service.method(GATT_CHRC_IFACE, in_signature="", out_signature="")
    def StopNotify(self):
        self.notifying = False
        print(f"[BLE] Notifications disabled for {self.uuid[-4:]}")

    @dbus.service.signal(DBUS_PROP_IFACE, signature="sa{sv}as")
    def PropertiesChanged(self, interface, changed, invalidated):
        pass


class Service(dbus.service.Object):
    def __init__(self, bus, path, uuid, primary=True):
        self.path = path
        self.uuid = uuid
        self.primary = primary
        self.characteristics = []
        super().__init__(bus, path)

    def add_characteristic(self, chrc):
        self.characteristics.append(chrc)

    def get_properties(self):
        return {
            GATT_SERVICE_IFACE: {
                "UUID": self.uuid,
                "Primary": self.primary,
                "Characteristics": dbus.Array(
                    [c.get_path() for c in self.characteristics], signature="o"
                ),
            }
        }

    def get_path(self):
        return dbus.ObjectPath(self.path)

    @dbus.service.method(DBUS_PROP_IFACE, in_signature="s", out_signature="a{sv}")
    def GetAll(self, interface):
        if interface != GATT_SERVICE_IFACE:
            raise dbus.exceptions.DBusException("org.freedesktop.DBus.Error.InvalidArgs")
        return self.get_properties()[GATT_SERVICE_IFACE]


class GattApplication(dbus.service.Object):
    def __init__(self, bus, path="/org/vista/app"):
        self.path = path
        self.services = []
        super().__init__(bus, path)

    def add_service(self, service):
        self.services.append(service)

    def get_path(self):
        return dbus.ObjectPath(self.path)

    @dbus.service.method(DBUS_OM_IFACE, out_signature="a{oa{sa{sv}}}")
    def GetManagedObjects(self):
        response = {}
        for service in self.services:
            response[service.get_path()] = service.get_properties()
            for chrc in service.characteristics:
                response[chrc.get_path()] = chrc.get_properties()
        return response


class VistaBleServer:
    def __init__(self, on_telemetry=None, on_theme=None, on_connection=None):
        dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
        self.bus = dbus.SystemBus()
        self.on_connection = on_connection

        adapter_path = self._find_adapter()
        adapter_obj = self.bus.get_object(BLUEZ_SERVICE, adapter_path)
        adapter_props = dbus.Interface(adapter_obj, DBUS_PROP_IFACE)
        adapter_props.Set(ADAPTER_IFACE, "Powered", dbus.Boolean(True))
        adapter_props.Set(ADAPTER_IFACE, "Alias", dbus.String("ClusterPi"))
        adapter_props.Set(ADAPTER_IFACE, "Discoverable", dbus.Boolean(True))
        adapter_props.Set(ADAPTER_IFACE, "Pairable", dbus.Boolean(True))

        self.app = GattApplication(self.bus)
        svc = Service(self.bus, "/org/vista/app/service0", SERVICE_UUID, True)

        mark_connected = lambda: on_connection and on_connection(True)

        self.fuel_chrc = Characteristic(
            self.bus, "/org/vista/app/service0/char0", FUEL_UUID,
            ["read", "notify"], svc.path, on_activity=mark_connected
        )
        self.battery_chrc = Characteristic(
            self.bus, "/org/vista/app/service0/char1", BATTERY_UUID,
            ["read", "notify"], svc.path, on_activity=mark_connected
        )
        self.nav_chrc = Characteristic(
            self.bus, "/org/vista/app/service0/char2", NAVIGATION_UUID,
            ["write", "write-without-response"], svc.path,
            on_write=on_telemetry, on_activity=mark_connected
        )
        self.theme_chrc = Characteristic(
            self.bus, "/org/vista/app/service0/char3", THEME_UUID,
            ["write", "write-without-response"], svc.path,
            on_write=on_theme, on_activity=mark_connected
        )

        for c in (self.fuel_chrc, self.battery_chrc, self.nav_chrc, self.theme_chrc):
            svc.add_characteristic(c)
        self.app.add_service(svc)

        self.adv = Advertisement(self.bus, "/org/vista/adv0", "ClusterPi", [SERVICE_UUID])

        gatt_mgr = dbus.Interface(adapter_obj, GATT_MANAGER_IFACE)
        adv_mgr = dbus.Interface(adapter_obj, LE_ADV_MANAGER_IFACE)

        gatt_mgr.RegisterApplication(
            self.app.get_path(), {},
            reply_handler=lambda: print("[BLE] GATT service registered"),
            error_handler=lambda e: print(f"[BLE] GATT register failed: {e}"),
        )
        adv_mgr.RegisterAdvertisement(
            self.adv.get_path(), {},
            reply_handler=lambda: print("[BLE] Advertising as 'ClusterPi'"),
            error_handler=lambda e: print(f"[BLE] Adv register failed: {e}"),
        )

        self.bus.add_signal_receiver(
            self._on_device_props,
            dbus_interface=DBUS_PROP_IFACE,
            signal_name="PropertiesChanged",
            arg0=DEVICE_IFACE,
        )

    def _find_adapter(self):
        om = dbus.Interface(self.bus.get_object(BLUEZ_SERVICE, "/"), DBUS_OM_IFACE)
        for path, props in om.GetManagedObjects().items():
            if GATT_MANAGER_IFACE in props and LE_ADV_MANAGER_IFACE in props:
                return path
        raise RuntimeError("No BLE GATT/Advertising adapter found (hci0)")

    def _on_device_props(self, interface, changed, invalidated):
        if "Connected" in changed and self.on_connection:
            connected = bool(changed["Connected"])
            print(f"[BLE] Phone {'CONNECTED' if connected else 'DISCONNECTED'}")
            self.on_connection(connected)

    def send_fuel(self, percent: float):
        self.fuel_chrc.notify_text(f"{percent:.1f}%")

    def send_battery(self, percent: float, status: str):
        self.battery_chrc.notify_text(f"{percent:.1f}%|{status}")
