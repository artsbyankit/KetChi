package app.ketchi

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.io.File
import java.io.IOException

/** Whether this phone needs KetChi to go easy on it: smaller call pictures and calmer effects. */
object Strength {
    private const val KEY = "goEasy"
    private const val FAST_KHZ = 2_600_000L
    private const val LITTLE_MEMORY = 4_500_000_000L

    /** Found out once, as the phone doesn't change. */
    @Volatile
    private var slow: Boolean? = null

    fun goEasy(context: Context): Boolean {
        val kept = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE)
        if (kept.contains(KEY)) return kept.getBoolean(KEY, false)
        if (context.getSystemService(PowerManager::class.java).isPowerSaveMode) return true
        return slow ?: isSlow(context).also { slow = it }
    }

    /** The viewer knows better. */
    fun choose(context: Context, goEasy: Boolean) =
        context.getSharedPreferences("ketchi", Context.MODE_PRIVATE).edit().putBoolean(KEY, goEasy).apply()

    private fun isSlow(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        if (manager.isLowRamDevice || memory.totalMem < LITTLE_MEMORY) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Build.VERSION.MEDIA_PERFORMANCE_CLASS >= Build.VERSION_CODES.S) return false
        val fastest = (0 until Runtime.getRuntime().availableProcessors()).maxOf(::speed)
        return fastest in 1 until FAST_KHZ // 0 when the phone doesn't say
    }

    private fun speed(core: Int): Long = try {
        File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull() ?: 0
    } catch (_: IOException) {
        0
    } catch (_: SecurityException) {
        0
    }
}
