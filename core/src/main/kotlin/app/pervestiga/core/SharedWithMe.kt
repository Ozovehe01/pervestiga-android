package app.pervestiga.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SharedWithMe(
    @SerialName("note_id") val noteId: String,
    val title: String,
    val outcome: String? = null,
    val token: String,
    val author: String? = null,
    @SerialName("added_at") val addedAt: String,
    /** An invitation not answered yet (Accept / Decline). */
    val pending: Boolean = false,
)
