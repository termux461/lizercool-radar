# Подпись релиза

Пакет: `com.lizercool.radar`, Android 10+, версия 0.1.0. Открытый сертификат `release-cert.pem` принадлежит постоянному ключу Android RSA 4096. SHA-256 сертификата (DER):

`4a9a46dd48983a96c50acfe0572dcf2dcffeeeb4f6224ff93242cf38c6ca2068`

Закрытый PKCS12 и его пароль **не входят в Git**. Сохрани выданный файл в защищённой резервной копии и пароль отдельно. Alias: `lizercool-radar-release`. Не используй новый ключ для будущих обновлений.

Первая подписанная неотладочная сборка 0.1.0 отдельно передана владельцу. Её SHA-256:
`df8347665e25fc301bbd1ee81c511bac9258b69e0c9d695f1bd83ea9e389d039`.
Проверка подписи: `apksigner verify --verbose --print-certs LizerCool-Radar-Android-0.1.0-release.apk`. Android не разрешит заменить ранее установленный debug APK другой подписью; перед удалением debug-сборки сохрани нужные данные и учти регистрацию добровольца.

## Подписывать последующие APK в GitHub Actions

1. В приватном репозитории Settings → Environments создай `android-release`, ограничь деплой веткой main и включи подтверждение владельцем, если тариф поддерживает. Используй только доверенный код основной ветки.
2. Создай **environment secrets**: `ANDROID_KEYSTORE_BASE64` — base64 всего файла PKCS12, `ANDROID_KEYSTORE_PASSWORD` — пароль PKCS12 (он же пароль ключа). Для Windows в PowerShell можно скопировать base64 напрямую в буфер обмена: `[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path '.\lizercool-radar-release.p12'))) | Set-Clipboard`. Не печатай секрет в логах и не коммить его. Очисти буфер обмена после сохранения.
3. Создай environment variable `ANDROID_CERT_SHA256` с отпечатком выше.
4. Actions → Sign Android release → Run workflow → main. Сборка, тесты и lint идут в отдельном runner без ключа; шаг подписи загружает только собранный APK, проверяет его идентичность и сертификат; затем отдаёт signed APK и SHA256SUMS в закрытый артефакт Actions. Без секретов шаг подписи завершится ошибкой, а не создаст новый случайный ключ.

Перед публикацией на устройствах проверь установку и работу на физическом Android. Проект не содержит серверный API или сайт.
