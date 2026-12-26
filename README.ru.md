<div align="center">

<img src="screenshots/logo.png" alt="Voxum">

**Android-телефон как голосовой пульт для Android TV, ИК-техники и умного дома Tuya.**

[English](README.md) | [Русский](README.ru.md) · [Website](https://brandmauer.github.io/voxum/) · [Download](https://github.com/brandmauer/voxum/releases/latest)

<table><tr><td><img src="screenshots/sc.main.jpg" width="200"><br><sub>Главная</sub></td><td><img src="screenshots/sc.pult.jpg" width="200"><br><sub>Пульт</sub></td><td><img src="screenshots/sc.voice.jpg" width="200"><br><sub>Голос</sub></td><td><img src="screenshots/sc.devices.jpg" width="200"><br><sub>Устройства</sub></td></tr></table>

</div>

## Возможности
- Голосовые команды на русском, свои слова активации и синонимы.
- Android TV по Wi-Fi (ADB), ИК-порт телефона, сценарии и ИК-пульты Tuya.
- Распознавание онлайн или офлайн: Vosk small, sherpa-onnx Zipformer, GigaAM v3 (скачиваются отдельно).
- Приложения, поиск фильмов, каналы, плейлисты, громкость, таймеры, погода.
- Ответы ИИ: Groq, Google или любой API, совместимый с OpenAI.
- Обучение непонятым фразам в одно касание, диагностика, импорт и экспорт настроек.

## Настройка
1. Установите APK из Releases (Android 6.0+).
2. На телевизоре включите режим разработчика и отладку по сети, добавьте его IP в «Настройки → Устройства».
3. При необходимости впишите свои ключи Tuya и ИИ. Готовых ключей в приложении нет.

## Сеть и приватность
Рекламы и аналитики нет. Онлайн-распознавание, Tuya, ИИ, погода и загрузка моделей используют интернет; офлайн-движки обрабатывают речь на телефоне.

## Сборка
Откройте проект в Android Studio, синхронизируйте Gradle, запустите `app`.

## Почему Voxum
Около 1 МБ (модели речи скачиваются отдельно), бесплатно, открытый код, без рекламы и регистрации. Старый телефон на Android 6 превращается в центр умного дома.

[Руководство (PDF)](web/voxum.pdf)
