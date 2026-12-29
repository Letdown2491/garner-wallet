# Garner Wallet

Garner is a small Android wallet for [Scruple](https://scruple.money) that never tells servers which addresses are yours. It's built on [Electuary](https://github.com/Letdown2491/electuary), and shows how to use Electuary's Kotlin library in an app. It makes or restores a wallet, syncs, shows the balance and payments, sends and receives, keeps a little Scruple ecash in a Cash pocket beside your savings, makes codes for setting up other devices safely, and lets people choose their servers. Nobody has independently audited it, so don't keep real savings in it.

<p>
  <img src="docs/screenshots/garner-1-home.png" alt="Garner's home screen, with the total, the Cash and Savings pockets, the last 24 blocks and recent payments" width="200">
  <img src="docs/screenshots/garner-2-cash.png" alt="The Cash pocket, held by scruple.grownostr.org, with its payments" width="200">
  <img src="docs/screenshots/garner-3-send.png" alt="Sending cash, with a note" width="200">
  <img src="docs/screenshots/garner-5-settings.png" alt="Garner's settings" width="200">
</p>

## Install it

Garner needs Android 8.0 or newer and a device with a 64-bit ARM processor.

<a href="https://zapstore.dev/apps/xyz.electuary.garner"><img src="https://zapstore.dev/public/get-it-on-zapstore.svg" alt="Get it on Zapstore" height="60"></a>

1. Install Garner from [Zapstore](https://zapstore.dev/apps/xyz.electuary.garner), which also keeps it up to date. Or download the APK from the [latest release](https://github.com/Letdown2491/garner-wallet/releases/latest) on your phone and open it. Android will ask you to allow installing from your browser or file manager.
2. Make a wallet, or restore one with the 24 words from Scruple's own wallets. If you also use Cash with those words in another app, say so when Garner asks: Cash then gets its own balance here, and a number to write down with your words.
3. Write down your recovery phrase and keep it somewhere safe, because nothing else can bring a wallet back.

To check that the APK is genuine, run `apksigner verify --print-certs` on it. The signing certificate's SHA-256 should be `257c2c170e86a94312f2fd95c5d4960072eab7a8b84a562082b9c2a24dfadb86`.

## What to copy

- **`WalletRepo.kt`** holds the app's one `Wallet`. Everything that changes the wallet goes through it, so saving, syncing and paying never get in each other's way.
- **`PhraseVault.kt`** encrypts the recovery phrase with a key from the device's secure hardware, which only works just after the owner unlocks it.
- **`Background.kt`** looks for payments as often as the owner chooses with the wallet locked, follows moves between pockets until they're ready, and follows a server's live stream while the app is open.
- **`Scanner.kt`** reads QR codes with the camera.
- **`PaymentLink.kt`** reads `scruple:` and `payto://scruple/` payment links, from other apps, QR codes or the clipboard. Opening one only fills in a payment for the owner to check.
- **`Cash.kt`** is the Cash pocket: ecash held by a mint, through [scruple-mint](https://github.com/scruple-money/scruple-mint)'s library. It runs on the same 24 words or device code as Savings, or on a wallet of its own when another app uses the words for Cash too. Either way, it opens only for one action at a time after the owner unlocks it. `CashScreens.kt` is its interface.
- **`Claims.kt`** finds out whether cash you sent has been claimed, without any keys. It asks all of the mint's guardians, hides the real question among made-up ones, and believes the answer only when enough of them agree.
- **`Devices.kt`** reads device codes, the [SIP-0003](https://github.com/scruple-money/sips/blob/master/sip-0003.md) sub-seeds that give each extra device its own wallet, and picks the numbers for new ones. `DeviceScreens.kt` asks whether the words are used for Cash elsewhere, and makes codes for other devices. `Cash.kt` keeps the list of devices, in the encrypted ecash file.
- **`Denomination.kt`** shows and reads amounts in XSL or grains, and holds the smallest payment nodes will relay.
- **`MainActivity.kt`, `Screens.kt` and `Theme.kt`** are the interface, in Jetpack Compose.

The wallet opens locked. The app asks for a fingerprint or screen lock only to store the phrase, sign a payment, look for more addresses or do anything with cash, and the keys leave memory straight afterwards.

## Build it

You need what [the library needs](https://github.com/Letdown2491/electuary/blob/main/kotlin/README.md#build-it), and a phone with a 64-bit ARM processor. Put the repositories of Electuary and scruple-mint beside this one, build their native libraries, then build the app:

```sh
git clone https://github.com/Letdown2491/electuary ../electuary
git clone https://github.com/scruple-money/scruple-mint ../scruple-mint
../electuary/kotlin/generate.sh
(cd ../scruple-mint && rustup target add aarch64-linux-android)  # it pins its own Rust version
scripts/build-cash.sh
./gradlew installDebug
```

CI builds the versions of Electuary and scruple-mint named in `.github/workflows/ci.yml`, so check those out to build what CI builds. If either repository is somewhere else, add `-Pelectuary=PATH` or `-PscrupleMint=PATH`, and give `scripts/build-cash.sh` the path too.

`installRelease` installs a build shrunk by R8, as a published app would be. It's signed with your debug key unless you add `-Psigning=FILE`, where the file gives the `storeFile` and `password` of a keystore whose key is called `garner`. Phones only accept updates signed with the same key, so keep a backup of it.

## Try it without real coins

Debug builds can use a private test chain on your computer. Run these from here:

```sh
../electuary/tools/phone-devnet.sh               # leave it running
adb reverse tcp:8750 tcp:8750                    # in another terminal, with the phone connected
```

Tick "Use the test chain on this computer" when making a wallet, then mine some coins to its address with `../electuary/tools/phone-devnet.sh mine ADDRESS 5`. To try the shrunk build this way, install it with `./gradlew installRelease -PtestChain=true`.

## Licence

Garner is free to use and change under the [MIT licence](LICENSE). The fonts are Chivo Mono and Newsreader, under the [SIL Open Font License](licences). Cash uses scruple-mint's ecash library, under [its MIT licence](licences/MIT-scruple-mint.txt).
