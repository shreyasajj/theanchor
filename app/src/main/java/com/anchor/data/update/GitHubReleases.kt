package com.anchor.data.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Url

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
data class GitHubAsset(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long = 0,
    /** "sha256:<hex>", when GitHub has computed it. */
    val digest: String? = null,
)

/** The public releases API; the repository is public, so no token is sent. */
interface GitHubReleasesApi {
    @GET
    suspend fun latest(
        @Url url: String,
        @Header("Accept") accept: String = "application/vnd.github+json",
    ): GitHubRelease
}
