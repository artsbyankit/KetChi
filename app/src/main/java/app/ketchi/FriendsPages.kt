package app.ketchi

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.widget.Toast

/** Connects with friends, lets them into our movie, and visits theirs. */
class FriendsPages(
    private val activity: Activity,
    private val pages: Pages,
    private val codeIn: (String) -> String?,
    private val open: (Intent) -> Unit,
    private val visit: (Friend) -> Unit,
) {
    /** Those who may join the next movie. Only for one evening, so nobody walks in on the two of you. */
    var letIn = emptySet<Int>()
        private set

    fun isLetIn(friend: Friend) = friend.slot in letIn
    fun guests() = if (letIn.isEmpty()) emptyList() else Friends.all(activity).filter(::isLetIn)
    fun closeDoor() {
        letIn = emptySet()
    }

    private var list: Page? = null
    private var listed: Any? = null

    /** The friend we are connecting with right now. */
    private var pairing: Int? = null
    private var page: Page? = null
    private var shown: LinkState? = null
    private var beganAt = 0L

    /** Call it about once a second. */
    fun follow() {
        val slot = pairing
        if (slot != null) return followPairing(slot)
        if (list?.isInFront == true && standing() != listed) show(replace = true)
    }

    private fun standing() = Friends.all(activity).map { Triple(it.slot, it.name, reach(it)) } to letIn

    private fun reach(friend: Friend) = Friends.place(activity, friend.slot)?.reach

    fun show(replace: Boolean = false) {
        listed = standing()
        val friends = Friends.all(activity)
        val new = Page(pages, text(R.string.friends_title), text(R.string.friends_text))
        for (friend in friends) {
            val there = reach(friend) != Reach.OFFLINE
            val detail = if (isLetIn(friend)) text(R.string.friend_is_let_in, friend.name) else text(if (there) R.string.friend_connected else R.string.friend_away)
            new.item(friend.name, detail, stay = true) { show(friend) }
        }
        if (friends.size < Friends.MOST) {
            new.item(text(R.string.friend_new), text(R.string.friend_new_text), stay = true) { askForName { PhoneLink.ofFriend(activity, it).invite(); begin(it) } }
            new.item(text(R.string.friend_type), text(R.string.friend_type_text), stay = true) { askForName(::askForCode) }
        }
        list = new
        new.show(replace)
    }

    private fun show(friend: Friend, replace: Boolean = false) {
        val new = Page(pages, friend.name)
        if (isLetIn(friend)) {
            new.item(text(R.string.friend_is_let_in, friend.name), text(R.string.friend_let_in_not), stay = true) {
                letIn -= friend.slot
                show(friend, replace = true)
            }
        } else {
            new.item(text(R.string.friend_let_in, friend.name), text(R.string.friend_let_in_text), stay = true) {
                if (PhoneLink.of(activity).state() !is LinkState.Paired) return@item say(R.string.friends_need_bunny)
                letIn += friend.slot
                show(friend, replace = true)
            }
        }
        new.item(text(R.string.friend_visit, friend.name), text(R.string.friend_visit_text), stay = true) {
            pages.closeAll()
            visit(friend)
        }
        new.holdCorner(R.string.friend_forget, Contents.HOLD_TO_FORGET_MS, tapped = { say(R.string.friend_forget) }) {
            letIn -= friend.slot
            Friends.forget(activity, friend.slot)
            say(R.string.friend_forgotten)
        }
        new.show(replace)
    }

    // ---- Connecting ----

    private fun askForName(then: (Int) -> Unit) {
        val slot = Friends.freeSlot(activity) ?: return
        val type = InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
        Sheet(activity, R.string.friend_name, R.string.friend_name_text)
            .field("", R.string.friend_name_hint, type, R.string.friend_name_yes) { name ->
                if (name.isBlank()) return@field false
                Friends.rename(activity, slot, name)
                then(slot)
                true
            }.show()
    }

    private fun askForCode(slot: Int) {
        val copied = activity.getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 && it.description.hasMimeType("text/*") }
            ?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
        val type = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        Sheet(activity, R.string.friend_type)
            .field(codeIn(copied).orEmpty(), R.string.code_hint, type, R.string.code_yes, code = true) { typed ->
                val code = codeIn(typed)
                if (code != null) {
                    PhoneLink.ofFriend(activity, slot).join(code)
                    begin(slot)
                } else {
                    say(R.string.bad_code)
                }
                code != null
            }.show()
    }

    private fun begin(slot: Int) {
        pairing = slot
        PairingService.friend = slot
        page = null
        beganAt = SystemClock.elapsedRealtime()
        followPairing(slot)
    }

    private fun followPairing(slot: Int) {
        val link = PhoneLink.ofFriend(activity, slot)
        val state = link.state()
        if (page == null) {
            // The link has just been asked, and may need a moment.
            if (state.isPairing) return showPairing(slot, state, replace = false)
            if (state is LinkState.Paired || SystemClock.elapsedRealtime() - beganAt > BEGINS_WITHIN_MS) end()
            return
        }
        if (page?.isInFront != true) {
            if (state.isPairing) link.cancel() // they went back
            return end()
        }
        when {
            state is LinkState.Paired || state == LinkState.Alone -> {
                pages.back()
                end()
            }
            state != shown -> showPairing(slot, state, replace = true)
        }
    }

    private fun end() {
        pairing = null
        PairingService.friend = null
        page = null
        shown = null
        if (list?.isInFront == true) show(replace = true)
    }

    private fun showPairing(slot: Int, state: LinkState, replace: Boolean) {
        val link = PhoneLink.ofFriend(activity, slot)
        val new = when (state) {
            is LinkState.Inviting -> {
                val code = "${state.code.take(4)} ${state.code.drop(4)}"
                Page(pages, text(R.string.friend_code_title, Friends.name(activity, slot)), text(R.string.friend_code_text))
                    .large(code)
                    .primary(R.string.pair_send, stay = true) {
                        val words = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text(R.string.friend_send_text, code))
                        open(Intent.createChooser(words, null))
                    }
                    .item(text(R.string.pair_copy), stay = true) {
                        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(text(R.string.pair_code_title), state.code))
                        say(R.string.pair_copied)
                    }
            }
            is LinkState.Asked -> Page(pages, text(R.string.friend_asked_title), text(R.string.pair_asked_text))
                .large(state.pictures)
                .primary(R.string.pair_yes, stay = true) { link.answer(true) }
                .secondary(R.string.pair_no, stay = true) { link.answer(false) }
            is LinkState.AwaitingYes -> Page(pages, text(R.string.friend_waiting), text(R.string.friend_waiting_text)).large(state.pictures)
            is LinkState.Failed -> {
                val why = when (state.reason) {
                    "notFound" -> R.string.friend_not_found
                    "refused" -> R.string.friend_refused
                    else -> R.string.pair_lost
                }
                Page(pages, text(R.string.pair_failed), text(why)).primary(R.string.pair_again, stay = true) { link.cancel() }
            }
            else -> Page(pages, text(R.string.friend_looking), text(R.string.pair_looking_text))
        }
        page = new
        shown = state
        new.show(replace)
    }

    private fun say(words: Int) = Toast.makeText(activity, words, Toast.LENGTH_LONG).show()
    private fun text(id: Int, vararg with: Any) = activity.getString(id, *with)

    private companion object {
        const val BEGINS_WITHIN_MS = 5_000L
    }
}
