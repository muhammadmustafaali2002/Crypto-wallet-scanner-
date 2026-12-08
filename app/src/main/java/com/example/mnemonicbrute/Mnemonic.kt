package com.example.mnemonicbrute

import org.web3j.crypto.Bip32ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.MnemonicUtils
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

enum class PhraseStrategy(
    val id: String,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    FULL_RANDOM(
        id = "full_random",
        label = "128-Bit Random",
        shortLabel = "Random",
        description = "Cryptographic 128-bit CSPRNG entropy (2¹²⁸ space)"
    ),
    LOW_BIT_ENTROPY(
        id = "low_bit",
        label = "Low-Bit Entropy",
        shortLabel = "Low-Bit",
        description = "Sequential small integers, repeating bytes & 1–32 bit zero-padded seeds"
    ),
    BRAINWALLET(
        id = "brainwallet",
        label = "Brainwallet SHA-256",
        shortLabel = "Brainwallet",
        description = "SHA-256 of common passphrases, PINs, years & keyboard patterns"
    ),
    REPEATED_PATTERN(
        id = "pattern",
        label = "Wordlist Patterns",
        shortLabel = "Pattern",
        description = "Checksum-valid repeated words, alternating pairs & sequential BIP-39 runs"
    ),
    MIXED_LOW_ENTROPY(
        id = "mixed_low",
        label = "Mixed Low-Entropy",
        shortLabel = "Mixed Weak",
        description = "Rotates across Low-Bit, Brainwallet & Wordlist Pattern generators"
    );

    companion object {
        fun fromId(id: String?): PhraseStrategy =
            entries.firstOrNull { it.id == id } ?: FULL_RANDOM
    }
}

object Mnemonic {

    private const val HARDENED = 0x80000000.toInt()

    // m/44'/60'/0'/0 — index appended per address
    private val PATH_PREFIX = intArrayOf(
        44 or HARDENED,
        60 or HARDENED,
        0 or HARDENED,
        0
    )

    // Per-thread SecureRandom and SHA-256 avoid lock contention across concurrent workers.
    private val rngThreadLocal = ThreadLocal.withInitial { SecureRandom() }
    private val sha256ThreadLocal = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    private val lowBitSeq = AtomicLong(0L)
    private val brainwalletSeq = AtomicLong(0L)
    private val patternSeq = AtomicLong(0L)
    private val mixedSeq = AtomicLong(0L)

    private val wordlist: List<String> by lazy { MnemonicUtils.getWords() }

    private val SPECIAL_LOW_ENTROPY_SEEDS: List<ByteArray> by lazy {
        buildList {
            // Uniform repeating byte seeds (0x00, 0x01, 0x11, 0x55, 0xAA, 0xFF, etc.)
            for (b in intArrayOf(0x00, 0x01, 0x02, 0x03, 0x07, 0x0F, 0x11, 0x22, 0x33, 0x42, 0x55, 0x7F, 0x80, 0xAA, 0xCC, 0xEE, 0xFF)) {
                add(ByteArray(16) { b.toByte() })
            }
            // Ascending and descending byte sequences
            add(ByteArray(16) { it.toByte() })
            add(ByteArray(16) { (it + 1).toByte() })
            add(ByteArray(16) { (15 - it).toByte() })
            add(ByteArray(16) { (0xFF - it).toByte() })
            // Single-bit powers of two across all 128 bit positions
            for (bit in 0 until 128) {
                val arr = ByteArray(16)
                val byteIdx = 15 - (bit / 8)
                arr[byteIdx] = (1 shl (bit % 8)).toByte()
                add(arr)
            }
        }
    }

    private val BRAINWALLET_SEEDS: List<String> by lazy {
        val baseWords = listOf(
            "", "0", "1", "123", "1234", "12345", "123456", "12345678", "123456789",
            "0000", "000000", "1111", "111111", "6969", "420", "777", "999",
            "password", "password1", "password123", "pass", "pass123", "letmein",
            "qwerty", "qwerty123", "abc123", "admin", "root", "test", "testing",
            "secret", "hello", "world", "love", "god", "money", "cash", "rich",
            "crypto", "cryptocurrency", "bitcoin", "btc", "ethereum", "eth", "ether",
            "satoshi", "nakamoto", "vitalik", "buterin", "wallet", "seed", "mnemonic",
            "bip39", "metamask", "ledger", "trezor", "web3", "defi", "nft", "hodl",
            "moon", "lambo", "gm", "wagmi", "ngmi", "yolo", "alpha", "beta",
            "abandon", "zoo", "foo", "bar", "foobar", "a", "aa", "aaa", "aaaa",
            "iloveyou", "dragon", "monkey", "sunshine", "princess", "welcome",
            "correct horse battery staple", "to be or not to be", "hello world",
            "my secret passphrase", "ethereum wallet", "bitcoin wallet"
        )
        val years = (1970..2030).map { it.toString() }
        val suffixes = listOf("", "1", "123", "2020", "2021", "2022", "2023", "2024", "2025", "!", "00")
        val cryptoBases = listOf("eth", "btc", "crypto", "wallet", "pass", "seed", "test", "satoshi", "vitalik")

        buildList {
            addAll(baseWords)
            addAll(years)
            for (base in cryptoBases) {
                for (suffix in suffixes) {
                    if (suffix.isNotEmpty()) add("$base$suffix")
                }
            }
        }.distinct()
    }

    fun generate(strategy: PhraseStrategy = PhraseStrategy.FULL_RANDOM): String = when (strategy) {
        PhraseStrategy.FULL_RANDOM -> random()
        PhraseStrategy.LOW_BIT_ENTROPY -> lowBitEntropy()
        PhraseStrategy.BRAINWALLET -> brainwallet()
        PhraseStrategy.REPEATED_PATTERN -> repeatedPattern()
        PhraseStrategy.MIXED_LOW_ENTROPY -> {
            when ((mixedSeq.getAndIncrement() % 3L).toInt()) {
                0 -> lowBitEntropy()
                1 -> brainwallet()
                else -> repeatedPattern()
            }
        }
    }

    /** 128 bits of entropy + 4-bit checksum => always a checksum-valid 12-word phrase. */
    fun random(): String {
        val entropy = ByteArray(16)
        rngThreadLocal.get()!!.nextBytes(entropy)
        return MnemonicUtils.generateMnemonic(entropy)
    }

    /**
     * Generates low-bit zero-padded entropy seeds:
     * 1) Classic uniform/ascending/power-of-2 byte patterns
     * 2) Sequential small integers in the trailing 64 bits
     * 3) 16-bit, 24-bit, and 32-bit zero-padded weak PRNG spaces
     */
    fun lowBitEntropy(): String {
        val seq = lowBitSeq.getAndIncrement()
        if (seq < SPECIAL_LOW_ENTROPY_SEEDS.size) {
            return MnemonicUtils.generateMnemonic(SPECIAL_LOW_ENTROPY_SEEDS[seq.toInt()].copyOf())
        }

        val step = seq - SPECIAL_LOW_ENTROPY_SEEDS.size
        val entropy = ByteArray(16)
        if (step % 2L == 0L) {
            // Sequential small integer space: 0, 1, 2, ...
            val value = step / 2L
            for (i in 0 until 8) {
                entropy[15 - i] = ((value ushr (i * 8)) and 0xFFL).toByte()
            }
        } else {
            // Random 16-bit, 24-bit, or 32-bit zero-prefixed weak seed
            val rng = rngThreadLocal.get()!!
            val tailBytes = when ((step / 2L) % 3L) {
                0L -> 2 // 16-bit entropy
                1L -> 3 // 24-bit entropy
                else -> 4 // 32-bit entropy
            }
            val startIdx = 16 - tailBytes
            for (i in startIdx until 16) {
                entropy[i] = rng.nextInt(256).toByte()
            }
        }
        return MnemonicUtils.generateMnemonic(entropy)
    }

    /**
     * Generates BIP-39 phrases from SHA-256(passphrase) truncated to 128 bits.
     * Sweeps curated weak passphrases/dates/PINs first, then numeric and combined dictionary seeds.
     */
    fun brainwallet(): String {
        val seq = brainwalletSeq.getAndIncrement()
        val passphrase = if (seq < BRAINWALLET_SEEDS.size) {
            BRAINWALLET_SEEDS[seq.toInt()]
        } else {
            val idx = seq - BRAINWALLET_SEEDS.size
            val word = wordlist[(idx % wordlist.size).toInt()]
            val round = idx / wordlist.size
            when {
                idx % 2L == 0L -> (idx / 2L).toString()
                round == 0L -> word
                else -> "$word$round"
            }
        }
        return mnemonicFromPassphrase(passphrase)
    }

    fun mnemonicFromPassphrase(passphrase: String): String {
        val digest = sha256ThreadLocal.get()!!
        digest.reset()
        val hash = digest.digest(passphrase.toByteArray(StandardCharsets.UTF_8))
        return MnemonicUtils.generateMnemonic(hash.copyOf(16))
    }

    /**
     * Generates checksum-valid 12-word BIP-39 phrases built from repeating words,
     * alternating word pairs, or sequential wordlist slices.
     */
    fun repeatedPattern(): String {
        val wordsCount = wordlist.size // 2048
        val seq = patternSeq.getAndIncrement()
        val words11 = IntArray(11)

        val tail7: Int = when {
            seq < wordsCount.toLong() -> {
                // Single repeated word across positions 1..11 (+ closest checksum word in pos 12)
                val w = seq.toInt()
                words11.fill(w)
                w ushr 4
            }

            seq < wordsCount.toLong() * 2L -> {
                // Sequential 11-word run from BIP-39 wordlist (sliding window)
                val start = (seq - wordsCount).toInt()
                for (i in 0 until 11) {
                    words11[i] = (start + i) % wordsCount
                }
                ((start + 11) % wordsCount) ushr 4
            }

            else -> {
                // Alternating pairs (A, B, A, B, ...) across the 2048-word dictionary
                val pairIdx = seq - wordsCount.toLong() * 2L
                val a = ((pairIdx / 32L) % wordsCount).toInt()
                val b = ((pairIdx * 131L + 17L) % wordsCount).toInt()
                for (i in 0 until 11) {
                    words11[i] = if (i % 2 == 0) a else b
                }
                b ushr 4
            }
        }

        val entropy = pack121BitsAndTailToEntropy(words11, tail7)
        return MnemonicUtils.generateMnemonic(entropy)
    }

    internal fun pack121BitsAndTailToEntropy(words11: IntArray, tail7: Int): ByteArray {
        val entropy = ByteArray(16)
        var bitPos = 0
        for (w in words11) {
            val clamped = w and 0x7FF
            for (b in 10 downTo 0) {
                if (((clamped ushr b) and 1) == 1) {
                    entropy[bitPos ushr 3] = (entropy[bitPos ushr 3].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
                }
                bitPos++
            }
        }
        val clampedTail = tail7 and 0x7F
        for (b in 6 downTo 0) {
            if (((clampedTail ushr b) and 1) == 1) {
                entropy[bitPos ushr 3] = (entropy[bitPos ushr 3].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
            }
            bitPos++
        }
        return entropy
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
