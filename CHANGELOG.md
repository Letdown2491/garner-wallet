# Changelog

Every release of Garner Wallet, newest first. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.2.2] - 2026-12-15

### Added

- **Amounts in grains.** Tap the balance, or "Show as grains" on Send, to see and type every amount in grains instead of XSL. One XSL is 100,000,000 grains. Garner remembers your choice.
- **A button to hide amounts.** The eye next to Settings hides and shows every amount. Tapping the balance used to do this, and now switches between XSL and grains.

### Fixed

- **Nostr payment buttons with older addresses.** Satori and other Nostr apps often publish a Scruple address in its older form, because Scruple's own wallets still hand it out. Garner turned these links away; it now opens them on a mainnet wallet and shows the address in its usual form.
- **Payments below the minimum.** Scruple's nodes won't pass on a payment smaller than 5,000 grains (0.00005 XSL). Send now says so as you type, rather than after your fingerprint.
- **Links in capital letters.** QR codes often put links in capitals, such as `SCRUPLE:XSL1P…`, and Android didn't open Garner for them.
- **Only links from other apps.** Another app could open Garner with any text and have it appear in the To field as if you had typed it. Garner now ignores anything from another app that isn't a payment link.
- **Switching units keeps amounts honest.** An amount that can't be read is cleared when you switch, so "1.5" refused as grains can't become 1.5 XSL. Grains can be typed with the thousands separator your phone shows.

## [0.2.1] - 2026-12-15

### Added

- **Payment links.** Tapping a `scruple:` link, or the "Open in wallet" button that Nostr apps such as Satori show for Scruple, opens Garner with the address and amount filled in. Android may ask which wallet to use if you have more than one.
- **Nothing is sent without you.** A link only fills in the payment. You still check it, choose the fee and confirm with your fingerprint or screen lock.
- **What a link says, and what it doesn't.** A shop's name or order number from a link appears under "From the link, not checked", because anyone can make a link with any name on it. Always check the address.
- **Scanning and pasting understand links too.** A checkout QR code now fills in its amount as well as its address.
- **Bad links are refused.** Links for another network, with a damaged address or with conflicting details are turned away with a reason, and nothing is filled in.

### Changed

- **Faster first sync.** Garner is now built on Electuary 0.4.0, whose newer checkpoint gives new wallets less to download.

## [0.2] - 2026-12-13

The first public release.

### Added

- **Make or restore a wallet** with the same 24 words as Scruple's own wallets.
- **Pay and get paid.** Scan or show a QR code, choose a fee, and raise it later if a payment is stuck. Tap a payment for its details, and tap the balance to hide it.
- **Private by design.** Your phone works out which payments are yours. Servers never learn your addresses, though they do see your internet address and any payments you send through them.
- **Locked away.** The recovery phrase is encrypted with a key from your phone's secure hardware, and needs your fingerprint or screen lock.
- **Background checks.** Garner looks for payments every six hours while it's closed, and you can turn that off.

[0.2.1]: https://github.com/Letdown2491/garner-wallet/compare/v0.2...v0.2.1
[0.2]: https://github.com/Letdown2491/garner-wallet/releases/tag/v0.2
