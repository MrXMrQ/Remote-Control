package de.mrxmrq.remotecontrol.core.network.connection

import de.mrxmrq.remotecontrol.core.data.Endpoint
import de.mrxmrq.remotecontrol.core.data.PairedHost
import de.mrxmrq.remotecontrol.core.network.discovery.DiscoveredHost
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class TargetsTest {
    private val id = "ab".repeat(32)
    private val old = InetAddress.getByName("192.168.178.20")
    private val new = InetAddress.getByName("192.168.178.31")

    @Test
    fun usesTheLastAddressBeforeMdnsAnswers() {
        val pin = PairedHost(id, "PC", Endpoint("192.168.178.20", 47820))

        val targets = targets(listOf(pin), emptyList())

        assertEquals(listOf(Target(pin, listOf(old), 47820, remembered = true)), targets)
    }

    @Test
    fun skipsTheLastAddressWhenMdnsReportsIt() {
        val pin = PairedHost(id, "PC", Endpoint("192.168.178.20", 47820))

        val targets = targets(listOf(pin), listOf(found(old)))

        assertEquals(listOf(Target(pin, listOf(old), 47820, remembered = false)), targets)
    }

    @Test
    fun triesMdnsFirstWhenTheAddressChanged() {
        val pin = PairedHost(id, "PC", Endpoint("192.168.178.20", 47820))

        val targets = targets(listOf(pin), listOf(found(new)))

        assertEquals(
            listOf(
                Target(pin, listOf(new), 47820, remembered = false),
                Target(pin, listOf(old), 47820, remembered = true)
            ),
            targets
        )
    }

    @Test
    fun ignoresHostsThatAreNotPaired() {
        val pin = PairedHost(id, "PC")
        val other = found(new).copy(id = "cd".repeat(32))

        assertEquals(emptyList<Target>(), targets(listOf(pin), listOf(other)))
    }

    private fun found(address: InetAddress) =
        DiscoveredHost(id, "PC", listOf(address), 47820, 47820, 1)
}
