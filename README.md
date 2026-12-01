# Digital Automotive Instrument Cluster

A Raspberry Pi 3B digital instrument cluster that reads vehicle telemetry via an external ADC, displays real-time gauges and navigation cues on a 5-inch display, and communicates bidirectionally with an Android device over Bluetooth Low Energy (BLE).

## System Architecture

~~text
[Potentiometers / Sensors] --> [MCP3008 ADC (SPI)] --> [Raspberry Pi 3B (BLE GATT Server)]
                                                                 ^            |
                                    Turn-by-Turn Nav & Theme     |    BLE     |    Fuel & Battery Levels
                                                                 |            v
                                                     [Android Phone (BLE GATT Client)]
                                                      (nRF Connect / Android Studio App)
~~

### Core Roles & Minimum Scope
- **Raspberry Pi 3B (GATT Server / Peripheral):** Reads analog fuel and battery sensor inputs (or simulated values during development) through an **MCP3008 ADC** over SPI, hosts the BLE GATT server (`ClusterPi`), and drives the cluster dashboard UI.
- **Android Mobile Device (GATT Client / Central):** Connects to the Pi over BLE without pairing to receive live telemetry and send navigation and UI commands.
- **Pi -> Phone (Current):** Streams live **Battery voltage/health** and **Fuel level** readings every 2 seconds via BLE Notifications.
- **Phone -> Pi (Current):** Sends **Turn-by-Turn Navigation** instructions and **Cluster Theme** selections (`ECO`, `SPORT`, `NIGHT`) via BLE Writes.

> **BLE Specifications:** All 128-bit Service/Characteristic UUIDs, payload formats, and parsing rules are documented in [docs/BLE_CONTRACT.md](docs/BLE_CONTRACT.md).

## Project Structure

~~text
cluster_project/
├── config.py              # Shared settings, SPI channels, thresholds, and BLE UUIDs
├── main.py                # Main cluster application entry point
├── sensors/
│   └── adc_reader.py      # MCP3008 SPI reader + built-in simulation mode
├── ble/
│   └── gatt_server.py     # BlueZ/bluezero BLE GATT peripheral server
├── ui/
│   └── dashboard.py       # 5-inch cluster dashboard UI
├── android_app/           # Companion Android Studio project (BLE GATT client)
└── docs/
    └── BLE_CONTRACT.md    # Full BLE UUID and payload contract
~~

## Quick Start & Testing (Raspberry Pi)

1. **Activate the Python virtual environment:**
~~bash
cd ~/cluster_project
source venv/bin/activate
~~

2. **Test the sensor reader (uses simulated values when `SIMULATION_MODE = True` in `config.py`):**
~~bash
python3 -m sensors.adc_reader
~~

3. **Start the BLE GATT server:**
~~bash
python3 -m ble.gatt_server
~~

## Testing with Mobile (nRF Connect)

Before integrating the custom Android Studio companion app, verify the Pi GATT server using **nRF Connect for Mobile** (available on the Google Play Store):

1. Turn on **Bluetooth** and **Location** on your Android phone (do **not** pair from Android's Bluetooth Settings).
2. Open **nRF Connect**, tap **Scan**, locate **`ClusterPi`**, and tap **Connect**.
3. Expand the custom primary service (`...def0`):
   - Enable **Notifications** on the Fuel (`...def1`) and Battery (`...def2`) characteristics to view live updates from the Pi.
   - Use **Write (UTF-8 Text)** on the Navigation (`...def3`, e.g., `LEFT|200m|Avinashi Rd`) and Theme (`...def4`, e.g., `SPORT`) characteristics to send commands to the Pi.
