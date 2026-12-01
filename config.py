# Flip to False once the MCP3008 ADC hardware is wired
SIMULATION_MODE = True

# Bluetooth Low Energy (BLE) Settings
BLE_ADAPTER_ADDRESS = "B8:27:EB:AA:6A:02"
BLE_DEVICE_NAME = "ClusterPi"

# Custom 128-bit GATT Service & Characteristic UUIDs (Share with Android App)
CLUSTER_SERVICE_UUID = "12345678-1234-5678-1234-56789abcdef0"
FUEL_CHAR_UUID = "12345678-1234-5678-1234-56789abcdef1"      # Read + Notify
BATTERY_CHAR_UUID = "12345678-1234-5678-1234-56789abcdef2"   # Read + Notify
NAV_CHAR_UUID = "12345678-1234-5678-1234-56789abcdef3"       # Read + Write
THEME_CHAR_UUID = "12345678-1234-5678-1234-56789abcdef4"     # Read + Write (ECO/SPORT/NIGHT)

# Hardware SPI Settings (MCP3008 ADC)
SPI_BUS = 0
SPI_DEVICE = 0
FUEL_ADC_CHANNEL = 0
BATTERY_ADC_CHANNEL = 1

# Vehicle & Warning Thresholds
MAX_RANGE_KM = 400.0
LOW_FUEL_PERCENT = 15.0
LOW_BATTERY_VOLTS = 11.8
