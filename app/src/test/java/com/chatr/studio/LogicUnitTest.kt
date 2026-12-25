package com.chatr.studio

import com.chatr.studio.data.ChatMessage
import com.chatr.studio.data.MsgStatus
import com.chatr.studio.data.PromptMemory
import com.chatr.studio.data.ProxyType
import com.chatr.studio.engine.ProxyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicUnitTest {

    private fun assistantMsg(prompt: String, createdAt: Long = 1000L, status: MsgStatus = MsgStatus.COMPLETED) = ChatMessage(
        id = "a$createdAt",
        threadId = "t1",
        role = "assistant",
        text = prompt,
        sentPrompt = prompt,
        status = status,
        createdAt = createdAt
    )

    @Test
    fun `first prompt with memory enabled is sent verbatim`() {
        val (sent, merged) = PromptMemory.buildSentPrompt("A cat in space", emptyList(), true)
        assertEquals("A cat in space", sent)
        assertFalse(merged)
    }

    @Test
    fun `follow-up modification merges prior scene context`() {
        val prior = listOf(assistantMsg("A red fox sitting in a snowy forest"))
        val (sent, merged) = PromptMemory.buildSentPrompt("make it night time with aurora lights", prior, true)
        assertTrue(merged)
        assertTrue(sent.contains("A red fox sitting in a snowy forest"))
        assertTrue(sent.contains("make it night time with aurora lights"))
    }

    @Test
    fun `brand-new standalone scene is not polluted by prior context`() {
        val prior = listOf(assistantMsg("A red fox sitting in a snowy forest"))
        val longNewPrompt = "An ultra wide futuristic cyberpunk megacity skyline during heavy rain at night with flying cars and holographic billboards"
        val (sent, merged) = PromptMemory.buildSentPrompt(longNewPrompt, prior, true)
        assertFalse(merged)
        assertEquals(longNewPrompt, sent)
    }

    @Test
    fun `memory disabled always sends verbatim`() {
        val prior = listOf(assistantMsg("A red fox sitting in a snowy forest"))
        val (sent, merged) = PromptMemory.buildSentPrompt("make it brighter", prior, false)
        assertFalse(merged)
        assertEquals("make it brighter", sent)
    }

    @Test
    fun `native ChatrSigner matches verified site signature vector`() {
        // Reference vector computed from exact MD5/SHA256 salt+concat rule verified live against API.
        assertEquals("ca3b6d8e3332b041bfb64b195c180ab3", com.chatr.studio.engine.ChatrSigner.md5Hex("socialbook".toByteArray()))
        assertEquals("b19fdda6bac443976", com.chatr.studio.engine.ChatrSigner.signParams(mapOf("ts" to 1798199999000L)))
    }

    @Test
    fun `legacy paused and waiting states are active so startup migration auto-resumes them`() {
        fun activeFor(s: MsgStatus) = ChatMessage(id = "m", threadId = "t", role = "assistant", text = "p", status = s).isActive
        assertTrue(activeFor(MsgStatus.WAITING_IP))
        assertTrue(activeFor(MsgStatus.RESETTING))
        assertTrue(activeFor(MsgStatus.QUEUED))
    }

    @Test
    fun `upload spec ratio validation matches site strict 2_5 rule`() {
        val spec = com.chatr.studio.data.UploadSpec
        assertTrue(spec.isAspectRatioValid(1000, 401))
        assertFalse(spec.isAspectRatioValid(1000, 400)) // exactly 2.5 -> rejected by site's strict <
        assertFalse(spec.isAspectRatioValid(500, 1500))
        assertFalse(spec.isAspectRatioValid(0, 500))
    }

    @Test
    fun `upload spec dimensions match site computeDimensions vectors`() {
        val spec = com.chatr.studio.data.UploadSpec
        assertEquals(512 to 512, spec.computeDimensions(512, 512))
        assertEquals(1024 to 768, spec.computeDimensions(1024, 768))
        assertEquals(2048 to 1536, spec.computeDimensions(4000, 3000))
        assertEquals(1536 to 2048, spec.computeDimensions(3000, 4000))
        assertEquals(512 to 512, spec.computeDimensions(200, 200))
        assertEquals(512 to 1024, spec.computeDimensions(200, 400))
    }

    @Test
    fun `proxy ledger tracks exhaustion until resetAt and persists across reload`() {
        val store = arrayOf("")
        val ledger = com.chatr.studio.engine.ProxyLedger({ store[0] }, { s -> store[0] = s })
        val now = 1_000_000L
        val resetAt = now + 3_600_000L

        ledger.record("10.0.0.1:8080", 3, resetAt, now)
        assertFalse(ledger.isExhausted("10.0.0.1:8080", now))
        assertEquals(3, ledger.getRemaining("10.0.0.1:8080"))

        ledger.record("10.0.0.1:8080", 0, resetAt, now + 1000)
        assertTrue(ledger.isExhausted("10.0.0.1:8080", now + 2000))

        // Reload from serialized string (simulates app restart)
        val reloaded = com.chatr.studio.engine.ProxyLedger({ store[0] }, { s -> store[0] = s })
        assertTrue(reloaded.isExhausted("10.0.0.1:8080", now + 2000))
        assertEquals(0, reloaded.getRemaining("10.0.0.1:8080"))

        // After reset window passes, no longer exhausted
        assertFalse(reloaded.isExhausted("10.0.0.1:8080", resetAt + 1))

        // Fresh good observation clears exhaustion and shows in usableEntries
        reloaded.record("10.0.0.1:8080", 2, resetAt, now + 5000)
        assertFalse(reloaded.isExhausted("10.0.0.1:8080", now + 6000))
        assertEquals(1, reloaded.usableEntries(10, now + 6000).size)
    }

    @Test
    fun `proxy sharding prefers distinct slices and preserves all candidates`() {
        val pool = (1..3200).map { "192.168.1.$it" } // string keys unique
        val orderedA = com.chatr.studio.engine.ProxySharding.orderedCandidatesForInstall("install-aaa", pool, 32, seed = 42L)
        val orderedA2 = com.chatr.studio.engine.ProxySharding.orderedCandidatesForInstall("install-aaa", pool, 32, seed = 99L)
        val orderedB = com.chatr.studio.engine.ProxySharding.orderedCandidatesForInstall("install-bbb", pool, 32, seed = 42L)

        // No candidates dropped or duplicated
        assertEquals(pool.size, orderedA.size)
        assertEquals(pool.toSet(), orderedA.toSet())
        val sh = com.chatr.studio.engine.ProxySharding
        val myA = sh.myShard("install-aaa")
        val myB = sh.myShard("install-bbb")

        // Every candidate belonging to install A's shard appears before any outside-shard candidate.
        val lastOwnIndexA = orderedA.indexOfLast { sh.shardOf(it) == myA }
        assertTrue(orderedA.take(lastOwnIndexA + 1).all { sh.shardOf(it) == myA })
        assertTrue(orderedA.drop(lastOwnIndexA + 1).none { sh.shardOf(it) == myA })

        // Same install always prefers the exact same own-shard set (regardless of seed).
        val ownSetA1 = orderedA.take(lastOwnIndexA + 1).toSet()
        val ownSetA2 = orderedA2.filter { sh.shardOf(it) == myA }.toSet()
        assertEquals(ownSetA1, ownSetA2)

        // Two installs on different shards have completely disjoint preferred slices.
        if (myA != myB) {
            val ownBSet = orderedB.filter { sh.shardOf(it) == myB }.toSet()
            assertTrue(ownSetA1.intersect(ownBSet).isEmpty())
        }
    }

    @Test
    fun `edit follow-up detection routes modifications to image chain and new scenes to txt2img`() {
        val pm = com.chatr.studio.data.PromptMemory
        assertTrue(pm.isFollowUpEdit("change the background location"))
        assertTrue(pm.isFollowUpEdit("make the background green"))
        assertTrue(pm.isFollowUpEdit("red dress"))
        assertTrue(pm.isFollowUpEdit("blonde hair"))
        assertTrue(pm.isFollowUpEdit("darker"))
        assertFalse(pm.isFollowUpEdit("a cute orange cat sleeping on a sofa"))
        assertFalse(pm.isFollowUpEdit("cinematic portrait of a traveler in neon rain"))
        assertFalse(pm.isFollowUpEdit("epic fantasy landscape of floating islands above clouds"))
        assertFalse(pm.isFollowUpEdit("futuristic cyberpunk skyline with flying cars"))
        assertFalse(pm.isFollowUpEdit(""))
    }

    @Test
    fun `version comparator compares semantic versions numerically`() {
        val vc = com.chatr.studio.update.VersionComparator
        assertTrue(vc.isNewer("v1.1.0", "1.0.0"))
        assertTrue(vc.isNewer("1.10.0", "1.9.9"))
        assertTrue(vc.isNewer("v1.0.1", "v1.0.0"))
        assertFalse(vc.isNewer("1.0.0", "v1.0.0"))
        assertFalse(vc.isNewer("1.0.0", "1.1.0"))
    }

    @Test
    fun `proxy parser handles all supported formats`() {
        val p1 = ProxyManager.parseProxyLine("192.168.1.10:8080")!!
        assertEquals("192.168.1.10", p1.host)
        assertEquals(8080, p1.port)
        assertEquals(ProxyType.HTTP, p1.type)

        val p2 = ProxyManager.parseProxyLine("user:pass@10.0.0.5:3128")!!
        assertEquals("10.0.0.5", p2.host)
        assertEquals("user", p2.username)
        assertEquals("pass", p2.password)

        val p3 = ProxyManager.parseProxyLine("http://alice:secret@proxy.example.com:8888")!!
        assertEquals("proxy.example.com", p3.host)
        assertEquals(8888, p3.port)
        assertEquals("secret", p3.password)

        val p4 = ProxyManager.parseProxyLine("socks5://1.2.3.4:1080")!!
        assertEquals(ProxyType.SOCKS5, p4.type)
        assertEquals("socks5://1.2.3.4:1080", p4.proxyRule)

        val p5 = ProxyManager.parseProxyLine("5.6.7.8:9000:myuser:mypass")!!
        assertEquals("5.6.7.8", p5.host)
        assertEquals(9000, p5.port)
        assertEquals("myuser", p5.username)
        assertEquals("mypass", p5.password)

        assertNull(ProxyManager.parseProxyLine("not-a-proxy"))
        assertNull(ProxyManager.parseProxyLine("# comment line"))
        assertNull(ProxyManager.parseProxyLine("1.2.3.4:99999"))
    }
}
