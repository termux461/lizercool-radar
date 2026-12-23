# Сборка Android
Проект: нативный Java, Gradle 8.13, Android Gradle Plugin 8.13.2, WorkManager 2.10.5. Поддержка Android 10 (API 29) и новее; compileSdk / targetSdk 36. В выпущенный APK не помещайте общие токены, admin-ключи или ключи подписи.

1. Установите JDK 17 либо 21 и Android SDK Platform 36 + Android SDK Build-Tools 35.0.0 через SDK Manager. Укажите SDK в Android Studio либо через `ANDROID_HOME`. Для сборки из исходников требуется доступ к Google Maven, Maven Central и дистрибутиву Gradle.
2. В корне проекта на Linux/macOS: `./gradlew clean testDebugUnitTest assembleDebug`; на Windows: `.\gradlew.bat clean testDebugUnitTest assembleDebug`.
3. Выход: `app/build/outputs/apk/debug/app-debug.apk`. Подпись debug подходит для локальной приёмки, а не для публикации или гарантированного обновления на устройствах участников.
4. С подключённым собственным устройством: `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Если подпись не совпала, не удаляйте установленное приложение с его данными без согласования.
5. Для публикации установите постоянный release signing отдельно от Git через защищённое хранилище CI или Android Studio (Generate Signed Bundle / APK). По умолчанию `assembleRelease` и `bundleRelease` не используют ключ владельца. Не передавайте keystore или пароли вместе с исходниками.
6. Проверьте APK до распространения: `apksigner verify --verbose --print-certs app/build/outputs/apk/debug/app-debug.apk`. Запишите SHA-256 сертификата релизной подписи и APK независимо от канала доставки.

Официальные документы: [AGP 8.13](https://developer.android.com/build/releases/agp-8-13-0-release-notes), [WorkManager](https://developer.android.com/jetpack/androidx/releases/work), [подпись](https://developer.android.com/studio/publish/app-signing).


## Проверка комплекта без установки

После **полного**, не отфильтрованного `testDebugUnitTest assembleDebug` запусти `bash qa/release-check.sh app/build/outputs/apk/debug/app-debug.apk [путь-к-архиву-исходников.zip]`. Скрипт использует Python 3 и официальные SDK Build-Tools из `ANDROID_HOME`, проверяет подпись одним сертификатом, имя пакета, launcher, SDK и разрешения реально собранного APK; при наличии исходного ZIP проверяет его структуру, CRC, обязательные файлы и типичные признаки секретов/сборочного мусора. Это не полная проверка отсутствия секретов: сверяй состав архива до отправки. `RADAR_CERT_SHA256` позволяет сравнить сертификат с заранее независимо согласованным отпечатком. Локальные XML-отчёты не доказывают проверки на телефоне или запуск полного набора, если Gradle запускался с фильтром.

К манифесту приложения WorkManager/AndroidX добавляет служебные разрешения (пробуждение при планировании, восстановление расписания после перезагрузки, объявление поддержки foreground service и собственное разрешение для приёмника). Доступ к GPS, контактам, содержимому телефона, точным будильникам или исключению из энергосбережения не запрашивается. Разрешение служб в манифесте не означает постоянный скрытый процесс.

Для постоянного ключа и подписанного CI-релиза см. [signing/README.md](signing/README.md).
