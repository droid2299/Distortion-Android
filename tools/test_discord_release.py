import unittest

import discord_release


class DiscordReleaseTest(unittest.TestCase):
    def test_release_api_path_encodes_tag(self):
        self.assertEqual(discord_release.release_api_path(None), "releases/latest")
        self.assertEqual(
            discord_release.release_api_path("v1.0.0-beta.1+foo/bar"),
            "releases/tags/v1.0.0-beta.1%2Bfoo%2Fbar",
        )

    def test_validate_webhook_url_requires_https(self):
        url = "https://discord.com/api/webhooks/123/abc"
        self.assertEqual(discord_release.validate_webhook_url(url), url)
        for bad in ("http://discord.com/api/webhooks/123/abc", "file:///etc/passwd", "not-a-url", "https://"):
            with self.assertRaises(ValueError):
                discord_release.validate_webhook_url(bad)

    def test_shorten_handles_single_long_line_within_discord_limit(self):
        single_line = "x" * 5000
        url = "https://github.com/droid2299/Distortion-Android/releases/tag/v1.0.0"
        out = discord_release.shorten(single_line, url)
        self.assertLessEqual(len(out), discord_release.DISCORD_DESCRIPTION_LIMIT)
        self.assertIn(url, out)

    def test_payload_uses_distortion_branding_and_default_repo(self):
        release = {
            "tag_name": "v1.2.0",
            "html_url": "https://github.com/droid2299/Distortion-Android/releases/tag/v1.2.0",
            "body": "### Highlights\n- Faster playback\n\n## What's Changed\n* PR #1",
            "published_at": "2026-11-29T00:00:00Z",
            "assets": [
                {
                    "name": "Distortion-1.2.0-ARMv8.apk",
                    "browser_download_url": "https://example.invalid/Distortion-1.2.0-ARMv8.apk",
                    "size": 10 * 1_048_576,
                }
            ],
        }
        data = discord_release.payload(release, repo="droid2299/Distortion-Android")
        self.assertEqual(data["username"], "Distortion")
        self.assertEqual(data["content"], "**Distortion 1.2.0** is out.")
        self.assertEqual(data["embeds"][0]["title"], "Distortion 1.2.0")
        self.assertEqual(data["embeds"][0]["description"], "### Highlights\n- Faster playback")
        self.assertEqual(data["embeds"][0]["footer"]["text"], "droid2299/Distortion-Android")


if __name__ == "__main__":
    unittest.main()
