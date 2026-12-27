package app.typix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpTest {
    @Test fun codeFirst() = assertEquals("123456", Otp.parse("123456 is your verification code. Don't share it."))
    @Test fun otpWord() = assertEquals("4829", Otp.parse("Your OTP is 4829. Valid for 5 minutes."))
    @Test fun googleStyle() = assertEquals("482913", Otp.parse("G-482913 is your Google verification code."))
    @Test fun splitCode() = assertEquals("123456", Otp.parse("Use 123-456 as your Typix code"))
    @Test fun nearestToKeyword() = assertEquals("482913", Otp.parse("Your OTP is 482913. Amount Rs 5000 will be charged."))
    @Test fun amountIsNotACode() = assertNull(Otp.parse("Your balance is Rs 1234.50"))
    @Test fun noKeyword() = assertNull(Otp.parse("See you at 2026 near the hall"))
    @Test fun codeBoxes() {
        assertTrue(Otp.looksLikeCodeField("Enter OTP"))
        assertTrue(Otp.looksLikeCodeField("Passcode"))
        assertTrue(Otp.looksLikeCodeField("Verification code"))
        assertFalse(Otp.looksLikeCodeField("Promo code"))
        assertFalse(Otp.looksLikeCodeField("Postal code"))
        assertFalse(Otp.looksLikeCodeField("Search"))
    }
    @Test fun copiedDigits() = assertEquals("482913", Otp.fromCopy(" 482913 "))
    @Test fun copiedMessage() = assertEquals("4829", Otp.fromCopy("Your OTP is 4829. Valid for 5 minutes."))
    @Test fun copiedOther() { assertNull(Otp.fromCopy("hello there")); assertNull(Otp.fromCopy("12")) }
}
