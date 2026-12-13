package com.example.nexremote.di

import android.content.Context
import androidx.room.Room
import com.example.nexremote.core.common.DefaultDispatcherProvider
import com.example.nexremote.core.common.DispatcherProvider
import com.example.nexremote.core.discovery.CompositeLocalDiscoveryService
import com.example.nexremote.core.discovery.LocalDiscoveryService
import com.example.nexremote.data.local.db.NexRemoteDatabase
import com.example.nexremote.data.local.db.TvDeviceDao
import com.example.nexremote.data.local.db.WaltonGroupDao
import com.example.nexremote.data.repository.CredentialRepositoryImpl
import com.example.nexremote.data.repository.DeviceRepositoryImpl
import com.example.nexremote.data.repository.DiscoveryRepositoryImpl
import com.example.nexremote.data.repository.RemoteSessionRepositoryImpl
import com.example.nexremote.data.repository.SettingsRepositoryImpl
import com.example.nexremote.domain.driver.TvDriverRegistry
import com.example.nexremote.domain.repository.CredentialRepository
import com.example.nexremote.domain.repository.DeviceRepository
import com.example.nexremote.domain.repository.DiscoveryRepository
import com.example.nexremote.domain.repository.RemoteSessionRepository
import com.example.nexremote.domain.repository.SettingsRepository
import com.example.nexremote.drivers.TvDriverRegistryImpl
import com.example.nexremote.drivers.samsung.OkHttpSamsungNetworkTransport
import com.example.nexremote.drivers.samsung.SamsungNetworkTransport
import com.example.nexremote.drivers.walton.AndroidBoxAdapter
import com.example.nexremote.drivers.walton.AndroidConsumerIrTransmitter
import com.example.nexremote.drivers.walton.CecCapabilityAdapter
import com.example.nexremote.drivers.walton.ConsumerIrTransmitter
import com.example.nexremote.drivers.walton.DefaultAndroidBoxAdapter
import com.example.nexremote.drivers.walton.DefaultCecCapabilityAdapter
import com.example.nexremote.drivers.walton.DefaultIrCapabilityAdapter
import com.example.nexremote.drivers.walton.IrCapabilityAdapter
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
  @Provides
  @Singleton
  fun provideNexRemoteDatabase(@ApplicationContext context: Context): NexRemoteDatabase =
    Room.databaseBuilder(context, NexRemoteDatabase::class.java, "nexremote.db")
      .fallbackToDestructiveMigration(dropAllTables = false)
      .build()

  @Provides fun provideTvDeviceDao(db: NexRemoteDatabase): TvDeviceDao = db.tvDeviceDao()

  @Provides fun provideWaltonGroupDao(db: NexRemoteDatabase): WaltonGroupDao = db.waltonGroupDao()
}

@Module
@InstallIn(SingletonComponent::class)
object CoreModule {
  @Provides
  @Singleton
  fun provideDispatchers(): DispatcherProvider = DefaultDispatcherProvider()

  @Provides
  @Singleton
  fun provideOkHttpClient(): OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(5, TimeUnit.SECONDS)
      .readTimeout(10, TimeUnit.SECONDS)
      .writeTimeout(5, TimeUnit.SECONDS)
      .build()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
  @Binds
  @Singleton
  abstract fun bindDiscoveryService(impl: CompositeLocalDiscoveryService): LocalDiscoveryService

  @Binds
  @Singleton
  abstract fun bindDriverRegistry(impl: TvDriverRegistryImpl): TvDriverRegistry

  @Binds
  @Singleton
  abstract fun bindDeviceRepository(impl: DeviceRepositoryImpl): DeviceRepository

  @Binds
  @Singleton
  abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository

  @Binds
  @Singleton
  abstract fun bindCredentialRepository(impl: CredentialRepositoryImpl): CredentialRepository

  @Binds
  @Singleton
  abstract fun bindDiscoveryRepository(impl: DiscoveryRepositoryImpl): DiscoveryRepository

  @Binds
  @Singleton
  abstract fun bindRemoteSessionRepository(
    impl: RemoteSessionRepositoryImpl
  ): RemoteSessionRepository

  @Binds
  @Singleton
  abstract fun bindAndroidBoxAdapter(impl: DefaultAndroidBoxAdapter): AndroidBoxAdapter

  @Binds
  @Singleton
  abstract fun bindCecCapabilityAdapter(impl: DefaultCecCapabilityAdapter): CecCapabilityAdapter

  @Binds
  @Singleton
  abstract fun bindIrCapabilityAdapter(impl: DefaultIrCapabilityAdapter): IrCapabilityAdapter

  @Binds
  @Singleton
  abstract fun bindSamsungNetworkTransport(
    impl: OkHttpSamsungNetworkTransport
  ): SamsungNetworkTransport

  @Binds
  @Singleton
  abstract fun bindConsumerIrTransmitter(
    impl: AndroidConsumerIrTransmitter
  ): ConsumerIrTransmitter

  @Binds
  @Singleton
  abstract fun bindDeviceIdentifier(
    impl: com.example.nexremote.core.discovery.DefaultDeviceIdentifier
  ): com.example.nexremote.core.discovery.DeviceIdentifier

  @Binds
  @Singleton
  abstract fun bindProtocolDetector(
    impl: com.example.nexremote.core.discovery.DefaultProtocolDetector
  ): com.example.nexremote.core.discovery.ProtocolDetector

  @Binds
  @Singleton
  abstract fun bindConnectionCapabilityProvider(
    impl: com.example.nexremote.core.discovery.DefaultConnectionCapabilityProvider
  ): com.example.nexremote.core.discovery.ConnectionCapabilityProvider

  @Binds
  @Singleton
  abstract fun bindConnectionDiagnosticProvider(
    impl: com.example.nexremote.core.diagnostics.ConnectionDiagnosticEngine
  ): com.example.nexremote.core.diagnostics.ConnectionDiagnosticProvider

  @Binds
  @Singleton
  abstract fun bindDiagnosticReportExporter(
    impl: com.example.nexremote.core.diagnostics.JsonDiagnosticReportExporter
  ): com.example.nexremote.core.diagnostics.DiagnosticReportExporter
}
