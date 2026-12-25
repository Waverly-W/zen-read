package com.zenread.feature.settings.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.sync.pairing.PairingAccount
import com.zenread.data.sync.pairing.PairingCheck
import com.zenread.data.sync.pairing.PairingProblem
import com.zenread.data.sync.pairing.PairingResult
import com.zenread.data.sync.pairing.PairingScan
import com.zenread.data.sync.pairing.WebPairing
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface PairingStep {
    data object Checking : PairingStep
    data class Blocked(val problem: PairingProblem) : PairingStep

    /** [seen] is the last QR code that was of no use. */
    data class Scanning(val account: PairingAccount, val seen: PairingScan? = null) : PairingStep
    data class Confirming(val account: PairingAccount, val code: PairingScan.Code) : PairingStep
    data class Sending(val account: PairingAccount) : PairingStep
    data class Done(val account: PairingAccount, val result: PairingResult) : PairingStep
}

@HiltViewModel
internal class WebPairingViewModel @Inject constructor(private val pairing: WebPairing) : ViewModel() {
    private val _step = MutableStateFlow<PairingStep>(PairingStep.Checking)
    val step: StateFlow<PairingStep> = _step.asStateFlow()

    init {
        check()
    }

    /** Before the camera opens: whether the web client could use this account at all. */
    fun check() {
        _step.value = PairingStep.Checking
        viewModelScope.launch {
            _step.value = when (val check = pairing.check()) {
                is PairingCheck.Ready -> PairingStep.Scanning(check.account)
                is PairingCheck.Blocked -> PairingStep.Blocked(check.problem)
            }
        }
    }

    /** Called for every camera frame with a code in it, from the camera's thread. */
    fun onScanned(text: String) = _step.update { step ->
        if (step !is PairingStep.Scanning) return@update step
        when (val scan = pairing.parse(text, step.account)) {
            is PairingScan.Code -> PairingStep.Confirming(step.account, scan)
            else -> step.copy(seen = scan)
        }
    }

    fun scanAgain() = _step.update { step ->
        when (step) {
            is PairingStep.Confirming -> PairingStep.Scanning(step.account)
            is PairingStep.Done -> PairingStep.Scanning(step.account)
            else -> step
        }
    }

    fun send() {
        val step = _step.value as? PairingStep.Confirming ?: return
        if (!_step.compareAndSet(step, PairingStep.Sending(step.account))) return
        viewModelScope.launch { _step.value = PairingStep.Done(step.account, pairing.send(step.code, step.account)) }
    }
}
