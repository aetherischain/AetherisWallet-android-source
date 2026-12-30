# Security Policy — AetherisWallet for Android

## Security Model

1. **Non-Custodial Self-Custody:** Your BIP-39 12-word recovery phrase and private keys are generated on-device, protected by Android Keystore / PIN / biometrics, and never leave your device.
2. **Cryptographic Staking Withdrawals:** PoS Staking unstake requests are authorized using an on-device `verifymessage` cryptographic signature rather than custodial passwords.
3. **Secret-Free Crash Telemetry (`ErrorReporter`):** Uncaught crashes and critical auth/staking errors in `BETA 7+` strip all sensitive inputs — zero PINs, passwords, private keys, or seed phrases are ever transmitted.
4. **Public Code & Static Analysis:** Full Java, Kotlin, and vendored native C SPV sources (`loafwallet-core`) are open source on GitHub, with automated static security scanning via **GitHub CodeQL** (`Security → Code scanning`). No paid third-party commercial audit has been commissioned yet.

---

## Verifying Official APK Releases (SHA-256 & PGP)

Official release APKs are published at [aetherischain/Aetheris-android/releases](https://github.com/aetherischain/Aetheris-android/releases) with `SHA256SUMS.txt` and detached PGP signatures (`SHA256SUMS.txt.asc`) signed by the **Aetheris Release Signing Key**:

- **Signing Key:** `Aetheris Release Signing <aetheris@aetherischain.com>`
- **Fingerprint:** `9E12 8336 2B18 335C A2A6 5D24 F897 B50E 8383 32DE`
- **Public Key:** [`Aetheris-Signing-Key.asc`](./Aetheris-Signing-Key.asc)

```bash
gpg --import Aetheris-Signing-Key.asc
gpg --verify SHA256SUMS.txt.asc SHA256SUMS.txt
sha256sum -c --ignore-missing SHA256SUMS.txt
```

---

## Reporting a Vulnerability

Please report security issues responsibly before public disclosure:
- **Email:** `aetheris@aetherischain.com`
- **Discord:** https://discord.gg/PykGYppcDy
