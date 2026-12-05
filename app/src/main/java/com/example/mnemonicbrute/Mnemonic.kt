package com.example.mnemonicbrute

import org.web3j.crypto.Bip32ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.MnemonicUtils
import java.security.SecureRandom

object Mnemonic {

    private const val HARDENED = 0x80000000.toInt()

    // m/44'/60'/0'/0 — index appended per address
    private val PATH_PREFIX = intArrayOf(
        44 or HARDENED,
        60 or HARDENED,
        0 or HARDENED,
        0
    )

    // Per-thread SecureRandom avoids lock contention across concurrent background workers.
    private val rngThreadLocal = ThreadLocal.withInitial { SecureRandom() }

    /** 128 bits of entropy + 4-bit checksum => always a checksum-valid 12-word phrase. */
    fun random(): String {
        val entropy = ByteArray(16)
        rngThreadLocal.get()!!.nextBytes(entropy)
        return MnemonicUtils.generateMnemonic(entropy)
    }

    /**
     * Derives the first `count` addresses of the BIP-44 Ethereum path (m/44'/60'/0'/0/i).
     * Derives the shared m/44'/60'/0'/0 chain key once, then derives each index child directly.
     */
    fun addresses(mnemonic: String, count: Int): List<String> {
        if (count <= 0) return emptyList()
        val seed = MnemonicUtils.generateSeed(mnemonic, "")
        val master = Bip32ECKeyPair.generateKeyPair(seed)
        val accountChain = Bip32ECKeyPair.deriveKeyPair(master, PATH_PREFIX)
        val out = ArrayList<String>(count)
        val childIndex = IntArray(1)
        for (i in 0 until count) {
            childIndex[0] = i
            val pair = Bip32ECKeyPair.deriveKeyPair(accountChain, childIndex)
            out.add("0x" + Keys.getAddress(pair))
        }
        return out
    }
}
