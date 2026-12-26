// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SigningFamilyTest {
    @Test fun classifiesPublishedDigests() {
        assertEquals(SigningFamily.FDROID, SigningFamily.classify(listOf("228FB2CFE90831C1499EC3CCAF61E96E8E1CE70766B9474672CE427334D41C42")))
        assertEquals(SigningFamily.GITHUB, SigningFamily.classify(listOf("B6DA01480EEFD5FBF2CD3771B8D1021EC791304BDD6C4BF41D3FAABAD48EE5E1")))
        assertEquals(SigningFamily.GOOGLE_PLAY, SigningFamily.classify(listOf("738F0A30A04D3C8A1BE304AF18D0779BCF3EA88FB60808F657A3521861C2EBF9")))
        assertEquals(SigningFamily.TERMUX_DEVS, SigningFamily.classify(listOf("F7A038EB551F1BE8FDF388686B784ABAB4552A5D82DF423E3D8F1B5CBE1C69AE")))
    }

    @Test fun acceptsKeytoolFormatAndLowercase() {
        // As `keytool -list -v` prints it for termux-app's testkey_untrusted.jks.
        val keytool = "B6:DA:01:48:0E:EF:D5:FB:F2:CD:37:71:B8:D1:02:1E:C7:91:30:4B:DD:6C:4B:F4:1D:3F:AA:BA:D4:8E:E5:E1"
        assertEquals(SigningFamily.GITHUB, SigningFamily.classify(listOf(keytool)))
        assertEquals(SigningFamily.FDROID, SigningFamily.classify(listOf("228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42")))
    }

    @Test fun unknownAndRotationHistory() {
        assertEquals(SigningFamily.UNKNOWN, SigningFamily.classify(emptyList()))
        assertEquals(SigningFamily.UNKNOWN, SigningFamily.classify(listOf("00".repeat(32))))
        // A rotated signer history containing a known cert still classifies.
        assertEquals(SigningFamily.FDROID, SigningFamily.classify(listOf("11".repeat(32), "228FB2CFE90831C1499EC3CCAF61E96E8E1CE70766B9474672CE427334D41C42")))
    }

    @Test fun playIsNotRecommended() {
        assertFalse(SigningFamily.GOOGLE_PLAY.recommended)
        assertFalse(SigningFamily.UNKNOWN.recommended)
        assertTrue(SigningFamily.FDROID.recommended)
        assertTrue(SigningFamily.GITHUB.recommended)
    }

    @Test fun versionGate() {
        assertTrue(TermuxVersion.atLeast("0.118.0", 118))
        assertTrue(TermuxVersion.atLeast("0.118.3", 1022))
        assertTrue(TermuxVersion.atLeast("0.119.0-beta.3", 1020))
        assertTrue(TermuxVersion.atLeast("1.0", 0))
        assertFalse(TermuxVersion.atLeast("0.117.0", 117))
        assertFalse(TermuxVersion.atLeast("0.101", 101))
        // Play builds are named by date: fall back to the version code.
        assertFalse(TermuxVersion.atLeast("googleplay.2020.01.15", 100))
        assertTrue(TermuxVersion.atLeast("googleplay.2024.01.10", 1002))
        assertFalse(TermuxVersion.atLeast(null, 0))
    }
}
