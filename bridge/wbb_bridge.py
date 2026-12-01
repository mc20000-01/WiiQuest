#!/usr/bin/env python3
"""Wii Balance Board -> UDP bridge (Linux / BlueZ).

Usage: python3 bridge/wbb_bridge.py QUEST_IP [--port 50123] [--mac MAC]
The board must be awake (press SYNC under its battery cover).
"""
import argparse
import json
import math
import re
import socket
import subprocess
import sys
import time
from abc import ABC, abstractmethod


class WiiboardProtocol:
    """Wii Balance Board protocol helpers and packet decoder."""

    BLUETOOTH_NAME = "Nintendo RVL-WBC-01"
    PSM_CONTROL = 0x11
    PSM_DATA = 0x13
    COMMAND_LIGHT = b"\x11"
    COMMAND_REPORTING = b"\x12"
    COMMAND_REQUEST_STATUS = b"\x15"
    COMMAND_REGISTER = b"\x16"
    COMMAND_READ_REGISTER = b"\x17"
    INPUT_STATUS = 0x20
    INPUT_READ_DATA = 0x21
    EXTENSION_8BYTES = 0x32
    CONTINUOUS_REPORTING = b"\x04"
    TOP_RIGHT, BOTTOM_RIGHT, TOP_LEFT, BOTTOM_LEFT = 0, 1, 2, 3

    def __init__(self):
        self.calibration = [[10000] * 4 for _ in range(3)]
        self.calibration_requested = False

    @staticmethod
    def b2i(data):
        return int.from_bytes(data, "big")

    def init_commands(self):
        self.calibration_requested = True
        return [
            (self.COMMAND_READ_REGISTER, b"\x04\xA4\x00\x24\x00\x18"),
            (self.COMMAND_REGISTER, b"\x04\xA4\x00\x40\x00"),
            (self.COMMAND_REQUEST_STATUS, b"\x00"),
            (self.COMMAND_LIGHT, b"\x00"),
        ]

    def reporting_command(self):
        return self.COMMAND_REPORTING, self.CONTINUOUS_REPORTING, bytes([self.EXTENSION_8BYTES])

    def light_command(self, on):
        return self.COMMAND_LIGHT, b"\x10" if on else b"\x00"

    def calc_mass(self, raw, pos):
        low, mid, high = (float(row[pos]) for row in self.calibration)
        if not (low < mid < high):
            return 0.0
        if raw <= low:
            return 0.0
        if raw < mid:
            value = 17.0 * (raw - low) / (mid - low)
        else:
            value = 17.0 + 17.0 * (raw - mid) / (high - mid)
        return max(0.0, min(value, 150.0))

    def get_mass(self, payload):
        if len(payload) < 8:
            raise ValueError("Balance Board sensor payload must contain 8 bytes")
        return {
            "top_right": self.calc_mass(self.b2i(payload[0:2]), self.TOP_RIGHT),
            "bottom_right": self.calc_mass(self.b2i(payload[2:4]), self.BOTTOM_RIGHT),
            "top_left": self.calc_mass(self.b2i(payload[4:6]), self.TOP_LEFT),
            "bottom_left": self.calc_mass(self.b2i(payload[6:8]), self.BOTTOM_LEFT),
        }

    def _parse_calibration_values(self, data):
        if len(data) < 8:
            raise ValueError("Calibration block must contain 8 bytes")
        return [self.b2i(data[j:j + 2]) for j in (0, 2, 4, 6)]

    def parse_calibration_packet(self, pkt):
        if len(pkt) < 7:
            return None
        length = pkt[4] // 16 + 1
        payload = pkt[7:7 + length]
        if len(payload) != length:
            return None
        if length == 16:
            self.calibration = [
                self._parse_calibration_values(payload[0:8]),
                self._parse_calibration_values(payload[8:16]),
                [10000] * 4,
            ]
        elif length == 8:
            values = self._parse_calibration_values(payload)
            if all(self.calibration[0][i] < self.calibration[1][i] < values[i] for i in range(4)):
                self.calibration[2] = values
                self.calibration_requested = False
                return self.calibration
        return None

    def decode_packet(self, pkt):
        if len(pkt) < 2:
            return []
        input_type = pkt[1]
        if input_type == self.INPUT_STATUS:
            return [{"type": "status"}]
        if input_type == self.INPUT_READ_DATA and self.calibration_requested:
            calibration = self.parse_calibration_packet(pkt)
            if calibration is not None:
                return [{"type": "calibrated", "calibration": calibration}]
        if input_type == self.EXTENSION_8BYTES and len(pkt) >= 12:
            return [{"type": "mass", "mass": self.get_mass(pkt[4:12])}]
        return []


class UdpPublisher:
    def __init__(self, target_ip, target_port):
        self.target = (target_ip, target_port)
        self.seq = 0
        self.udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)

    def format_packet(self, mass):
        self.seq += 1
        return json.dumps({"seq": self.seq, "t": time.time(), **mass}, allow_nan=False)

    def publish(self, mass):
        self.udp.sendto(self.format_packet(mass).encode("utf-8"), self.target)

    def close(self):
        self.udp.close()


class BluetoothBackend(ABC):
    @abstractmethod
    def discover(self): ...
    @abstractmethod
    def connect(self, mac): ...
    @abstractmethod
    def send_control(self, data): ...
    @abstractmethod
    def recv_data(self): ...
    @abstractmethod
    def close(self): ...


class LinuxBlueZBackend(BluetoothBackend):
    def __init__(self, timeout=8):
        self.timeout = timeout
        self.control = None
        self.data = None

    def discover(self):
        print(f"Scanning for '{WiiboardProtocol.BLUETOOTH_NAME}' for {self.timeout}s — press SYNC now...")
        try:
            subprocess.run(
                ["bluetoothctl", "--timeout", str(self.timeout), "scan", "on"],
                capture_output=True, text=True, check=False,
            )
            result = subprocess.run(
                ["bluetoothctl", "devices"], capture_output=True, text=True, check=False
            )
        except FileNotFoundError:
            print("bluetoothctl not found. Install bluez-utils or pass --mac directly.")
            return None
        for line in result.stdout.splitlines():
            if WiiboardProtocol.BLUETOOTH_NAME in line:
                parts = line.split()
                if len(parts) >= 2 and re.fullmatch(r"(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}", parts[1]):
                    return parts[1]
        return None

    def connect(self, mac):
        self.control = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP)
        self.data = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP)
        try:
            self.control.connect((mac, WiiboardProtocol.PSM_CONTROL))
            self.data.connect((mac, WiiboardProtocol.PSM_DATA))
        except Exception:
            self.close()
            raise

    def send_control(self, data):
        self.control.send(b"\x52" + data)

    def recv_data(self):
        return self.data.recv(64)

    def close(self):
        for sock in (self.control, self.data):
            if sock is not None:
                try:
                    sock.close()
                except OSError:
                    pass
        self.control = self.data = None


class WiiboardBridge:
    def __init__(self, mac_address, publisher, backend, protocol=None):
        self.mac = mac_address
        self.publisher = publisher
        self.backend = backend
        self.protocol = protocol or WiiboardProtocol()

    def connect(self):
        print(f"Connecting to {self.mac} ...")
        self.backend.connect(self.mac)
        print("Connected. Requesting calibration data...")
        for command in self.protocol.init_commands():
            self.send(*command)

    def send(self, *parts):
        self.backend.send_control(b"".join(parts))

    def reporting(self):
        self.send(*self.protocol.reporting_command())

    def light(self, on):
        self.send(*self.protocol.light_command(on))

    def loop(self):
        self.connect()
        print(f"Streaming to {self.publisher.target[0]}:{self.publisher.target[1]} — step on the board.")
        while True:
            for event in self.protocol.decode_packet(self.backend.recv_data()):
                if event["type"] == "status":
                    self.reporting()
                    self.light(True)
                elif event["type"] == "calibrated":
                    print("Board calibrated.")
                elif event["type"] == "mass":
                    self.publisher.publish(event["mass"])

    def close(self):
        self.backend.close()
        self.publisher.close()


def build_backend(name):
    if name == "linux-bluez":
        return LinuxBlueZBackend()
    raise ValueError(f"Unsupported backend: {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("quest_ip", help="Quest headset IP address")
    parser.add_argument("--port", type=int, default=50123, help="Quest UDP port")
    parser.add_argument("--mac", help="Board MAC address; skips discovery")
    parser.add_argument("--backend", choices=("linux-bluez",), default="linux-bluez")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("--port must be between 1 and 65535")
    try:
        socket.inet_aton(args.quest_ip)
    except OSError:
        parser.error("quest_ip must be a valid IPv4 address")
    if args.mac and not re.fullmatch(r"(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}", args.mac):
        parser.error("--mac must be a Bluetooth MAC address (AA:BB:CC:DD:EE:FF)")

    backend = build_backend(args.backend)
    publisher = UdpPublisher(args.quest_ip, args.port)
    bridge = None
    try:
        mac = args.mac or backend.discover()
        if not mac:
            raise RuntimeError("No Balance Board found. Press SYNC under the battery cover or pass --mac.")
        bridge = WiiboardBridge(mac, publisher, backend)
        bridge.loop()
    except KeyboardInterrupt:
        print("\nStopping.")
    except PermissionError:
        print("Permission denied opening Bluetooth L2CAP sockets. Try running with the required Bluetooth privileges.", file=sys.stderr)
        return 1
    except (OSError, RuntimeError) as exc:
        print(f"Bridge error: {exc}", file=sys.stderr)
        return 1
    finally:
        backend.close()
        publisher.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
