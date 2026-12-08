# ALT.edu.kz — студенческий портал (Java + PostgreSQL)

Учебный проект: веб-портал колледжа/университета с ролями **студент** и **директор**.
Сервер написан на чистой Java (встроенный `com.sun.net.httpserver`, без Spring), интерфейс — один HTML-файл, данные хранятся в **PostgreSQL** (удобно смотреть в pgAdmin 4).

## Возможности
- Вход и регистрация (студент / директор)
- 4 класса (Class A, B, E, F) × 25 студентов = 100 студентов, 5 предметов
- Оценки и НБ; GPA и сумма НБ пересчитываются автоматически
- Рейтинг студентов, радар рисков (низкий GPA, много НБ, долг по оплате)
- Справки и приказы с подписью ЭЦП, экстренные рассылки директора, загрузка корпусов кампуса
- Языки интерфейса: RU / KZ / EN

## Структура проекта
```
AltEduKz-Project/
├── pom.xml                                  # Maven, Java 17, драйвер PostgreSQL
├── src/main/java/AltEduKzApp.java           # сервер + REST API + работа с БД
├── src/main/resources/static/index.html     # весь фронтенд (HTML + CSS + JS)
└── database/
    ├── alt_edu_kz_full.sql                  # полная БД для pgAdmin: таблицы, триггер, views, данные
    └── schema_minimal.sql                   # только таблицы (без данных/триггера)
```

## Что нужно установить
- **JDK 17 или новее**
- **PostgreSQL** + **pgAdmin 4** (порт обычно 5432, иногда 5433)
- **IntelliJ IDEA** (или Maven: `mvn`)

## Запуск
### Вариант 1 — IntelliJ IDEA (проще всего)
1. Склонируй репозиторий и открой папку с `pom.xml` в IntelliJ (IntelliJ сам скачает зависимости Maven).
2. Открой `src/main/java/AltEduKzApp.java` и нажми ▶ **Run**.
3. Браузер откроет http://localhost:8080.
4. Нажми кнопку **«🐘 Настроить PostgreSQL (pgAdmin 4)»**, укажи порт (5432 или 5433) и пароль пользователя `postgres`.
   Приложение само создаст базу `alt_edu_kz`, таблицы и 100 студентов.

### Вариант 2 — Maven в терминале
```bash
mvn compile exec:java
```

### Вариант 3 — настройка подключения через переменные окружения
По умолчанию приложение подключается к `jdbc:postgresql://localhost:5432/alt_edu_kz`, пользователь `postgres`, пароль `postgres`. Чтобы изменить:
```bash
export ALT_DB_URL=jdbc:postgresql://localhost:5433/alt_edu_kz
export ALT_DB_USER=postgres
export ALT_DB_PASS=твой_пароль
mvn compile exec:java
```
(В Windows PowerShell: `$env:ALT_DB_PASS="твой_пароль"`.)

## База данных вручную через pgAdmin (по желанию)
Приложение создаёт БД само, но можно и вручную — тогда в pgAdmin будут ещё **триггер и views**:
1. pgAdmin → ПКМ по *Databases* → *Create → Database…* → имя `alt_edu_kz` → Save.
2. ПКМ по `alt_edu_kz` → *Query Tool*.
3. Открой `database/alt_edu_kz_full.sql`, вставь содержимое и нажми **F5**.
4. Внизу появится сводка по 4 классам (`v_group_summary`).

> Скрипт в начале делает `DROP TABLE` — он пересоздаёт все таблицы с нуля.

## Как это работает
1. `main()` стартует HTTP-сервер на порту **8080** и пытается подключиться к PostgreSQL.
2. Если базы `alt_edu_kz` нет — приложение создаёт её, затем таблицы и тестовые данные.
3. `GET /` отдаёт `index.html`; браузер общается с сервером через JSON-API (`fetch`):

| Метод | Путь | Что делает |
|---|---|---|
| GET  | `/api/state` | всё состояние портала (студенты, справки, уведомления, корпуса) |
| POST | `/api/db/connect` | подключение к PostgreSQL (url, user, password) |
| POST | `/api/auth/login` | вход |
| POST | `/api/auth/register` | регистрация студента |
| POST | `/api/director/grade` | поставить оценку / НБ |
| POST | `/api/director/student-action` | действие директора над студентом |
| POST | `/api/director/sign` | подписать справку или приказ ЭЦП |
| POST | `/api/director/broadcast` | рассылка уведомления |
| POST | `/api/director/building` | сменить статус корпуса |
| POST | `/api/student/cert` | заказать справку |

4. Если PostgreSQL недоступен, портал работает на данных в памяти (после перезапуска они сбрасываются).
5. В БД (`alt_edu_kz_full.sql`) триггер `trg_recalc_student_metrics` при любом изменении таблицы `student_subjects` пересчитывает `gpa` и `total_nb` у студента. Баллы переводятся в GPA функцией `fn_score_to_gpa` (95+ → 4.00, 90+ → 3.67, … 50+ → 1.00).
6. Views: `v_student_top_rating` (рейтинг), `v_group_summary` (сводка по классам), `v_risk_radar` (группа риска).

## Тестовые входы
| Роль | Email | Пароль |
|---|---|---|
| Директор | director@alt.edu.kz | director2026 |
| Студент | dauren@alt.edu.kz | alt2026 |
| Другие студенты | student_a02@alt.edu.kz … student_f25@alt.edu.kz | alt2026 |

## Важно (безопасность)
Это учебный проект: пароли хранятся **открытым текстом** (поле `password_hash` — просто строка), пароль БД по умолчанию `postgres`. Не используй это в реальной системе и не публикуй свои настоящие пароли в репозитории — задавай их через переменные окружения.
