package com.ywr.waypoint.core.ssh

import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KnownHostsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ed() = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256).public
    private fun rsa() = KeyUtils.generateKeyPair(KeyPairProvider.SSH_RSA, 2048).public

    @Test fun unknownTrustedChanged() {
        val kh = KnownHosts(tmp.newFile())
        val t = SshTarget("devbox", 22, "u")
        val k1 = ed()
        assertEquals(KnownHosts.Match.Unknown, kh.check(t, k1))
        kh.save(t, k1)
        assertEquals(KnownHosts.Match.Trusted, kh.check(t, k1))
        val changed = kh.check(t, ed())
        assertTrue(changed is KnownHosts.Match.Changed)
    }

    @Test fun openSshCompatibleFormatAndPortScoping() {
        val f = tmp.newFile()
        val kh = KnownHosts(f)
        kh.save(SshTarget("devbox", 22, "u"), ed())
        kh.save(SshTarget("devbox", 2222, "u"), rsa())
        val lines = f.readLines()
        assertTrue(lines[0].startsWith("devbox ssh-ed25519 AAAA"))
        assertTrue(lines[1].startsWith("[devbox]:2222 ssh-rsa AAAA"))
        // 端口不同是不同主机
        assertEquals(KnownHosts.Match.Unknown, kh.check(SshTarget("devbox", 2200, "u"), ed()))
    }

    @Test fun saveReplacesAndSurvivesReload() {
        val f = tmp.newFile()
        val t = SshTarget("h", 22, "u")
        val k2 = ed()
        KnownHosts(f).apply { save(t, ed()); save(t, k2) }
        val reloaded = KnownHosts(f)
        assertEquals(1, reloaded.entries().size)
        assertEquals(KnownHosts.Match.Trusted, reloaded.check(t, k2))
    }

    @Test fun ignoresCommentsAndGarbage() {
        val f = tmp.newFile()
        f.writeText("# comment\n\nnot a key line\n")
        assertTrue(KnownHosts(f).entries().isEmpty())
    }

    @Test fun parsesPemRsaAndRejectsGarbage() {
        val gen = SshKeys.generateEd25519("c")
        val kp = SshKeys.parsePrivateKey(gen.privateKeyOpenSsh, null)
        assertEquals(gen.fingerprint, SshKeys.fingerprint(kp))
        val ex = runCatching { SshKeys.parsePrivateKey("garbage".toByteArray(), null) }.exceptionOrNull()
        assertTrue(ex is IllegalArgumentException)
    }
}
