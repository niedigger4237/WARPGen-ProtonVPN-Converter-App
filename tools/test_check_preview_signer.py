import unittest

from check_preview_signer import signer_digest


class SignerTest(unittest.TestCase):
    cert = "Signer #1 certificate SHA-256 digest: " + "ab" * 32
    key = "Signer #1 public key SHA-256 digest: " + "de" * 32

    def test_multiple_schemes_must_agree(self):
        self.assertEqual(signer_digest(self.cert), "ab" * 32)
        output = "v2 " + self.cert + "\nv3 " + self.cert + "\n" + self.key
        self.assertEqual(signer_digest(output), "ab" * 32)

    def test_reject_missing_malformed_and_multiple_signers(self):
        for text in ("", self.key, self.cert[:-1], self.cert + "\n" + self.cert.replace("ab", "fe")):
            with self.assertRaises(ValueError):
                signer_digest(text)
