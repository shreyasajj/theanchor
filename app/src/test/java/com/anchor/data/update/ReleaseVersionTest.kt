package com.anchor.data.update

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReleaseVersionTest {

    @Test
    fun `a tag maps to the versionCode CI builds it with`() {
        assertThat(ReleaseVersion.codeOf("v1.1.0")).isEqualTo(1_001_000L)
        assertThat(ReleaseVersion.codeOf("2.10.7")).isEqualTo(2_010_007L)
        assertThat(ReleaseVersion.codeOf(" v1.0.12 ")).isEqualTo(1_000_012L)
    }

    @Test
    fun `anything else is not a release`() {
        assertThat(ReleaseVersion.codeOf("build-25")).isNull()
        assertThat(ReleaseVersion.codeOf("v1.2")).isNull()
        assertThat(ReleaseVersion.codeOf("v1.2.3-rc1")).isNull()
    }

    @Test
    fun `the release APK is picked, never the debug one`() {
        val debug = GitHubAsset("anchor-1.1.0-debug.apk", "https://x/debug")
        val release = GitHubAsset("anchor-1.1.0.apk", "https://x/release")
        val notes = GitHubAsset("notes.txt", "https://x/notes")
        assertThat(ReleaseVersion.releaseApk(listOf(debug, notes, release))).isEqualTo(release)
        assertThat(ReleaseVersion.releaseApk(listOf(debug, notes))).isNull()
    }
}
