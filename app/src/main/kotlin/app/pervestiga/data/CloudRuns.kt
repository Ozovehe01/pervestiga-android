package app.pervestiga.data

import android.content.Context

/** The runs in the cloud of cells the account doesn't have, by cell, with the code each is of: how a run is found again after the app was closed. */
object CloudRuns {
    private val prefs get() = PhoneStore.context.getSharedPreferences("cloud_runs", Context.MODE_PRIVATE)

    fun keep(cellId: String, runId: String, codeHash: String) = prefs.edit().putString(cellId, "$runId $codeHash").apply()

    fun of(cellId: String): Pair<String, String>? = prefs.getString(cellId, null)?.split(' ')?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun drop(runId: String) {
        val edit = prefs.edit()
        prefs.all.forEach { (cell, v) -> if ((v as? String)?.substringBefore(' ') == runId) edit.remove(cell) }
        edit.apply()
    }
}
