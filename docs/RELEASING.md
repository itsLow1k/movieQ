# Подготовка выпуска movieQ

## Версия и совместимость

Источник версии — `version.properties`. Для каждого публичного выпуска увеличивайте `versionCode` и обновляйте отображаемую версию `versionName`. Добавляйте запись с обеими версиями и изменениями для пользователей в `CHANGELOG.md`. Ставьте тег `v<versionName>` на коммит, из которого собран выпуск, и прикладывайте подписанный APK и его SHA-256 к выпуску GitHub.

Для обновления из приложения публикуйте стабильный выпуск с числовой версией вида `1.2.3` и сохраняйте имя APK, созданное скриптом, например `movieQ-1.2.3.apk`. При загрузке приложение сверяет SHA-256 APK с полем `digest` в GitHub Releases API.

Основная сборка movieQ использует идентификатор `ru.movieq.tv`. Android устанавливает её отдельно от прежнего приложения `ru.torrent.tv`. История, настройки и сеансы входа остаются в прежней установке. В movieQ их нужно настроить заново.

Debug использует `ru.movieq.tv.debug`, а `releaseCheck` — `ru.movieq.tv.releasecheck`, чтобы проверки не меняли основную установку.

## Сборка

Требуются Android SDK платформы 37, установленные SDK Build Tools, JDK 25, Python 3 и PowerShell. Версии Gradle, AGP и зависимостей закреплены в проекте; wrapper проверяет контрольную сумму Gradle. Перед выпуском не требуется автоматически обновлять весь набор библиотек.

```powershell
./tools/prepare-release.ps1
```

Скрипт проверяет структуру пакетов, выполняет JVM-тесты и lint release, собирает оптимизированные APK и AAB. Затем проверяет фактические версию, идентификатор, TV launcher, отсутствие debuggable/testOnly, запрет backup, отсутствие отладочной Activity и файлов подписи в APK. Дополнительно проверяются выравнивание ZIP и сегментов 64-битных native-библиотек на 16 КиБ. Для подписанного APK сертификат сверяется с существующим `app/release/app-release.apk` при наличии этого файла. Ошибка проверки останавливает подготовку.

Результат: `build/distributions/<версия>/`: APK, AAB, `mapping.txt` для расшифровки стеков R8, `verification.json`, `SHA256SUMS.txt`. Каталог сборки исключён из Git. Эти файлы следует хранить вместе с тегом исходников конкретного выпуска.

Для подготовки без ключа, когда подпись намеренно отложена:

```powershell
./tools/prepare-release.ps1 -AllowUnsigned
```

Результат помещается отдельно в `build/distributions/<версия>-unsigned/`, имена APK/AAB содержат `-unsigned`, присутствует `NOT-SIGNED.txt`. Это кандидат, который необходимо пересобрать с подписью перед установкой и распространением. Повреждённая или некорректная имеющаяся подпись не считается неподписанным APK.

## Локальная подпись

Скопируйте `keystore.properties.example` в `keystore.properties` и заполните `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. В Windows-путях используйте `/`. Файл и стандартные расширения хранилищ ключей исключены из Git; храните ключ вне проекта. Альтернатива — переменные `RUTORRENT_STORE_FILE`, `RUTORRENT_STORE_PASSWORD`, `RUTORRENT_KEY_ALIAS`, `RUTORRENT_KEY_PASSWORD`; окружение имеет приоритет. Неполная настройка оставляет сборку неподписанной, а команда выпуска без `-AllowUnsigned` её отвергнет.

Последующие обновления `ru.movieq.tv` подписывайте тем же ключом, что и первую распространяемую сборку movieQ. Храните этот ключ для следующих выпусков. Для сверки сертификата можно локально положить APK предыдущего выпуска в `app/release/app-release.apk`. [Документация Android о подписи](https://developer.android.com/studio/publish/app-signing).

## Ключ Кинопоиска для сборки

Необязательный ключ по умолчанию задаётся в исключённом из Git файле `poster-defaults.properties`
через `kinopoiskApiKey` либо переменной `RUTORRENT_KINOPOISK_KEY`. Образец файла не содержит ключа.
Значение попадает в APK через BuildConfig и может быть извлечено; это общий ключ с общим лимитом.
На устройстве сохранённый личный ключ имеет приоритет. Старые пустые настройки получают
встроенное значение, а явное удаление ключа в новой версии сохраняется после перезапуска.
Без этого локального файла сборка остаётся работоспособной с Cinemeta по умолчанию и вводом личных ключей.

## Проверки на устройстве

```powershell
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleReleaseCheck
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w ru.movieq.tv.debug.test/androidx.test.runner.AndroidJUnitRunner
python tools/verify_release.py app/build/outputs/apk/releaseCheck/app-releaseCheck.apk --smoke
adb install -r app/build/outputs/apk/releaseCheck/app-releaseCheck.apk
adb shell am start -n ru.movieq.tv.releasecheck/ru.movieq.tv.MainActivity
```

`releaseCheck` наследует оптимизацию release, остаётся недоступным для отладки, подписывается debug-ключом и предназначен только для локального запуска. Отладочная Activity и тестовые ресурсы в него не включаются. Не распространяйте этот APK. После проверки его можно удалить командой `adb uninstall ru.movieq.tv.releasecheck`.

Инструментальные тесты используют локальные ответы и не доказывают доступность публичных серверов. Live-поиск, реальные постеры, воспроизведение и измерения производительности требуют отдельных явно включаемых сценариев. Перед публичным выпуском следует проверить реальный Android TV, вход/Cloudflare при необходимости и открытие доступной пользователю раздачи в его TorrServe.

## Принятые решения

- Резервное копирование и перенос данных явно исключают настройки, WebView и локальные файлы, поскольку они могут содержать сессии, ключи и пароли. Это дополнение к `allowBackup=false`; [Android отдельно описывает поведение переноса между устройствами](https://developer.android.com/identity/data/autobackup).
- HTTP оставлен для локального TorrServer и пользовательских серверов JacRed. Публичные сервисы постеров и HTML RuTracker используют HTTPS. Удаление общей поддержки HTTP сломало бы существующие локальные подключения.
- В release работает R8; методы JavascriptInterface защищены от переименования, подробные диагностические Log.d/v/i удаляются. Ошибки остаются в ограниченном журнале приложения.
- Логотип TMDB использует градиент на API 24+ и одноцветный вариант на поддерживаемом API 23.
