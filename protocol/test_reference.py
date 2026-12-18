import base64
import unittest

from reference import (
    Envelope,
    MessageType,
    PairingState,
    PairingStateMachine,
    ProtocolError,
    SequenceWindow,
)


class EnvelopeTests(unittest.TestCase):
    def test_round_trip_is_canonical(self):
        envelope = Envelope(1, "session-1", 0, MessageType.HELLO, b"hello", b"x" * 16)
        raw = envelope.to_bytes()
        self.assertEqual(raw, Envelope.from_bytes(raw).to_bytes())

    def test_rejects_unknown_fields(self):
        envelope = {
            "version": 1,
            "session_id": "session-1",
            "sequence": 0,
            "type": "HELLO",
            "ciphertext": base64.b64encode(b"hello").decode(),
            "tag": base64.b64encode(b"x" * 16).decode(),
            "extra": True,
        }
        with self.assertRaises(ProtocolError):
            Envelope.from_bytes(__import__("json").dumps(envelope).encode())

    def test_rejects_bad_tag_length(self):
        envelope = Envelope(1, "session-1", 0, MessageType.HELLO, b"hello", b"x" * 15)
        with self.assertRaises(ProtocolError):
            envelope.to_bytes()


class SequenceTests(unittest.TestCase):
    def test_requires_contiguous_sequences(self):
        window = SequenceWindow()
        window.accept(0)
        with self.assertRaises(ProtocolError):
            window.accept(0)
        with self.assertRaises(ProtocolError):
            window.accept(2)
        window.accept(1)
        self.assertEqual(window.next_sequence, 2)


class PairingTests(unittest.TestCase):
    def test_approval_and_revoke_flow(self):
        machine = PairingStateMachine()
        self.assertEqual(machine.state, PairingState.UNPAIRED)
        machine.request_pairing()
        machine.approve_pairing()
        machine.open_session()
        machine.close_session()
        machine.revoke()
        self.assertEqual(machine.state, PairingState.REVOKED)

    def test_session_requires_pairing(self):
        machine = PairingStateMachine()
        with self.assertRaises(ProtocolError):
            machine.open_session()


if __name__ == "__main__":
    unittest.main()
