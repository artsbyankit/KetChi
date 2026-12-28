package app.ketchi.tv

import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

class MoviesScreen(tv: MainActivity) : Screen(tv) {
    override val sky = R.drawable.sky_low

    private val here = tab(R.string.movies_here, partner = false)
    private val theirs = tab(R.string.movies_partner, partner = true)
    override val first = here

    private fun tab(name: Int, partner: Boolean) =
        tv.button(tv.getString(name)) { show(partner) }.apply { setBackgroundResource(R.drawable.bare) }

    private val cards = Cards()
    private val grid = Grid(tv).apply {
        layoutManager = GridLayoutManager(tv, 3)
        adapter = cards
        itemAnimator = null
        clipToPadding = false
        setPadding(tv.dp(48 - GAP), tv.dp(8), tv.dp(48 - GAP), tv.dp(27))
        isFocusable = false
    }
    private val note = tv.words("", 22f, quiet = true).apply {
        gravity = Gravity.CENTER
        maxWidth = tv.dp(640)
    }
    private val action = tv.button("") { act() }
    private val bunny = ImageView(tv).apply {
        setImageResource(R.drawable.logo)
        setBackgroundResource(R.drawable.logo_small)
        setPadding(tv.dp(18), tv.dp(18), tv.dp(18), tv.dp(18))
        layoutParams = LinearLayout.LayoutParams(tv.dp(120), tv.dp(120))
    }
    private val empty = tv.column(bunny, note, action, gap = 22).apply {
        gravity = Gravity.CENTER
        setPadding(0, 0, 0, tv.dp(48))
    }

    private val header = tv.row(
        tv.words(tv.getString(R.string.movies_title), 40f).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
        here,
        theirs,
        gap = 18,
    ).apply { setPadding(tv.dp(48), tv.dp(30), tv.dp(48), tv.dp(10)) }

    override val view = LinearLayout(tv).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(
            FrameLayout(tv).apply {
                addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f),
        )
    }

    private var partner = false
    private var found: List<Movie>? = null
    private var closed = false
    private val background = Executors.newSingleThreadExecutor { work ->
        Thread(work, "movies").apply { priority = Thread.MIN_PRIORITY } // the remote comes first
    }
    private val pictures = LruCache<Movie, Bitmap>(18)

    override fun onShown() = if (found == null) look() else {
        show(partner)
        cards.showPlaces()
    }

    private fun look() {
        found = null
        show(partner)
        if (!tv.movies.mayLook()) return
        background.execute {
            val all = tv.movies.all()
            tv.runOnUiThread {
                if (closed) return@runOnUiThread
                found = all
                show(partner)
                if (!tv.isOnTop(this)) return@runOnUiThread
                // The button they pressed may be gone now. And whoever hasn't moved yet wants a movie.
                if (tv.currentFocus == null) here.requestFocus()
                if (here.isFocused) grid.post { grid.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
            }
        }
    }

    private fun act() = if (tv.movies.mayLook()) look() else tv.askForMovies { if (!closed) look() }

    private fun show(partner: Boolean) {
        this.partner = partner
        here.isSelected = !partner
        theirs.isSelected = partner
        // As a second screen, this TV has the phone in between, which can't pass on the partner's movie yet.
        val theirs = if (tv.live.isPaired && !tv.live.isSecondScreen && !tv.live.partnerIsWeb) listOf(Movie.theirs(tv, tv.live.theirs?.name)) else emptyList()
        val movies = if (partner) theirs else found.orEmpty()
        cards.show(movies)
        grid.visibility = if (movies.isEmpty()) View.GONE else View.VISIBLE
        val may = tv.movies.mayLook()
        // Looking usually takes a moment too short to say so.
        val looking = may && found == null && !partner
        empty.removeCallbacks(sayLooking)
        empty.visibility = if (movies.isEmpty() && !looking) View.VISIBLE else View.GONE
        if (looking) empty.postDelayed(sayLooking, 700)
        note.setText(if (partner && tv.live.isSecondScreen) R.string.movies_theirs_second else if (partner && tv.live.partnerIsWeb) R.string.movies_theirs_web else if (partner) R.string.movies_theirs_none else if (!may) R.string.movies_ask else if (found == null) R.string.movies_looking else R.string.movies_none)
        action.setText(if (may) R.string.movies_again else R.string.movies_allow)
        action.visibility = if (partner || may && found == null) View.GONE else View.VISIBLE
    }

    private val sayLooking = Runnable { empty.visibility = View.VISIBLE }

    private fun choose(movie: Movie) = tv.open(PlayerScreen(tv, movie))

    override fun onClosed() {
        closed = true
        background.shutdownNow()
    }

    /** Left and right stay among the movies, and don't jump up to the tabs. */
    private class Grid(context: Context) : RecyclerView(context) {
        override fun focusSearch(focused: View, direction: Int): View? {
            val next = super.focusSearch(focused, direction)
            val sideways = direction == FOCUS_LEFT || direction == FOCUS_RIGHT
            return if (sideways && (next == null || findContainingItemView(next) == null)) focused else next
        }
    }

    private class Card(
        view: View, val frame: View, val picture: ImageView, val name: TextView, val details: TextView, val seen: TimeBar,
    ) : RecyclerView.ViewHolder(view)

    private inner class Cards : RecyclerView.Adapter<Card>() {
        private var movies = emptyList<Movie>()

        fun show(new: List<Movie>) {
            // Drawing the same ones again would take the remote away from the one it is on.
            val same = new.map { it.uri to it.file } == movies.map { it.uri to it.file }
            movies = new
            if (same) return
            @Suppress("NotifyDataSetChanged") // it's a different list, not a changed one
            notifyDataSetChanged()
        }

        /** They may have watched one in the meantime. */
        fun showPlaces() {
            for (index in 0 until grid.childCount) {
                val card = grid.getChildViewHolder(grid.getChildAt(index)) as Card
                movies.getOrNull(card.bindingAdapterPosition)?.let { showPlace(card, it) }
            }
        }

        private fun showPlace(card: Card, movie: Movie) {
            val part = tv.places.part(movie)
            card.seen.visibility = if (part > 0.005f) View.VISIBLE else View.GONE
            card.seen.part = part
        }

        override fun getItemCount() = movies.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Card {
            val picture = ImageView(tv)
            val seen = TimeBar(tv, knob = false)
            val frame = FrameLayout(tv).apply {
                setBackgroundResource(R.drawable.picture)
                foreground = tv.getDrawable(R.drawable.ring)
                clipToOutline = true
                isDuplicateParentStateEnabled = true // Android wants to know this before it's added
                addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(seen, FrameLayout.LayoutParams(MATCH_PARENT, tv.dp(6), Gravity.BOTTOM).apply {
                    setMargins(tv.dp(14), 0, tv.dp(14), tv.dp(12))
                })
            }
            val name = tv.words("", 20f).apply {
                setTextColor(tv.getColorStateList(R.color.on_card))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isDuplicateParentStateEnabled = true
            }
            val details = tv.words("", 18f, quiet = true).apply { maxLines = 1 }
            val card = LinearLayout(tv).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                isFocusable = true
                isClickable = true
                addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, tv.dp(151)))
                addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(tv.dp(4), tv.dp(10), tv.dp(4), 0) })
                addView(details, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { marginStart = tv.dp(4) })
                Motion.giveLife(this, 1.05f)
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    setMargins(tv.dp(GAP), tv.dp(8), tv.dp(GAP), tv.dp(12))
                }
            }
            return Card(card, frame, picture, name, details, seen)
        }

        override fun onBindViewHolder(card: Card, position: Int) {
            val movie = movies[position]
            card.name.text = movie.title
            card.details.text = listOfNotNull(movie.year, tv.lengthOf(movie.duration).takeIf { movie.duration > 0 }).joinToString(" · ")
            card.itemView.contentDescription = "${card.name.text}, ${card.details.text}"
            card.itemView.setOnClickListener { choose(movie) }
            showPlace(card, movie)
            card.picture.tag = movie // read from the other thread too, where a moment late does no harm
            showPicture(card, pictures[movie])
            if (movie.uri == null || pictures[movie] != null) return
            background.execute {
                if (card.picture.tag !== movie) return@execute // scrolled past already
                val picture = tv.movies.picture(movie) ?: return@execute
                tv.runOnUiThread {
                    pictures.put(movie, picture)
                    if (card.picture.tag === movie) Motion.turnInto(card.picture) { showPicture(card, picture) }
                }
            }
        }

        /** Until there is one, the bunny keeps its place. */
        private fun showPicture(card: Card, picture: Bitmap?) = card.picture.run {
            val space = if (picture == null) tv.dp(44) else 0
            setPadding(space, space, space, space)
            scaleType = if (picture == null) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            animate().cancel()
            alpha = 1f
            imageAlpha = if (picture == null) 90 else 255
            if (picture == null) setImageResource(R.drawable.logo) else setImageBitmap(picture)
        }
    }

    private companion object {
        const val GAP = 11
    }
}
