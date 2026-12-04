package com.anchor.data.update

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class ApkDownloaderTest {

    @get:Rule val temp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val downloader = ApkDownloader(OkHttpClient())
    private val body = "not really an apk".repeat(5_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(body.toByteArray())
        .joinToString("") { "%02x".format(it) }

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() = server.shutdown()

    private fun asset(digest: String?) = GitHubAsset("anchor-1.2.0.apk", server.url("/a.apk").toString(), digest = digest)

    @Test
    fun `a download matching the digest is kept`() {
        server.enqueue(MockResponse().setBody(body))
        val file = downloader.download(asset("sha256:$sha"), temp.root)
        assertThat(file!!.readText()).isEqualTo(body)
        assertThat(file.name).isEqualTo("anchor-1.2.0.apk")
    }

    @Test
    fun `without a digest the download is kept as is`() {
        server.enqueue(MockResponse().setBody(body))
        assertThat(downloader.download(asset(null), temp.root)).isNotNull()
    }

    @Test
    fun `a download that does not match is thrown away`() {
        server.enqueue(MockResponse().setBody(body))
        assertThat(downloader.download(asset("sha256:${"0".repeat(64)}"), temp.root)).isNull()
        assertThat(temp.root.listFiles()).isEmpty()
    }

    @Test
    fun `an error response or a dropped connection is no file`() {
        server.enqueue(MockResponse().setResponseCode(404))
        assertThat(downloader.download(asset(null), temp.root)).isNull()
        server.enqueue(MockResponse().setBody(body).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertThat(downloader.download(asset("sha256:$sha"), temp.root)).isNull()
        assertThat(temp.root.listFiles()).isEmpty()
    }

    @Test
    fun `older downloads are cleared first`() {
        temp.newFile("anchor-1.1.0.apk").writeText("old")
        server.enqueue(MockResponse().setBody(body))
        downloader.download(asset(null), temp.root)
        assertThat(temp.root.list()!!.toList()).containsExactly("anchor-1.2.0.apk")
    }
}
