package com.anchor.di

import com.anchor.data.update.AndroidInstalledBuild
import com.anchor.data.update.ApkInstaller
import com.anchor.data.update.GitHubReleasesApi
import com.anchor.data.update.InstalledBuild
import com.anchor.data.update.PackageInstallerApkInstaller
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.anchor.data.db.AnchorDatabase
import com.anchor.data.db.CustomQuestionDao
import com.anchor.data.db.DailyLogDao
import com.anchor.data.db.DefaultQuestions
import com.anchor.data.db.Migrations
import com.anchor.data.export.DocumentStoreFactory
import com.anchor.data.export.JoplinApi
import com.anchor.data.export.SafDocumentStore
import com.anchor.data.ha.HomeAssistantApi
import com.anchor.data.location.AndroidPhoneLocationSource
import com.anchor.data.location.PhoneLocationSource
import com.anchor.data.settings.SettingsProvider
import com.anchor.data.settings.SettingsRepository
import com.anchor.data.usage.AndroidUsageStatsSource
import com.anchor.data.usage.AppLimitDao
import com.anchor.data.usage.EarlyLockDao
import com.anchor.data.usage.LimitOpenDao
import com.anchor.data.usage.MeditationSessionDao
import com.anchor.data.usage.UsageStatsSource
import com.anchor.domain.CachedLimitLookup
import com.anchor.domain.LimitLookup
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import java.time.Clock
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * Central Hilt module: the clock, storage, HTTP, and the small seams the
 * domain layer depends on.
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    /**
     * The single source of "now" for the whole app. Every piece of time-window
     * logic takes this as a dependency so tests can pin it to a fixed instant.
     */
    @Provides
    @Singleton
    fun provideClock(): Clock = Clock.systemDefaultZone()

    // --- Room ---

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AnchorDatabase =
        Room.databaseBuilder(context, AnchorDatabase::class.java, "anchor.db")
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) = DefaultQuestions.seed(db)
            })
            .addMigrations(*Migrations.ALL)
            // Versions 1 and 2 predate any install that was kept; anything
            // from 3 on migrates, so an update never loses the questions or
            // the daily log again.
            .fallbackToDestructiveMigrationFrom(dropAllTables = false, 1, 2)
            .build()

    @Provides fun provideDailyLogDao(db: AnchorDatabase): DailyLogDao = db.dailyLogDao()

    @Provides fun provideCustomQuestionDao(db: AnchorDatabase): CustomQuestionDao = db.customQuestionDao()

    @Provides fun provideAppLimitDao(db: AnchorDatabase): AppLimitDao = db.appLimitDao()

    @Provides fun provideEarlyLockDao(db: AnchorDatabase): EarlyLockDao = db.earlyLockDao()

    @Provides fun provideLimitOpenDao(db: AnchorDatabase): LimitOpenDao = db.limitOpenDao()

    @Provides
    fun provideMeditationSessionDao(db: AnchorDatabase): MeditationSessionDao = db.meditationSessionDao()

    // --- Settings ---

    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { context.preferencesDataStoreFile("anchor_settings") },
        )

    /** A fresh snapshot per call, so no gate ever decides on stale settings. */
    @Provides
    fun provideSettingsProvider(repository: SettingsRepository): SettingsProvider =
        SettingsProvider { repository.current() }

    // --- HTTP ---

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Provides
    @Singleton
    fun provideOkHttp(): OkHttpClient = OkHttpClient.Builder()
        // A blocking decision must never leave the user staring at a spinner.
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun provideRetrofit(okHttpClient: OkHttpClient, json: Json): Retrofit =
        Retrofit.Builder()
            // Placeholder: every call supplies an absolute @Url.
            .baseUrl("http://localhost/")
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

    @Provides
    @Singleton
    fun provideHomeAssistantApi(retrofit: Retrofit): HomeAssistantApi =
        retrofit.create(HomeAssistantApi::class.java)

    @Provides
    @Singleton
    fun provideGitHubReleasesApi(retrofit: Retrofit): GitHubReleasesApi =
        retrofit.create(GitHubReleasesApi::class.java)

    @Provides
    fun provideApkInstaller(impl: PackageInstallerApkInstaller): ApkInstaller = impl

    @Provides
    fun provideInstalledBuild(impl: AndroidInstalledBuild): InstalledBuild = impl

    @Provides
    @Singleton
    fun provideJoplinApi(retrofit: Retrofit): JoplinApi = retrofit.create(JoplinApi::class.java)

    // --- Export ---

    @Provides
    @Singleton
    fun provideDocumentStoreFactory(@ApplicationContext context: Context): DocumentStoreFactory =
        DocumentStoreFactory { treeUri ->
            runCatching { SafDocumentStore(context, Uri.parse(treeUri)) }.getOrNull()
        }

    // --- Background work ---

    /**
     * Anything thrown here would otherwise reach the thread's uncaught
     * handler and kill the process, accessibility service included. Log it
     * and carry on: nothing launched here is worth the phone's protection.
     */
    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() +
            CoroutineExceptionHandler { _, e -> Log.w("Anchor", "background work failed", e) }
    )

    // --- Usage ---

    @Provides
    @Singleton
    fun provideUsageStatsSource(impl: AndroidUsageStatsSource): UsageStatsSource = impl

    // --- Location ---

    @Provides
    @Singleton
    fun providePhoneLocationSource(impl: AndroidPhoneLocationSource): PhoneLocationSource = impl

    /**
     * Limits are read on every foreground change; keep them in memory rather
     * than hitting Room from the accessibility service's hot path.
     */
    @Provides
    @Singleton
    fun provideLimitLookup(dao: AppLimitDao): LimitLookup =
        CachedLimitLookup(dao, CoroutineScope(Dispatchers.IO + SupervisorJob()))
}
