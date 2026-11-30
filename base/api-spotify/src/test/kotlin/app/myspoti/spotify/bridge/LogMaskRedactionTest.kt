package app.myspoti.spotify.bridge

import app.myspoti.spotify.report.DiagnosticDigest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class LogMaskRedactionTest {
    @Test fun redactsInviteTokensAndSignaturesInQueryStrings() {
        val sample = "GET https://open.spotify.com/playlist/123?pt=secret_invite_tok&hmac=abc123&sig=xyz789&code=oauth_code"
        val masked = LogMask.redact(sample)
        assertFalse(masked.contains("secret_invite_tok"))
        assertFalse(masked.contains("abc123"))
        assertFalse(masked.contains("xyz789"))
        assertFalse(masked.contains("oauth_code"))
    }

    @Test fun diagnosticDigestMasksCookiesOtpAndInviteTokens() {
        val sample = """{"sp_dc":"cookie_val","otp":"123456","password":"pw1"} https://open.spotify.com/playlist/123?pt=inv_tok&code=oauth_c"""
        val masked = DiagnosticDigest.mask(sample)
        assertFalse(masked.contains("cookie_val"))
        assertFalse(masked.contains("123456"))
        assertFalse(masked.contains("pw1"))
        assertFalse(masked.contains("inv_tok"))
        assertFalse(masked.contains("oauth_c"))
    }
}
