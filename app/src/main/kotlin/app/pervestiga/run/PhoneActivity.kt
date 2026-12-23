package app.pervestiga.run

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * What a `phone` command needs a person for (PhoneActions.kt): Android's own question about a permission, a photo
 * to take, or whether the Assistant may. Nothing of its own shows; the question sits over whatever was open.
 */
class PhoneActivity : ComponentActivity() {
    private val id by lazy { intent.getIntExtra("id", 0) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got -> done(got.values.any { it }) }
    private val photo = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> done(r.resultCode == RESULT_OK) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // turned while the question was open: its answer still comes
        val words = intent.getStringExtra("question")
        val names = intent.getStringArrayExtra("permissions")
        val to = intent.getStringExtra("photo")
        when {
            words != null -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("The Assistant wants to $words").setMessage("It asked from the note it is working in. This is for this time only.")
                .setPositiveButton("Allow") { _, _ -> done(true) }.setNegativeButton("Don’t allow") { _, _ -> done(false) }.setOnCancelListener { done(false) }.show()
            names != null -> permission.launch(names)
            to != null -> runCatching {
                photo.launch(Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, Uri.parse(to)).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { done(false) }
            else -> finish()
        }
    }

    private fun done(ok: Boolean) {
        waiting.remove(id)?.complete(ok)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) waiting.remove(id)?.complete(false)
    }

    companion object {
        private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
        private val next = java.util.concurrent.atomic.AtomicInteger(1)

        suspend fun ask(context: Context, show: (Intent) -> Unit, fill: Intent.() -> Unit): Boolean {
            val id = next.getAndIncrement()
            val answer = CompletableDeferred<Boolean>()
            waiting[id] = answer
            try {
                show(Intent(context, PhoneActivity::class.java).putExtra("id", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS).apply(fill))
                return answer.await()
            } finally { waiting.remove(id) }
        }
    }
}
