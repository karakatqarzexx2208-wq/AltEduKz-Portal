-- ============================================================================
-- ALT.edu.kz — Полноценная база данных PostgreSQL для pgAdmin 4
-- ============================================================================
-- КАК ЗАПУСТИТЬ В pgAdmin 4:
--   1. В pgAdmin 4 кликни ПКМ по "Databases" -> Create -> Database...
--      Имя базы: alt_edu_kz   (Encoding: UTF8) -> Save
--   2. Кликни ПКМ по базе "alt_edu_kz" -> Query Tool
--   3. Вставь весь этот скрипт и нажми F5 (Execute / Play)
--
-- ВНИМАНИЕ: скрипт в начале удаляет таблицы (DROP TABLE) и создаёт их заново.
-- ============================================================================

DROP VIEW IF EXISTS v_risk_radar CASCADE;
DROP VIEW IF EXISTS v_group_summary CASCADE;
DROP VIEW IF EXISTS v_student_top_rating CASCADE;

DROP TABLE IF EXISTS audit_logs CASCADE;
DROP TABLE IF EXISTS campus_buildings CASCADE;
DROP TABLE IF EXISTS notifications CASCADE;
DROP TABLE IF EXISTS orders CASCADE;
DROP TABLE IF EXISTS student_subjects CASCADE;
DROP TABLE IF EXISTS subjects CASCADE;
DROP TABLE IF EXISTS students CASCADE;
DROP TABLE IF EXISTS users CASCADE;
DROP TABLE IF EXISTS study_groups CASCADE;

-- ============================================================================
-- 1. ОСНОВНЫЕ ТАБЛИЦЫ ПОРТАЛА
-- ============================================================================

-- 4 учебные группы: Class A, Class B, Class E, Class F
CREATE TABLE study_groups (
    code        VARCHAR(20) PRIMARY KEY,
    faculty     VARCHAR(120) NOT NULL,
    curator     VARCHAR(120) NOT NULL,
    room        VARCHAR(30)  NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);

-- Аккаунты для входа и регистрации (студенты и директор)
CREATE TABLE users (
    id            SERIAL PRIMARY KEY,
    email         VARCHAR(160) UNIQUE NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    full_name     VARCHAR(160) NOT NULL,
    role          VARCHAR(20)  NOT NULL CHECK (role IN ('student', 'director')),
    group_code    VARCHAR(20)  REFERENCES study_groups(code) ON UPDATE CASCADE,
    faculty       VARCHAR(120) NOT NULL DEFAULT 'ALT University',
    created_at    TIMESTAMP    NOT NULL DEFAULT NOW()
);

-- Профили студентов (GPA и total_nb пересчитываются автоматически триггером!)
CREATE TABLE students (
    id           SERIAL PRIMARY KEY,
    user_id      INT UNIQUE   REFERENCES users(id) ON DELETE CASCADE,
    full_name    VARCHAR(160) NOT NULL,
    group_code   VARCHAR(20)  NOT NULL REFERENCES study_groups(code) ON UPDATE CASCADE,
    faculty      VARCHAR(120) NOT NULL,
    xp           INT          NOT NULL DEFAULT 500 CHECK (xp >= 0),
    tuition_debt INT          NOT NULL DEFAULT 0   CHECK (tuition_debt >= 0),
    discount     INT          NOT NULL DEFAULT 0   CHECK (discount BETWEEN 0 AND 100),
    gpa          NUMERIC(3,2) NOT NULL DEFAULT 0.00 CHECK (gpa BETWEEN 0.00 AND 4.00),
    total_nb     INT          NOT NULL DEFAULT 0   CHECK (total_nb >= 0),
    created_at   TIMESTAMP    NOT NULL DEFAULT NOW()
);

-- Справочник дисциплин (KZ / RU / EN)
CREATE TABLE subjects (
    code     VARCHAR(20) PRIMARY KEY,
    name_ru  VARCHAR(160) NOT NULL,
    name_kz  VARCHAR(160) NOT NULL,
    name_en  VARCHAR(160) NOT NULL,
    credits  INT          NOT NULL DEFAULT 5
);

-- Журнал баллов и НБ по предметам каждого студента
CREATE TABLE student_subjects (
    id           SERIAL PRIMARY KEY,
    student_id   INT         NOT NULL REFERENCES students(id) ON DELETE CASCADE,
    subject_code VARCHAR(20) NOT NULL REFERENCES subjects(code) ON UPDATE CASCADE,
    score        INT         NOT NULL DEFAULT 80 CHECK (score BETWEEN 0 AND 100),
    nb           INT         NOT NULL DEFAULT 0  CHECK (nb BETWEEN 0 AND 15),
    updated_at   TIMESTAMP   NOT NULL DEFAULT NOW(),
    UNIQUE (student_id, subject_code)
);

-- Справки ЦОО и приказы директора на подпись ЭЦП
CREATE TABLE orders (
    id          SERIAL PRIMARY KEY,
    order_type  VARCHAR(20)  NOT NULL CHECK (order_type IN ('cert', 'order')),
    title_ru    VARCHAR(255) NOT NULL,
    title_kz    VARCHAR(255) NOT NULL,
    title_en    VARCHAR(255) NOT NULL,
    author      VARCHAR(160) NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'ready')),
    order_date  VARCHAR(30)  NOT NULL,
    qr_code     VARCHAR(60)  NOT NULL,
    signed_at   TIMESTAMP,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);

-- Уведомления и экстренные рассылки (Мегафон директора)
CREATE TABLE notifications (
    id          SERIAL PRIMARY KEY,
    title       VARCHAR(200) NOT NULL,
    body        TEXT         NOT NULL,
    time_label  VARCHAR(60)  NOT NULL DEFAULT 'Только что',
    urgent      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMP    NOT NULL DEFAULT NOW()
);

-- Корпуса кампуса ALT (ул. Шевченко 97)
CREATE TABLE campus_buildings (
    code      VARCHAR(10) PRIMARY KEY,
    name_ru   VARCHAR(160) NOT NULL,
    name_kz   VARCHAR(160) NOT NULL,
    name_en   VARCHAR(160) NOT NULL,
    load_pct  INT          NOT NULL CHECK (load_pct BETWEEN 0 AND 100),
    status    VARCHAR(20)  NOT NULL CHECK (status IN ('open', 'online', 'busy'))
);

-- Журнал аудита всех действий на портале (регистрации, оценки, НБ, ЭЦП)
CREATE TABLE audit_logs (
    id          SERIAL PRIMARY KEY,
    actor_role  VARCHAR(30) NOT NULL,
    action_type VARCHAR(60) NOT NULL,
    details     TEXT        NOT NULL,
    created_at  TIMESTAMP   NOT NULL DEFAULT NOW()
);

-- Индексы для мгновенного поиска и сортировки рейтинга
CREATE INDEX idx_students_group   ON students(group_code);
CREATE INDEX idx_students_gpa     ON students(gpa DESC, total_nb ASC);
CREATE INDEX idx_sub_student      ON student_subjects(student_id);
CREATE INDEX idx_orders_status    ON orders(status);
CREATE INDEX idx_notif_created    ON notifications(created_at DESC);

-- ============================================================================
-- 2. ФУНКЦИЯ И ТРИГГЕР АВТОПЕРЕСЧЁТА GPA И НБ В РЕАЛЬНОМ ВРЕМЕНИ
-- ============================================================================
CREATE OR REPLACE FUNCTION fn_score_to_gpa(p_score INT)
RETURNS NUMERIC(3,2) AS $$
BEGIN
    IF p_score >= 95 THEN RETURN 4.00;
    ELSIF p_score >= 90 THEN RETURN 3.67;
    ELSIF p_score >= 85 THEN RETURN 3.33;
    ELSIF p_score >= 80 THEN RETURN 3.00;
    ELSIF p_score >= 75 THEN RETURN 2.67;
    ELSIF p_score >= 70 THEN RETURN 2.33;
    ELSIF p_score >= 65 THEN RETURN 2.00;
    ELSIF p_score >= 60 THEN RETURN 1.67;
    ELSIF p_score >= 55 THEN RETURN 1.33;
    ELSIF p_score >= 50 THEN RETURN 1.00;
    ELSE RETURN 0.00;
    END IF;
END;
$$ LANGUAGE plpgsql IMMUTABLE;

CREATE OR REPLACE FUNCTION fn_recalc_student_metrics()
RETURNS TRIGGER AS $$
DECLARE
    v_student_id INT;
BEGIN
    v_student_id := COALESCE(NEW.student_id, OLD.student_id);
    UPDATE students s
    SET
        gpa = COALESCE((
            SELECT ROUND(AVG(fn_score_to_gpa(ss.score))::numeric, 2)
            FROM student_subjects ss
            WHERE ss.student_id = v_student_id
        ), 0.00),
        total_nb = COALESCE((
            SELECT SUM(ss.nb)
            FROM student_subjects ss
            WHERE ss.student_id = v_student_id
        ), 0)
    WHERE s.id = v_student_id;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_recalc_student_metrics
AFTER INSERT OR UPDATE OR DELETE ON student_subjects
FOR EACH ROW
EXECUTE FUNCTION fn_recalc_student_metrics();

-- ============================================================================
-- 3. АНАЛИТИЧЕСКИЕ ПРЕДСТАВЛЕНИЯ (VIEWS) ДЛЯ pgAdmin 4
-- ============================================================================

-- Топ-рейтинг всех студентов с местом в общем зачёте и внутри своего класса
CREATE OR REPLACE VIEW v_student_top_rating AS
SELECT
    RANK() OVER (ORDER BY s.gpa DESC, s.total_nb ASC, s.xp DESC) AS global_rank,
    RANK() OVER (PARTITION BY s.group_code ORDER BY s.gpa DESC, s.total_nb ASC) AS class_rank,
    s.id,
    s.full_name,
    u.email,
    s.group_code,
    s.faculty,
    s.gpa,
    s.total_nb,
    s.xp,
    s.discount,
    s.tuition_debt
FROM students s
LEFT JOIN users u ON u.id = s.user_id
ORDER BY global_rank;

-- Сводка по 4 классам (Class A, Class B, Class E, Class F)
CREATE OR REPLACE VIEW v_group_summary AS
SELECT
    g.code AS class_name,
    g.faculty,
    g.curator,
    COUNT(s.id) AS student_count,
    ROUND(AVG(s.gpa), 2) AS avg_gpa,
    SUM(s.total_nb) AS sum_nb,
    COUNT(*) FILTER (WHERE s.gpa >= 3.50) AS honor_students,
    COUNT(*) FILTER (WHERE s.gpa < 2.50 OR s.total_nb >= 10) AS risk_students,
    COALESCE(SUM(s.tuition_debt), 0) AS total_debt_kzt
FROM study_groups g
LEFT JOIN students s ON s.group_code = g.code
GROUP BY g.code, g.faculty, g.curator
ORDER BY g.code;

-- Радар рисков для директора
CREATE OR REPLACE VIEW v_risk_radar AS
SELECT
    s.id,
    s.full_name,
    s.group_code,
    s.gpa,
    s.total_nb,
    s.tuition_debt,
    CASE
        WHEN s.total_nb >= 12 THEN 'Критические НБ'
        WHEN s.gpa < 2.20 THEN 'Риск отчисления (GPA)'
        WHEN s.tuition_debt > 0 THEN 'Задолженность по оплате'
        ELSE 'Требует внимания'
    END AS risk_reason
FROM students s
WHERE s.gpa < 2.50 OR s.total_nb >= 10 OR s.tuition_debt > 0
ORDER BY s.total_nb DESC, s.gpa ASC;

-- ============================================================================
-- 4. НАПОЛНЕНИЕ ДАННЫМИ: 4 КЛАССА × 25 УЧЕНИКОВ = 100 СТУДЕНТОВ + 500 ОЦЕНОК
-- ============================================================================

INSERT INTO study_groups (code, faculty, curator, room) VALUES
('Class A', 'ИТ и Телеком',          'Ахметов М.К.',   'В505'),
('Class B', 'Кибербезопасность',     'Сулейменова А.Б.','В302'),
('Class E', 'Логистика и Транспорт', 'Жумабаев Д.Е.',  'А214'),
('Class F', 'Энергетика и АСУ',      'Касымова Г.Т.',  'Б108');

INSERT INTO subjects (code, name_ru, name_kz, name_en, credits) VALUES
('JAVA', 'Java & Backend Архитектура', 'Java және Backend',  'Java & Backend',         6),
('AI',   'Искусственный интеллект',    'Жасанды интеллект',  'Artificial Intelligence', 5),
('WEB',  'Креативный Web & UX',        'Креативті Web & UX', 'Creative Web & UX',      5),
('ALGO', 'Алгоритмы и структуры',      'Алгоритмдер',        'Algorithms & DS',        6),
('SQL',  'Базы данных и SQL',          'Дерекқор және SQL',  'Databases & SQL',        5);

-- Аккаунт директора
INSERT INTO users (email, password_hash, full_name, role, group_code, faculty) VALUES
('director@alt.edu.kz', 'director2026', 'Ерлан Кайратович', 'director', NULL, 'Ректорат ALT University');

-- Генерация ровно 100 уникальных студентов (по 25 в Class A, Class B, Class E, Class F)
DO $$
DECLARE
    v_classes   TEXT[] := ARRAY['Class A', 'Class B', 'Class E', 'Class F'];
    v_slugs     TEXT[] := ARRAY['a', 'b', 'e', 'f'];
    v_faculties TEXT[] := ARRAY['ИТ и Телеком', 'Кибербезопасность', 'Логистика и Транспорт', 'Энергетика и АСУ'];
    v_first_names TEXT[] := ARRAY[
        'Даурен','Айгерим','Алишер','Мадина','Тимур','Диана','Санжар','Амина','Нурсултан','Аружан',
        'Бекзат','Камила','Ерасыл','Томирис','Арман','Жанель','Ислам','Алиса','Дамир','Сабина',
        'Мирас','Айдана','Расул','Инжу','Нурали'
    ];
    v_last_names TEXT[] := ARRAY[
        'Сериков','Нурланова','Муратов','Толегенова','Ержанов','Ахметова','Касымов','Бектурова',
        'Смагулов','Абдрахманова','Оспанов','Жунусова','Ибрагимов','Садыкова','Кенжебаев',
        'Турсынова','Болатов','Есимова','Куанышев','Махмутова'
    ];
    v_subj_codes TEXT[] := ARRAY['JAVA', 'AI', 'WEB', 'ALGO', 'SQL'];

    c_idx INT;
    i INT;
    s_idx INT;
    v_global_num INT := 0;
    v_user_id INT;
    v_student_id INT;
    v_email TEXT;
    v_full_name TEXT;
    v_base_score INT;
    v_score INT;
    v_nb INT;
    v_debt INT;
    v_discount INT;
    v_xp INT;
BEGIN
    FOR c_idx IN 1..4 LOOP
        FOR i IN 1..25 LOOP
            v_global_num := v_global_num + 1;

            -- Первый студент Class A — главный демо-аккаунт dauren@alt.edu.kz
            IF c_idx = 1 AND i = 1 THEN
                v_email := 'dauren@alt.edu.kz';
                v_full_name := 'Даурен Сериков';
                v_debt := 0;
                v_discount := 15;
                v_xp := 2180;
            ELSE
                v_email := 'student_' || v_slugs[c_idx] || LPAD(i::TEXT, 2, '0') || '@alt.edu.kz';
                v_full_name := v_first_names[((i + (c_idx - 1) * 5 - 1) % 25) + 1]
                               || ' '
                               || v_last_names[((v_global_num * 3 + c_idx) % 20) + 1];

                -- Распределение должников, отличников и обычных студентов
                IF (v_global_num % 11 = 0) THEN
                    v_debt := 180000 + (i * 5000);
                    v_discount := 0;
                ELSIF (v_global_num % 5 = 0) THEN
                    v_debt := 0;
                    v_discount := 10 + ((i % 3) * 5);
                ELSE
                    v_debt := 0;
                    v_discount := 0;
                END IF;
                v_xp := 950 + ((v_global_num * 73) % 1650);
            END IF;

            INSERT INTO users (email, password_hash, full_name, role, group_code, faculty)
            VALUES (v_email, 'alt2026', v_full_name, 'student', v_classes[c_idx], v_faculties[c_idx])
            RETURNING id INTO v_user_id;

            INSERT INTO students (user_id, full_name, group_code, faculty, xp, tuition_debt, discount)
            VALUES (v_user_id, v_full_name, v_classes[c_idx], v_faculties[c_idx], v_xp, v_debt, v_discount)
            RETURNING id INTO v_student_id;

            -- Формируем профиль успеваемости (отличники, средние и группа риска)
            IF c_idx = 1 AND i = 1 THEN
                v_base_score := 93;
            ELSIF (v_global_num % 12 = 0) THEN
                v_base_score := 56; -- группа риска
            ELSIF (v_global_num % 4 = 0) THEN
                v_base_score := 92; -- отличник
            ELSIF (v_global_num % 3 = 0) THEN
                v_base_score := 83;
            ELSE
                v_base_score := 76;
            END IF;

            FOR s_idx IN 1..5 LOOP
                v_score := LEAST(100, GREATEST(45, v_base_score + (((v_global_num * 7 + s_idx * 13) % 13) - 6)));
                IF v_base_score <= 60 THEN
                    v_nb := 2 + ((v_global_num + s_idx) % 4);
                ELSIF v_base_score >= 90 THEN
                    v_nb := CASE WHEN (v_global_num + s_idx) % 5 = 0 THEN 1 ELSE 0 END;
                ELSE
                    v_nb := (v_global_num + s_idx) % 3;
                END IF;

                INSERT INTO student_subjects (student_id, subject_code, score, nb)
                VALUES (v_student_id, v_subj_codes[s_idx], v_score, v_nb);
            END LOOP;
        END LOOP;
    END LOOP;
END $$;

-- Справки ЦОО и приказы директора
INSERT INTO orders (order_type, title_ru, title_kz, title_en, author, status, order_date, qr_code, signed_at) VALUES
('cert',  'Справка с места учёбы (Прил. 2)',              'Оқу орнынан анықтама (Қос. 2)',             'Enrollment Certificate (App. 2)',    'Даурен Сериков', 'ready',   '05.12.2026', 'ALT-ECP-10073', NOW()),
('cert',  'Академический транскрипт (KZ/EN)',             'Академиялық транскрипт (KZ/EN)',            'Academic Transcript (KZ/EN)',        'Даурен Сериков', 'pending', '07.12.2026', 'ALT-ECP-10146', NULL),
('order', 'Приказ №412: Закупка GPU для AI-лаборатории',  '№412 бұйрық: AI-зертханасына GPU алу',      'Order #412: GPU Cluster for AI Lab', 'Деканат ИТ',     'pending', '07.12.2026', 'ALT-ECP-10219', NULL),
('order', 'Приказ №415: Повышенная стипендия Class A–F',  '№415 бұйрық: Class A–F үздік шәкіртақысы',  'Order #415: Merit Scholarship A-F',  'Учебный отдел',  'pending', '07.12.2026', 'ALT-ECP-10292', NULL);

-- Уведомления
INSERT INTO notifications (title, body, time_label, urgent) VALUES
('База PostgreSQL подключена!', 'Портал ALT.edu.kz синхронизирован с pgAdmin: 4 класса (Class A, B, E, F) и 100 студентов.', 'Сегодня', FALSE),
('Рубежный контроль РК-2', 'Окно сдачи РК-2 открыто до 18 декабря. Все оценки сохраняются в PostgreSQL.', '2 ч назад', FALSE);

-- Корпуса кампуса ALT (ул. Шевченко 97)
INSERT INTO campus_buildings (code, name_ru, name_kz, name_en, load_pct, status) VALUES
('A', 'Главный корпус А (Шевченко 97)',   'А бас корпусы (Шевченко 97)',      'Main Building A (Shevchenko 97)', 74, 'open'),
('V', 'Лабораторный корпус В (ИТ и AI)',  'В зертхана корпусы (IT & AI)',     'Lab Building V (IT & AI)',        86, 'busy'),
('B', 'Инженерный корпус Б',              'Б инженерлік корпусы',             'Engineering Building B',          58, 'open'),
('D', 'Дом студентов №1 (Общежитие)',     '№1 Студенттер үйі (Жатақхана)',    'Student Dormitory #1',            91, 'open');

-- Стартовая запись в аудит
INSERT INTO audit_logs (actor_role, action_type, details) VALUES
('system', 'DB_SEED', 'Создано 4 класса (Class A, Class B, Class E, Class F) по 25 учеников — всего 100 студентов и 500 записей оценок.');

-- Итоговая проверка в pgAdmin 4 (сразу покажет таблицу по 4 классам!)
SELECT * FROM v_group_summary;
