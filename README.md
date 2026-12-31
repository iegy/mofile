# MoFile

**Mohammed Hussein | iegy.net**

> الحالة: **نسخة تجريبية 1.0.0-beta1**. ليست مستقرة بعد. التفاصيل في [docs/STATUS.md](docs/STATUS.md).
> Status: **beta 1.0.0-beta1**, not stable yet. See [docs/STATUS.md](docs/STATUS.md).

## بالعربي

MoFile مدير ملفات أندرويد أصلي بالعربي والإنجليزي، مبني حول سلامة الملفات. لا حسابات ولا إعلانات ولا تحليلات ولا صلاحية إنترنت.

- **تصفح** المجلدات المسموحة فقط، مع ترتيب وعرض قائمة أو شبكة وإظهار المخفي، ودعم كامل للاتجاه من اليمين لليسار.
- **نسخ ونقل آمن**: مراجعة قبل البدء، تعارض الأسماء يحتفظ بالنسختين ولا يستبدل أبدًا، تحقق من النسخة، إلغاء وإعادة محاولة للفاشل فقط، وسجل عمليات يكمل بعد إعادة التشغيل.
- **السلة المؤقتة (Basket)**: اجمع ملفات من أماكن مختلفة كمراجع فقط، ثم انسخها أو انقلها أو شاركها معًا، واحفظها كمجموعة.
- **سلة المحذوفات**: الحذف يذهب لمجلد مخفي `.MoFileTrash` داخل نفس المكان، مع استعادة لمكان تختاره إن اختفى الأصل. الحذف النهائي منفصل وله تأكيد.
- **بحث عربي وإنجليزي** يفهم «صور واتساب» و«فيديوهات كبيرة هذا الأسبوع» و«pdf أقدم من 30 يوم»، ويوحّد أ/إ/آ/ا والتشكيل والأرقام ٥٠٠/500، مع فلاتر محفوظة.
- **تحليل المساحة**: أكبر المجلدات والملفات، الملفات الكبيرة، التنزيلات القديمة، والمكررات المؤكدة بـ SHA-256 كامل ومقارنة بايت ببايت. لا يوجد تحديد مسبق للحذف.
- **أدوات**: إنشاء وتصفح وفك ZIP بأمان، وإعادة تسمية جماعية مع معاينة قبل/بعد.

### النسختان
- **scoped** (`net.iegy.mofile.scoped`): تعمل على المجلدات التي تختارها من منتقي النظام فقط، بدون `MANAGE_EXTERNAL_STORAGE`. مناسبة للمتجر.
- **full** (`net.iegy.mofile`): تطلب «إدارة كل الملفات» لتعمل كمدير ملفات تقليدي. للتوزيع المباشر.

### التثبيت للتجربة
حمّل ملف `MoFile-…-debug-….apk` من آخر تشغيل ناجح في GitHub Actions أو من صفحة الإصدارات التجريبية، وفعّل التثبيت من مصادر غير معروفة. ملفات release غير موقعة ولا تُثبت مباشرة.

## English

MoFile is a native Android file manager (Arabic & English) built around data safety. No accounts, ads, analytics or INTERNET permission.

- **Browse** only the places you allow; list/grid, sort, hidden files, full RTL.
- **Safe copy/move**: review first, name conflicts always keep both (never replace), verified copies, cancel and retry-failed-only, a persistent operations log that survives restarts.
- **Basket**: collect references from anywhere, then copy/move/share together; save as a collection.
- **Trash**: items move to a hidden `.MoFileTrash` folder on the same storage, restorable to a folder you choose if the original is gone. Permanent delete is separate and confirmed.
- **Arabic + English search** with natural phrases, Arabic letter/diacritic/digit normalisation and saved live filters.
- **Space**: largest folders/files, large files, old downloads, and duplicates confirmed by full SHA-256 plus a byte-by-byte check. Nothing is preselected for deletion.
- **Tools**: safe ZIP create/browse/extract, batch rename with a full before/after preview.

### Build
```
./gradlew :core:test :storage:testDebugUnitTest :app:testScopedDebugUnitTest :app:testFullDebugUnitTest
./gradlew :app:lintScopedDebug :app:lintFullDebug :app:assembleScopedDebug :app:assembleFullDebug
./gradlew :app:connectedScopedDebugAndroidTest :app:connectedFullDebugAndroidTest   # needs a device/emulator
```
JDK 17, Android SDK 36. CI: `.github/workflows/android.yml` (device tests run manually via *workflow_dispatch*).

### Documents
[STATUS](docs/STATUS.md) · [ARCHITECTURE](docs/ARCHITECTURE.md) · [PRIVACY](docs/PRIVACY.md) · [TESTS](docs/TESTS.md) · [PERFORMANCE](docs/PERFORMANCE.md) · [PLAY-ACCESS](docs/PLAY-ACCESS.md) · [DECISIONS](docs/DECISIONS.md) · [THIRD-PARTY](docs/THIRD-PARTY.md) · [CHANGELOG](CHANGELOG.md)

### License
© Mohammed Hussein, iegy.net. All rights reserved: the source code is private to its owner and may not be copied, changed or redistributed. Third-party libraries keep their own licenses ([docs/THIRD-PARTY.md](docs/THIRD-PARTY.md)).
