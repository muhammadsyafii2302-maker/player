package com.soundhoreg.player

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val SPECTRUM_BANDS = 32
val EQ_CENTER_HZ = floatArrayOf(60f, 230f, 910f, 3600f, 14000f)

/** Batas frekuensi band visualizer (log, 30 Hz - 16 kHz). */
fun bandEdgeHz(i: Int): Double = 30.0 * (16000.0 / 30.0).pow(i.toDouble() / SPECTRUM_BANDS)

/** Filter biquad (RBJ cookbook), transposed direct form II, 2 kanal. */
internal class Biquad {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private val z1 = DoubleArray(2)
    private val z2 = DoubleArray(2)

    fun reset() {
        z1.fill(0.0)
        z2.fill(0.0)
    }

    fun process(ch: Int, x: Float): Float {
        val xd = x.toDouble()
        val y = b0 * xd + z1[ch]
        z1[ch] = b1 * xd - a1 * y + z2[ch]
        z2[ch] = b2 * xd - a2 * y
        return y.toFloat()
    }

    private fun commit(nb0: Double, nb1: Double, nb2: Double, a0: Double, na1: Double, na2: Double) {
        b0 = nb0 / a0
        b1 = nb1 / a0
        b2 = nb2 / a0
        a1 = na1 / a0
        a2 = na2 / a0
    }

    fun lowPass(fs: Double, f: Double, q: Double) {
        val w = 2.0 * PI * min(f, fs * 0.45) / fs
        val c = cos(w)
        val alpha = sin(w) / (2.0 * q)
        commit((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
    }

    fun highPass(fs: Double, f: Double, q: Double) {
        val w = 2.0 * PI * min(f, fs * 0.45) / fs
        val c = cos(w)
        val alpha = sin(w) / (2.0 * q)
        commit((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
    }

    fun peaking(fs: Double, f: Double, q: Double, gainDb: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2.0 * PI * min(f, fs * 0.45) / fs
        val c = cos(w)
        val alpha = sin(w) / (2.0 * q)
        commit(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
    }

    fun highShelf(fs: Double, f: Double, q: Double, gainDb: Double) {
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2.0 * PI * min(f, fs * 0.45) / fs
        val c = cos(w)
        val alpha = sin(w) / (2.0 * q)
        val beta = 2.0 * sqrt(a) * alpha
        commit(
            a * ((a + 1) + (a - 1) * c + beta),
            -2 * a * ((a - 1) + (a + 1) * c),
            a * ((a + 1) + (a - 1) * c - beta),
            (a + 1) - (a - 1) * c + beta,
            2 * ((a - 1) - (a + 1) * c),
            (a + 1) - (a - 1) * c - beta
        )
    }
}

/**
 * Mesin DSP untuk ExoPlayer (PCM 16-bit, mono/stereo).
 * Rantai: LUFS normalizer -> crossover (HP subsonic + LP sub band) -> EQ 5 band ->
 * kompresor -> brickwall limiter (lookahead) -> analisa spektrum/VU.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class HoregAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var params = DspParams()
    private var applied: DspParams? = null

    private var sampleRate = 48000
    private var channels = 2

    // ---- data untuk visualizer / UI ----
    @Volatile
    var peakL = 0f
        private set

    @Volatile
    var peakR = 0f
        private set

    @Volatile
    var bass = 0f
        private set

    @Volatile
    var measuredLufs = -99f
        private set

    @Volatile
    var normGainDb = 0f
        private set

    @Volatile
    private var spectrum = FloatArray(SPECTRUM_BANDS)

    // ---- Loudness normalizer ----
    private val kShelf = Biquad()
    private val kHp = Biquad()
    private var normOn = true
    private var targetLufs = -14f
    private var msSmooth = 0.0
    private var loudCount = 0L
    private var loudAlpha = 1e-5
    private var blockPos = 0
    private var normGain = 1f
    private var normTarget = 1f
    private var normSlew = 0.001f

    // ---- Crossover ----
    private val hp1 = Biquad()
    private val hp2 = Biquad()
    private val lp1 = Biquad()
    private val lp2 = Biquad()
    private var xoOn = false
    private var subGm1 = 0f

    // ---- EQ ----
    private val eq = Array(5) { Biquad() }
    private val eqActive = BooleanArray(5)

    // ---- Kompresor ----
    private var compOn = false
    private var compEnv = 0f
    private var compAtk = 0.01f
    private var compRel = 0.001f
    private var compThr = -12f
    private var compSlope = 0f
    private var compMakeup = 0f

    // ---- Limiter ----
    private var limCeil = 1f
    private var limW = 72
    private var limAudioL = FloatArray(72)
    private var limAudioR = FloatArray(72)
    private var limT = FloatArray(72) { 1f }
    private var limM = FloatArray(72) { 1f }
    private var limSum = 72.0
    private var limSm = 1f
    private var limPos = 0
    private var limRelCoef = 0.001f

    // ---- FFT ----
    private val fftSize = 1024
    private val fftBuf = FloatArray(fftSize)
    private var fftPos = 0
    private val fftRe = FloatArray(fftSize)
    private val fftIm = FloatArray(fftSize)
    private val window = FloatArray(fftSize) { (0.5 - 0.5 * cos(2.0 * PI * it / (fftSize - 1))).toFloat() }
    private val cosT = FloatArray(fftSize / 2) { cos(2.0 * PI * it / fftSize).toFloat() }
    private val sinT = FloatArray(fftSize / 2) { sin(2.0 * PI * it / fftSize).toFloat() }
    private val rev = IntArray(fftSize)
    private val binLo = IntArray(SPECTRUM_BANDS)
    private val binHi = IntArray(SPECTRUM_BANDS)

    private var outL = 0f
    private var outR = 0f

    init {
        val bits = Integer.numberOfTrailingZeros(fftSize)
        for (i in 0 until fftSize) {
            rev[i] = Integer.reverse(i) ushr (32 - bits)
        }
    }

    fun updateParams(p: DspParams) {
        params = p
    }

    fun readSpectrum(out: FloatArray) {
        val s = spectrum
        System.arraycopy(s, 0, out, 0, min(out.size, s.size))
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount !in 1..2) {
            // Format tidak didukung: processor nonaktif (audio lewat apa adanya).
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    override fun onFlush() {
        initState()
    }

    override fun onReset() {
        initState()
    }

    private fun initState() {
        val fs = sampleRate.toDouble()
        kShelf.reset(); kHp.reset()
        hp1.reset(); hp2.reset(); lp1.reset(); lp2.reset()
        for (b in eq) b.reset()
        kShelf.highShelf(fs, 1681.974450955533, 0.7071752369554196, 3.999843853973347)
        kHp.highPass(fs, 38.13547087602444, 0.5003270373238773)
        msSmooth = 0.0
        loudCount = 0L
        blockPos = 0
        loudAlpha = 1.0 - exp(-1.0 / (3.0 * fs))
        normSlew = (1.0 - exp(-1.0 / (0.25 * fs))).toFloat()
        compEnv = 0f

        limW = max(8, (fs * 0.0015).toInt())
        limAudioL = FloatArray(limW)
        limAudioR = FloatArray(limW)
        limT = FloatArray(limW) { 1f }
        limM = FloatArray(limW) { 1f }
        limSum = limW.toDouble()
        limSm = 1f
        limPos = 0
        limRelCoef = (1.0 - exp(-1.0 / (0.08 * fs))).toFloat()

        val binHz = fs / fftSize
        for (b in 0 until SPECTRUM_BANDS) {
            val lo = (bandEdgeHz(b) / binHz).toInt().coerceIn(1, fftSize / 2 - 1)
            val hi = (bandEdgeHz(b + 1) / binHz).toInt().coerceIn(lo + 1, fftSize / 2)
            binLo[b] = lo
            binHi[b] = hi
        }
        fftPos = 0
        applied = null
        refreshParams()
    }

    private fun coef(ms: Float): Float =
        (1.0 - exp(-1.0 / (max(0.1f, ms) * 0.001 * sampleRate))).toFloat()

    private fun refreshParams() {
        val p = params
        if (p === applied) return
        applied = p
        val fs = sampleRate.toDouble()

        normOn = p.normalizerEnabled
        targetLufs = p.targetLufs
        if (!normOn) normTarget = 1f

        xoOn = p.crossoverEnabled
        hp1.highPass(fs, p.highPassHz.toDouble(), 0.70710678)
        hp2.highPass(fs, p.highPassHz.toDouble(), 0.70710678)
        lp1.lowPass(fs, p.lowPassHz.toDouble(), 0.70710678)
        lp2.lowPass(fs, p.lowPassHz.toDouble(), 0.70710678)
        subGm1 = (10.0.pow(p.subLevelDb / 20.0) - 1.0).toFloat()

        for (b in 0 until 5) {
            val g = p.eqGainsDb.getOrElse(b) { 0f }
            eqActive[b] = !p.useHardwareEq && abs(g) >= 0.05f
            if (eqActive[b]) eq[b].peaking(fs, EQ_CENTER_HZ[b].toDouble(), 1.0, g.toDouble())
        }

        compOn = p.compressorEnabled
        compAtk = coef(p.compAttackMs)
        compRel = coef(p.compReleaseMs)
        compThr = p.compThresholdDb
        compSlope = 1f - 1f / max(1f, p.compRatio)
        compMakeup = p.compMakeupDb

        limCeil = min(1f, 10f.pow(p.limiterCeilingDb / 20f))
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerFrame = 2 * channels
        val frames = inputBuffer.remaining() / bytesPerFrame
        if (frames <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        refreshParams()
        val out = replaceOutputBuffer(frames * bytesPerFrame)
        var pkL = 0f
        var pkR = 0f
        for (i in 0 until frames) {
            val l = inputBuffer.getShort() / 32768f
            val r = if (channels == 2) inputBuffer.getShort() / 32768f else l
            processFrame(l, r)
            val al = abs(outL)
            val ar = abs(outR)
            if (al > pkL) pkL = al
            if (ar > pkR) pkR = ar
            out.putShort((outL * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            if (channels == 2) {
                out.putShort((outR * 32767f).toInt().coerceIn(-32768, 32767).toShort())
            }
            fftBuf[fftPos++] = (outL + outR) * 0.5f
            if (fftPos >= fftSize) runFft()
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
        peakL = pkL
        peakR = pkR
    }

    private fun processFrame(inL: Float, inR: Float) {
        var l = inL
        var r = inR

        // 1. LUFS normalizer (K-weighting, estimasi jendela 3 detik)
        if (normOn) {
            val kl = kHp.process(0, kShelf.process(0, l))
            val kr = kHp.process(1, kShelf.process(1, r))
            val inst = if (channels == 1) (kl * kl).toDouble() else (kl * kl + kr * kr).toDouble()
            loudCount++
            msSmooth += (inst - msSmooth) * max(1.0 / loudCount, loudAlpha)
            if (++blockPos >= 512) {
                blockPos = 0
                updateNormTarget()
            }
        }
        normGain += (normTarget - normGain) * normSlew
        l *= normGain
        r *= normGain

        // 2. Active crossover: HP subsonic, lalu band sub (LP) diatur levelnya
        if (xoOn) {
            val hl = hp2.process(0, hp1.process(0, l))
            val hr = hp2.process(1, hp1.process(1, r))
            val sl = lp2.process(0, lp1.process(0, hl))
            val sr = lp2.process(1, lp1.process(1, hr))
            l = hl + subGm1 * sl
            r = hr + subGm1 * sr
        }

        // 3. EQ multi-band manual
        for (b in 0 until 5) {
            if (eqActive[b]) {
                l = eq[b].process(0, l)
                r = eq[b].process(1, r)
            }
        }

        // 4. Dynamics compressor (stereo-linked, soft knee 6 dB)
        if (compOn) {
            val lvl = max(abs(l), abs(r))
            compEnv += (lvl - compEnv) * (if (lvl > compEnv) compAtk else compRel)
            val envDb = 20f * log10(compEnv + 1e-9f)
            val over = envDb - compThr
            val knee = 6f
            val gr = when {
                over <= -knee / 2f -> 0f
                over < knee / 2f -> compSlope * (over + knee / 2f) * (over + knee / 2f) / (2f * knee)
                else -> compSlope * over
            }
            val g = Math.exp(((compMakeup - gr) * 0.11512925464970229)).toFloat()
            l *= g
            r *= g
        }

        // 5. Brickwall limiter dengan lookahead (tidak pernah melewati ceiling)
        val peak = max(abs(l), abs(r))
        val tgt = if (peak > limCeil) limCeil / peak else 1f
        val pos = limPos
        limAudioL[pos] = l
        limAudioR[pos] = r
        limT[pos] = tgt
        var m = 1f
        for (k in 0 until limW) {
            val v = limT[k]
            if (v < m) m = v
        }
        limSm = if (m < limSm) m else limSm + (m - limSm) * limRelCoef
        limSum += (limSm - limM[pos]).toDouble()
        limM[pos] = limSm
        val g = (limSum / limW).toFloat()
        val dpos = (pos + 1) % limW
        outL = (limAudioL[dpos] * g).coerceIn(-limCeil, limCeil)
        outR = (limAudioR[dpos] * g).coerceIn(-limCeil, limCeil)
        limPos = dpos
    }

    private fun updateNormTarget() {
        if (msSmooth > 1e-10) {
            val lufs = -0.691 + 10.0 * log10(msSmooth)
            measuredLufs = lufs.toFloat()
            if (lufs > -55.0) {
                val gDb = (targetLufs - lufs).coerceIn(-24.0, 18.0)
                normTarget = 10.0.pow(gDb / 20.0).toFloat()
            }
        }
        normGainDb = 20f * log10(max(normGain, 1e-6f))
    }

    // ------------------------------------------------------------------ FFT
    private fun runFft() {
        for (i in 0 until fftSize) {
            fftRe[i] = fftBuf[i] * window[i]
            fftIm[i] = 0f
        }
        fftPos = 0
        fft()
        val outBands = FloatArray(SPECTRUM_BANDS)
        for (b in 0 until SPECTRUM_BANDS) {
            var m = 0f
            for (k in binLo[b] until binHi[b]) {
                val a = sqrt(fftRe[k] * fftRe[k] + fftIm[k] * fftIm[k])
                if (a > m) m = a
            }
            val amp = m * (4f / fftSize)
            val db = 20f * log10(amp + 1e-6f) + 10f * b / (SPECTRUM_BANDS - 1)
            outBands[b] = ((db + 72f) / 72f).coerceIn(0f, 1f)
        }
        var bs = 0f
        for (b in 0 until 8) bs = max(bs, outBands[b])
        bass = bs
        spectrum = outBands
    }

    private fun fft() {
        val n = fftSize
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                val tr = fftRe[i]; fftRe[i] = fftRe[j]; fftRe[j] = tr
                val ti = fftIm[i]; fftIm[i] = fftIm[j]; fftIm[j] = ti
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]
                    val wi = -sinT[k]
                    val xr = fftRe[j + half]
                    val xi = fftIm[j + half]
                    val tr = wr * xr - wi * xi
                    val ti = wr * xi + wi * xr
                    fftRe[j + half] = fftRe[j] - tr
                    fftIm[j + half] = fftIm[j] - ti
                    fftRe[j] += tr
                    fftIm[j] += ti
                    k += step
                }
                i += size
            }
            size *= 2
        }
    }
}

/**
 * Efek hardware Android pada audio session ExoPlayer: Equalizer, BassBoost, Virtualizer.
 * Semua dibungkus try/catch karena dukungan berbeda-beda di tiap perangkat/firmware TV.
 */
class HardwareFx {
    private var eq: Equalizer? = null
    private var bass: BassBoost? = null
    private var virt: Virtualizer? = null

    fun attach(sessionId: Int) {
        release()
        if (sessionId == 0) return
        try {
            eq = Equalizer(0, sessionId)
        } catch (e: Throwable) {
            eq = null
        }
        try {
            bass = BassBoost(0, sessionId)
        } catch (e: Throwable) {
            bass = null
        }
        try {
            virt = Virtualizer(0, sessionId)
        } catch (e: Throwable) {
            virt = null
        }
    }

    private fun gainAt(hz: Float, g: List<Float>): Float {
        if (g.size < 5) return 0f
        if (hz <= EQ_CENTER_HZ[0]) return g[0]
        if (hz >= EQ_CENTER_HZ[4]) return g[4]
        for (i in 0 until 4) {
            val a = EQ_CENTER_HZ[i]
            val b = EQ_CENTER_HZ[i + 1]
            if (hz in a..b) {
                val t = ln(hz / a) / ln(b / a)
                return g[i] + (g[i + 1] - g[i]) * t
            }
        }
        return 0f
    }

    fun apply(p: DspParams) {
        eq?.let { e ->
            try {
                val range = e.bandLevelRange
                val minL = range[0].toInt()
                val maxL = range[1].toInt()
                val n = e.numberOfBands.toInt()
                for (b in 0 until n) {
                    val hz = e.getCenterFreq(b.toShort()) / 1000f
                    val level = if (p.useHardwareEq) {
                        (gainAt(hz, p.eqGainsDb) * 100f).toInt().coerceIn(minL, maxL)
                    } else 0
                    e.setBandLevel(b.toShort(), level.toShort())
                }
                e.setEnabled(p.useHardwareEq)
            } catch (t: Throwable) {
                // tidak didukung
            }
        }
        bass?.let { b ->
            try {
                if (b.strengthSupported) b.setStrength(p.bassBoostStrength.coerceIn(0, 1000).toShort())
                b.setEnabled(p.bassBoostStrength > 0)
            } catch (t: Throwable) {
            }
        }
        virt?.let { v ->
            try {
                if (v.strengthSupported) v.setStrength(p.virtualizerStrength.coerceIn(0, 1000).toShort())
                v.setEnabled(p.virtualizerStrength > 0)
            } catch (t: Throwable) {
            }
        }
    }

    fun release() {
        try { eq?.release() } catch (t: Throwable) { }
        try { bass?.release() } catch (t: Throwable) { }
        try { virt?.release() } catch (t: Throwable) { }
        eq = null
        bass = null
        virt = null
    }
}
