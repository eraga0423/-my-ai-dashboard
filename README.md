# my-ai-dashboard

Дашборд для управления AI Harness. Дальше здесь же планируется нативное мобильное приложение на Kotlin: дашборд и GitLab-клиент (просмотр и одобрение MR, чтение коммитов).

## Состав

- `harness-dashboard/backend` — API на FastAPI (`/api/v1`, схема: `/api/v1/openapi.json`).
- `harness-dashboard/frontend` — веб-интерфейс на React + Vite.
- `harness-dashboard/tests` — тесты backend.
- `harness-dashboard/deploy` — systemd unit и пример переменных окружения без значений секретов.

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

## Тесты

```sh
cd harness-dashboard/tests
python3 -m unittest test_mr_dashboard
```

`test_answers` и `test_usage_and_overview` используют фикстуры Harness: рядом с `harness-dashboard` должен лежать каталог `harness-queue` (`scripts`, `tests`, `policy`).

## Авторизация API

`POST /api/v1/auth/login` возвращает `access_token`. Клиент передаёт его в заголовке `Authorization: Bearer <token>`; веб-интерфейс использует cookie.
