package com.omnifiles.feature.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.LocalDate

class SecurityEnginesTest {

    // ------------------------------------------------------------ risk engine

    private fun app(
        perms: Set<String> = emptySet(), installer: String? = "com.android.vending", target: Int = 34,
        a11y: Boolean = false, admin: Boolean = false, listener: Boolean = false, debug: Boolean = false, apk: Boolean = false,
    ) = AppFacts("com.x", "X", perms.map { "android.permission.$it" }.toSet(), installer, target, debug, a11y, admin, listener, apk)

    @Test fun plainStoreAppIsLowRisk() {
        val a = RiskEngine.assess(app(perms = setOf("INTERNET", "CAMERA")))
        assertEquals(Level.LOW, a.level); assertTrue(a.findings.isEmpty())
    }

    @Test fun bankingTrojanPatternIsHighAndExplained() {
        val a = RiskEngine.assess(app(perms = setOf("READ_SMS", "INTERNET", "SYSTEM_ALERT_WINDOW"), installer = null, a11y = true))
        assertEquals(Level.HIGH, a.level)
        assertTrue(a.findings.any { it.text.contains("banking-trojan") })
        assertEquals("score is the sum of the listed reasons (capped)", minOf(100, a.findings.sumOf { it.points }), a.score)
    }

    @Test fun mediumRisk_andSideloadingAloneIsNotAlarming() {
        assertEquals(Level.LOW, RiskEngine.assess(app(installer = null)).level)
        assertEquals(Level.MEDIUM, RiskEngine.assess(app(installer = null, perms = setOf("READ_SMS", "SYSTEM_ALERT_WINDOW"), listener = true)).level)
    }

    @Test fun apkFilesAreNotCalledSideloaded() {
        assertTrue(RiskEngine.assess(app(installer = null, apk = true)).findings.none { it.text.contains("outside a known app store") })
    }

    // ------------------------------------------------------------ disguised files

    private fun bytes(vararg v: Int) = ByteArray(16).also { b -> v.forEachIndexed { i, x -> b[i] = x.toByte() } }

    @Test fun sniff_recognisesCommonSignatures() {
        assertEquals(Signature.ZIP, DisguiseDetector.sniff(bytes(0x50, 0x4B, 3, 4)))
        assertEquals(Signature.ELF, DisguiseDetector.sniff(bytes(0x7F, 0x45, 0x4C, 0x46)))
        assertEquals(Signature.DEX, DisguiseDetector.sniff(bytes(0x64, 0x65, 0x78, 0x0A)))
        assertEquals(Signature.JPEG, DisguiseDetector.sniff(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals(Signature.UNKNOWN, DisguiseDetector.sniff(bytes(1, 2, 3, 4)))
    }

    @Test fun disguise_programsPretendingToBePhotosAreFlagged() {
        assertEquals(Level.HIGH, DisguiseDetector.evaluate("holiday.jpg", bytes(0x7F, 0x45, 0x4C, 0x46))!!.first)
        assertEquals(Level.HIGH, DisguiseDetector.evaluate("invoice.pdf.apk", bytes(1, 2, 3, 4))!!.first)
        assertEquals(Level.MEDIUM, DisguiseDetector.evaluate("clip.mp4", bytes(0x50, 0x4B, 3, 4))!!.first)
        assertEquals(Level.MEDIUM, DisguiseDetector.evaluate("setup.exe", bytes(0x4D, 0x5A))!!.first)
    }

    @Test fun disguise_honestFilesAreLeftAlone() {
        assertNull(DisguiseDetector.evaluate("photo.jpg", bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertNull(DisguiseDetector.evaluate("report.docx", bytes(0x50, 0x4B, 3, 4))) // docx is a zip by design
        assertNull(DisguiseDetector.evaluate("notes.txt", bytes(0x68, 0x69)))
        assertFalse(DisguiseDetector.needsLook("archive.zip"))
    }

    // ------------------------------------------------------------ checksums

    @Test fun checksums_matchKnownVectors() = runBlocking<Unit> {
        val r = Checksums.compute(ByteArrayInputStream("abc".toByteArray()))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", r["MD5"])
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", r["SHA-1"])
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", r["SHA-256"])
        assertTrue(r.getValue("SHA-512").startsWith("ddaf35a193617aba"))
    }

    @Test fun checksums_compareIgnoresCaseSpacesAndColons() {
        val h = "BA7816BF 8F01CFEA:414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"
        assertTrue(Checksums.matches(h, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
        assertFalse(Checksums.matches("", ""))
        assertEquals("SHA-256", Checksums.identify(h))
    }

    // ------------------------------------------------------------ reputation answers

    @Test fun virusTotal_answersAreInterpreted() {
        fun body(m: Int, s: Int, u: Int, h: Int) =
            """{"data":{"attributes":{"last_analysis_stats":{"malicious":$m,"suspicious":$s,"undetected":$u,"harmless":$h}}}}"""
        assertTrue(ReputationParsers.virusTotal(200, body(40, 0, 20, 0)) is Reputation.Malicious)
        assertTrue(ReputationParsers.virusTotal(200, body(1, 0, 60, 10)) is Reputation.Suspicious)
        assertTrue(ReputationParsers.virusTotal(200, body(0, 0, 60, 10)) is Reputation.Clean)
        assertTrue(ReputationParsers.virusTotal(404, "") is Reputation.Unknown)
        assertTrue(ReputationParsers.virusTotal(429, "") is Reputation.Failed)
        assertTrue(ReputationParsers.virusTotal(200, "not json") is Reputation.Failed)
    }

    @Test fun malwareBazaar_answersAreInterpreted() {
        val hit = ReputationParsers.malwareBazaar("""{"query_status":"ok","data":[{"signature":"Hydra"}]}""")
        assertTrue(hit is Reputation.Malicious && hit.detail.contains("Hydra"))
        assertTrue(ReputationParsers.malwareBazaar("""{"query_status":"hash_not_found"}""") is Reputation.Unknown)
        assertTrue(ReputationParsers.malwareBazaar("""{"query_status":"no_api_key"}""") is Reputation.Failed)
    }

    // ------------------------------------------------------------ device audit

    private fun facts(patch: LocalDate? = LocalDate.of(2026, 10, 5), lock: Boolean = true, sdk: Int = 35,
                      adb: Boolean = false, a11y: List<String> = emptyList()) =
        AuditFacts(lock, patch, sdk, "16", adb, false, true, emptyList(), a11y, emptyList(), emptyList(), LocalDate.of(2026, 11, 14))

    @Test fun audit_healthyDeviceScoresFull() {
        val checks = DeviceAudit.evaluate(facts())
        assertTrue(checks.all { it.status == Status.OK })
        assertEquals(100, DeviceAudit.score(checks))
    }

    @Test fun audit_flagsRealProblemsWithAFixLink() {
        val checks = DeviceAudit.evaluate(facts(patch = LocalDate.of(2025, 1, 1), lock = false, sdk = 31, adb = true, a11y = listOf("Foo")))
        fun status(id: String) = checks.first { it.id == id }.status
        assertEquals(Status.BAD, status("lock")); assertEquals(Status.BAD, status("patch")); assertEquals(Status.BAD, status("android"))
        assertEquals(Status.WARN, status("adb")); assertEquals(Status.WARN, status("a11y"))
        assertNotNull(checks.first { it.id == "lock" }.settingsAction)
        assertTrue(DeviceAudit.score(checks) < 60)
    }
}
