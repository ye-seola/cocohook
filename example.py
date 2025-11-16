# pymongo

import base64
from dataclasses import dataclass
import json
import socket
import struct

import bson
import time
import threading


class MsgIdGenerator:
    _lock = threading.Lock()

    # DEVICE_UUID.hashCode() % 100
    DEVICE_HASH = 42

    last_id: int = 0
    last_generated_base: int = 0

    last_timestamp = int(time.time() * 1000)

    @classmethod
    def _base_id(cls, millis: int) -> int:
        return ((millis % 2147483547) // 100) * 100 + cls.DEVICE_HASH

    @classmethod
    def generate_id(cls) -> int:
        with cls._lock:
            timestamp = int(time.time() * 1000)
            if timestamp > cls.last_timestamp:
                cls.last_timestamp = timestamp
            else:
                cls.last_timestamp += 1

            base = cls._base_id(cls.last_timestamp)

            if base > cls.last_id or base < cls.last_generated_base:
                new_id = base
            else:
                new_id = cls.last_id + 100
                if new_id > 2147483647:
                    new_id = cls._base_id(new_id)

            cls.last_id = new_id
            cls.last_generated_base = base

            return new_id


@dataclass
class LocoPacket:
    packet_id: int
    status_code: int
    packet_name: str
    body_type: int
    body_size: int
    body: dict

    @classmethod
    def from_bytes(cls, data: bytes):
        (
            packet_id,
            status_code,
            packet_name,
            body_type,
            body_size,
        ) = struct.unpack("<IH11sBI", data[:22])

        assert body_size == len(data[22:])

        return cls(
            packet_id,
            status_code,
            packet_name.rstrip(b"\x00").decode(),
            body_type,
            body_size,
            bson.BSON(data[22:]).decode(),
        )

    def to_bytes(self):
        body = bson.BSON().encode(self.body)

        return (
            struct.pack(
                "<IH11sBI",
                self.packet_id,
                self.status_code,
                self.packet_name.encode().rstrip(b"\x00"),
                self.body_type,
                len(body),
            )
            + body
        )


def recv_line(sock: socket.socket):
    data_buffer = ""
    while True:
        try:
            chunk = sock.recv(1024).decode()
            if not chunk:
                return None
            data_buffer += chunk
            while "\n" in data_buffer:
                line, data_buffer = data_buffer.split("\n", 1)
                yield line
        except socket.error as e:
            print(f"Error receiving data: {e}")
            return None


s = socket.socket()
s.connect(("10.106.7.205", 9920))

print("CONNECTED")


def send_loco(method: str, body: dict):
    s.send(
        base64.b64encode(
            LocoPacket(
                packet_id=0,
                status_code=0,
                packet_name=method,
                body_type=0,
                body_size=0,
                body=body,
            ).to_bytes()
        )
        + b"\n"
    )


for line in recv_line(s):
    if line == "PING":
        continue

    dir, b64 = line.split(":", 1)
    pkt = LocoPacket.from_bytes(base64.b64decode(b64))

    print(dir, pkt)

    if dir == "RECV":
        if pkt.packet_name == "MSG":
            if "chatLog" not in pkt.body:
                continue

            message: str = pkt.body["chatLog"]["message"] or ""
            authorId = pkt.body["chatLog"]["authorId"]
            chatId = pkt.body["chatId"]

            if message == "!hello":
                send_loco(
                    "WRITE",
                    {
                        "chatId": bson.Int64(chatId),
                        "msgId": bson.Int64(MsgIdGenerator.generate_id()),
                        "msg": "hello @placeholder",
                        "type": 1,
                        "noSeen": False,
                        "extra": json.dumps(
                            {
                                "mentions": [
                                    {
                                        "user_id": bson.Int64(authorId),
                                        "at": [1],
                                        "len": 11,
                                    }
                                ]
                            },
                            ensure_ascii=False,
                            separators=(",", ":"),
                        ),
                        "scope": 1,
                    },
                )

