package app.ketchi

import android.content.Context

/** The partner's own TV, once we have said yes to it. See [Introduction]. */
object PartnersTv {
    /** Whether somebody waits there in a movie. Asks over the network, so not on the main thread. */
    fun waits(context: Context): Boolean {
        val state = place(context) ?: return false
        if (state.reach == Reach.OFFLINE) return false
        val id = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE).getString("clientId", null) ?: return false
        val plan = (lookAtPlan(state.address, state.room, id) as? PlanResult.Known)?.plan
        return plan?.online == true && plan.watching
    }

    fun place(context: Context) =
        if (PhoneLink.knowsDirect(context)) PhoneLink.ofDirect(context).state() as? LinkState.Paired else null
}
