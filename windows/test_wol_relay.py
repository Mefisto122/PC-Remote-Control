import json
import tempfile
import unittest
from pathlib import Path

from wol_relay import magic_packet, parse_mac, parse_port, read_config, require_tailscale_ipv4


class WakeOnLanRelayTests(unittest.TestCase):
    def test_magic_packet_contains_six_sync_bytes_and_sixteen_mac_repetitions(self):
        mac = parse_mac("AA:BB:CC:DD:EE:FF")
        packet = magic_packet(mac)

        self.assertEqual(len(packet), 102)
        self.assertEqual(packet[:6], b"\xff" * 6)
        self.assertEqual(packet[6:], bytes.fromhex("AABBCCDDEEFF") * 16)

    def test_parse_mac_rejects_malformed_addresses(self):
        with self.assertRaises(ValueError):
            parse_mac("AA:BB:CC:DD:EE")

    def test_parse_port_checks_valid_udp_range(self):
        self.assertEqual(parse_port(9, "wake_port"), 9)
        with self.assertRaises(ValueError):
            parse_port(65536, "wake_port")

    def test_relay_addresses_must_be_in_tailscale_range(self):
        self.assertEqual(require_tailscale_ipv4("100.90.12.34", "listen_ip"), "100.90.12.34")
        with self.assertRaises(ValueError):
            require_tailscale_ipv4("8.8.8.8", "listen_ip")

    def test_relay_configuration_is_restricted_to_tailscale_and_private_lan(self):
        config = {
            "listen_ip": "100.90.12.34",
            "allowed_source_ip": "100.90.12.35",
            "target_mac": "AA:BB:CC:DD:EE:FF",
            "broadcast_ip": "192.168.1.255",
        }
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "config.json"
            path.write_text(json.dumps(config), encoding="utf-8")
            values = read_config(path)
            self.assertEqual(values[0:2], ("100.90.12.34", "100.90.12.35"))
            config["listen_ip"] = "8.8.8.8"
            path.write_text(json.dumps(config), encoding="utf-8")
            with self.assertRaises(ValueError):
                read_config(path)


if __name__ == "__main__":
    unittest.main()
