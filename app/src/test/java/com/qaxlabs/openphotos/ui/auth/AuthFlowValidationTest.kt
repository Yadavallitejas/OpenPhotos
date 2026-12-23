package com.qaxlabs.openphotos.ui.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AuthFlowValidationTest {

    @Test
    fun countryDirectory_containsMajorAndAllCountries() {
        val all = CountryCodeDirectory.allCountries
        assertTrue("Expected >200 countries, got ${all.size}", all.size >= 220)
        assertEquals("+91", all.first { it.isoCode == "IN" }.dialCode)
        assertEquals("+1", all.first { it.isoCode == "US" }.dialCode)
        assertEquals("+44", all.first { it.isoCode == "GB" }.dialCode)
        assertTrue(CountryCodeDirectory.defaultCountry(Locale("en", "IN")).isoCode == "IN")
    }

    @Test
    fun formatPhoneToE164_handlesLocalTrunkZeroAndFullPlusInput() {
        val india = CountryCodeDirectory.allCountries.first { it.isoCode == "IN" }
        assertEquals("+919876543210", CountryCodeDirectory.formatPhoneToE164(india, "98765 43210"))
        assertEquals("+919876543210", CountryCodeDirectory.formatPhoneToE164(india, "09876543210"))
        assertEquals("+447911123456", CountryCodeDirectory.formatPhoneToE164(india, "+44 7911 123456"))
    }

    @Test
    fun apiCredentialsValidation_enforces32HexApiHashAndPositiveId() {
        assertTrue(AuthViewModel.isValidApiId("1234567"))
        assertFalse(AuthViewModel.isValidApiId("0"))
        assertFalse(AuthViewModel.isValidApiId("abc"))

        assertTrue(AuthViewModel.isValidApiHash("0123456789abcdef0123456789ABCDEF"))
        assertFalse(AuthViewModel.isValidApiHash("short"))
        assertFalse(AuthViewModel.isValidApiHash("0123456789abcdef0123456789abcdeg")) // non-hex 'g'
    }

    @Test
    fun otpValidation_acceptsFiveToEightDigits() {
        assertTrue(AuthViewModel.isValidOtpCode("12345"))
        assertTrue(AuthViewModel.isValidOtpCode("123456"))
        assertTrue(AuthViewModel.isValidOtpCode("12345678"))
        assertFalse(AuthViewModel.isValidOtpCode("1234"))
        assertFalse(AuthViewModel.isValidOtpCode("123456789"))
        assertFalse(AuthViewModel.isValidOtpCode("12a456"))
    }
}
