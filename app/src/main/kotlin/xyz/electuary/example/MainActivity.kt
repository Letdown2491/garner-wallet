package xyz.electuary.example

import android.Manifest
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import xyz.electuary.Network
import xyz.electuary.Payment
import xyz.electuary.SendAmount
import xyz.electuary.WalletException
import xyz.electuary.newPhrase
import xyz.electuary.newWalletBirthday

enum class Screen { HOME, NEW_PHRASE, RESTORE, RECEIVE, SEND, REVIEW, SETTINGS }

/** What has to outlive a rotation: the screen, and work that's half done. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val repo = (app as ExampleApp).repo
    var screen by mutableStateOf(Screen.HOME)
        private set
    var busy by mutableStateOf(false)
        private set

    /** The result of the last action, good or bad. */
    var message by mutableStateOf<String?>(null)
    var phrase by mutableStateOf<ByteArray?>(null)
        private set
    var payment by mutableStateOf<Payment?>(null)
        private set

    fun show(next: Screen) {
        if (busy) return
        phrase?.fill(0)
        phrase = if (next == Screen.NEW_PHRASE) newPhrase() else null
        if (next != Screen.REVIEW) payment = null
        message = null
        screen = next
    }

    /** Run [block] unless something else is running, and show what goes wrong. */
    private fun act(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: e.toString()
            } finally {
                busy = false
            }
        }
    }

    private fun goTo(next: Screen) {
        busy = false
        show(next)
    }

    fun create(activity: FragmentActivity, network: Network) = act {
        val phrase = phrase ?: return@act
        if (protect(activity)) {
            repo.add(phrase, network, newWalletBirthday(network))
            goTo(Screen.HOME)
        }
    }

    fun restore(activity: FragmentActivity, typed: String, birthday: ULong?, network: Network) = act {
        val phrase = typed.toByteArray()
        try {
            if (protect(activity)) {
                repo.add(phrase, network, birthday)
                goTo(Screen.HOME)
            }
        } finally {
            phrase.fill(0)
        }
    }

    private suspend fun protect(activity: FragmentActivity): Boolean {
        check(repo.phrases.canProtect()) {
            "Set a screen lock on this phone first. It's what protects the recovery phrase."
        }
        return askOwner(activity, "Protect the recovery phrase")
    }

    fun review(activity: FragmentActivity, address: String, amount: SendAmount) = act {
        if (askOwner(activity, "Sign a payment")) {
            payment = repo.prepare(address, amount)
            goTo(Screen.REVIEW)
        }
    }

    fun send() = act {
        val sending = payment ?: return@act
        try {
            repo.send(sending)
            goTo(Screen.HOME)
            message = "Sent. It's pending until a block includes it."
        } catch (e: WalletException.Unsure) {
            goTo(Screen.HOME)
            message = "The connection dropped, so this may or may not have been sent. Don't pay again: " +
                "it's listed as pending, and Send again is safe."
        }
    }

    fun sendAgain(txid: String) = act {
        repo.sendAgain(txid)
        message = "Sent again."
    }

    fun unlockAndSync(activity: FragmentActivity) = act {
        if (askOwner(activity, "Look for more addresses")) repo.syncUnlocked()
    }

    fun saveServers(text: String) = act {
        repo.servers = text.lines().map(String::trim).filter(String::isNotEmpty)
        message = "Saved."
    }

    fun remove() = act {
        repo.remove()
        goTo(Screen.HOME)
    }

    override fun onCleared() {
        phrase?.fill(0)
    }
}

class MainActivity : FragmentActivity() {
    private val model by viewModels<AppModel>()
    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Keeps the recovery phrase and balance out of screenshots and the recent apps list.
        if (!BuildConfig.DEBUG) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        }
        setContent { ExampleTheme { App(model, this) } }

        // While the app is on screen: catch up, then follow along.
        val repo = model.repo
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repo.view.map { it != null }.distinctUntilChanged().collectLatest { hasWallet ->
                    if (hasWallet) {
                        if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                        repo.startSync()
                        followLive(repo)
                    }
                }
            }
        }
    }
}
