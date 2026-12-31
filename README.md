# B Browser Nova (prototype)

আলাদা prototype app — বর্তমান live B Browser (WebView) এতে বদলায় না।
পরিকল্পনা: এটাই শেষে মূল B Browser হবে, নাম থাকবে B Browser;
এখন prototype নামই থাকছে।

- Package: `com.bulbuli.browser.engine`, নাম: B Browser Nova
- Engine: **Nova** — Mozilla GeckoView `162.0.20261218144139` (arm64-v8a)
  ভিত্তিতে তৈরি, Firefox-এর আসল Gecko engine, Android WebView নয়।
  GeckoView MPL-2.0 লাইসেন্সের। সৎ কথা: Nova এখনো শূন্য থেকে লেখা
  নিজের engine নয়, Gecko ভিত্তির উপর আমাদের browser।
- minSdk 26, targetSdk 35, শুধু arm64-v8a।

## Download

Bulbuli App Store থেকে নামান:
https://store.bulbuli.workers.dev/apps/b-browser-engine
এই source-এর version `0.3.4` (versionCode 8); Store listing-এ
সেই version-ই দেখানোর কথা। APK-টা Store-এর Vercel build-এ এই
source থেকেই বানানো হয় (`build_ci.py`): GeckoView AAR ও dependency
tree Mozilla/Google/Maven Central থেকে নামিয়ে aapt2 + javac + d8 +
zipalign + apksigner দিয়ে build হয়।

খেয়াল: CI build prototype debug key দিয়ে sign করা — Bulbuli upload
key নয়। পরের version-এ আসল key দিয়ে sign করলে আগেরটা uninstall
করে নতুনটা install করতে হতে পারে।

## 0.3.4-তে যা এলো

- **Gmail/Google login fix**: login popup এখন Gecko নিজে load করে
  (আগে আমরা load করে race বানাতাম, account list আসত না/blank হতো);
  popup নিজে বন্ধ হলে আগের page-এ ফিরে আসে; menu-তে "Gmail login"
  — account বেছে login করার page নিজের tab-এ খোলে।
- 0.3.4 phone-এ পরীক্ষা বাকি।

## 0.3.3-তে যা এলো

- **Chrome ছাড়ার ব্যবস্থা শুরু**: menu থেকে "Set as default browser"
  (Android-এর নিজের পর্দায় confirm), প্রথমবার একবার ভদ্রভাবে জিজ্ঞেস
  করে, "Check for update" Store-এর Nova page খোলে।
- 0.3.4 phone-এ পরীক্ষা বাকি।

## 0.3.2-তে যা এলো

- **গতি**: চলতি tab high priority + active, পেছনের tab inactive
  (Chrome-এর মতো শক্তি চলতি page-এ); progress tick-এ পুরো bar
  আবার আঁকা বন্ধ; session save debounce; history একবারই লেখা হয়;
  tab বদলালে first paint পর্যন্ত cover, সাদা ঝলক কম।
- 0.3.4 phone-এ পরীক্ষা বাকি।

## 0.3.1-তে যা এলো

- **Blank about:blank fix**: নতুন session-এর প্রথম about:blank আর
  আসল page-এর ঠিকানা মুছে save হয় না; পুরনো save করা blank tab
  restore-এ বাদ যায়; page আটকে থাকলে watchdog একবার আবার load করে।
- **Slow load fix**: history/session-এর file লেখা এখন background-এ
  হয় (আগে প্রতিটা event-এ UI thread-এ পুরো JSON লেখা হতো);
  restore-এ শুধু চলতি tab আগে খোলে, বাকি tab tap করলে খোলে।
- 0.3.4 phone-এ পরীক্ষা বাকি।

## 0.3.0-তে যা এলো

- **Layout fix**: Android 15 edge-to-edge-এ status bar / navigation
  bar / cutout-এর জায়গা ছেড়ে layout বসে — উপরের bar আর ঘড়ি/charge
  আইকনের সঙ্গে মেশে না। Status bar-এর রঙ bar-এর সঙ্গে মেলে, আইকন
  light/dark ঠিক থাকে (incognito dark হলে উল্টো)। Error screen-এও
  একই নিয়ম।
- **Chrome-মতো mobile top bar** মূল B Browser-এর মতো: home আইকন,
  peach address pill (ভিতরে site-info/lock, live URL দেখায়), +
  (new tab), tab-count square, ⋮ menu। Back/forward/reload এখন
  menu-তে; system back আগের মতো page-by-page।
- **Tab cap 16** সব পথে: new tab, popup (cap-এ popup একই tab-এ
  খোলে), restore, duplicate।
- Reopen closed tab, duplicate tab, share page, copy link।
- Translate to Bengali — সৎ কথা: নিজের translate engine এখনো নেই,
  menu থেকে Google Translate-এর পেজ নতুন tab-এ খোলে।
- Reading list: save/list/open/delete, phone-এই persist থাকে;
  incognito পেজ save হয় না।
- Pin tab: তালিকায় সবার আগে, close করতে গেলে আগে জিজ্ঞেস করে,
  সাধারণ tab-এর pin app বন্ধ করলেও থাকে (incognito pin থাকে না)।
- Menu থেকে B Account / B Mail / Bulbuli AI / App Store — প্রতিটা
  নিজের tab-এ, আগের tab থাকলে সেটাই সামনে আসে (duplicate নয়)।
  Home-ও একই নিয়মে নিজের tab-এ।
- Tracking protection strict/standard toggle menu-তে; default strict।

## যা কাজ করে (আগের থেকে)

- Address/search (Bulbuli Search), একাধিক tab, page-by-page back,
  Desktop site toggle, incognito tab, popup নতুন tab-এ
- Strict tracking protection: ad/analytics/social/cryptomining/
  fingerprinting tracker block, cookie isolation
- History, Bookmarks, Downloads, Find in page, file upload, HTTPS lock,
  tab restore, clear browsing data
- Camera/mic/location site-ভিত্তিক Allow/Block

## যা এখনো নেই

Reader mode, password saving, sync (B Account দিয়ে sync এখনো হয় না —
menu entry শুধু website-এর tab খোলে), extensions UI, floating
windows, mouse controller, Desktop Mode পুরোটা (শুধু Desktop site
toggle আছে), download pause/resume, নিজের translate engine।
0.3.4 phone-এ পরীক্ষা বাকি।
