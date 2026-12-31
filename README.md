# B Browser Nova (prototype)

আলাদা prototype app — বর্তমান live B Browser (WebView) এতে বদলায় না।

- Package: `com.bulbuli.browser.engine`, নাম: B Browser Nova
- Engine: **Nova** — Mozilla GeckoView `162.0.20261218144139` (arm64-v8a)
  ভিত্তিতে তৈরি, Firefox-এর আসল Gecko engine, Android WebView নয়।
  GeckoView MPL-2.0 লাইসেন্সের। সৎ কথা: Nova এখনো শূন্য থেকে লেখা
  নিজের engine নয়, Gecko ভিত্তির উপর আমাদের browser।
- minSdk 26, targetSdk 35, শুধু arm64-v8a।

## Download

Bulbuli App Store থেকে নামান:
https://store.bulbuli.workers.dev/apps/b-browser-engine
বর্তমান version `0.2.1` (versionCode 3)। APK-টা Store-এর Vercel
build-এ এই source থেকেই বানানো হয় (`build_ci.py`): GeckoView AAR ও
dependency tree Mozilla/Google/Maven Central থেকে নামিয়ে
aapt2 + javac + d8 + zipalign + apksigner দিয়ে build হয়।

খেয়াল: CI build prototype debug key দিয়ে sign করা — Bulbuli upload
key নয়। পরের version-এ আসল key দিয়ে sign করলে আগেরটা uninstall
করে নতুনটা install করতে হতে পারে।

## যা কাজ করে

- Chrome-মতো উপরের bar, address/search (Bulbuli Search), একাধিক tab,
  page-by-page back, Desktop site toggle, incognito tab, popup নতুন tab-এ
- Strict tracking protection: ad/analytics/social/cryptomining/
  fingerprinting tracker block, cookie isolation
- History, Bookmarks, Downloads, Find in page, file upload, HTTPS lock,
  tab restore, clear browsing data
- Camera/mic/location site-ভিত্তিক Allow/Block

## যা এখনো নেই

Translate, reader, password saving, sync/B Account, extensions UI,
floating windows, mouse controller, download pause/resume।
Phone-এ পরীক্ষা বাকি।
