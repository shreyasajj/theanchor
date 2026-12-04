package com.anchor.data.update

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Fetches a release APK into [dir] and checks it against GitHub's SHA-256
 * digest when the release has one. Android checks the signature again at
 * install, so a tampered file could never replace the app either way; the
 * digest only saves installing a truncated download.
 */
open class ApkDownloader @Inject constructor(okHttp: OkHttpClient) {

    // The shared client gives up after five seconds, which suits a blocking
    // decision and not a several-megabyte download.
    private val client = okHttp.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    /** @return the verified file, or null if the download or the check failed */
    open fun download(asset: GitHubAsset, dir: File): File? {
        dir.mkdirs()
        // Only one update is kept: older downloads are dead weight.
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, asset.name.substringAfterLast('/'))
        return runCatching {
            client.newCall(Request.Builder().url(asset.downloadUrl).build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val sha = MessageDigest.getInstance("SHA-256")
                response.body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            sha.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                    }
                }
                val expected = asset.digest?.removePrefix("sha256:")?.lowercase()
                val actual = sha.digest().joinToString("") { "%02x".format(it) }
                if (expected != null && expected != actual) {
                    target.delete()
                    null
                } else {
                    target
                }
            }
        }.getOrElse {
            target.delete()
            null
        }
    }
}
