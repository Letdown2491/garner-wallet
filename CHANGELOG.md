# Changelog

Every release of Garner Wallet, newest first. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [0.4.0] - 2026-12-28

### Added

- **Cash on more than one device.** Open Settings, then "Use Cash on another device", and scan the code it shows on the other one. That device gets its own balance, separate from yours, so the two can't clash. Your 24 words and the device's number can bring its money back.
- **Restoring from a code.** "Restore a wallet" now takes either your 24 words or a code from another device, starting with `xslsubA`. The code can come from Garner or any other wallet that makes them.
- **Cash beside another app on the same words.** Two apps with Cash on the same 24 words can lose it. If you restore a wallet, Garner asks once whether you use Cash with those words elsewhere. If you do, Cash gets its own balance here and a number to write down with your words. Savings stays the same in both apps.
- **Seeing when cash is claimed.** Cash you sent now changes from "Not claimed yet" to "Claimed" by itself while Garner is open, and the code's own screen shows a tick. Garner believes it only when enough of the mint's guardians agree. It can't tell who claimed it.
- **Showing a cash code again.** If nobody has claimed cash you sent, open Cash and tap "Show code" under it.
- **Going back to one Cash wallet.** If you no longer use Cash in the other app, open Settings, then "Stop using this Cash number". Cash goes back on your 24 words, and any cash already there shows up.

### Changed

- **If you already use Garner, it asks the same question once,** the next time you add, send or claim cash. If you use Cash in another app too, Garner asks you to move what's here to Savings before Cash gets its own balance.
- **Two servers from the start.** New and restored wallets now use both public servers, node1.electuary.xyz and electuary.ruxit.tech, which are run by different people. Garner compares them to catch one that lies, and carries on if one is down. Both see your internet address, but never which payments are yours. Wallets already in Garner keep their own list. To add the second server, open Settings, then Servers.
- **A simpler restore screen.** The block number to start from is now under Advanced.
- **Built on scruple-mint 0.2.0,** which keeps device codes apart from each other and from your words.
- **Quicker start for new wallets.** Garner is now built on Electuary 0.6.0, which has newer checkpoints built in than the version before, so a new wallet's first sync skips another 2,000 blocks.

### Fixed

- **Claiming your first cash works.** If you had never used Cash, Garner refused cash from its own mint, saying it came from another one. The mint is run by several guardians with their own addresses, and Garner took one of those for a different mint.
- **Typing a block number the way Garner shows it,** such as 6,000, no longer blocks restoring.
- **A clearer message when the mint is slow.** If too few guardians answer in time, Garner says so, instead of saying they don't agree.
- **Checkboxes respond to a tap on their words,** not only on the box.

## [0.3.0] - 2026-12-20

### Added

- **A Cash pocket.** Next to Savings, Garner now holds ecash: Scruple cash kept by a mint, which you can hand to someone as a code or QR code, quickly and privately, without waiting for a block. It uses the same 24 words as Savings and as Scruple's Android wallet, so cash made there shows up here too. Garner starts at scruple.grownostr.org and keeps at most 0.5 XSL in Cash, as nobody has audited the mint.
- **Moving between pockets.** "Add from Savings" pays the mint from Savings, and the cash arrives once that payment has its confirmations. Garner follows it without your fingerprint and tells you when it's ready; tap it to add it to Cash. "Move to Savings" sends cash back to your own address.
- **Sending and claiming cash.** Send asks which pocket to pay from. Cash you send can carry a short note, and you can reclaim it if nobody claims it. To claim cash someone gave you, paste or scan it on Receive. Every cash action needs your fingerprint or screen lock.
- **Choose how often Garner checks.** Payment notifications can look every 15 minutes, every hour, every 6 hours or once a day, or not at all. If you had them on, they stay at every 6 hours.

### Changed

- **A simpler home screen.** The total sits above two tiles, Cash and Savings, which each open their own screen with their own payments. A move between pockets shows as one row with its progress.
- **Your balance stays steady while you pay.** Change from your own payment now counts as soon as you send, as it can't be lost. Before, the balance dropped by the whole coin you spent until the next block. Payments from others still count once they're in a block, and Savings says when something is waiting.
- **Built on Electuary 0.5.1**, which also tells Garner the smallest payment Scruple's nodes pass on, rather than Garner keeping its own copy.

## [0.2.2] - 2026-12-15

### Added

- **Amounts in grains.** Tap the balance, or "Show as grains" on Send, to see and type every amount in grains instead of XSL. One XSL is 100,000,000 grains. Garner remembers your choice, converts an amount you've already typed, and reads grains written the way your phone shows them.
- **A button to hide amounts.** The eye next to Settings hides and shows every amount. Tapping the balance used to do this, and now switches between XSL and grains.

### Fixed

- **Nostr payment buttons with older addresses.** Satori and other Nostr apps often publish a Scruple address in its older form, because Scruple's own wallets still hand it out. Garner turned these links away; it now opens them on a mainnet wallet and shows the address in its usual form.
- **Payments below the minimum.** Scruple's nodes won't pass on a payment smaller than 5,000 grains (0.00005 XSL). Send now says so as you type, or when you choose "Send all" with less than that, rather than after your fingerprint.
- **"1,000" XSL is no longer read as 1 XSL.** A comma counts as a decimal point only where your phone's language uses one, and elsewhere the amount is refused, since it probably meant a thousand.
- **Links in capital letters.** QR codes often put links in capitals, such as `SCRUPLE:XSL1P…`, and Android didn't open Garner for them.
- **Only links from other apps.** Another app could open Garner with any text and have it appear in the To field as if you had typed it. Garner now ignores anything from another app that isn't a payment link.
- **Impossible amounts in links.** A link asking for more than any wallet can pay is turned away with a reason, rather than filling in an amount that can't be reviewed.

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

[0.4.0]: https://github.com/Letdown2491/garner-wallet/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/Letdown2491/garner-wallet/compare/v0.2.2...v0.3.0
[0.2.2]: https://github.com/Letdown2491/garner-wallet/compare/v0.2.1...v0.2.2
[0.2.1]: https://github.com/Letdown2491/garner-wallet/compare/v0.2...v0.2.1
[0.2]: https://github.com/Letdown2491/garner-wallet/releases/tag/v0.2
