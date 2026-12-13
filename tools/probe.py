"""Minimal headless Minecraft client used to verify proxy behaviour (login -> config -> play).

Usage: python probe.py <name> [host] [port] [seconds] [--open-hub <uuid>]
Prints every clientbound packet id/length with timestamps so routing decisions can be observed.
"""
import hashlib
import json
import socket
import struct
import sys
import threading
import time
import urllib.request
import zlib


def varint(n):
    out = b""
    while True:
        b = n & 0x7F
        n >>= 7
        out += bytes([b | (0x80 if n else 0)])
        if not n:
            return out


def mcstr(x):
    b = x.encode()
    return varint(len(b)) + b


def read_varint_sock(s):
    n = 0
    sh = 0
    while True:
        c = s.recv(1)
        if not c:
            raise EOFError
        b = c[0]
        n |= (b & 0x7F) << sh
        sh += 7
        if not b & 0x80:
            return n


def read_exact(s, n):
    buf = b""
    while len(buf) < n:
        c = s.recv(n - len(buf))
        if not c:
            raise EOFError
        buf += c
    return buf


def read_varint_buf(d, i):
    n = 0
    sh = 0
    while True:
        b = d[i]
        i += 1
        n |= (b & 0x7F) << sh
        sh += 7
        if not b & 0x80:
            return n, i


def send_packet(s, pid, payload, threshold):
    data = varint(pid) + payload
    if threshold:
        data = varint(0) + data
    s.sendall(varint(len(data)) + data)


def main():
    name = sys.argv[1] if len(sys.argv) > 1 else "ProbeBot"
    host = sys.argv[2] if len(sys.argv) > 2 else "127.0.0.1"
    port = int(sys.argv[3]) if len(sys.argv) > 3 else 25565
    seconds = float(sys.argv[4]) if len(sys.argv) > 4 else 20.0
    api_key = None
    hub_uuid = None
    for i, a in enumerate(sys.argv):
        if a == "--open-hub":
            hub_uuid = sys.argv[i + 1]
        if a == "--apikey":
            api_key = sys.argv[i + 1]

    uid = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    uid[6] = (uid[6] & 0x0F) | 0x30
    uid[8] = (uid[8] & 0x3F) | 0x80

    s = socket.create_connection((host, port), timeout=15)
    hs = varint(0) + varint(777) + mcstr(host) + struct.pack(">H", port) + varint(2)
    s.sendall(varint(len(hs)) + hs)
    login = varint(0) + mcstr(name) + bytes(uid)
    s.sendall(varint(len(login)) + login)

    state = {"name": "login", "threshold": 0, "done": False}
    packets = []
    started = time.time()

    def counter(*a):
        pass


    def enter_config():
        # 现代协议：客户端进入 configuration 阶段后先报已知数据包，服务器才会下发注册表
        try:
            info = mcstr("en_us") + bytes([8]) + varint(0) + b"\x01" + bytes([0x7F]) \
                + varint(1) + b"\x00\x01" + varint(0)                    # client_information
            send_packet(s, 0x00, info, state["threshold"])
        except Exception as e:  # noqa: BLE001
            packets.append(("ERR_CONFIG_HELLO", str(e)))

    def reader():
        while not state["done"]:
            try:
                length = read_varint_sock(s)
                raw = read_exact(s, length)
            except Exception as e:  # noqa: BLE001
                packets.append(("CLOSE", 0, round(time.time() - started, 1), str(e)))
                return
            data = raw
            if state["threshold"]:
                uncompressed, i = read_varint_buf(data, 0)
                data = zlib.decompress(data[i:]) if uncompressed else data[i:]
            pid, i = read_varint_buf(data, 0)
            t = round(time.time() - started, 1)
            packets.append((state["name"], hex(pid), len(raw), t))
            try:
                if state["name"] == "login":
                    if pid == 0x03:
                        th, _ = read_varint_buf(data, i)
                        state["threshold"] = th
                        print(f"  [login] compression threshold={th}")
                    elif pid == 0x02:  # LoginSuccess -> ack
                        send_packet(s, 0x03, b"", state["threshold"])  # login_acknowledged
                        state["name"] = "config"
                        print("  [login] success -> configuration")
                    elif pid == 0x00:
                        packets.append(("LOGIN_DISCONNECT", data[i:][:200]))
                        return
                elif state["name"] == "config":
                    if not state.get("ci"):
                        state["ci"] = True
                        enter_config()
                        # client_information: locale, view distance, chat mode, colors, skin parts,
                        # main hand, text filtering, server listings, particle status
                        info = mcstr("en_us") + bytes([8]) + varint(0) + b"\x01" + bytes([0x7F]) \
                            + varint(1) + b"\x00\x01" + varint(0)
                        send_packet(s, 0x00, info, state["threshold"])

                        def later():
                            time.sleep(2.0)
                            if state["name"] == "config":
                                try:
                                    send_packet(s, 0x03, b"", state["threshold"])
                                except Exception:  # noqa: BLE001
                                    pass
                        threading.Thread(target=later, daemon=True).start()
                    if pid == 0x03:  # finish_configuration
                        send_packet(s, 0x03, b"", state["threshold"])
                        state["name"] = "play"
                        print("  [config] finish_configuration acked -> play")
                    elif pid == 0x04:  # keepalive
                        send_packet(s, 0x04, data[i:], state["threshold"])
                    elif pid == 0x0E:  # known_packs
                        send_packet(s, 0x07, varint(0), state["threshold"])
                    elif pid == 0x02:  # disconnect
                        packets.append(("CONFIG_DISCONNECT", data[i:][:200]))
                        return
                else:
                    if pid == 0x78:  # start_configuration: proxy moves us to another backend
                        print("  [play] start_configuration -> back to configuration")
                        state["name"] = "config"
                        enter_config()
                    if pid == 0x1A or pid == 0x1B or pid == 0x1F:  # keep alive variants
                        send_packet(s, pid, data[i:], state["threshold"])
            except Exception as e:  # noqa: BLE001
                packets.append(("ERR", str(e)))

    threading.Thread(target=reader, daemon=True).start()
    time.sleep(min(6.0, seconds))

    if hub_uuid and api_key:
        print(f">> opening instance {hub_uuid}")
        url = ("http://127.0.0.1:23333/api/protected_instance/open"
               f"?apikey={api_key}&uuid={hub_uuid}&daemonId=fbb3492c9622482f8465f2a77bbaa6d5")
        try:
            urllib.request.urlopen(urllib.request.Request(url, data=b"", method="POST"), timeout=30)
        except Exception as e:  # noqa: BLE001
            print("  api error", e)

    time.sleep(max(0.0, seconds - 6.0))
    state["done"] = True
    try:
        s.close()
    except Exception:  # noqa: BLE001
        pass

    print(f"--- {len(packets)} packets ---")
    for p in packets:
        print(" ", p)


if __name__ == "__main__":
    main()
