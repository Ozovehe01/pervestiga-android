package app.pervestiga.run

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Android 10 and earlier's own question about the phone's files, over whatever is open (PhoneActions.kt). Nothing of its own shows. */
class PhoneActivity : ComponentActivity() {
    private val id by lazy { intent.getIntExtra("id", 0) }
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { done(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // turned while the question was open: its answer still comes
        intent.getStringExtra("permission")?.let(permission::launch) ?: finish()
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
        private val next = AtomicInteger(1)

        suspend fun ask(context: Context, show: (Intent) -> Unit, permission: String): Boolean {
            val id = next.getAndIncrement()
            val answer = CompletableDeferred<Boolean>()
            waiting[id] = answer
            try {
                show(Intent(context, PhoneActivity::class.java).putExtra("id", id).putExtra("permission", permission).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                return answer.await()
            } finally { waiting.remove(id) }
        }
    }
}
