import math
import time
import config


class SensorReader:
    """Reads fuel level (%) and battery voltage (V) from MCP3008 or simulator."""

    def __init__(self, simulate=config.SIMULATION_MODE):
        self.simulate = simulate
        self._start_time = time.time()
        self.spi = None

        if not self.simulate:
            import spidev
            self.spi = spidev.SpiDev()
            self.spi.open(config.SPI_BUS, config.SPI_DEVICE)
            self.spi.max_speed_hz = 1350000

    def _read_adc_channel(self, channel):
        """Read 10-bit raw value (0-1023) from MCP3008 channel (0-7)."""
        adc = self.spi.xfer2([1, (8 + channel) << 4, 0])
        return ((adc[1] & 3) << 8) + adc[2]

    def get_fuel_percent(self):
        """Return fuel level percentage (0.0 to 100.0)."""
        if self.simulate:
            elapsed = time.time() - self._start_time
            return round(50.0 + 40.0 * math.sin(elapsed / 10.0), 1)

        raw = self._read_adc_channel(config.FUEL_ADC_CHANNEL)
        return round((raw / 1023.0) * 100.0, 1)

    def get_battery_voltage(self):
        """Return car battery voltage in Volts."""
        if self.simulate:
            elapsed = time.time() - self._start_time
            return round(12.9 + 1.3 * math.cos(elapsed / 12.0), 2)

        raw = self._read_adc_channel(config.BATTERY_ADC_CHANNEL)
        v_adc = (raw / 1023.0) * 3.3
        return round(v_adc * 5.0, 2)

    @staticmethod
    def get_battery_status(voltage):
        """Classify battery state for cluster diagnostics."""
        if voltage >= 13.5:
            return "CHARGING"
        if voltage >= config.LOW_BATTERY_VOLTS:
            return "HEALTHY"
        return "LOW"

    @staticmethod
    def get_estimated_range_km(fuel_percent):
        """Estimate distance to empty based on current fuel percentage."""
        return int(round((fuel_percent / 100.0) * config.MAX_RANGE_KM))


if __name__ == "__main__":
    reader = SensorReader()
    mode = "SIMULATION" if reader.simulate else "HARDWARE (MCP3008)"
    print(f"--- Sensor Reader Test [{mode}] (Press Ctrl+C to stop) ---")
    try:
        while True:
            fuel = reader.get_fuel_percent()
            volts = reader.get_battery_voltage()
            status = reader.get_battery_status(volts)
            dte = reader.get_estimated_range_km(fuel)
            alert = " [LOW FUEL!]" if fuel < config.LOW_FUEL_PERCENT else ""
            print(f"Fuel: {fuel:5.1f}% (Range: {dte:3d} km){alert} | Battery: {volts:5.2f}V ({status})")
            time.sleep(1)
    except KeyboardInterrupt:
        print("\nSensor test stopped.")
