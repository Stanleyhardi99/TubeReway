<div align="center">

<img src="../../assets/logo.png" width="96" height="96" alt="TubeReway">

# تیوب ری‌وی (TubeReway)

<h3>یوتیوب روی تلویزیون — بدون فیلترشکن، بدون تبلیغ.</h3>

یک کلاینت متن‌باز و مستقل یوتیوب برای <b>اندروید تی‌وی</b> و باکس‌ها (روی گوشی هم کار می‌کند).
یوتیوب را از مسیر فرانت‌اندهای خود گوگل می‌گیرد؛ پس ویدیو مستقیم از سرورهای گوگل پخش می‌شود و
هیچ سروری از ما در مسیر ویدیو نیست.

<p>
<a href="https://github.com/Stanleyhardi99/TubeReway/releases/latest"><img alt="آخرین نسخه" src="https://img.shields.io/github/v/release/Stanleyhardi99/TubeReway?style=flat-square&label=release&labelColor=181c20&color=e5322d"></a>
<img alt="پلتفرم" src="https://img.shields.io/badge/Android%20TV%20%C2%B7%20Box%20%C2%B7%20Phone-24%2B-e5322d?style=flat-square&labelColor=181c20">
<a href="../../../LICENSE"><img alt="لایسنس MIT" src="https://img.shields.io/badge/license-MIT-e5322d?style=flat-square&labelColor=181c20"></a>
<img alt="بدون فیلترشکن · بدون تبلیغ" src="https://img.shields.io/badge/no%20VPN%20%C2%B7%20no%20ads-%E2%9C%93-1db954?style=flat-square&labelColor=181c20">
</p>

**[دانلود](#دانلود)** · **[ویژگی‌ها](#ویژگیها)** · **[ساخت (Build)](#ساخت-build)** · **[چطور کار می‌کند](#چطور-کار-میکند)**

**به زبان‌های دیگر:** [English](../../../README.md) · [فارسی](README.md)


</div>

<br>

## ویژگی‌ها

<table>
<tr>
<td width="33%" valign="top">

**🚫 بدون فیلترشکن**<br>
از مسیر فرانت‌اندهای باز گوگل به یوتیوب می‌رسد. چیزی از ما در مسیر ویدیو نیست؛ مستقیم از سرورهای گوگل پخش می‌شود.

</td>
<td width="33%" valign="top">

**🧼 بدون تبلیغ**<br>
نه تبلیغ ابتدایی، نه وسط ویدیو، نه بنر. فقط خود ویدیو.

</td>
<td width="33%" valign="top">

**🎞️ کیفیت بالا**<br>
فوری شروع می‌کند و وقتی خط اجازه دهد به ۷۲۰ می‌رود — و وسط پخش دیگر قطع نمی‌شود.

</td>
</tr>
<tr>
<td width="33%" valign="top">

**📺 ساخته‌شده برای تلویزیون**<br>
صفحه خانه سینمایی، ردیف‌های پربازدید و منوی کناری با فوکوس — همه برای ریموت. روی گوشی منو پایین صفحه است و با کشیدن انگشت عقب‌جلو می‌رود.

</td>
<td width="33%" valign="top">

**🔎 پیدا کردن سریع**<br>
جستجو با فیلتر (کلیپ کوتاه، فیلم بلند، پربازدیدترین، زبان و کشور)، موضوع‌ها و دسته‌بندی‌ها، پربازدیدهای ایران و جهان، و نشان کردن ویدیو و سریال.

</td>
<td width="33%" valign="top">

**⏯️ جای دیدن را نگه می‌دارد**<br>
تاریخچه، ادامه دیدن و پخش خودکار ویدیوی بعدی. سریال‌ها همه قسمت‌ها را یکجا دارند و قسمت بعد خودش پخش می‌شود.

</td>
</tr>
</table>

## دانلود

آخرین نسخه را از **[Releases](https://github.com/Stanleyhardi99/TubeReway/releases/latest)** بگیرید، یا مستقیم (نسخه ۰٫۹٫۲۱):

- **گوشی:**
  ```
  https://github.com/Stanleyhardi99/TubeReway/releases/download/v0.9.21/TubeReway-0.9.21-phone.apk
  ```
- **تلویزیون و باکس اندروید:**
  ```
  https://github.com/Stanleyhardi99/TubeReway/releases/download/v0.9.21/TubeReway-0.9.21.apk
  ```

نسخه تلویزیون خودش از همین صفحه به‌روز می‌شود؛ نسخه گوشی نسخه جدید را خبر می‌دهد و از همین‌جا دانلود می‌شود.

**نصب:** فایل APK را باز کنید و اگر پرسید، نصب از مرورگر/فایل‌منیجر را اجازه دهید. اگر Google
Play Protect درباره «برنامه ناشناس» هشدار داد، روی **More details ← Install anyway** بزنید — برنامه
سالم است (فقط مجوز `INTERNET`، بدون ردیاب؛ بخش [امنیت](#امنیت)).

## ساخت (Build)

نیازمند JDK 17 و Android SDK (کامپایل/تارگت SDK 36). رپر گریدل همراه مخزن است.

```sh
git clone https://github.com/Stanleyhardi99/TubeReway.git
cd TubeReway
./gradlew assembleDebug        # ← app/build/outputs/apk/debug/app-debug.apk
```

نسخه **ریلیز** با یک کی‌استور امضا می‌شود که در مخزن **نیست** — مسیر و رمزهایش از `secrets.env`
(در gitignore) خوانده می‌شوند. بدون آن، همان نسخه دیباگ بالا را بسازید.


## چطور کار می‌کند

در ایران، `youtube.com` و `googlevideo.com` بر اساس نام مسدودند، ولی `www.google.com` باز است و
فرانت‌اندهای گوگل، یوتیوب را به درخواستی که نام TLS آن `www.google.com` و هدر `Host` آن میزبان
واقعی است، سرو می‌کنند. تیوب ری‌وی هر درخواست را همین‌طور می‌فرستد، روی اتصال به آدرس سرور واقعی،
و گواهی همچنان نسبت به یک دامنه گوگل بررسی می‌شود — پس ویدیو مستقیم از گوگل می‌آید و چیزی از ما در
میان نیست. برای ۷۲۰ از وب‌پلیر خود یوتیوب (SABR) با یک توکن اصالت استفاده می‌شود؛ ۳۶۰ کف
بدون‌توکن است که همیشه پخش می‌شود.

## امنیت

- نسخه گوشی فقط مجوز `INTERNET` دارد؛ نسخه تلویزیون برای نصب به‌روزرسانی خودش از گیت‌هاب `REQUEST_INSTALL_PACKAGES` هم دارد و فقط فایلی با همان امضای برنامه را نصب می‌کند — نه مکان، نه مخاطبین، نه ذخیره‌ساز، نه حساب، نه آنالیتیکس.
- فقط HTTPS، cleartext بسته، گواهی‌ها بررسی می‌شوند؛ `allowBackup` خاموش.
- هیچ رمزی در مخزن نیست؛ کلید امضای ریلیز بیرون مخزن است.
- حل‌کننده امضای `n` در `app/src/main/assets/ejs/`، همان EJS yt-dlp است (Unlicense/MIT/ISC) و
  لایسنس خودش کنارش نگه داشته شده.

## لایسنس

[MIT](../../../LICENSE) © TubeReway. اپلیکیشنی **مستقل و غیررسمی** — وابسته به، مورد تأیید، یا مرتبط
با یوتیوب/گوگل نیست. «YouTube» علامت تجاری Google LLC است.
