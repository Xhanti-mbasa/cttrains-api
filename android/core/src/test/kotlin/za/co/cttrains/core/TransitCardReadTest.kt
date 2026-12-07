package za.co.cttrains.core

import org.junit.Assert.*
import org.junit.Test
import za.co.cttrains.core.TransitCardReader.hex

class TransitCardReadTest {
    /** A scripted card: answers each command by its leading bytes and records what was sent. */
    private class FakeCard(private val answers: Map<String, String>) : CardTransport {
        val sent = mutableListOf<String>()
        override fun transceive(command: ByteArray): ByteArray {
            val c = command.joinToString("") { "%02X".format(it) }
            sent += c
            val key = answers.keys.firstOrNull { c.startsWith(it) } ?: return hex("6A82")
            return hex(answers.getValue(key))
        }
    }

    private val selectEmv = "00A404000BA0000000041010D710005000"
    private val selectDesfire = "00A4040010A00000039656434103F015400000000B00"
    // 9F76, length 10, balance 0x1F40 = 8000 cents at value offset 8.
    private val balanceAnswer = "9F760A00000000000000001F409000"

    @Test fun `select commands match the official app byte for byte`() {
        assertEquals(selectEmv, TransitCardReader.selectByName(TransitCardReader.MYCONNECT_EMV_AID).toHex())
        assertEquals(selectDesfire, TransitCardReader.selectByName(TransitCardReader.MYCONNECT_DESFIRE_DF).toHex())
        assertEquals("80CA9F7600", TransitCardReader.GET_MOVER_BALANCE.toHex())
    }

    @Test fun `legacy myconnect balance is read without a processing session when the card allows it`() {
        val card = FakeCard(mapOf(selectEmv to "9000", "80CA9F76" to balanceAnswer))
        val r = TransitCardReader.read(card) { 42L } as CardReadResult.Balance
        assertEquals(8000L, r.cents); assertEquals("R80.00", r.rands)
        assertEquals(CardGeneration.MYCONNECT_EMV, r.generation); assertEquals(42L, r.readAtMillis)
        assertFalse(card.sent.any { it.startsWith("80A8") })
    }

    @Test fun `legacy card that needs a processing session gets one and then the balance`() {
        var asked = 0
        val card = object : CardTransport {
            val sent = mutableListOf<String>()
            override fun transceive(command: ByteArray): ByteArray {
                val c = command.toHex(); sent += c
                return when {
                    c == selectEmv -> hex("9000")
                    c.startsWith("80CA9F76") -> if (asked++ == 0) hex("6985") else hex(balanceAnswer)
                    c.startsWith("80A8") -> hex("7710820200009404080101009000")
                    else -> hex("6A82")
                }
            }
        }
        val r = TransitCardReader.read(card) as CardReadResult.Balance
        assertEquals(8000L, r.cents)
        assertEquals(1, card.sent.count { it.startsWith("80A8") })
    }

    @Test fun `reader never asks for the card number or writes`() {
        val card = FakeCard(mapOf(selectEmv to "9000", "80CA9F76" to balanceAnswer))
        TransitCardReader.read(card)
        // READ RECORD (B2), UPDATE BINARY/RECORD (D6/DC), DESFire write/credit/debit/commit (3D/0C/DC/C7) and auth (71/AA/1A).
        val forbidden = listOf("00B2", "00D6", "00DC", "903D", "900C", "90DC", "90C7", "9071", "90AA", "901A")
        assertTrue(card.sent.none { s -> forbidden.any { s.startsWith(it) } })
    }

    @Test fun `new desfire myconnect card is recognised but not unlocked`() {
        val card = FakeCard(mapOf(selectDesfire to "9000"))
        val r = TransitCardReader.read(card) as CardReadResult.Unsupported
        assertEquals(CardGeneration.MYCONNECT_DESFIRE, r.generation)
        assertTrue(card.sent.none { it.startsWith("9071") || it.startsWith("90AA") || it.startsWith("90AD") })
    }

    @Test fun `bank cards and other tags are not transit cards`() {
        assertTrue(TransitCardReader.read(FakeCard(emptyMap())) is CardReadResult.NotTransitCard)
    }

    @Test fun `card pulled away mid-read is a retryable failure`() {
        val card = CardTransport { throw java.io.IOException("Tag was lost.") }
        assertTrue(TransitCardReader.read(card) is CardReadResult.Failed)
    }

    @Test fun `balance parsing handles wrapped and short answers`() {
        assertEquals(8000L, TransitCardReader.moverBalanceCents(hex("9F760A00000000000000001F40")))
        assertEquals(255L, TransitCardReader.moverBalanceCents(hex("00000000000000000000000000FF".substring(2))))
        assertNull(TransitCardReader.moverBalanceCents(hex("9F7602FFFF")))
        assertNull(TransitCardReader.moverBalanceCents(hex("9F760A0000")))
        val card = FakeCard(mapOf(selectEmv to "9000", "80CA9F76" to "9F76020001" + "9000"))
        assertTrue(TransitCardReader.read(card) is CardReadResult.Failed)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02X".format(it) }
}
