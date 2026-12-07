package za.co.cttrains.app.nfc

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import za.co.cttrains.core.CardReadResult
import za.co.cttrains.core.CardTransport
import za.co.cttrains.core.TransitCardReader

/** What the tap-to-check sheet should show. */
sealed interface CardScanState {
    data object NoNfc : CardScanState
    data object NfcOff : CardScanState
    data object Idle : CardScanState
    data object Waiting : CardScanState
    data object Reading : CardScanState
    data class Done(val result: CardReadResult) : CardScanState
}

/**
 * Listens for a transit card held against the back of the phone while [start]ed, using
 * NFC reader mode so the card goes to CT Trains instead of a payment app. Reads only:
 * see [TransitCardReader]. Nothing about the card is stored.
 */
class TransitCardScanner(context: Context) {
    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(context.applicationContext)
    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<CardScanState> = _state.asStateFlow()
    private var activity: Activity? = null

    private fun initialState(): CardScanState = when {
        adapter == null -> CardScanState.NoNfc
        !adapter.isEnabled -> CardScanState.NfcOff
        else -> CardScanState.Idle
    }

    /** Starts listening. Call from the visible activity, for example when the sheet opens or in onResume. */
    fun start(activity: Activity) {
        val nfc = adapter ?: run { _state.value = CardScanState.NoNfc; return }
        if (!nfc.isEnabled) { _state.value = CardScanState.NfcOff; return }
        this.activity = activity
        if (_state.value !is CardScanState.Reading) _state.value = CardScanState.Waiting
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
        nfc.enableReaderMode(activity, ::onTag, flags, Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250) })
    }

    /** Stops listening. Call when the sheet closes and in onPause. */
    fun stop() {
        activity?.let { runCatching { adapter?.disableReaderMode(it) } }
        activity = null
        if (_state.value is CardScanState.Waiting || _state.value is CardScanState.Reading) _state.value = initialState()
    }

    /** Returns to waiting for another card after a result. */
    fun again() {
        val a = activity
        if (a != null) _state.value = CardScanState.Waiting else _state.value = initialState()
    }

    /** Called by Android on its NFC thread, so the blocking card exchange happens off the main thread. */
    private fun onTag(tag: Tag) {
        val isoDep = IsoDep.get(tag) ?: run {
            _state.value = CardScanState.Done(CardReadResult.NotTransitCard("This card doesn't use the chip type MyCiTi cards use. Golden Arrow Gold Card reading is still being researched."))
            return
        }
        _state.value = CardScanState.Reading
        val result = try {
            isoDep.connect()
            isoDep.timeout = 2_000
            TransitCardReader.read(IsoDepTransport(isoDep))
        } catch (e: java.io.IOException) {
            CardReadResult.Failed("The card moved away before it finished reading. Hold it still against the back of the phone.")
        } catch (e: SecurityException) {
            CardReadResult.Failed("The card moved away before it finished reading. Try again.")
        } finally {
            runCatching { isoDep.close() }
        }
        _state.value = CardScanState.Done(result)
    }

    private class IsoDepTransport(private val isoDep: IsoDep) : CardTransport {
        override fun transceive(command: ByteArray): ByteArray = isoDep.transceive(command)
    }
}
