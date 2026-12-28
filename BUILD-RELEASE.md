# Сборка RU-BIRDS 4.0.69

Исходный снимок приложения соответствует ревизии `69667c16a2d3f3b02f9ad010d86133a8f77b4b7b`. В публичном снимке исключены кэш Python и регрессионный тест с локальными данными авторизации. Исполняемый код приложения, ресурсы и конфигурация сборки сохранены. Исходники RU-BIRDS распространяются по GPL‑3.0. Условия сторонних компонентов описаны в `THIRD-PARTY-NOTICES.md`.

Для сборки нужны JDK 17 и Android SDK 36. Укажите Android SDK через `ANDROID_HOME` или локальный `local.properties`. В архив включены нативные библиотеки ARM64 и x86_64 и обе модели, побайтово сверенные с опубликованным APK.

```powershell
./gradlew.bat testDebugUnitTest lintRelease assembleRelease
```

Для пересборки нативных библиотек дополнительно нужны Python 3, curl, Android NDK r28c и Rust 1.94.0.

```powershell
rustup toolchain install 1.94.0
rustup target add --toolchain 1.94.0 aarch64-linux-android x86_64-linux-android
$stage = 'build/tinyasr'
New-Item -ItemType Directory -Force $stage | Out-Null
Copy-Item third_party/tinyasr/tree.json "$stage/tree.json"
Copy-Item -Recurse third_party/tinyasr "$stage/source-39021c5372df3d311c9968583c60331e03ab097b"
python tools/build_tinyasr.py --ndk <путь-к-ndk-r28c>
Copy-Item app/src/debug/jniLibs/arm64-v8a/libtinyasr_rubirds.so app/src/main/jniLibs/arm64-v8a/
Copy-Item app/src/debug/jniLibs/x86_64/libtinyasr_rubirds.so app/src/main/jniLibs/x86_64/
Copy-Item app/src/debug/assets/asr/tinyasr/*.packed app/src/main/assets/asr/tinyasr/
./gradlew.bat assembleRelease
```

Скрипт сверяет исходники TinyASR с манифестом и загрузки моделей по SHA‑256. Для установки собственной сборки можно использовать отладочный APK или подписать релиз собственным ключом. Чтобы установить APK с другим сертификатом поверх приложения, Android требует сначала удалить установленный пакет с тем же идентификатором. Для сохранения данных используйте экспорт или синхронизацию до удаления.
