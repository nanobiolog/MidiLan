package com.midilan.app

/**
 * Donation links and crypto wallet addresses.
 * Update these with your real links/addresses before publishing to Google Play.
 */
object DonationConfig {
    const val BUY_ME_A_COFFEE_URL = "https://buymeacoffee.com/nanobiolog"
    const val GITHUB_SPONSORS_URL = "https://github.com/sponsors/nanobiolog"
    const val GITHUB_REPO_URL = "https://github.com/nanobiolog/midilan"

    val CRYPTO_WALLETS = listOf(
        "Bitcoin (BTC)" to "bc1q_replace_with_your_btc_address",
        "Ethereum / USDC (ETH)" to "0xReplaceWithYourEthereumAddress",
        "Solana (SOL)" to "ReplaceWithYourSolanaAddress",
        "USDT (TRC-20)" to "TReplaceWithYourTronAddress"
    )
}
