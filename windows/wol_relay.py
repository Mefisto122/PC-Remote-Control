import argparse
import ipaddress
import json
import re
import socket
import time
from pathlib import Path


def parse_ipv4(value, name):
    try:
        return str(ipaddress.IPv4Address(value))
    except ipaddress.AddressValueError as exc:
        raise ValueError(f"{name} must be an IPv4 address") from exc


def require_tailscale_ipv4(value, name):
    address = ipaddress.IPv4Address(value)
    if address not in ipaddress.IPv4Network("100.64.0.0/10"):
        raise ValueError(f"{name} must be in the Tailscale IPv4 range 100.64.0.0/10")
    return str(address)


def parse_port(value, name):
    try:
        port = int(value)
    except (TypeError, ValueError) as exc:
        raise ValueError(f"{name} must be a number") from exc
    if not 1 <= port <= 65535:
        raise ValueError(f"{name} must be between 1 and 65535")
    return port


def parse_mac(value):
    if not re.fullmatch(r"(?:[0-9a-fA-F]{2}:){5}[0-9a-fA-F]{2}", value):
        raise ValueError("target_mac must use AA:BB:CC:DD:EE:FF format")
    return bytes.fromhex(value.replace(":", ""))


def magic_packet(mac):
    return b"\xff" * 6 + mac * 16


def read_config(path):
    with path.open(encoding="utf-8") as file:
        config = json.load(file)
    if not isinstance(config, dict):
        raise ValueError("configuration must be a JSON object")
    listen_ip = require_tailscale_ipv4(config["listen_ip"], "listen_ip")
    allowed_source = require_tailscale_ipv4(config["allowed_source_ip"], "allowed_source_ip")
    target_mac = parse_mac(config["target_mac"])
    broadcast_ip = parse_ipv4(config["broadcast_ip"], "broadcast_ip")
    if not ipaddress.IPv4Address(broadcast_ip).is_private:
        raise ValueError("broadcast_ip must be a private home-network IPv4 address")
    listen_port = parse_port(config.get("listen_port", 4009), "listen_port")
    wake_port = parse_port(config.get("wake_port", 9), "wake_port")
    if listen_ip == allowed_source:
        raise ValueError("allowed_source_ip must be the Android device's Tailscale IPv4")
    return listen_ip, allowed_source, target_mac, broadcast_ip, listen_port, wake_port


def main():
    parser = argparse.ArgumentParser(description="Tailscale-only, single-target Wake-on-LAN relay")
    parser.add_argument(
        "--config",
        type=Path,
        default=Path(__file__).with_name("wol_relay_config.json"),
        help="path to the local relay configuration file",
    )
    args = parser.parse_args()

    try:
        listen_ip, allowed_source, target_mac, broadcast_ip, listen_port, wake_port = read_config(args.config)
    except (OSError, KeyError, ValueError, json.JSONDecodeError) as exc:
        parser.error(f"invalid relay configuration: {exc}")

    expected_packet = magic_packet(target_mac)
    listener = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sender = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sender.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    try:
        listener.bind((listen_ip, listen_port))
        print(f"WoL relay listening on {listen_ip}:{listen_port}/UDP")
        print(f"Allowed Android Tailscale IP: {allowed_source}")
        print("Only the configured MAC's Magic Packet will be forwarded. Press Ctrl+C to stop.")
        last_forward = None
        while True:
            data, (source_ip, _) = listener.recvfrom(2048)
            if source_ip != allowed_source:
                print(f"Ignored packet from unapproved Tailscale IP {source_ip}")
                continue
            if data != expected_packet:
                print("Ignored packet that does not match the configured Magic Packet")
                continue
            now = time.monotonic()
            if last_forward is not None and now - last_forward < 5:
                print("Ignored repeated Wake-on-LAN request (rate limit)")
                continue
            sender.sendto(data, (broadcast_ip, wake_port))
            listener.sendto(b"PCREMOTE_WOL_OK", (source_ip, _))
            last_forward = now
            print(f"Forwarded Magic Packet for {target_mac.hex(':').upper()} to {broadcast_ip}:{wake_port}")
    except OSError as exc:
        raise SystemExit(f"Relay network error: {exc}") from exc
    finally:
        listener.close()
        sender.close()


if __name__ == "__main__":
    main()
