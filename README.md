# Garner Wallet

Garner is a small Android wallet that shows how to use the Electuary library in an Android app. It makes or restores a wallet, syncs, shows the balance and payments, sends and receives, and lets people choose their servers. It's sample code: nobody has audited it, so don't keep real savings in it.

## What to copy

- **`WalletRepo.kt`** holds the app's one `Wallet`. Everything that changes the wallet goes through it, so saving, syncing and paying never get in each other's way.
- **`PhraseVault.kt`** encrypts the recovery phrase with a key from the phone's secure hardware, which only works just after the owner unlocks it.
- **`Background.kt`** looks for payments every six hours with the wallet locked, and follows a server's live stream while the app is open.
- **`Scanner.kt`** reads QR codes with the camera.
- **`MainActivity.kt`, `Screens.kt` and `Theme.kt`** are the interface, in Jetpack Compose.

The wallet opens locked. The app asks for a fingerprint or screen lock only to store the phrase, sign a payment or look for more addresses, and the keys leave memory straight afterwards.

## Build it

You need what [the library needs](../README.md), and a phone with a 64-bit ARM processor. Build the native library first, then the app:

```sh
kotlin/generate.sh
cd kotlin/example
../gradlew installDebug
```

`installRelease` installs a build shrunk by R8, as a published app would be. It's signed with your debug key unless you add `-Psigning=FILE`, where the file gives the `storeFile` and `password` of a keystore whose key is called `garner`. Phones only accept updates signed with the same key, so keep a backup of it.

## Try it without real coins

Debug builds can use a private test chain on your computer. Run these from the repository:

```sh
tools/phone-devnet.sh               # leave it running
adb reverse tcp:8750 tcp:8750       # in another terminal, with the phone connected
```

Tick "Use the test chain on this computer" when making a wallet, then mine some coins to its address with `tools/phone-devnet.sh mine ADDRESS 5`. To try the shrunk build this way, install it with `../gradlew installRelease -PtestChain=true`.

The fonts are Chivo Mono and Newsreader, under the [SIL Open Font License](licences).
