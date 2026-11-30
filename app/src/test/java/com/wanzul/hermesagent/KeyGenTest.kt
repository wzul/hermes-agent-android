package com.wanzul.hermesagent

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Guards the runtime dependency that is easy to lose: JSch's POM declares none,
 * and EdDSA (ssh-ed25519) throws NoClassDefFoundError without Bouncy Castle.
 * On a device that surfaced as "Key generation failed".
 */
class KeyGenTest {

    private fun generate(type: Int, bits: Int = 0): Pair<String, String> {
        val jsch = JSch()
        val kp = if (bits > 0) KeyPair.genKeyPair(jsch, type, bits)
        else KeyPair.genKeyPair(jsch, type)
        val priv = ByteArrayOutputStream().use { out ->
            kp.writeOpenSSHv1PrivateKey(out, null)
            out.toString("UTF-8")
        }
        val pub = ByteArrayOutputStream().use { out ->
            kp.writePublicKey(out, "hermes-android@test")
            out.toString("UTF-8").trim()
        }
        return priv to pub
    }

    @Test
    fun ed25519KeypairIsUsable() {
        val (priv, pub) = generate(KeyPair.ED25519)
        assertTrue("unexpected public key line: $pub", pub.startsWith("ssh-ed25519 "))
        assertTrue(priv.contains("OPENSSH PRIVATE KEY"))

        // The app re-reads the pasted key to show its public half and to sign in.
        val reloaded = KeyPair.load(JSch(), priv.toByteArray(Charsets.UTF_8), null)
        assertEquals(
            "reloaded key must be the same key",
            pub.split(" ")[1],
            java.util.Base64.getEncoder()
                .encodeToString(reloaded.publicKeyBlob)
        )
    }

    @Test
    fun rsaFallbackIsUsable() {
        val (_, pub) = generate(KeyPair.RSA, 3072)
        assertTrue("unexpected public key line: ${pub.take(40)}", pub.startsWith("ssh-rsa "))
    }
}