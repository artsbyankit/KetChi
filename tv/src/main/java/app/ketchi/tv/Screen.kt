package app.ketchi.tv

import android.view.KeyEvent
import android.view.View

/** One page on the TV. The [MainActivity] keeps them in a pile, and Back takes the top one away. */
abstract class Screen(protected val tv: MainActivity) {
    abstract val view: View

    /** Where the remote starts. */
    abstract val first: View

    /** Nothing behind it can be seen. */
    open val coversAll = false

    /** What is behind it, unless it [coversAll]. */
    open val sky = R.drawable.sky

    /** On top now, for the first time or again. */
    open fun onShown() {}

    /** Something about the connection to the phone has changed. */
    open fun onLink() {}

    /** The viewer went to another app or turned the TV off. */
    open fun onLeft() {}

    /** Another screen is on top now. */
    open fun onHidden() {}

    /** Gone for good. */
    open fun onClosed() {}

    /** Whether Back did something here, so the screen stays. */
    open fun onBack() = false

    /** Sees each button of the remote before anything else does. */
    open fun onKey(event: KeyEvent) = false
}
