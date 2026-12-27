# Лицензии голосового ввода

| Компонент | Условия, указанные upstream |
|---|---|
| TinyASR на ревизии `39021c5` | GPL-3.0-or-later по Cargo.toml и LICENSE |
| Набор моделей TinyASR на ревизии `7a22af6` | GPL-3.0 по карточке набора |
| Silero VAD | MIT в собственном репозитории. Для загружаемого модельного файла сохранить происхождение и уведомления обоих проектов |
| Vosk API и Android AAR | Apache-2.0 |
| Vosk small ru 0.22 | Apache-2.0 по таблице моделей |
| JNA 5.18.0 | Двойное лицензирование LGPL-2.1-or-later / Apache-2.0 по upstream |

В исходном снимке приложения отсутствует общий LICENSE. Ветка эксперимента не изменяет лицензию проекта. Перед распространением APK с включённым TinyASR необходимо согласовать лицензию комбинированного приложения, проверить совместимость всех компонентов распространения и подготовить соответствующие исходники, инструкции сборки, уведомления и копии лицензий. Отладочную сборку оставить для внутренних испытаний до решения владельца.

[TinyASR](https://github.com/dkaraush/tinyasr/blob/39021c5372df3d311c9968583c60331e03ab097b/Cargo.toml) · [Модели TinyASR](https://huggingface.co/TelegramMessenger/TinyASR) · [Silero VAD](https://github.com/snakers4/silero-vad/blob/master/LICENSE) · [Vosk API](https://github.com/alphacep/vosk-api/blob/master/COPYING) · [Модели Vosk](https://alphacephei.com/vosk/models) · [JNA](https://github.com/java-native-access/jna/tree/5.18.0)
