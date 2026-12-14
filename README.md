# 🎵 Car Folder Player
<img width="2048" height="2048" alt="CarFolderPlayer3" src="https://github.com/user-attachments/assets/1a32167f-b1fe-44d4-850b-131431b45706" />
**Ultra-lightweight, folder-based Android music player built specifically for car head units.**  
**Надлегкий автомобільний музичний плеєр для Android-магнітол із відтворенням за папками.**

[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B-3B82F6.svg)](#)
[![Orientation](https://img.shields.io/badge/Orientation-Landscape-1E1E1E.svg)](#)
[![Engine](https://img.shields.io/badge/Engine-Media3%20ExoPlayer-00E5FF.svg)](#)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](#)

[English](#-english) | [Українська](#-українська)

---

## 🇬🇧 English

### Overview
**CarFolder Player** is a minimalist, zero-bloat audio player designed for landscape Android car head units (AOSP / aftermarket stereo systems). Unlike traditional players overloaded with heavy media library scanners, artist/album databases, or streaming integrations, CarFolder Player does one thing well: **it opens a folder on your USB flash drive and plays your music immediately.**

Inspired by the clean, flat aesthetic of [OpenLauncher](https://github.com/dw2lam/openlauncher), it features large touch targets for safe driving and native `MediaSession` integration for launcher widgets and steering wheel controls.

### Key Features
* **Direct Folder & USB Playback:** Pick your root music directory via Android Storage Access Framework (SAF) and switch between subfolders in 1–2 taps. Supports `.mp3`, `.flac`, `.wav`, `.m4a`, `.ogg`, and `.aac`.
* **Driver-Friendly Split UI (2/3 + 1/3):**
  * **Left Pane (67%):** Large embedded album artwork, track metadata (Title, Artist, Album), thick touch-friendly seekbar, and oversized playback controls (Shuffle, Previous, Play/Pause, Next, Repeat).
  * **Right Pane (33%):** Scrollable playlist of the current folder with active track highlighting and auto-scroll.
* **Native Launcher & SWC Integration:** Full `MediaSessionService` support ensures seamless compatibility with **OpenLauncher's built-in media widget**, system lockscreens, and physical Steering Wheel Controls (SWC).
* **Built for Car Head Units:**
  * **Auto-Play with Configurable Startup Delay (`0s–8s`):** Waits for USB flash drives to finish mounting after ignition (`ACC ON` / boot) before resuming playback.
  * **Steering Wheel Long-Press Folder Switching:** Hold `Next` or `Previous` on your steering wheel to jump directly to the next or previous folder.
  * **Auto-Advance Folder:** Automatically moves to the next folder once the current folder finishes.
  * **Per-Folder Position Memory:** Remembers the exact track and timestamp for each folder independently (great for switching between music folders and long DJ mixes or audiobooks).
  * **Audio Focus Management:** Automatically pauses or ducks volume during navigation voice prompts and phone calls.

### Tech Stack
* **Language:** Kotlin
* **Playback Engine:** AndroidX Media3 (`ExoPlayer` + `MediaSessionService` foreground service)
* **Storage & Metadata:** Storage Access Framework (`DocumentFile` / `ContentResolver`) + asynchronous `MediaMetadataRetriever` with `LruCache` artwork caching
* **Compatibility:** Android 7.0 (API 24) and higher

### Installation
1. Download the latest `.apk` from the [Releases](../../releases) page.
2. Install it on your Android head unit.
3. *(Recommended)* Add **CarFolder Player** to your head unit's **Auto-Start / Memory Whitelist / Sleep Protection** settings so playback resumes instantly after `ACC OFF/ON`.
4. Open **Settings** inside the app and select your USB flash drive or root music folder.

---

## 🇺🇦 Українська

### Огляд
**CarFolder Player** — це мінімалістичний та максимально швидкий аудіоплеєр, створений спеціально для автомобільних головних пристроїв (Android-магнітол) в альбомній орієнтації. На відміну від громіздких медіакомбайнів із повільним індексуванням бібліотек за виконавцями та жанрами, цей плеєр вирішує головне завдання водія: **обрати потрібну папку на USB-флешці та миттєво увімкнути музику.**

Інтерфейс натхненний лаконічним стилем [OpenLauncher](https://github.com/dw2lam/openlauncher), має великі кнопки для безпечного керування за кермом і повноцінно працює зі штатним віджетом програвання цього лаунчера та кнопками на кермі.

### Основні можливості
* **Просте відтворення з папок та USB-флешок:** Вибір кореневої директорії з музикою через системний Storage Access Framework (SAF) та швидке перемикання підпапок у 1–2 дотики. Підтримуються формати `.mp3`, `.flac`, `.wav`, `.m4a`, `.ogg`, `.aac`.
* **Ергономічний інтерфейс (2/3 + 1/3):**
  * **Ліва частина (67% екрана):** Обкладинка треку з тегів, назва, виконавець та альбом, зручний seekbar і великі кнопки керування (перемішування, попередній, плей/пауза, наступний, повтор).
  * **Права частина (33% екрана):** Список треків поточної папки з підсвічуванням активної композиції та автопрокруткою.
* **Інтеграція з віджетом лаунчера та кнопками на кермі:** Повноцінна робота через `MediaSessionService` забезпечує коректне відображення обкладинок, тегів і керування треками у **штатному віджеті OpenLauncher**, а також підтримку штатних кнопок керма (SWC).
* **Спеціальні функції для автомагнітол:**
  * **Автозапуск із затримкою (`0–8 сек`):** Очікує, доки система змонтує USB-флешку після ввімкнення запалювання (`ACC ON`), перш ніж відновити відтворення.
  * **Перемикання папок довгим натисканням на кермі:** Утримання кнопок `Наступний` або `Попередній` перемикає на наступну чи попередню папку.
  * **Автоперехід на наступну папку:** Після завершення останнього треку автоматично запускає наступну папку.
  * **Запам'ятовування позиції для кожної папки:** Зберігає останній трек і хвилину відтворення окремо для кожної папки (зручно для довгих міксів чи аудіокниг).
  * **Робота з Audio Focus:** Автоматично приглушує або ставить музику на паузу під час голосових підказок навігатора чи дзвінків.

### Стек технологій
* **Мова:** Kotlin
* **Аудіорушій:** AndroidX Media3 (`ExoPlayer` + `MediaSessionService` як Foreground-сервіс)
* **Файлова система та теги:** Storage Access Framework (`ContentResolver`) + асинхронний `MediaMetadataRetriever` з кешуванням обкладинок у `LruCache`
* **Сумісність:** Android 7.0 (API 24) і вище

### Встановлення
1. Завантажте актуальний `.apk` зі сторінки [Releases](../../releases).
2. Встановіть застосунок на Android-магнітолу.
3. *(Рекомендовано)* Додайте **CarFolder Player** у білий список сну / автозапуску в налаштуваннях магнітоли, щоб плеєр не вивантажувався з пам'яті при вимкненні запалювання (`ACC OFF`).
4. Відкрийте **Налаштування** в плеєрі та вкажіть кореневу папку з музикою на флешці.

---

### 📸 Screenshots / Скріншоти
<img width="1024" height="600" alt="image" src="https://github.com/user-attachments/assets/393b1a79-04b2-4bc2-838b-e711aeb795cb" />
<img width="1024" height="600" alt="image" src="https://github.com/user-attachments/assets/4ea67445-cc24-4be7-895e-780436b3aecb" />

