package com.example.nexremote.drivers.walton

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.nexremote.core.hardware.IrHardwareReport
import com.example.nexremote.domain.model.RemoteKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.irProfileDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "nexremote_ir_profiles"
)

@Serializable
data class IrCommandProfile(
  val id: String,
  val displayName: String,
  val brand: String,
  val modelHint: String,
  val carrierFrequencyHz: Int,
  val isVerifiedForWalton: Boolean,
  val patternsMicros: Map<String, List<Int>>,
) {
  fun patternFor(key: RemoteKey): IntArray? = patternsMicros[key.name]?.toIntArray()

  fun supportedKeys(): Set<RemoteKey> =
    patternsMicros.keys.mapNotNull { raw -> runCatching { RemoteKey.valueOf(raw) }.getOrNull() }.toSet()
}

sealed interface IrAvailabilityState {
  val hardwareReport: IrHardwareReport?
  val summary: String

  data class NoIrHardware(
    override val hardwareReport: IrHardwareReport,
    override val summary: String,
  ) : IrAvailabilityState

  data class ProfileRequired(
    override val hardwareReport: IrHardwareReport,
    override val summary: String,
  ) : IrAvailabilityState

  data class UnsupportedCarrier(
    override val hardwareReport: IrHardwareReport,
    val profile: IrCommandProfile,
    override val summary: String,
  ) : IrAvailabilityState

  data class Ready(
    override val hardwareReport: IrHardwareReport,
    val profile: IrCommandProfile,
    override val summary: String,
  ) : IrAvailabilityState
}

interface ConsumerIrTransmitter {
  fun inspectHardware(): IrHardwareReport

  fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray): Result<Unit>
}

@Singleton
class AndroidConsumerIrTransmitter @Inject constructor(
  @ApplicationContext private val context: Context
) : ConsumerIrTransmitter {
  override fun inspectHardware(): IrHardwareReport {
    val hasFeature =
      context.packageManager.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)
    val irManager = context.getSystemService(ConsumerIrManager::class.java)
    val hasEmitter = hasFeature && (irManager?.hasIrEmitter() == true)
    val ranges =
      if (hasEmitter && irManager != null) {
        runCatching {
            irManager.carrierFrequencies.map { it.minFrequency..it.maxFrequency }
          }
          .getOrDefault(emptyList())
      } else {
        emptyList()
      }

    val message =
      if (hasEmitter) {
        val rangeDesc =
          if (ranges.isEmpty()) "unknown carrier range"
          else ranges.joinToString { "${it.first / 1000}-${it.last / 1000} kHz" }
        "Built-in IR blaster detected ($rangeDesc). Requires a verified Walton TV IR profile before transmitting."
      } else {
        "This Android device does not contain an onboard IR blaster."
      }

    return IrHardwareReport(
      hasIrEmitter = hasEmitter,
      carrierFrequencyRangesHz = ranges,
      statusMessage = message,
    )
  }

  override fun transmit(carrierFrequencyHz: Int, patternMicros: IntArray): Result<Unit> =
    runCatching {
      val irManager =
        context.getSystemService(ConsumerIrManager::class.java)
          ?: error("ConsumerIrManager service unavailable")
      require(irManager.hasIrEmitter()) { "Phone has no hardware IR emitter" }
      require(patternMicros.isNotEmpty() && patternMicros.all { it > 0 }) {
        "IR pulse pattern must contain positive microsecond durations"
      }
      irManager.transmit(carrierFrequencyHz, patternMicros)
    }
}

object IrPulseEncoder {
  const val NEC_CARRIER_HZ = 38_000

  fun isCarrierSupported(carrierHz: Int, supportedRanges: List<IntRange>): Boolean =
    supportedRanges.any { range -> carrierHz in range }

  /**
   * Encodes a verified 32-bit NEC frame from [address] (8-bit or 16-bit extended) and 8-bit [command].
   * Caller must only invoke this with verified physical remote NEC codes.
   */
  fun encodeNecCommand(address: Int, command: Int, extendedAddress: Boolean = false): List<Int> {
    val pulses = ArrayList<Int>(68)
    pulses.add(9_000)
    pulses.add(4_500)

    val b0 = address and 0xFF
    val b1 = if (extendedAddress) (address ushr 8) and 0xFF else b0.inv() and 0xFF
    val b2 = command and 0xFF
    val b3 = b2.inv() and 0xFF

    for (byteVal in intArrayOf(b0, b1, b2, b3)) {
      for (bit in 0 until 8) {
        pulses.add(562)
        val isOne = ((byteVal ushr bit) and 1) == 1
        pulses.add(if (isOne) 1_687 else 562)
      }
    }
    pulses.add(562)
    pulses.add(40_000)
    return pulses
  }

  /**
   * Parses standard learned Pronto Hex ("0000 <freqCode> <seq1Pairs> <seq2Pairs> ...")
   * into `(carrierHz, microsecondPulses)`. Returns null if malformed.
   */
  fun parseProntoHex(rawHex: String): Pair<Int, List<Int>>? {
    val tokens =
      rawHex
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }
    if (tokens.size < 6) return null
    val words = tokens.mapNotNull { it.toIntOrNull(16) }
    if (words.size != tokens.size) return null

    if (words[0] != 0x0000) return null
    val freqCode = words[1]
    if (freqCode <= 0) return null
    val carrierHz = (1_000_000.0 / (freqCode * 0.241246)).roundToInt()
    if (carrierHz !in 15_000..100_000) return null

    val seq1Pairs = words[2]
    val seq2Pairs = words[3]
    val totalPairs = seq1Pairs + seq2Pairs
    if (totalPairs <= 0 || words.size < 4 + totalPairs * 2) return null

    val periodUs = 1_000_000.0 / carrierHz
    val pulses =
      words
        .subList(4, 4 + totalPairs * 2)
        .map { count -> (count * periodUs).roundToInt() }
    if (pulses.isEmpty() || pulses.any { it <= 0 }) return null
    return carrierHz to pulses
  }
}

@Singleton
class IrProfileStore @Inject constructor(
  @ApplicationContext private val context: Context,
  dispatchers: com.example.nexremote.core.common.DispatcherProvider,
) {
  private val json = Json { ignoreUnknownKeys = true }
  private val activeProfileKey = stringPreferencesKey("active_walton_ir_profile_json")
  private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
  private val _cachedProfile = MutableStateFlow<IrCommandProfile?>(null)

  val activeProfileFlow: Flow<IrCommandProfile?> =
    context.irProfileDataStore.data.map { prefs ->
      prefs[activeProfileKey]?.let { raw ->
        runCatching { json.decodeFromString<IrCommandProfile>(raw) }.getOrNull()
      }
    }

  init {
    scope.launch {
      activeProfileFlow.collect { profile -> _cachedProfile.value = profile }
    }
  }

  fun currentProfileCached(): IrCommandProfile? = _cachedProfile.value

  suspend fun getActiveProfile(): IrCommandProfile? =
    activeProfileFlow.first().also { _cachedProfile.value = it }

  suspend fun saveVerifiedProfile(profile: IrCommandProfile) {
    require(profile.isVerifiedForWalton) {
      "Refusing to persist unverified IR codes for Walton TV."
    }
    require(profile.patternsMicros.isNotEmpty()) {
      "IR profile must contain at least one command pattern."
    }
    _cachedProfile.value = profile
    context.irProfileDataStore.edit { prefs ->
      prefs[activeProfileKey] = json.encodeToString(profile)
    }
  }

  suspend fun clearProfile() {
    _cachedProfile.value = null
    context.irProfileDataStore.edit { prefs -> prefs.remove(activeProfileKey) }
  }
}
