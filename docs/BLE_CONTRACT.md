# Raspberry Pi BLE GATT Server Specification

## Connection Details
- **Role:** Raspberry Pi 3B = BLE GATT Server (Peripheral) | Android App = BLE GATT Client (Central)
- **Advertised Name:** `ClusterPi` *(raw scans may occasionally show hostname `soilnet-pi`; filter scans by Primary Service UUID)*
- **Bluetooth MAC Address:** `B8:27:EB:AA:6A:02`
- **Pairing / Bonding:** None (connect directly via GATT without pairing)
- **Encoding:** UTF-8 plain text on all characteristics
- **Recommended MTU:** Request MTU `128` after connecting to avoid 20-byte truncation
- **Primary Service UUID:** `12345678-1234-5678-1234-56789abcdef0`
- **CCCD UUID (Enable Notify):** `00002902-0000-1000-8000-00805f9b34fb`

## GATT Characteristics & Payload Contract

| Characteristic | UUID | Properties | Direction & Rate | UTF-8 Format | Example Values |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Fuel Level** | `12345678-1234-5678-1234-56789abcdef1` | `READ`, `NOTIFY` | Pi → Phone (2s) | `<float>%` | `74.8%`, `12.6%` |
| **Battery Health** | `12345678-1234-5678-1234-56789abcdef2` | `READ`, `NOTIFY` | Pi → Phone (2s) | `<volts>V\|<STATUS>` | `14.18V\|CHARGING`, `11.75V\|LOW` |
| **Navigation** | `12345678-1234-5678-1234-56789abcdef3` | `READ`, `WRITE`, `WRITE_NO_RESPONSE` | Phone → Pi | `<DIR>\|<DIST>\|<ROAD>` | `LEFT\|200m\|Avinashi Rd` |
| **Cluster Theme** | `12345678-1234-5678-1234-56789abcdef4` | `READ`, `WRITE`, `WRITE_NO_RESPONSE` | Phone → Pi | `<THEME>` | `ECO`, `SPORT`, `NIGHT` |

## Parsing Rules & Allowed Values
- **Delimiter:** Pipe (`|`) separates fields on Battery and Navigation payloads.
- **Fuel Warning:** Below `15.0%` triggers Low Fuel warning (max range scaled to `400 km`).
- **Battery Status Thresholds:** `CHARGING` (>= 13.5V), `HEALTHY` (11.8V–13.49V), `LOW` (< 11.8V).
- **Navigation `<DIR>` Keywords:** `LEFT`, `RIGHT`, `STRAIGHT`, `UTURN`, `ARRIVED`, `READY` (default: `READY|0m|Awaiting Route`).
- **Allowed Themes:** `ECO`, `SPORT`, `NIGHT` (default: `ECO`; other values are ignored).
- **Notifications:** Fuel and Battery push every 2 seconds once descriptor `0x2902` is enabled, and stop on disconnect.

## Repository Folder Structure
- **Pi Cluster Code:** `config.py`, `main.py`, `ble/`, `sensors/`, `ui/`
- **Android Studio Project:** Place inside `android_app/` (already configured in `.gitignore`)
