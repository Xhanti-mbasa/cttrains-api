package za.co.cttrains.core

/**
 * Read-only balance checks for Cape Town transit cards held against the phone.
 *
 * Every command sent here is a read or a selection. Nothing writes to a card, no
 * operator keys are used, and the card number is never requested, so nothing
 * identifying leaves the card.
 */
fun interface CardTransport {
    /** Sends one ISO 7816-4 command APDU and returns the response including SW1 SW2. */
    fun transceive(command: ByteArray): ByteArray
}

enum class CardOperator { MYCITI, GOLDEN_ARROW, UNKNOWN }

enum class CardGeneration { MYCONNECT_EMV, MYCONNECT_DESFIRE, OTHER }

sealed interface CardReadResult {
    /** A balance read straight from the card. [cents] is the Mover balance in South African cents. */
    data class Balance(val operator: CardOperator, val generation: CardGeneration, val cents: Long, val readAtMillis: Long) : CardReadResult {
        val rands: String get() = "R%d.%02d".format(cents / 100, cents % 100)
    }
    /** The card was recognised but its balance cannot be read without operator secrets. */
    data class Unsupported(val operator: CardOperator, val generation: CardGeneration, val reason: String) : CardReadResult
    /** Not a card CT Trains knows how to read. */
    data class NotTransitCard(val reason: String) : CardReadResult
    /** The card moved away or answered unexpectedly. Trying again usually works. */
    data class Failed(val reason: String) : CardReadResult
}

object TransitCardReader {
    /** MyCiTi's own application on legacy Absa-issued myconnect EMV cards. */
    internal val MYCONNECT_EMV_AID = hex("A0000000041010D7100050")
    /** ISO DF name of the MyCiTi application on new MIFARE DESFire EV2 myconnect cards. */
    internal val MYCONNECT_DESFIRE_DF = hex("A00000039656434103F015400000000B")
    private const val TAG_MOVER_BALANCE = 0x9F76

    fun read(card: CardTransport, now: () -> Long = System::currentTimeMillis): CardReadResult = try {
        readLegacyMyConnect(card, now)
            ?: detectDesfireMyConnect(card)
            ?: CardReadResult.NotTransitCard("This isn't a MyCiTi myconnect card. Golden Arrow Gold Card reading is still being researched.")
    } catch (e: java.io.IOException) {
        CardReadResult.Failed("The card moved away before it finished reading. Hold it still against the back of the phone.")
    } catch (e: CardProtocolException) {
        CardReadResult.Failed(e.message ?: "The card answered unexpectedly.")
    }

    private fun readLegacyMyConnect(card: CardTransport, now: () -> Long): CardReadResult? {
        val selected = card.transceive(selectByName(MYCONNECT_EMV_AID))
        if (!selected.isOk()) return null
        // Some cards answer GET DATA straight after SELECT. Only start a processing session
        // if the card says it needs one, which is the same sequence the official app uses.
        var data = card.transceive(GET_MOVER_BALANCE)
        if (data.sw() == 0x6985 || data.sw() == 0x6986) {
            val gpo = card.transceive(GET_PROCESSING_OPTIONS)
            if (!gpo.isOk()) throw CardProtocolException("The myconnect card refused the balance request.")
            data = card.transceive(GET_MOVER_BALANCE)
        }
        if (!data.isOk()) throw CardProtocolException("The myconnect card didn't return a balance (status ${"%04X".format(data.sw())}).")
        val cents = moverBalanceCents(data.body())
            ?: throw CardProtocolException("The myconnect card returned a balance in an unknown format.")
        return CardReadResult.Balance(CardOperator.MYCITI, CardGeneration.MYCONNECT_EMV, cents, now())
    }

    private fun detectDesfireMyConnect(card: CardTransport): CardReadResult? {
        val selected = card.transceive(selectByName(MYCONNECT_DESFIRE_DF))
        if (!selected.isOk()) return null
        return CardReadResult.Unsupported(
            CardOperator.MYCITI, CardGeneration.MYCONNECT_DESFIRE,
            "This is a new-generation myconnect card. MyCiTi locks its balance with a key only their systems hold, so check it at a station card reader or kiosk.",
        )
    }

    /**
     * Parses the GET DATA 9F76 response body. The balance is two big-endian bytes in
     * cents at value offset 8 (raw offset 11 when the tag header is included).
     */
    internal fun moverBalanceCents(body: ByteArray): Long? {
        if (body.size >= 3 && body.u(0) == 0x9F && body.u(1) == 0x76) {
            val len = body.u(2)
            if (body.size < 3 + len) return null
            val value = body.copyOfRange(3, 3 + len)
            if (value.size < 10) return null
            return ((value.u(8) shl 8) or value.u(9)).toLong()
        }
        // Unwrapped answers keep the official app's raw offset (11, 12).
        if (body.size < 13) return null
        return ((body.u(11) shl 8) or body.u(12)).toLong()
    }

    internal fun selectByName(name: ByteArray): ByteArray =
        byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, name.size.toByte()) + name + byteArrayOf(0x00)

    internal val GET_PROCESSING_OPTIONS = hex("80A8000002830000")
    internal val GET_MOVER_BALANCE = byteArrayOf(0x80.toByte(), 0xCA.toByte(), (TAG_MOVER_BALANCE shr 8).toByte(), (TAG_MOVER_BALANCE and 0xFF).toByte(), 0x00)

    internal fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.u(i: Int) = this[i].toInt() and 0xFF
    private fun ByteArray.sw(): Int = if (size < 2) -1 else (u(size - 2) shl 8) or u(size - 1)
    private fun ByteArray.isOk() = sw() == 0x9000
    private fun ByteArray.body() = copyOfRange(0, maxOf(0, size - 2))
}

class CardProtocolException(message: String) : Exception(message)
