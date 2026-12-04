package com.soundhoreg.player

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Seluruh parameter DSP. Objek immutable: processor membaca referensi terbaru secara aman antar-thread. */
data class DspParams(
    val normalizerEnabled: Boolean = true,
    val targetLufs: Float = -14f,
    val crossoverEnabled: Boolean = false,
    val highPassHz: Float = 25f,          // 20..150 (subsonic)
    val lowPassHz: Float = 120f,          // 60..200 (batas band sub)
    val subLevelDb: Float = 0f,           // -12..+12 dB pada band sub
    val eqGainsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f), // 60, 230, 910, 3600, 14000 Hz
    val compressorEnabled: Boolean = false,
    val compThresholdDb: Float = -12f,
    val compRatio: Float = 3f,
    val compAttackMs: Float = 10f,
    val compReleaseMs: Float = 120f,
    val compMakeupDb: Float = 0f,
    val limiterCeilingDb: Float = 0f,     // Brickwall limiter 0 dB
    val bassBoostStrength: Int = 0,       // 0..1000 (hardware BassBoost)
    val virtualizerStrength: Int = 0,     // 0..1000 (hardware Virtualizer)
    val useHardwareEq: Boolean = false    // true: EQ hardware dipakai, EQ software dimatikan
)

enum class PresetId(val label: String) {
    NORMAL("Normal (suara asli)"),
    HOREG("Horeg Sub-Bass"),
    KOPLO("Live Koplo / Dangdut"),
    CINEMA("Cinema Surround"),
    STUDIO("Flat / Studio"),
    CUSTOM("Custom Manual")
}

object SoundPresets {
    fun paramsFor(id: PresetId): DspParams = when (id) {
        PresetId.NORMAL -> DspParams(normalizerEnabled = false)
        PresetId.HOREG -> DspParams(
            crossoverEnabled = true,
            highPassHz = 25f,
            lowPassHz = 100f,
            subLevelDb = 6f,
            eqGainsDb = listOf(6f, 3f, -2f, 1f, 2f),
            compressorEnabled = true,
            compThresholdDb = -10f,
            compRatio = 4f,
            compAttackMs = 15f,
            compReleaseMs = 150f,
            compMakeupDb = 2f,
            bassBoostStrength = 800
        )
        PresetId.KOPLO -> DspParams(
            crossoverEnabled = true,
            highPassHz = 30f,
            lowPassHz = 120f,
            subLevelDb = 3f,
            eqGainsDb = listOf(4f, 3f, 1f, 3f, 2f),
            compressorEnabled = true,
            compThresholdDb = -14f,
            compRatio = 3f,
            compAttackMs = 10f,
            compReleaseMs = 120f,
            compMakeupDb = 2f,
            bassBoostStrength = 500
        )
        PresetId.CINEMA -> DspParams(
            crossoverEnabled = true,
            highPassHz = 30f,
            lowPassHz = 100f,
            subLevelDb = 2f,
            eqGainsDb = listOf(3f, 1f, -1f, 1f, 3f),
            compressorEnabled = true,
            compThresholdDb = -18f,
            compRatio = 2.5f,
            compAttackMs = 20f,
            compReleaseMs = 200f,
            compMakeupDb = 1f,
            bassBoostStrength = 300,
            virtualizerStrength = 800
        )
        PresetId.STUDIO -> DspParams()
        PresetId.CUSTOM -> DspParams()
    }
}

/** Penyimpanan pengaturan DSP di SharedPreferences. */
class DspStore(context: Context) {
    private val sp = context.getSharedPreferences("dsp_settings", Context.MODE_PRIVATE)

    var presetId: PresetId
        get() = try {
            PresetId.valueOf(sp.getString("preset", PresetId.NORMAL.name) ?: PresetId.NORMAL.name)
        } catch (e: Exception) {
            PresetId.NORMAL
        }
        set(v) {
            sp.edit().putString("preset", v.name).apply()
        }

    var targetLufs: Float
        get() = sp.getFloat("target_lufs", -14f)
        set(v) {
            sp.edit().putFloat("target_lufs", v).apply()
        }

    var normalizerEnabled: Boolean
        get() = sp.getBoolean("norm_enabled", true)
        set(v) {
            sp.edit().putBoolean("norm_enabled", v).apply()
        }

    var custom: DspParams
        get() = fromJson(sp.getString("custom", null)) ?: SoundPresets.paramsFor(PresetId.STUDIO)
        set(v) {
            sp.edit().putString("custom", toJson(v)).apply()
        }

    /** Parameter efektif: preset terpilih + pengaturan LUFS global. */
    fun effective(): DspParams {
        // Normal = suara asli: seluruh DSP (termasuk normalizer LUFS) dilewati
        if (presetId == PresetId.NORMAL) return DspParams(normalizerEnabled = false)
        val base = if (presetId == PresetId.CUSTOM) custom else SoundPresets.paramsFor(presetId)
        return base.copy(normalizerEnabled = normalizerEnabled, targetLufs = targetLufs)
    }

    /** Ubah manual: salin parameter saat ini ke Custom lalu terapkan perubahan. */
    fun modify(change: (DspParams) -> DspParams) {
        custom = change(effective())
        presetId = PresetId.CUSTOM
    }

    private fun toJson(p: DspParams): String {
        val o = JSONObject()
        o.put("xo", p.crossoverEnabled)
        o.put("hp", p.highPassHz.toDouble())
        o.put("lp", p.lowPassHz.toDouble())
        o.put("sub", p.subLevelDb.toDouble())
        val arr = JSONArray()
        for (g in p.eqGainsDb) arr.put(g.toDouble())
        o.put("eq", arr)
        o.put("comp", p.compressorEnabled)
        o.put("thr", p.compThresholdDb.toDouble())
        o.put("ratio", p.compRatio.toDouble())
        o.put("atk", p.compAttackMs.toDouble())
        o.put("rel", p.compReleaseMs.toDouble())
        o.put("mk", p.compMakeupDb.toDouble())
        o.put("bass", p.bassBoostStrength)
        o.put("virt", p.virtualizerStrength)
        o.put("hw", p.useHardwareEq)
        return o.toString()
    }

    private fun fromJson(s: String?): DspParams? {
        if (s == null) return null
        return try {
            val o = JSONObject(s)
            val arr = o.getJSONArray("eq")
            DspParams(
                crossoverEnabled = o.optBoolean("xo", false),
                highPassHz = o.optDouble("hp", 25.0).toFloat(),
                lowPassHz = o.optDouble("lp", 120.0).toFloat(),
                subLevelDb = o.optDouble("sub", 0.0).toFloat(),
                eqGainsDb = List(5) { arr.optDouble(it, 0.0).toFloat() },
                compressorEnabled = o.optBoolean("comp", false),
                compThresholdDb = o.optDouble("thr", -12.0).toFloat(),
                compRatio = o.optDouble("ratio", 3.0).toFloat(),
                compAttackMs = o.optDouble("atk", 10.0).toFloat(),
                compReleaseMs = o.optDouble("rel", 120.0).toFloat(),
                compMakeupDb = o.optDouble("mk", 0.0).toFloat(),
                bassBoostStrength = o.optInt("bass", 0),
                virtualizerStrength = o.optInt("virt", 0),
                useHardwareEq = o.optBoolean("hw", false)
            )
        } catch (e: Exception) {
            null
        }
    }
}
