# my-ai-dashboard

Дашборд для управления AI Harness. Здесь же находится нативное Android-приложение на Kotlin. В нём есть список и экран задач дашборда, а также GitLab-клиент: списки MR и проектов, изменения, коммиты и одобрение MR.

## Состав

- `harness-dashboard/backend` — API на FastAPI (`/api/v1`, схема: `/api/v1/openapi.json`).
- `harness-dashboard/frontend` — веб-интерфейс на React + Vite.
- `harness-dashboard/tests` — тесты backend.
- `harness-dashboard/deploy` — systemd unit и пример переменных окружения без значений секретов.
- `android` — приложение на Kotlin и Jetpack Compose (Android 8.0 и новее).

Backend читает данные Harness из `HARNESS_ROOT` и вызывает его скрипты. Сам Harness в этот репозиторий не входит.

## Запуск

Нужны Python 3.12 и Node.js. Переменные окружения описаны в `harness-dashboard/deploy/env.example`.

```sh
cd harness-dashboard/backend
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/uvicorn app.main:app --host 127.0.0.1 --port 8090
```

```sh
cd harness-dashboard/frontend
npm ci
npm run dev     # разработка, /api проксируется на 127.0.0.1:8090
npm run build   # сборка в dist/
```

## Android

Нужны JDK 17 и Android SDK 36.

```sh
cd android
export JAVA_HOME=<путь к JDK 17>
export ANDROID_HOME=<путь к Android SDK>
./gradlew assembleDebug testDebugUnitTest lintDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`. Адрес сервера вводится при входе и должен использовать HTTPS. Debug-сборка разрешает HTTP только для локального backend: из эмулятора он доступен как `http://10.0.2.2:8090`.

GitLab подключается на отдельной вкладке личным токеном (personal access token). Для одобрения MR нужен scope `api`, для просмотра достаточно `read_api`. Приложение обращается к GitLab напрямую, токен хранится на телефоне в зашифрованном виде. Одобрение привязано к показанной версии MR: если появились новые коммиты, GitLab его отклонит.

Ссылки GitLab открываются в приложении через «Поделиться» → AI Dashboard или кнопкой «Ссылка» на вкладке GitLab. Поддерживаются проекты, MR, коммиты, ветки, теги, сравнения `a...b`, пайплайны и задачи CI; остальные страницы можно открыть в браузере. Если GitLab ещё не подключён, ссылка откроется сразу после подключения. Вход в Harness для GitLab не нужен.

В проекте есть ветки, теги и пайплайны. Ветка сравнивается с основной веткой проекта или с выбранной вручную, выбор запоминается. Числа «впереди» и «отстаёт» считаются по коммитам между двумя SHA; больше 500 показывается как `500+`. Пайплайны, задачи и логи доступны только для чтения. Лог обновляется, пока задача идёт; в памяти остаются последние 2 МБ.

Обычное нажатие на ссылку `gitlab.com` Android по умолчанию отдаёт браузеру: подтвердить домен может только GitLab. На Android 12 и новее это можно включить вручную в системных настройках приложения («Открывать по умолчанию»), но Telegram всё равно может использовать встроенный браузер.

## Тесты

```sh
cd harness-dashboard/tests
python3 -m unittest test_mr_dashboard
```

`test_answers` и `test_usage_and_overview` используют фикстуры Harness: рядом с `harness-dashboard` должен лежать каталог `harness-queue` (`scripts`, `tests`, `policy`).

## Авторизация API

`POST /api/v1/auth/login` возвращает `access_token`. Клиент передаёт его в заголовке `Authorization: Bearer <token>`; веб-интерфейс использует cookie.
