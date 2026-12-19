# 🪺 Nestnix

Nestnix তোমার নিজের Telegram account-কে cloud storage বানায়। প্রতিটা **folder = একটা private Telegram channel**, file গুলো ওই channel-এই থাকে — তোমার account, তোমার নিয়ন্ত্রণ।

Nestnix turns your own Telegram account into cloud storage. Each **folder is a private Telegram channel**; files live in that channel under your account.

## Download / ডাউনলোড

এক ক্লিকে APK: https://github.com/Eshanxx2/Nestnix/raw/main/Nestnix.apk

## প্রথমবার setup / First-run setup

1. Nestnix খোলো → **phone number** বসাও। (API ID/Hash app-এ বসাতে হয় না — owner GitHub Actions secret `TG_API_ID` ও `TG_API_HASH` থেকে build-এর সময় বসিয়ে দেয়; secret-এর মান কখনো chat/repo-তে লেখা যাবে না।)
2. Telegram app-এ login code আসবে → Nestnix-এ বসাও। Two-step password থাকলে সেটাও চাইবে।
3. **➕ New Folder** দিয়ে folder বানাও → folder খুলে **⬆️ Upload File**।
4. File-এ চাপ দিলে app-এর ভেতরেই **preview/streaming** হবে। Long-press করলে **Make offline** (শুধু app-এর ভেতরে, gallery-তে যাবে না), **Save to phone** (Downloads/Nestnix — বাইরে দেখা যাবে) আর Star পাবে।

## Features (v1.6.0)

- API ID/Hash GitHub Actions secret (`TG_API_ID`/`TG_API_HASH`) থেকে build-এ বসে; user-কে শুধু phone + OTP দিতে হয়
- Phone + OTP login, 2-step password support (TDLib)
- Folder তৈরি/তালিকা — প্রতিটা folder private Telegram channel; নতুন ফোনে login করলেই folder ফিরে আসে (channel description marker দিয়ে খুঁজে পায়)
- File list (document/photo/video/audio), filename search, মোট size dashboard
- Upload (document picker)
- **Online preview (v1.6.0):** ছবিতে চাপ দিলে full-screen viewer (pinch zoom, swipe করে পরের ছবি), PDF পৃষ্ঠা ধরে পড়া, text file পড়া — সব app-এর ভেতরে, gallery-তে কিছু যায় না। File list-এ thumbnail-ও দেখা যায়।
- **Online streaming (v1.6.0):** video/audio চাপ দিলেই buffer করে play শুরু, পেছনে download চলতে থাকে; seek শুধু buffer হওয়া অংশ পর্যন্ত (download শেষ হলে পুরোটা), speed 0.5×–2×, rotate/fullscreen। Audio background-এ বাজতে থাকে notification সহ।
- **Offline download (v1.6.0):** long-press → Make offline দিলে file app-এর private storage-এ থাকে — gallery/Downloads/অন্য app-এ কখনো দেখা যায় না। Offline tab-এ তালিকা, মোট size, মুছে ফেলা ও সব মুছা যায়। বাইরে নিতে চাইলে আলাদা করে Save to phone (Downloads) দিতে হয়।
- Premium light interface (v1.2.0): dark storage card, রঙিন folder grid, Library, storage-by-type — সব হিসাব আসল file থেকে
- **Premium theme + Settings (v1.4.0):** Light/Dark theme, 5 accent colors, Grid/List view, sort by Date/Name/Size, Recent files on Home, bottom navigation (Home/Library/Upload/Settings) — সব choice ফোনে save থাকে।
- **Auto Backup (v1.5.0):** Settings → Auto Backup থেকে Camera / Screenshots / WhatsApp photos & videos আলাদা toggle করে চালু করা যায়, সাথে "+ Choose any folder" দিয়ে যেকোনো folder (SAF) যোগ করা যায়। প্রতিটা source-এর জন্য আলাদা private channel ("Nestnix Backup — Camera" ইত্যাদি) তৈরি হয়; file original quality-তে document হিসেবে, আসল filename-এই ওঠে। Wi-Fi only default চালু — mobile data-তে backup চলবে না, Wi-Fi এলে নিজে চলবে। Backup app খুললে, প্রতি ঘণ্টায় background-এ (JobScheduler), আর "Backup now" চাপলে চলে; notification-এ progress ও Pause/Cancel থাকে। একই file দুইবার ওঠে না (ফোনে dedupe তালিকা থাকে, Telegram-এ পাঠানো সফল হলেই তালিকায় ওঠে)। ফোনের file কখনো মোছা হয় না।
- **Private Vault PIN lock (v1.3.0):** প্রথমবার Vault খুললে 4–6 সংখ্যার PIN বসাতে হয় (দুবার দিয়ে নিশ্চিত); PIN নিজে কোথাও থাকে না, শুধু salted hash encrypted storage-এ থাকে। Vault folder সাধারণ folder grid, Library, search, storage হিসাব আর Home upload তালিকা থেকে লুকানো — শুধু Private Vault row থেকে PIN দিয়ে খোলে। Vault row-তে long-press করলে পুরনো PIN দিয়ে নতুন PIN বসানো যায়।

## সীমাবদ্ধতা / Honest limits

- এটা Telegram-এর নিয়মের ভেতরেই চলে: file size limit, flood-wait/rate limit Telegram-ই ঠিক করে। "Unlimited free storage forever" বলে কিছু নেই — Telegram policy বদলালে সীমা বদলাতে পারে।
- গুরুত্বপূর্ণ file-এর একমাত্র copy এখানে রেখো না; backup রাখো।
- Folder channel গুলো Telegram app-এও দেখা যাবে (private channel হিসেবে) — মুছে ফেললে file-ও যাবে।
- Gallery grid এখনো নেই; পরে আসবে। Auto Backup-এর pause মানে চলমান run থামানো — বাকি file পরের run-এ ওঠে, মাঝপথের একটা file আবার শুরু থেকে উঠতে পারে।
- Auto Backup শুধু তখনই চলবে যখন Nestnix-এ login করা আছে; logout থাকলে background backup "login needed" বলে থামবে। Android-এর background সীমা (battery saver, dataSync foreground-service সময়সীমা) বড় backup-কে পরের run-এ ঠেলে দিতে পারে — dedupe থাকায় file হারায় না, শুধু দেরি হয়।
- Backup folder গুলো সাধারণ folder হিসেবেই Home-এ দেখা যাবে (private channel বলে Telegram app-এও দেখা যাবে)। App uninstall/reinstall করলে dedupe তালিকা মুছে যায় — তখন আগের file আবার উঠতে পারে (duplicate)।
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

## Video playback (v1.9.0) / Credits

সব ধরনের video (mp4, mkv, webm, mov, ts/m2ts, avi, flv, wmv, 3gp, mpg/mpeg; HEVC/H.265, VP9, AV1; AC3/DTS/Opus audio track) app-এর ভেতরেই online stream হয়ে autoplay হয় — format বাছতে হয় না।

- [AndroidX Media3 ExoPlayer](https://github.com/androidx/media) — Apache License 2.0
- [NextLib Media3 FFmpeg extension](https://github.com/anilbeesetti/nextlib) — GNU GPL v3.0 (FFmpeg software decoding for codecs the phone lacks)
- [TDLib](https://github.com/tdlib/td) — Boost Software License 1.0
