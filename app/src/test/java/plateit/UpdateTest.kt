package plateit

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URI

class UpdateTest {
    @get:Rule val files = TemporaryFolder()
    private val arm = listOf("arm64-v8a", "armeabi-v7a")
    private val download = "https://github.com/vaakx-dev/plateit/releases/download/dev"
    private val checksum = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun releasesCompareNumericPartsAndRejectInvalidVersions() {
        val installed = updateVersion("0.9.11")!!
        assertTrue(updateVersion("v0.10.0")!!.newerThan(installed, UpdateChannel.Release))
        assertFalse(installed.newerThan(installed, UpdateChannel.Release))
        assertFalse(updateVersion("0.9.2")!!.newerThan(installed, UpdateChannel.Release))
        assertTrue(updateVersion("0.10.0")!!.newerThan(updateVersion("0.9.12-dev.202612262300")!!, UpdateChannel.Release))
        for (invalid in listOf("dev", "v0.1", "0.01.2", "0.2.1-rc", "1.2.3-dev.202602301234", "1.2.3-dev.9")) {
            assertNull(invalid, updateVersion(invalid))
        }
    }

    @Test fun devChannelAcceptsSameBaseThenOnlyLaterBuilds() {
        val stable = updateVersion("0.1.0")!!
        val early = updateVersion("0.1.0-dev.202612312359")!!
        val late = updateVersion("0.1.0-dev.202701010000")!!
        assertTrue(early.newerThan(stable, UpdateChannel.Dev))
        assertTrue(late.newerThan(early, UpdateChannel.Dev))
        assertFalse(early.newerThan(late, UpdateChannel.Dev))
        assertFalse(early.newerThan(early, UpdateChannel.Dev))
        assertFalse(late.newerThan(updateVersion("0.2.0")!!, UpdateChannel.Dev))
        assertFalse(late.newerThan(stable, UpdateChannel.Release))
    }

    @Test fun rollingDevUsesVersionLineAndStableUsesTagWithoutOfferingAndroidDowngrades() {
        val dev = "0.1.0-dev.202612262300"
        val body = """{"tag_name":"dev","body":"Version: $dev\r\nVersion code: 10\r\n\r\nBetter search"}"""
        val offer = readRelease(body, UpdateChannel.Dev, "0.1.0", 9, arm, false)
        assertEquals(dev, offer.version)
        assertTrue(offer.available)
        assertEquals(dev, readRelease("""{"tag_name":"v$dev"}""", UpdateChannel.Dev, "0.1.0", 9, arm, false).version)
        val release = body.replace("\"dev\"", "\"v0.2.0\"")
        assertEquals("0.2.0", readRelease(release, UpdateChannel.Release, dev, 9, arm, false).version)
        assertFalse(readRelease(release, UpdateChannel.Release, dev, 11, arm, false).available)
    }

    private fun choose(vararg names: String, debug: Boolean = false) =
        selectApk(names.map { UpdateAsset(it, "$download/$it") }, arm, debug)?.name

    @Test fun apkChoiceRespectsDeviceOrderFlavorAndAmbiguity() {
        val universal = "plateit-universal.apk"
        val arm64 = "plateit-arm64-v8a.apk"
        val debug = "plateit-arm64-v8a-debug.apk"
        assertEquals(arm64, choose(universal, "plateit-armeabi-v7a.apk", debug, arm64))
        assertEquals(debug, choose(universal, arm64, debug, debug = true))
        assertEquals(universal, choose("plateit-x86.apk", universal, "plateit-arm64-v8a-unsigned.apk"))
        assertEquals("plateit.apk", choose("plateit.apk", "source.tar.gz", "checksums.txt"))
        assertNull(choose("plateit-x86_64.apk", "plateit-unsigned.apk", "../plateit.apk", debug))
        assertNull(choose("one.apk", "two.apk"))
        assertNull(choose(universal, debug = true))
        assertEquals("plateit-release.apk", choose("plateit.apk", "plateit-release.apk"))
    }

    @Test fun incompleteAndUntrustedAssetsAnnounceWithoutInstall() {
        val apk = "plateit-universal.apk"
        fun release(host: String) = readRelease("""{
            "tag_name":"v0.2.0", "assets":[
                {"name":"$apk","browser_download_url":"$download/$apk"},
                {"name":"checksums.txt","browser_download_url":"https://$host/checksums.txt"}
            ]
        }""", UpdateChannel.Release, "0.1.0", 1, arm, false)
        assertEquals(apk, release("github.com").download?.apk?.name)
        val unsafe = release("github.com.example.org")
        assertTrue(unsafe.available)
        assertNull(unsafe.download)
    }

    @Test fun verifiedBytesArePromotedOnlyForAnExactUniqueFilenameAndHash() {
        val apk = File(files.root, "plateit.apk")
        val partial = File(files.root, "plateit.apk.part")
        fun save(text: String) = runBlocking {
            saveVerified("abc".byteInputStream(), 3, apk, expectedChecksum(text, apk.name)) {}
        }
        for (invalid in listOf("", "$checksum  old-plateit.apk", "${"0".repeat(64)}  plateit.apk", "$checksum  plateit.apk\n$checksum  plateit.apk")) {
            assertThrows(IOException::class.java) { save(invalid) }
            assertFalse(apk.exists())
            assertFalse(partial.exists())
        }
        save("${"0".repeat(64)}  other.apk\r\n${checksum.uppercase()} *plateit.apk\r\n")
        assertEquals("abc", apk.readText())
        assertFalse(partial.exists())
    }

    @Test fun interruptedDownloadRemovesPartialFile() {
        val apk = File(files.root, "plateit.apk")
        assertThrows(IOException::class.java) {
            runBlocking {
                saveVerified("abc".byteInputStream(), 3, apk, checksum) { throw IOException() }
            }
        }
        assertTrue(files.root.listFiles()!!.isEmpty())
    }

    @Test fun everyRedirectMustStayOnTrustedHttpsHosts() {
        val from = URI("$download/app.apk")
        for (host in listOf("github.com", "api.github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "github-releases.githubusercontent.com")) {
            assertEquals(host, trustedUpdateUrl("https://$host/file")?.host)
        }
        assertEquals(URI("$download/new.apk"), trustedUpdateUrl("new.apk", from))
        for (url in listOf("http://github.com", "https://github.com.example.org", "//other.example", "https://user@github.com", "https://github.com:8443", "https://bad host")) {
            assertNull(url, trustedUpdateUrl(url, from))
        }
    }

    @Test fun automaticChecksRespectTheTwelveHourBoundaryAndClockChanges() {
        val last = 1_700_000_000_000L
        assertTrue(updateDue(0, last))
        assertFalse(updateDue(last, last + 43_199_999))
        assertTrue(updateDue(last, last + 43_200_000))
        assertTrue(updateDue(last, last - 1))
    }
}
