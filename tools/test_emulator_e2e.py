import pathlib
import unittest


class EmulatorE2EHarnessTest(unittest.TestCase):
    def setUp(self) -> None:
        self.script = (pathlib.Path(__file__).resolve().parent / "emulator_e2e.ps1").read_text(encoding="utf-8")

    def test_targets_beta_dev_only_and_never_stable_package(self) -> None:
        self.assertIn('$PackageId = "app.distortion.music.beta.dev"', self.script)
        self.assertNotIn('"app.distortion.music"', self.script)

    def test_rejects_non_emulator_serials_by_default(self) -> None:
        self.assertIn('if ($Serial -notmatch "^emulator-\\d+$")', self.script)
        self.assertIn("Refusing to target non-emulator serial", self.script)

    def test_supports_network_throttling_and_audio_seeding(self) -> None:
        self.assertIn("emu network speed", self.script)
        self.assertIn("emu network delay", self.script)
        self.assertIn("Seed-TestAudio", self.script)
        self.assertIn("Write-ToneWav $local $t.freq 35.0", self.script)
        self.assertIn("content call --uri content://media --method scan_volume --arg external_primary", self.script)
        self.assertIn("AndroidRuntime:E FATAL:E", self.script)


if __name__ == "__main__":
    unittest.main()
