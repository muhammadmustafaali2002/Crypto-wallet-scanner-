package com.example.mnemonicbrute

object Config {
    const val DEFAULT_RPC_URL =
        "https://rpc.ankr.com/eth/1663de5e0383a049cd793c038a56e73012f22a4a0d9d15f11fc9748a8ff78057"

    val PRESET_RPCS = listOf(
        "Ankr (Default)" to DEFAULT_RPC_URL,
        "Cloudflare" to "https://cloudflare-eth.com",
        "PublicNode" to "https://ethereum.publicnode.com",
        "LlamaRPC" to "https://eth.llamarpc.com",
        "1RPC" to "https://1rpc.io/eth"
    )

    /** Address indices checked per mnemonic (m/44'/60'/0'/0/i). Higher = more RPC calls. */
    const val DEFAULT_ADDRESSES_PER_MNEMONIC = 1

    /** Pause between mnemonics per worker. Ankr's free tier throttles below ~100ms. */
    const val DEFAULT_DELAY_MS = 250L

    /** Concurrent background scanner workers overlapping CPU derivation and RPC network I/O. */
    const val DEFAULT_CONCURRENCY = 2
    val CONCURRENCY_OPTIONS = listOf(1, 2, 4, 6)

    /** Abort a mnemonic after this many consecutive RPC failures. */
    const val MAX_RPC_RETRIES = 3

    /** Throttled UI snapshot cadence and notification update cadence to minimize battery overhead. */
    const val UI_PUBLISH_INTERVAL_MS = 200L
    const val NOTIFICATION_UPDATE_INTERVAL_MS = 1500L
    const val STATS_PERSIST_INTERVAL_MS = 5000L

    const val NOTIFICATION_CHANNEL_ID = "bip39_scanner_bg"
    const val HIT_NOTIFICATION_CHANNEL_ID = "bip39_scanner_hits"
    const val NOTIFICATION_ID = 1001
    const val HIT_NOTIFICATION_BASE_ID = 2000
}
