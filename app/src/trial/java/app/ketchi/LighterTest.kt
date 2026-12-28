package app.ketchi

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import java.io.File
import kotlin.concurrent.thread

/** Measures the smaller copy: am start -n app.ketchi.test/app.ketchi.LighterTest --es movie PATH --ei part 40. Only in test builds. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LighterTest : Activity() {
    private var copy: LighterCopy? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val copy = LighterCopy(this, Uri.fromFile(File(intent.getStringExtra("movie")!!)), 97 * 60_000L) { android.util.Log.i("KetChiLighter", "gave up") }
        this.copy = copy
        thread { File(copy.folder, "want").writeText(intent.getIntExtra("part", 0).toString()) }
    }

    override fun onDestroy() {
        copy?.close()
        super.onDestroy()
    }
}
