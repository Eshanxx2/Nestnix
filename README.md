# 🪺 Nestnix

Nestnix তোমার নিজের Telegram account-কে cloud storage বানায়। প্রতিটা **folder = একটা private Telegram channel**, file গুলো ওই channel-এই থাকে — তোমার account, তোমার নিয়ন্ত্রণ।

Nestnix turns your own Telegram account into cloud storage. Each **folder is a private Telegram channel**; files live in that channel under your account.

## Download / ডাউনলোড

এক ক্লিকে APK: https://github.com/Eshanxx2/Nestnix/raw/main/Nestnix.apk

## প্রথমবার setup / First-run setup

1. Nestnix খোলো → **phone number** বসাও। (API ID/Hash app-এ বসাতে হয় না — owner GitHub Actions secret `TG_API_ID` ও `TG_API_HASH` থেকে build-এর সময় বসিয়ে দেয়; secret-এর মান কখনো chat/repo-তে লেখা যাবে না।)
2. Telegram app-এ login code আসবে → Nestnix-এ বসাও। Two-step password থাকলে সেটাও চাইবে।
3. **➕ New Folder** দিয়ে folder বানাও → folder খুলে **⬆️ Upload File**।
4. File-এ চাপ দিলে **Downloads/Nestnix/**-এ download হবে।

## Features (v1.3.0)

- API ID/Hash GitHub Actions secret (`TG_API_ID`/`TG_API_HASH`) থেকে build-এ বসে; user-কে শুধু phone + OTP দিতে হয়
- Phone + OTP login, 2-step password support (TDLib)
- Folder তৈরি/তালিকা — প্রতিটা folder private Telegram channel; নতুন ফোনে login করলেই folder ফিরে আসে (channel description marker দিয়ে খুঁজে পায়)
- File list (document/photo/video/audio), filename search, মোট size dashboard
- Upload (document picker), download to Downloads/Nestnix
- Premium light interface (v1.2.0): dark storage card, রঙিন folder grid, Library, storage-by-type — সব হিসাব আসল file থেকে
- **Private Vault PIN lock (v1.3.0):** প্রথমবার Vault খুললে 4–6 সংখ্যার PIN বসাতে হয় (দুবার দিয়ে নিশ্চিত); PIN নিজে কোথাও থাকে না, শুধু salted hash encrypted storage-এ থাকে। Vault folder সাধারণ folder grid, Library, search, storage হিসাব আর Home upload তালিকা থেকে লুকানো — শুধু Private Vault row থেকে PIN দিয়ে খোলে। Vault row-তে long-press করলে পুরনো PIN দিয়ে নতুন PIN বসানো যায়।

## সীমাবদ্ধতা / Honest limits

- এটা Telegram-এর নিয়মের ভেতরেই চলে: file size limit, flood-wait/rate limit Telegram-ই ঠিক করে। "Unlimited free storage forever" বলে কিছু নেই — Telegram policy বদলালে সীমা বদলাতে পারে।
- গুরুত্বপূর্ণ file-এর একমাত্র copy এখানে রেখো না; backup রাখো।
- Folder channel গুলো Telegram app-এও দেখা যাবে (private channel হিসেবে) — মুছে ফেললে file-ও যাবে।
- v1-এ gallery grid, auto-backup, pause/resume এখনো নেই; পরে আসবে।
- Vault PIN শুধু Nestnix app-এর ভেতরটা lock করে; Vault-এর private channel Telegram app-এও দেখা যাবে। PIN ভুলে গেলে app থেকে PIN ফেরত/ reset করা যায় না।

## Remote switch / Kill switch

Repo root-এর `switch.json` দিয়ে সব installed copy একসাথে বন্ধ/চালু করা যায়:

- বন্ধ করতে: `switch.json`-এ `"enabled": false` করে commit করো (চাইলে `"message"`-এ কারণ লিখে দাও — app-এর blocked screen-এ সেটাই দেখাবে)।
- আবার চালু করতে: `"enabled": true` করে commit করো।
- App খোলার সময় (6s timeout) এই file check করে; বন্ধ থাকলে login/main-এ যাবে না, "অ্যাপটি বন্ধ করা হয়েছে" screen দেখাবে, Re-check button-ও আছে।
- Tradeoff: offline থাকলে শেষ জানা (cached) state ব্যবহার হয়; একদম প্রথমবার offline খুললে cache নেই বলে app চলবে (fail-open), যাতে ভুল করে brick না হয়।

## Build

GitHub Actions (`.github/workflows/build-apk.yml`) release APK বানিয়ে repo root-এ `Nestnix.apk` commit করে, যাতে raw link-এ এক ক্লিকে download হয়। Signing key permanent (`keystore/release.p12.b64`), password শুধু GitHub Actions secret-এ (`KEYSTORE_PASSWORD`) — তাই update পুরনোটার উপরেই install হয়।

TDLib: `io.github.tdlib-android:core` (Boost Software License 1.0). Nestnix-এর নিজের code original।
