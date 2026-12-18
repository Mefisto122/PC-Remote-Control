import asyncio
import struct
import unittest

from relay import (
    Hello,
    MAX_FRAME_BYTES,
    OpaqueRelay,
    Peer,
    RelayProtocolError,
    encode_frame,
    parse_hello,
)


class RelayValidationTests(unittest.TestCase):
    def test_hello_and_frame_validation(self):
        self.assertEqual(parse_hello(b'{"session_id":"abc-1","role":"phone"}'), Hello("abc-1", "phone"))
        with self.assertRaises(RelayProtocolError):
            parse_hello(b'{"session_id":"abc-1","role":"unknown"}')
        with self.assertRaises(RelayProtocolError):
            parse_hello(b'{"session_id":"abc-1","role":"phone","extra":1}')
        encoded = encode_frame(b"ciphertext")
        self.assertEqual(struct.unpack("!I", encoded[:4])[0], len(b"ciphertext"))
        with self.assertRaises(RelayProtocolError):
            encode_frame(b"x" * (MAX_FRAME_BYTES + 1))


class RelaySessionTests(unittest.IsolatedAsyncioTestCase):
    async def test_only_one_peer_per_role_and_two_total(self):
        relay = OpaqueRelay()
        phone = Peer(None, None, Hello("s", "phone"))
        agent = Peer(None, None, Hello("s", "agent"))
        duplicate = Peer(None, None, Hello("s", "phone"))
        self.assertIsNone(await relay.attach(phone))
        self.assertIs(await relay.attach(agent), phone)
        with self.assertRaises(RelayProtocolError):
            await relay.attach(duplicate)
        await relay.detach(phone)
        await relay.detach(agent)


if __name__ == "__main__":
    unittest.main()
