# Как выпустить релиз

Релиз собирает и публикует только CI (`.github/workflows/release.yml`) по тегу `v*` на `main`
(docs/PROMPT.md, 19). С ноутбука релизы не выпускаются: ключ подписи живёт в секретах CI и у автора.

## Один раз

1. **Ключ подписи.** Сгенерировать и **не потерять**: без Play App Signing он единственный, и с
   потерей ни один установленный APK больше не обновится поверх — только удаление со всей перепиской.

   ```sh
   keytool -genkeypair -keystore iskra-release.jks -alias iskra -keyalg RSA -keysize 4096 -validity 10000
   ```

   Хранить у автора и зашифрованной копией в другом месте. **Никогда в репозитории** (`.gitignore`
   ловит `*.jks`, CI — gitleaks).
2. **Секреты** (Settings → Secrets and variables → Actions):
   - `ISKRA_KEYSTORE_BASE64` — `base64 -i iskra-release.jks`;
   - `ISKRA_KEYSTORE_PASSWORD`, `ISKRA_KEY_ALIAS`, `ISKRA_KEY_PASSWORD`.
3. **Переменная** `ISKRA_CERT_SHA256` — отпечаток сертификата (не секрет): workflow сверяет с ним
   подпись каждого APK и пишет его в описание релиза.

   ```sh
   keytool -list -v -keystore iskra-release.jks -alias iskra | grep SHA256
   ```

4. **Firebase для `gms`:** `app/src/gms/google-services.json` в репозитории и вход
   `wtf.iskra-android` в Sygnal (`docs/PUSH-GATEWAY.md`). Без файла workflow релиз не выпускает:
   `gms` без пушей — не релиз.
5. **Открыть репозиторий** (docs/PROMPT.md, 19.2). Workflow проверяет `visibility == PUBLIC` и
   отказывает: релиз в закрытом репозитории никто не скачает, а проверка обновлений получит 404.
   Репозиторий после этого не переименовывается и не переносится — старые версии ищут обновления
   только по адресу `iskra-app/iskra-android`.

## Каждый релиз

1. `versionName` и `versionCode` в `app/build.gradle.kts`. `versionName` — синхронно с iOS,
   `versionCode` — только растёт: встроенная проверка обновлений сравнивает именно его.
2. `release-notes/<versionName>.json` — «Что нового» на семи языках, русский пишется первым:

   ```json
   {"ru": "…", "en": "…", "de": "…", "es": "…", "fr": "…", "ja": "…", "zh-Hans": "…"}
   ```

   Проверить: `scripts/release_json.py --check-notes release-notes/1.4.0.json`.
3. Влить в `main`, поставить тег `v<versionName>` на коммит в `main`, отправить тег.

Сборка, подпись и публикация идут на разных исполнителях GitHub Actions.

1. `build` без ключа запускает `check`, собирает оба варианта для двух ABI, проверяет
   выравнивание на 16 КБ и передаёт четыре неподписанных APK по идентификатору артефакта.
2. `sign` запускает `apksigner` без Gradle. Ключ доступен только на этом шаге. Временный файл
   удаляется при выходе. После подписи проверяются схема v3, единственный подписант,
   его отпечаток, пакет, версия и ABI. Из готовых файлов формируются `release.json` и `SHA256SUMS`.
3. Только `release` имеет право записи. Он сверяет контрольные суммы, открытость репозитория
   и коммит тега, затем публикует четыре APK, `SHA256SUMS` и `release.json`.

Публичный `ISKRA_CERT_SHA256` принимается как 64 hex-цифры или пары через двоеточие.
Для Android App Links сверьте этот отпечаток и манифест выпуска скриптом
`scripts/set-assetlinks-cert.sh --release /path/to/release.json "$ISKRA_CERT_SHA256"`
в репозитории `s.iskra.wtf`. Проверку содержимого повторите с `--check`.
Для домена нужен сертификат распространяемого приложения.

Схема v3 даёт ротацию ключа. Схемы v2 при minSdk 29 apksigner не ставит: все поддерживаемые Android
проверяют v3.

`release.json` пишет `scripts/release_json.py` из готовых APK — никогда руками. Встроенная проверка
обновлений читает `releases/latest/download/release.json`. Пре-релизы и черновики в `latest` не
попадают, поэтому опубликованный релиз — это и есть канал.

## Проверить workflow без релиза

Запустите `python3 -B scripts/test_release_json.py`. Тестам не нужны ключи и сеть.

Для сквозной проверки используйте одноразовый тестовый ключ и временный каталог за пределами
репозитория. Сначала соберите `./gradlew assembleGmsRelease assembleFossRelease` без переменных
подписи. В подкаталог `unsigned/` скопируйте четыре `app-*-release-unsigned.apk`.
В окружении шага подписи задайте четыре тестовые переменные из пункта 2 и `RUNNER_TEMP`
с путём к временному каталогу. Из этого каталога выполните команды ниже.
`REPO` указывает на корень репозитория, `VERSION` совпадает с `versionName`,
`ISKRA_CERT_SHA256` содержит публичный отпечаток тестового ключа.

```sh
tools="$ANDROID_HOME/build-tools/37.0.0"
bash "$REPO/scripts/sign_release.sh" "$tools" "$VERSION"
python3 "$REPO/scripts/release_json.py" --dist dist --notes "$REPO/release-notes/$VERSION.json" \
  --apksigner "$tools/apksigner" --aapt2 "$tools/aapt2" --expect-cert "$ISKRA_CERT_SHA256"
```

Не публикуйте тестовые APK и отпечатки.
