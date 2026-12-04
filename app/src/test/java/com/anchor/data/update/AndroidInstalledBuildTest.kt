package com.anchor.data.update

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** What the updater knows about the installed app, read from the package manager. */
@RunWith(RobolectricTestRunner::class)
class AndroidInstalledBuildTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `the installed version, build type and download folder`() {
        val build = AndroidInstalledBuild(app)
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        assertThat(build.versionCode).isEqualTo(info.longVersionCode)
        assertThat(build.versionName).isEqualTo(info.versionName.orEmpty())
        assertThat(build.isDebuggable).isTrue()
        assertThat(build.downloadDir).isEqualTo(File(app.cacheDir, "updates"))
    }
}
