package com.anchor.data.location

import android.Manifest
import android.app.Application
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLocationManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** The platform location source against Robolectric's LocationManager. */
@RunWith(RobolectricTestRunner::class)
class AndroidPhoneLocationSourceTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val now = 1_800_000_000_000L
    private val clock = Clock.fixed(Instant.ofEpochMilli(now), ZoneOffset.UTC)
    private lateinit var manager: ShadowLocationManager
    private val source get() = AndroidPhoneLocationSource(app, clock)

    @Before
    fun setUp() {
        manager = shadowOf(app.getSystemService(LocationManager::class.java))
        for (p in listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
            manager.setProviderEnabled(p, false)
        }
    }

    private fun location(provider: String, time: Long, accuracy: Float? = 20f) = Location(provider).apply {
        latitude = 51.5; longitude = -0.12; this.time = time
        if (accuracy != null) this.accuracy = accuracy
    }

    private fun grant() = shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

    @Test
    fun `without permission there is no fix`() {
        assertThat(runBlocking { source.current() }).isNull()
    }

    @Test
    fun `a recent precise cached fix answers at once`() {
        grant()
        manager.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER, location(LocationManager.NETWORK_PROVIDER, now - 1_000))
        val fix = runBlocking { source.current() }
        assertThat(fix).isEqualTo(PhoneFix(51.5, -0.12, 20f, now - 1_000))
    }

    @Test
    fun `no provider means no fresh fix`() {
        grant()
        assertThat(runBlocking { source.current() }).isNull()
    }

    @Test
    fun `a fresh fix is asked for when the cache is old, and kept without an accuracy`() {
        grant()
        manager.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        manager.setLastKnownLocation(LocationManager.GPS_PROVIDER, location(LocationManager.GPS_PROVIDER, now - 3_600_000))
        val fix = runBlocking {
            val pending = async(Dispatchers.Default) { source.current(freshOnly = true) }
            // Robolectric answers getCurrentLocation on the main thread once a location is simulated.
            repeat(200) {
                if (pending.isCompleted) return@repeat
                manager.simulateLocation(location(LocationManager.GPS_PROVIDER, now, accuracy = null))
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            pending.await()
        }
        assertThat(fix?.timeMillis).isEqualTo(now)
        assertThat(fix?.accuracyMeters).isNull()
    }

    /** A context whose location service throws, as a misbehaving ROM might. */
    private fun failing(error: Throwable) = object : android.content.ContextWrapper(app) {
        override fun getSystemService(name: String): Any? =
            if (name == android.content.Context.LOCATION_SERVICE) throw error else super.getSystemService(name)
    }

    @Test
    fun `a failing location service reads as no fix, but cancellation goes through`() {
        grant()
        assertThat(runBlocking { AndroidPhoneLocationSource(failing(IllegalStateException("rom")), clock).current() }).isNull()
        val thrown = runCatching {
            runBlocking { AndroidPhoneLocationSource(failing(kotlinx.coroutines.CancellationException("gone")), clock).current() }
        }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)
    }
}
