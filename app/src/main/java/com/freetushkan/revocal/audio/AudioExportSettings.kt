package com.freetushkan.revocal.audio

import android.content.SharedPreferences

enum class AudioExportFormat(val extension: String) {
    AAC_M4A("m4a"),
    OPUS_OGG("ogg"),
    PCM_WAV("wav"),
}

/** Shared settings applied to both Save and Share exports. */
data class AudioExportSettings(
    val format: AudioExportFormat = AudioExportFormat.AAC_M4A,
    /** Target bitrate in kbit/s. Ignored for uncompressed WAV. */
    val bitrateKbps: Int = 192,
    val sampleRateHz: Int = 44_100,
    val channelCount: Int = 2,
) {
    fun normalized(opusAvailable: Boolean): AudioExportSettings {
        val safeFormat = if (format == AudioExportFormat.OPUS_OGG && !opusAvailable) {
            AudioExportFormat.AAC_M4A
        } else {
            format
        }
        val safeSampleRate = when {
            safeFormat == AudioExportFormat.OPUS_OGG -> 48_000
            sampleRateHz in SUPPORTED_SAMPLE_RATES -> sampleRateHz
            else -> 44_100
        }
        val safeBitrate = when (safeFormat) {
            AudioExportFormat.AAC_M4A -> bitrateKbps.coerceIn(64, 320)
            AudioExportFormat.OPUS_OGG -> bitrateKbps.coerceIn(48, 256)
            AudioExportFormat.PCM_WAV -> bitrateKbps.coerceIn(64, 320)
        }
        return copy(
            format = safeFormat,
            bitrateKbps = safeBitrate,
            sampleRateHz = safeSampleRate,
            channelCount = channelCount.coerceIn(1, 2),
        )
    }

    companion object {
        val SUPPORTED_SAMPLE_RATES = listOf(22_050, 32_000, 44_100, 48_000)
        val AAC_BITRATES_KBPS = listOf(64, 96, 128, 160, 192, 256, 320)
        val OPUS_BITRATES_KBPS = listOf(48, 64, 96, 128, 160, 192, 256)

        fun load(preferences: SharedPreferences, opusAvailable: Boolean): AudioExportSettings {
            val format = runCatching {
                AudioExportFormat.valueOf(
                    preferences.getString(KEY_FORMAT, AudioExportFormat.AAC_M4A.name)
                        ?: AudioExportFormat.AAC_M4A.name,
                )
            }.getOrDefault(AudioExportFormat.AAC_M4A)
            return AudioExportSettings(
                format = format,
                bitrateKbps = preferences.getInt(KEY_BITRATE, 192),
                sampleRateHz = preferences.getInt(KEY_SAMPLE_RATE, 44_100),
                channelCount = preferences.getInt(KEY_CHANNEL_COUNT, 2),
            ).normalized(opusAvailable)
        }

        fun save(preferences: SharedPreferences, settings: AudioExportSettings) {
            preferences.edit()
                .putString(KEY_FORMAT, settings.format.name)
                .putInt(KEY_BITRATE, settings.bitrateKbps)
                .putInt(KEY_SAMPLE_RATE, settings.sampleRateHz)
                .putInt(KEY_CHANNEL_COUNT, settings.channelCount)
                .apply()
        }

        private const val KEY_FORMAT = "export_format"
        private const val KEY_BITRATE = "export_bitrate_kbps"
        private const val KEY_SAMPLE_RATE = "export_sample_rate_hz"
        private const val KEY_CHANNEL_COUNT = "export_channel_count"
    }
}
