"""deploy/binpatch/si_wireless_patcher.py: the P4212 prepare() signature and its wider scan.

The checked-in US smartphone_integrator is rewritten in memory into the P4212 shape (r5 and r6
swapped in prepare(), the handler_event call at +0x324); no other firmware is needed.
SI_STOCK_IMAGES="name=path:..." adds real stock images, which must resolve as they are.
"""
import os
import struct
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "deploy" / "binpatch"))
import si_wireless_patcher as patcher  # noqa: E402

US = ROOT / "deploy/experimental/usb_replug_recovery/bundle_mu1316_p5087/stock/smartphone_integrator"
NOP = 0xE1A00000
FAR = 0x324


def word(raw, at):
    return struct.unpack_from("<I", raw, at)[0]


class PrepareScan(unittest.TestCase):
    def setUp(self):
        self.stock = US.read_bytes()
        self.info, err = patcher.resolve_si(self.stock)
        self.assertIsNone(err)
        self.rx = self.info["rx"]
        self.prep = self.info["hooks"][0][1]
        self.fo = self.prep - self.rx[2] + self.rx[1]

    def move_handler_event(self, raw):
        """Drop prepare()'s handler_event calls inside 0x240 and put one at +0x324."""
        target = self.info["addrs"]["handler_event"]
        moved = 0
        for k in range(8, 0x240, 4):
            w = word(raw, self.fo + k)
            if w >> 24 == 0xEB and patcher.decode_bl(self.prep + k, w) == target:
                struct.pack_into("<I", raw, self.fo + k, NOP)
                moved += 1
        self.assertGreater(moved, 0)
        struct.pack_into("<I", raw, self.fo + FAR, patcher.enc_b(self.prep + FAR, target) | 0x01000000)

    def swap_registers(self, raw):
        """The P4212 prologue, and r6 as the saved handler in the calls that follow."""
        sig = bytes.fromhex(patcher.SI_SIGS_ALT["prepare"])
        for i in range(0, len(sig), 4):
            value, mask = patcher.mask_arm_word(word(sig, i))
            old = word(raw, self.fo + i)
            struct.pack_into("<I", raw, self.fo + i, value | (old & ~mask & 0xFFFFFFFF))
        for k in range(len(sig), 0x240, 4):
            if word(raw, self.fo + k) == 0xE1A00005:
                struct.pack_into("<I", raw, self.fo + k, 0xE1A00006)

    def test_alternate_signature_with_a_far_call(self):
        raw = bytearray(self.stock)
        self.swap_registers(raw)
        self.move_handler_event(raw)
        info, err = patcher.resolve_si(bytes(raw))
        self.assertIsNone(err)
        self.assertEqual(info["addrs"], self.info["addrs"])

    def test_normal_signature_keeps_the_short_window(self):
        raw = bytearray(self.stock)
        self.move_handler_event(raw)
        info, err = patcher.resolve_si(bytes(raw))
        self.assertIsNone(info)
        self.assertEqual(err, "prepare/cleanup do not both call handler_event")

    def test_unknown_prologue_is_refused(self):
        raw = bytearray(self.stock)
        struct.pack_into("<I", raw, self.fo + 8, 0xE1A07000)
        info, err = patcher.resolve_si(bytes(raw))
        self.assertIsNone(info)
        self.assertEqual(err, "sig prepare not found")

    def test_real_images(self):
        for item in filter(None, os.environ.get("SI_STOCK_IMAGES", "").split(":")):
            name, path = item.split("=", 1)
            with self.subTest(name):
                self.assertIsNone(patcher.resolve_si(Path(path).read_bytes())[1])


if __name__ == "__main__":
    unittest.main()
