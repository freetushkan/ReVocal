package com.freetushkan.revocal.data

import android.content.SharedPreferences

enum class PitchShiftUnit {
    TONE,
    SEMITONE,
}

enum class PitchShiftStep {
    WHOLE,
    HALF,
    QUARTER,
}

data class PitchShiftSettings(
    val step: PitchShiftStep = PitchShiftStep.WHOLE,
    val unit: PitchShiftUnit = PitchShiftUnit.SEMITONE,
    val smartVocalPitch: Boolean = false,
) {
    val stepInQuarterTones: Int
        get() = when (unit) {
            PitchShiftUnit.TONE -> when (step) {
                PitchShiftStep.WHOLE -> 4
                PitchShiftStep.HALF -> 2
                PitchShiftStep.QUARTER -> 1
            }
            PitchShiftUnit.SEMITONE -> when (step) {
                PitchShiftStep.WHOLE -> 2
                PitchShiftStep.HALF -> 1
                PitchShiftStep.QUARTER -> 1
            }
        }

    fun normalized(): PitchShiftSettings =
        if (unit == PitchShiftUnit.SEMITONE && step == PitchShiftStep.QUARTER) {
            copy(step = PitchShiftStep.HALF)
        } else {
            this
        }

    companion object {
        fun load(preferences: SharedPreferences): PitchShiftSettings {
            val step = preferences.getString(KEY_STEP, null)
                ?.let { value -> PitchShiftStep.entries.firstOrNull { it.name == value } }
                ?: PitchShiftStep.WHOLE
            val unit = preferences.getString(KEY_UNIT, null)
                ?.let { value -> PitchShiftUnit.entries.firstOrNull { it.name == value } }
                ?: PitchShiftUnit.SEMITONE
            val smartVocalPitch = preferences.getBoolean(KEY_SMART_VOCAL_PITCH, false)
            return PitchShiftSettings(step, unit, smartVocalPitch).normalized()
        }

        fun save(preferences: SharedPreferences, settings: PitchShiftSettings) {
            val normalized = settings.normalized()
            preferences.edit()
                .putString(KEY_STEP, normalized.step.name)
                .putString(KEY_UNIT, normalized.unit.name)
                .putBoolean(KEY_SMART_VOCAL_PITCH, normalized.smartVocalPitch)
                .apply()
        }

        private const val KEY_STEP = "pitch_shift_step"
        private const val KEY_UNIT = "pitch_shift_unit"
        private const val KEY_SMART_VOCAL_PITCH = "smart_vocal_pitch"
    }
}
