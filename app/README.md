# أنا مسلم SYR

تطبيق أندرويد (Capacitor 8 + WebView) يعرض موقع **نُور — القرآن ومواقيت الصلاة**
`https://b-xlrs.github.io/-/#/more`، مع **أذان يعمل حتى والتطبيق مغلق تمامًا**.

- **المعرّف:** `com.syr.anamuslim` — **الاسم:** أنا مسلم SYR — **الإصدار:** 1.0.0
- **شاشة البداية:** أخضر داكن وذهبي (ألوان نُور) مع البسملة وشعار أكبر بهالة ذهبية
  وعنوان «أنا مسلم SYR»؛ تظهر 3 ثوانٍ بالضبط ثم تتلاشى (300ms) لتكشف الرئيسية،
  وشريط التقدم يمتلئ من 0 إلى 100٪ خلالها. نداء `AnaMuslim.webReady()` من الموقع
  قبل 3 ثوانٍ يُتجاهل، وبعدها يزيل الشاشة فورًا؛ صفحة `public/index.html` المحلية
  (للانقطاع) مرآة للتصميم نفسه وتخفي نفسها بعد 3 ثوانٍ أيضًا.
- **الأذان والتطبيق مغلق:** الموقع ينادي `AnaMuslim.scheduleAdhan(epochMillis, title, audioUrl)`
  عند حساب الصلاة التالية؛ التطبيق يضبط منبّهًا دقيقًا (`AlarmManager.setExactAndAllowWhileIdle`)
  ويحمّل صوت الأذان في الذاكرة المؤقتة، وعند الوقت يشغّل `AdhanService`
  (خدمة أمامية) الصوت مع إشعار وزر إيقاف. بعد إعادة تشغيل الجهاز يعيد
  `BootReceiver` ضبط المنبّه المحفوظ.

## أسرار GitHub المطلوبة (Settings → Secrets and variables → Actions)

| السر | القيمة |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | محتوى ملف `keystore/KEYSTORE_BASE64.txt` (يُنسخ مرة واحدة ثم يُحذف الملف) |
| `KEYSTORE_PASSWORD` | كلمة سر المتجر — انظر `keystore/PASSWORD.txt` (يُحذف بعد النسخ) |
| `KEY_ALIAS` | `ana-muslim` |
| `KEY_PASSWORD` | نفس كلمة سر المتجر (انظر `keystore/PASSWORD.txt`) |

⚠️ **ملف التوقيع (`keystore/ana-muslim-release.keystore`) وكلمة السر لا يُرفعان إلى
GitHub أبدًا** — المجلد `keystore/` في `.gitignore`، وسير العمل يفكّ تشفير المتجر
من السر فقط أثناء البناء. احتفظ بنسخة من المتجر وكلمة السر في مكان آمن؛ فقدانهما
يعني عدم القدرة على تحديث التطبيق بنفس التوقيع.

## البناء

ادفع إلى فرع `main` (أو شغّل `workflow_dispatch`) وسيبني سير العمل
`.github/workflows/build-apk.yml` ملفي APK وAAB موقّعين وينشرهما في
GitHub Release بالوسم `anamuslim-v1.0.0-build-<رقم التشغيل>`.

للبناء محليًا:

```bash
cd app
npm install
npx cap add android
npx cap sync android
# انسخ ملفات android-patches/*.java إلى
# android/app/src/main/java/com/syr/anamuslim/ ثم طبّق تعديلات الـ Manifest
# (أو اترك ذلك لسير العمل) ثم:
cd android && ./gradlew assembleRelease bundleRelease
```

## ما يحتاجه الموقع (أُضيف في `js/app.js` في مستودع نُور)

```js
// بعد تحميل الموقع: إزالة شاشة البداية الأصلية
window.addEventListener('load', () => {
  try { window.AnaMuslim?.webReady?.(); } catch { }
}, { once: true });

// عند حساب الصلاة التالية (داخل scheduleAdhan): ضبط منبّه الأذان الأصلي
try {
  const b = window.AnaMuslim;
  if (b && typeof b.scheduleAdhan === 'function') {
    b.scheduleAdhan(+nx.at, 'حان موعد صلاة ' + p.n, adhanUrl);
  }
} catch { /* لا يوجد جسر أصلي — متصفح عادي */ }
```

كل الاستدعاءات محمية بـ `try/catch` وفحص النوع، فالموقع يعمل كما هو في المتصفح
العادي دون أي تغيير سلوكي.

## ملاحظات صادقة

- المنبّه الدقيق يحتاج إذن `SCHEDULE_EXACT_ALARM` / `USE_EXACT_ALARM` (مُصرَّح
  بهما في الـ Manifest). على بعض الأجهزة قد يؤثر توفير البطارية
  (Battery Optimization) أو وضع «عدم الإزعاج» على دقة المنبّه؛ يُنصح باستثناء
  التطبيق من تحسين البطارية.
- إذا اختار المستخدم «نغمة تنبيه قصيرة» أو «ملف أذان خاص» في الموقع، لا يوجد
  رابط صوتي عبر الإنترنت يُمرَّر للمنبّه — عندها يُشغَّل الأذان داخل الموقع فقط
  عندما يكون مفتوحًا.
- لا توجد إشعارات OneSignal في هذه النسخة؛ أُزيلت لأنها تحتاج حساب OneSignal
  خاصًا بالتطبيق.
