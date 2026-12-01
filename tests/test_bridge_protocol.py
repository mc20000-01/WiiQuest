import unittest

from bridge.wbb_bridge import WiiboardProtocol, UdpPublisher


class ProtocolTests(unittest.TestCase):
    def setUp(self):
        self.protocol = WiiboardProtocol()

    def test_reporting_command_uses_one_byte_report_id(self):
        self.assertEqual(self.protocol.reporting_command(), (b"\x12", b"\x04", b"\x32"))

    def test_mass_packet_decodes_four_cells_in_board_order(self):
        self.protocol.calibration = [
            [100, 100, 100, 100],
            [200, 200, 200, 200],
            [300, 300, 300, 300],
        ]
        payload = b"".join(value.to_bytes(2, "big") for value in (150, 200, 250, 300))
        result = self.protocol.get_mass(payload)
        self.assertEqual(result, {
            "top_right": 8.5, "bottom_right": 17.0,
            "top_left": 25.5, "bottom_left": 34.0,
        })

    def test_invalid_calibration_does_not_divide_by_zero(self):
        self.protocol.calibration = [[100] * 4, [100] * 4, [100] * 4]
        self.assertEqual(self.protocol.calc_mass(150, 0), 0.0)

    def test_short_sensor_payload_is_rejected(self):
        with self.assertRaises(ValueError):
            self.protocol.get_mass(b"\x00" * 7)

    def test_short_packets_are_ignored(self):
        self.assertEqual(self.protocol.decode_packet(b""), [])
        self.assertEqual(self.protocol.decode_packet(b"\x00"), [])

    def test_unknown_report_is_ignored(self):
        self.assertEqual(self.protocol.decode_packet(b"\x00\x99"), [])

    def test_udp_packet_is_valid_json_and_monotonic(self):
        publisher = UdpPublisher("127.0.0.1", 50123)
        try:
            mass = {"top_left": 1.0, "top_right": 2.0, "bottom_left": 3.0, "bottom_right": 4.0}
            import json
            first = json.loads(publisher.format_packet(mass))
            second = json.loads(publisher.format_packet(mass))
            self.assertEqual(first["seq"] + 1, second["seq"])
            self.assertEqual(first["top_left"], 1.0)
        finally:
            publisher.close()


if __name__ == "__main__":
    unittest.main()
