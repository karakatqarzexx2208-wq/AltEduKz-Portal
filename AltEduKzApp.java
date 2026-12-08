import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class AltEduKzApp {

    private static final int DEFAULT_PORT = 8080;
    private static volatile String dbUrl  = System.getenv().getOrDefault("ALT_DB_URL",  "jdbc:postgresql://localhost:5432/alt_edu_kz");
    private static volatile String dbUser = System.getenv().getOrDefault("ALT_DB_USER", "postgres");
    private static volatile String dbPass = System.getenv().getOrDefault("ALT_DB_PASS", "postgres");
    private static volatile boolean dbConnected = false;
    private static volatile String dbInfo = "Нажми «pgAdmin» и укажи порт и пароль PostgreSQL";

    static class UserAccount {
        String email, password, fullName, role, group, faculty;
        UserAccount(String e, String p, String f, String r, String g, String fac) {
            email = e; password = p; fullName = f; role = r; group = g; faculty = fac;
        }
    }

    static class SubjectRecord {
        String code, nameRu, nameKz, nameEn;
        int score, nb;
        SubjectRecord(String c, String ru, String kz, String en, int sc, int n) {
            code = c; nameRu = ru; nameKz = kz; nameEn = en; score = sc; nb = n;
        }
    }

    static class StudentRecord {
        int id, xp, tuitionDebt, discount;
        String email, fullName, group, faculty;
        List<SubjectRecord> subjects = new ArrayList<>();
        StudentRecord(int i, String e, String f, String g, String fac, int x, int d, int disc) {
            id = i; email = e; fullName = f; group = g; faculty = fac; xp = x; tuitionDebt = d; discount = disc;
        }
        double gpa() {
            if (subjects.isEmpty()) return 0;
            double s = 0;
            for (SubjectRecord r : subjects) s += s2g(r.score);
            return Math.round((s / subjects.size()) * 100.0) / 100.0;
        }
        int totalNb() {
            int n = 0;
            for (SubjectRecord r : subjects) n += r.nb;
            return n;
        }
        static double s2g(int sc) {
            return sc >= 95 ? 4.00 : sc >= 90 ? 3.67 : sc >= 85 ? 3.33 : sc >= 80 ? 3.00
                 : sc >= 75 ? 2.67 : sc >= 70 ? 2.33 : sc >= 65 ? 2.00 : sc >= 60 ? 1.67
                 : sc >= 55 ? 1.33 : sc >= 50 ? 1.00 : 0.00;
        }
    }

    static class OrderRecord {
        int id;
        String type, titleRu, titleKz, titleEn, author, status, date, qrCode;
        OrderRecord(int i, String t, String r, String k, String e, String a, String s, String d, String q) {
            id = i; type = t; titleRu = r; titleKz = k; titleEn = e; author = a; status = s; date = d; qrCode = q;
        }
    }

    static class NotifRecord {
        int id;
        String title, body, time;
        boolean urgent;
        NotifRecord(int i, String t, String b, String tm, boolean u) {
            id = i; title = t; body = b; time = tm; urgent = u;
        }
    }

    static class BuildingRecord {
        String code, nameRu, nameKz, nameEn, status;
        int loadPct;
        BuildingRecord(String c, String r, String k, String e, int l, String s) {
            code = c; nameRu = r; nameKz = k; nameEn = e; loadPct = l; status = s;
        }
    }

    private static final Map<String, UserAccount> memUsers = new LinkedHashMap<>();
    private static final List<StudentRecord> memStudents = new CopyOnWriteArrayList<>();
    private static final List<OrderRecord> memOrders = new CopyOnWriteArrayList<>();
    private static final List<NotifRecord> memNotifs = new CopyOnWriteArrayList<>();
    private static final List<BuildingRecord> memBuildings = new CopyOnWriteArrayList<>();
    private static final AtomicInteger seq = new AtomicInteger(300);

    public static void main(String[] args) throws Exception {
        seedMemory();
        connectPostgres(dbUrl, dbUser, dbPass, true);

        String html = loadHtml();
        HttpServer server = HttpServer.create(new InetSocketAddress(DEFAULT_PORT), 0);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.createContext("/", ex -> send(ex, 200, html, "text/html; charset=UTF-8"));
        server.createContext("/api/", AltEduKzApp::handleApi);
        server.start();

        String url = "http://localhost:" + DEFAULT_PORT;
        System.out.println("==========================================");
        System.out.println("  ALT.edu.kz запущен: " + url);
        System.out.println("  Статус БД: " + dbInfo);
        System.out.println("==========================================");
        try { if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(new URI(url)); } catch (Exception ignored) {}
    }

    private static String loadHtml() throws IOException {
        try (InputStream is = AltEduKzApp.class.getResourceAsStream("/static/index.html")) {
            if (is != null) return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
        Path p = Path.of("src/main/resources/static/index.html");
        if (Files.exists(p)) return Files.readString(p, StandardCharsets.UTF_8);
        return "<h1>index.html not found in src/main/resources/static/index.html</h1>";
    }

    private static synchronized String connectPostgres(String url, String user, String pass, boolean bootstrap) {
        if (url != null && !url.isBlank()) dbUrl = url.trim();
        if (user != null && !user.isBlank()) dbUser = user.trim();
        if (pass != null) dbPass = pass;
        try {
            Class.forName("org.postgresql.Driver");
            try { try (Connection ignored = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {} }
            catch (SQLException ex) {
                if (bootstrap && ("3D000".equals(ex.getSQLState()) || String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT).contains("does not exist"))) {
                    createDbIfMissing(dbUrl, dbUser, dbPass);
                } else throw ex;
            }
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
                if (bootstrap) ensureSchemaAndSeed(c);
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM students")) {
                    int cnt = rs.next() ? rs.getInt(1) : 0;
                    dbConnected = true;
                    dbInfo = "PostgreSQL OK (alt_edu_kz · " + cnt + " уч.)";
                    return "Подключено к pgAdmin 4! В базе " + cnt + " учеников.";
                }
            }
        } catch (Exception e) {
            dbConnected = false;
            dbInfo = "pgAdmin выкл: " + e.getMessage();
            return "Не удалось подключиться к PostgreSQL: " + e.getMessage();
        }
    }

    private static void createDbIfMissing(String targetUrl, String user, String pass) throws SQLException {
        int idx = targetUrl.lastIndexOf('/');
        if (idx < 0) return;
        String base = targetUrl.substring(0, idx + 1);
        String name = targetUrl.substring(idx + 1).split("\\?")[0];
        if (!name.matches("[a-zA-Z0-9_]+")) return;
        try (Connection c = DriverManager.getConnection(base + "postgres", user, pass); Statement st = c.createStatement()) {
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM pg_database WHERE datname=?")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) { if (!rs.next()) st.execute("CREATE DATABASE " + name); }
            }
        }
    }

    private static void ensureSchemaAndSeed(Connection c) throws SQLException {
        String[] ddl = {
            "CREATE TABLE IF NOT EXISTS study_groups (code VARCHAR(20) PRIMARY KEY, faculty VARCHAR(120) NOT NULL, curator VARCHAR(120) NOT NULL, room VARCHAR(30) NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT NOW())",
            "CREATE TABLE IF NOT EXISTS users (id SERIAL PRIMARY KEY, email VARCHAR(160) UNIQUE NOT NULL, password_hash VARCHAR(255) NOT NULL, full_name VARCHAR(160) NOT NULL, role VARCHAR(20) NOT NULL, group_code VARCHAR(20) REFERENCES study_groups(code) ON UPDATE CASCADE, faculty VARCHAR(120) NOT NULL DEFAULT 'ALT University', created_at TIMESTAMP NOT NULL DEFAULT NOW())",
            "CREATE TABLE IF NOT EXISTS students (id SERIAL PRIMARY KEY, user_id INT UNIQUE REFERENCES users(id) ON DELETE CASCADE, full_name VARCHAR(160) NOT NULL, group_code VARCHAR(20) NOT NULL REFERENCES study_groups(code) ON UPDATE CASCADE, faculty VARCHAR(120) NOT NULL, xp INT NOT NULL DEFAULT 500, tuition_debt INT NOT NULL DEFAULT 0, discount INT NOT NULL DEFAULT 0, gpa NUMERIC(3,2) NOT NULL DEFAULT 0.00, total_nb INT NOT NULL DEFAULT 0, created_at TIMESTAMP NOT NULL DEFAULT NOW())",
            "CREATE TABLE IF NOT EXISTS subjects (code VARCHAR(20) PRIMARY KEY, name_ru VARCHAR(160) NOT NULL, name_kz VARCHAR(160) NOT NULL, name_en VARCHAR(160) NOT NULL, credits INT NOT NULL DEFAULT 5)",
            "CREATE TABLE IF NOT EXISTS student_subjects (id SERIAL PRIMARY KEY, student_id INT NOT NULL REFERENCES students(id) ON DELETE CASCADE, subject_code VARCHAR(20) NOT NULL REFERENCES subjects(code) ON UPDATE CASCADE, score INT NOT NULL DEFAULT 80, nb INT NOT NULL DEFAULT 0, updated_at TIMESTAMP NOT NULL DEFAULT NOW(), UNIQUE (student_id, subject_code))",
            "CREATE TABLE IF NOT EXISTS orders (id SERIAL PRIMARY KEY, order_type VARCHAR(20) NOT NULL, title_ru VARCHAR(255) NOT NULL, title_kz VARCHAR(255) NOT NULL, title_en VARCHAR(255) NOT NULL, author VARCHAR(160) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'pending', order_date VARCHAR(30) NOT NULL, qr_code VARCHAR(60) NOT NULL, signed_at TIMESTAMP, created_at TIMESTAMP NOT NULL DEFAULT NOW())",
            "CREATE TABLE IF NOT EXISTS notifications (id SERIAL PRIMARY KEY, title VARCHAR(200) NOT NULL, body TEXT NOT NULL, time_label VARCHAR(60) NOT NULL DEFAULT 'Только что', urgent BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMP NOT NULL DEFAULT NOW())",
            "CREATE TABLE IF NOT EXISTS campus_buildings (code VARCHAR(10) PRIMARY KEY, name_ru VARCHAR(160) NOT NULL, name_kz VARCHAR(160) NOT NULL, name_en VARCHAR(160) NOT NULL, load_pct INT NOT NULL, status VARCHAR(20) NOT NULL)",
            "CREATE TABLE IF NOT EXISTS audit_logs (id SERIAL PRIMARY KEY, actor_role VARCHAR(30) NOT NULL, action_type VARCHAR(60) NOT NULL, details TEXT NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT NOW())",
            "DROP VIEW IF EXISTS v_group_summary, v_student_top_rating CASCADE",
            "DROP FUNCTION IF EXISTS fn_score_to_gpa(integer) CASCADE",
            "CREATE OR REPLACE FUNCTION fn_score_to_gpa(p_score INT) RETURNS NUMERIC(3,2) AS $$ BEGIN RETURN CASE WHEN p_score>=95 THEN 4.00 WHEN p_score>=90 THEN 3.67 WHEN p_score>=85 THEN 3.33 WHEN p_score>=80 THEN 3.00 WHEN p_score>=75 THEN 2.67 WHEN p_score>=70 THEN 2.33 WHEN p_score>=65 THEN 2.00 WHEN p_score>=60 THEN 1.67 WHEN p_score>=55 THEN 1.33 WHEN p_score>=50 THEN 1.00 ELSE 0.00 END; END; $$ LANGUAGE plpgsql IMMUTABLE",
            "CREATE OR REPLACE FUNCTION fn_recalc_student_metrics() RETURNS TRIGGER AS $$ DECLARE vid INT; BEGIN vid := COALESCE(NEW.student_id, OLD.student_id); UPDATE students s SET gpa = COALESCE((SELECT ROUND(AVG(fn_score_to_gpa(ss.score))::numeric,2) FROM student_subjects ss WHERE ss.student_id=vid),0), total_nb = COALESCE((SELECT SUM(ss.nb) FROM student_subjects ss WHERE ss.student_id=vid),0) WHERE s.id=vid; RETURN NULL; END; $$ LANGUAGE plpgsql",
            "DROP TRIGGER IF EXISTS trg_recalc_student_metrics ON student_subjects",
            "CREATE TRIGGER trg_recalc_student_metrics AFTER INSERT OR UPDATE OR DELETE ON student_subjects FOR EACH ROW EXECUTE FUNCTION fn_recalc_student_metrics()",
            "CREATE OR REPLACE VIEW v_group_summary AS SELECT g.code AS class_name, g.faculty, g.curator, COUNT(s.id) AS student_count, ROUND(AVG(s.gpa),2) AS avg_gpa, COALESCE(SUM(s.total_nb),0) AS sum_nb, COALESCE(SUM(s.tuition_debt),0) AS total_debt_kzt FROM study_groups g LEFT JOIN students s ON s.group_code=g.code GROUP BY g.code,g.faculty,g.curator ORDER BY g.code",
            "CREATE OR REPLACE VIEW v_student_top_rating AS SELECT RANK() OVER (ORDER BY s.gpa DESC, s.total_nb ASC, s.xp DESC) AS global_rank, s.id, s.full_name, u.email, s.group_code, s.faculty, s.gpa, s.total_nb, s.discount, s.tuition_debt FROM students s LEFT JOIN users u ON u.id=s.user_id ORDER BY global_rank"
        };
        try (Statement st = c.createStatement()) { for (String sql : ddl) st.execute(sql); }
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM students")) {
            if (rs.next() && rs.getInt(1) > 0) return;
        }
        c.setAutoCommit(false);
        try {
            try (Statement st = c.createStatement()) {
                st.execute("INSERT INTO study_groups (code,faculty,curator,room) VALUES ('Class A','ИТ и Телеком','Ахметов М.К.','В505'),('Class B','Кибербезопасность','Сулейменова А.Б.','В302'),('Class E','Логистика и Транспорт','Жумабаев Д.Е.','А214'),('Class F','Энергетика и АСУ','Касымова Г.Т.','Б108') ON CONFLICT DO NOTHING");
                st.execute("INSERT INTO subjects (code,name_ru,name_kz,name_en,credits) VALUES ('JAVA','Java & Backend Архитектура','Java және Backend','Java & Backend',6),('AI','Искусственный интеллект','Жасанды интеллект','Artificial Intelligence',5),('WEB','Креативный Web & UX','Креативті Web & UX','Creative Web & UX',5),('ALGO','Алгоритмы и структуры','Алгоритмдер','Algorithms & DS',6),('SQL','Базы данных и SQL','Дерекқор және SQL','Databases & SQL',5) ON CONFLICT DO NOTHING");
                st.execute("INSERT INTO users (email,password_hash,full_name,role,group_code,faculty) VALUES ('director@alt.edu.kz','director2026','Ерлан Кайратович','director',NULL,'Ректорат ALT University') ON CONFLICT DO NOTHING");
                st.execute("INSERT INTO campus_buildings (code,name_ru,name_kz,name_en,load_pct,status) VALUES ('A','Главный корпус А (Шевченко 97)','А бас корпусы','Main Building A',74,'open'),('V','Лабораторный корпус В (ИТ и AI)','В зертхана корпусы','Lab Building V',86,'busy'),('B','Инженерный корпус Б','Б инженерлік корпусы','Engineering Building B',58,'open'),('D','Дом студентов №1','№1 Студенттер үйі','Dormitory #1',91,'open') ON CONFLICT DO NOTHING");
            }
            for (StudentRecord s : memStudents) {
                int uid;
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO users (email,password_hash,full_name,role,group_code,faculty) VALUES (?,'alt2026',?,'student',?,?) ON CONFLICT (email) DO UPDATE SET full_name=EXCLUDED.full_name RETURNING id")) {
                    ps.setString(1, s.email); ps.setString(2, s.fullName); ps.setString(3, s.group); ps.setString(4, s.faculty);
                    try (ResultSet rs = ps.executeQuery()) { rs.next(); uid = rs.getInt(1); }
                }
                int sid;
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO students (user_id,full_name,group_code,faculty,xp,tuition_debt,discount,gpa,total_nb) VALUES (?,?,?,?,?,?,?,?,?) RETURNING id")) {
                    ps.setInt(1, uid); ps.setString(2, s.fullName); ps.setString(3, s.group); ps.setString(4, s.faculty);
                    ps.setInt(5, s.xp); ps.setInt(6, s.tuitionDebt); ps.setInt(7, s.discount);
                    ps.setBigDecimal(8, BigDecimal.valueOf(s.gpa())); ps.setInt(9, s.totalNb());
                    try (ResultSet rs = ps.executeQuery()) { rs.next(); sid = rs.getInt(1); }
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO student_subjects (student_id,subject_code,score,nb) VALUES (?,?,?,?) ON CONFLICT DO NOTHING")) {
                    for (SubjectRecord sub : s.subjects) {
                        ps.setInt(1, sid); ps.setString(2, sub.code); ps.setInt(3, sub.score); ps.setInt(4, sub.nb); ps.addBatch();
                    }
                    ps.executeBatch();
                }
            }
            for (OrderRecord o : memOrders) {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO orders (order_type,title_ru,title_kz,title_en,author,status,order_date,qr_code) VALUES (?,?,?,?,?,?,?,?)")) {
                    ps.setString(1, o.type); ps.setString(2, o.titleRu); ps.setString(3, o.titleKz); ps.setString(4, o.titleEn);
                    ps.setString(5, o.author); ps.setString(6, o.status); ps.setString(7, o.date); ps.setString(8, o.qrCode);
                    ps.executeUpdate();
                }
            }
            for (NotifRecord n : memNotifs) {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO notifications (title,body,time_label,urgent) VALUES (?,?,?,?)")) {
                    ps.setString(1, n.title); ps.setString(2, n.body); ps.setString(3, n.time); ps.setBoolean(4, n.urgent);
                    ps.executeUpdate();
                }
            }
            c.commit();
        } catch (SQLException e) { c.rollback(); throw e; } finally { c.setAutoCommit(true); }
    }

    private static void handleApi(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        Map<String, String> body = parseJson(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        try {
            if ("/api/state".equals(path)) { send(ex, 200, stateJson(), "application/json; charset=UTF-8"); return; }
            if ("/api/db/connect".equals(path)) {
                String msg = connectPostgres(body.get("url"), body.get("user"), body.get("password"), true);
                send(ex, 200, "{\"ok\":" + dbConnected + ",\"message\":\"" + esc(msg) + "\",\"state\":" + stateJson() + "}", "application/json; charset=UTF-8");
                return;
            }
            if ("/api/auth/login".equals(path)) {
                UserAccount u = doLogin(body.get("email"), body.get("password"));
                if (u == null) send(ex, 200, "{\"ok\":false}", "application/json; charset=UTF-8");
                else send(ex, 200, "{\"ok\":true,\"user\":" + userJson(u) + ",\"state\":" + stateJson() + "}", "application/json; charset=UTF-8");
                return;
            }
            if ("/api/auth/register".equals(path)) {
                UserAccount u = doRegister(body.get("fullName"), body.get("email"), body.get("group"), body.get("password"));
                if (u == null) send(ex, 200, "{\"ok\":false}", "application/json; charset=UTF-8");
                else send(ex, 200, "{\"ok\":true,\"user\":" + userJson(u) + ",\"state\":" + stateJson() + "}", "application/json; charset=UTF-8");
                return;
            }
            if ("/api/director/grade".equals(path)) {
                doGrade(pInt(body.get("studentId")), body.getOrDefault("subjectCode", "JAVA"), pInt(body.get("deltaScore")), pInt(body.get("deltaNb")), pInt(body.get("addDiscount")));
                send(ex, 200, "{\"ok\":true,\"state\":" + stateJson() + "}", "application/json; charset=UTF-8"); return;
            }
            if ("/api/director/student-action".equals(path)) {
                doStudentAction(pInt(body.get("studentId")), body.getOrDefault("action", ""), body.getOrDefault("group", "Class A"), body.getOrDefault("message", ""));
                send(ex, 200, "{\"ok\":true,\"state\":" + stateJson() + "}", "application/json; charset=UTF-8"); return;
            }
            if ("/api/director/sign".equals(path)) { doSign(pInt(body.get("orderId"))); send(ex, 200, "{\"ok\":true,\"state\":" + stateJson() + "}", "application/json; charset=UTF-8"); return; }
            if ("/api/student/cert".equals(path)) { doCert(body.get("titleRu"), body.get("titleKz"), body.get("titleEn"), body.get("author")); send(ex, 200, "{\"ok\":true,\"state\":" + stateJson() + "}", "application/json; charset=UTF-8"); return; }
            if ("/api/director/broadcast".equals(path)) { doBroadcast(body.get("title"), body.get("body"), Boolean.parseBoolean(body.getOrDefault("urgent", "false"))); send(ex, 200, "{\"ok\":true,\"state\":" + stateJson() + "}", "application/json; charset=UTF-8"); return; }
            if ("/api/director/building".equals(path)) { doBuilding(body.get("code")); send(ex, 200, "{\"ok\":true,\"state\":" + stateJson() + "}", "application/json; charset=UTF-8"); return; }
            send(ex, 404, "{\"ok\":false}", "application/json; charset=UTF-8");
        } catch (Exception e) {
            e.printStackTrace();
            send(ex, 500, "{\"ok\":false,\"error\":\"" + esc(e.getMessage()) + "\"}", "application/json; charset=UTF-8");
        }
    }

    private static String facFor(String g) {
        return "Class B".equals(g) ? "Кибербезопасность" : "Class E".equals(g) ? "Логистика и Транспорт" : "Class F".equals(g) ? "Энергетика и АСУ" : "ИТ и Телеком";
    }

    private static UserAccount doLogin(String em, String pw) throws SQLException {
        if (em == null || pw == null) return null;
        String e = em.trim().toLowerCase(Locale.ROOT);
        if (dbConnected) {
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass);
                 PreparedStatement ps = c.prepareStatement("SELECT email,password_hash,full_name,role,COALESCE(group_code,''),faculty FROM users WHERE LOWER(email)=?")) {
                ps.setString(1, e);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && pw.equals(rs.getString(2))) return new UserAccount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6));
                    return null;
                }
            }
        }
        UserAccount u = memUsers.get(e);
        return (u != null && u.password.equals(pw)) ? u : null;
    }

    private static UserAccount doRegister(String fn, String em, String grp, String pw) throws SQLException {
        if (fn == null || fn.isBlank() || em == null || !em.contains("@") || pw == null || pw.length() < 4) return null;
        String e = em.trim().toLowerCase(Locale.ROOT);
        String g = (grp == null || grp.isBlank()) ? "Class A" : grp;
        String f = facFor(g);
        if (dbConnected) {
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
                c.setAutoCommit(false);
                try (PreparedStatement chk = c.prepareStatement("SELECT 1 FROM users WHERE LOWER(email)=?")) {
                    chk.setString(1, e);
                    try (ResultSet rs = chk.executeQuery()) { if (rs.next()) { c.rollback(); return null; } }
                }
                int uid, sid;
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO users (email,password_hash,full_name,role,group_code,faculty) VALUES (?,?,?,'student',?,?) RETURNING id")) {
                    ps.setString(1, e); ps.setString(2, pw); ps.setString(3, fn.trim()); ps.setString(4, g); ps.setString(5, f);
                    try (ResultSet rs = ps.executeQuery()) { rs.next(); uid = rs.getInt(1); }
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO students (user_id,full_name,group_code,faculty,xp) VALUES (?,?,?,?,600) RETURNING id")) {
                    ps.setInt(1, uid); ps.setString(2, fn.trim()); ps.setString(3, g); ps.setString(4, f);
                    try (ResultSet rs = ps.executeQuery()) { rs.next(); sid = rs.getInt(1); }
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO student_subjects (student_id,subject_code,score,nb) VALUES (?,?,85,0)")) {
                    for (String sc : new String[]{"JAVA", "AI", "WEB", "ALGO", "SQL"}) { ps.setInt(1, sid); ps.setString(2, sc); ps.addBatch(); }
                    ps.executeBatch();
                }
                c.commit();
                return new UserAccount(e, pw, fn.trim(), "student", g, f);
            }
        }
        if (memUsers.containsKey(e)) return null;
        UserAccount u = new UserAccount(e, pw, fn.trim(), "student", g, f);
        memUsers.put(e, u);
        StudentRecord s = new StudentRecord(seq.incrementAndGet(), e, fn.trim(), g, f, 600, 0, 0);
        for (String sc : new String[]{"JAVA", "AI", "WEB", "ALGO", "SQL"}) s.subjects.add(new SubjectRecord(sc, sc, sc, sc, 85, 0));
        memStudents.add(s);
        return u;
    }

    private static void doGrade(int sid, String sc, int ds, int dn, int disc) throws SQLException {
        if (dbConnected) {
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
                if (disc != 0) try (PreparedStatement ps = c.prepareStatement("UPDATE students SET discount=LEAST(100,GREATEST(0,discount+?)) WHERE id=?")) { ps.setInt(1, disc); ps.setInt(2, sid); ps.executeUpdate(); }
                if (ds != 0 || dn != 0) try (PreparedStatement ps = c.prepareStatement("UPDATE student_subjects SET score=LEAST(100,GREATEST(0,score+?)), nb=LEAST(15,GREATEST(0,nb+?)) WHERE student_id=? AND subject_code=?")) { ps.setInt(1, ds); ps.setInt(2, dn); ps.setInt(3, sid); ps.setString(4, sc.isBlank() ? "JAVA" : sc); ps.executeUpdate(); }
                return;
            }
        }
        for (StudentRecord s : memStudents) if (s.id == sid) {
            s.discount = Math.min(100, Math.max(0, s.discount + disc));
            for (SubjectRecord r : s.subjects) if (sc.isBlank() || r.code.equals(sc)) { r.score = Math.min(100, Math.max(0, r.score + ds)); r.nb = Math.min(15, Math.max(0, r.nb + dn)); break; }
        }
    }

    private static void doStudentAction(int sid, String act, String grp, String msg) throws SQLException {
        if (dbConnected) {
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
                if ("transfer".equals(act)) try (PreparedStatement ps = c.prepareStatement("UPDATE students SET group_code=?,faculty=? WHERE id=?")) { ps.setString(1, grp); ps.setString(2, facFor(grp)); ps.setInt(3, sid); ps.executeUpdate(); }
                else if ("clear_debt".equals(act)) try (PreparedStatement ps = c.prepareStatement("UPDATE students SET tuition_debt=0 WHERE id=?")) { ps.setInt(1, sid); ps.executeUpdate(); }
                else if ("add_debt".equals(act)) try (PreparedStatement ps = c.prepareStatement("UPDATE students SET tuition_debt=tuition_debt+50000 WHERE id=?")) { ps.setInt(1, sid); ps.executeUpdate(); }
                else if ("message".equals(act)) try (PreparedStatement ps = c.prepareStatement("INSERT INTO notifications (title,body,time_label,urgent) VALUES (?,?,'Только что',TRUE)")) { ps.setString(1, "Лично ученику #" + sid); ps.setString(2, msg.isBlank() ? "Проверьте успеваемость" : msg); ps.executeUpdate(); }
                else if ("delete".equals(act)) try (PreparedStatement ps = c.prepareStatement("DELETE FROM students WHERE id=?")) { ps.setInt(1, sid); ps.executeUpdate(); }
                return;
            }
        }
        for (StudentRecord s : memStudents) if (s.id == sid) {
            if ("transfer".equals(act)) { s.group = grp; s.faculty = facFor(grp); }
            else if ("clear_debt".equals(act)) s.tuitionDebt = 0;
            else if ("add_debt".equals(act)) s.tuitionDebt += 50000;
            else if ("message".equals(act)) memNotifs.add(0, new NotifRecord(seq.incrementAndGet(), "Лично для " + s.fullName, msg, "Только что", true));
            else if ("delete".equals(act)) memStudents.remove(s);
            break;
        }
    }

    private static void doSign(int id) throws SQLException {
        if (dbConnected) { try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass); PreparedStatement ps = c.prepareStatement("UPDATE orders SET status='ready',signed_at=NOW() WHERE id=?")) { ps.setInt(1, id); ps.executeUpdate(); return; } }
        for (OrderRecord o : memOrders) if (o.id == id) o.status = "ready";
    }

    private static void doCert(String ru, String kz, String en, String au) throws SQLException {
        String dt = LocalDate.now().format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        String qr = "ALT-ECP-" + (10000 + (int) (Math.random() * 89999));
        if (dbConnected) { try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass); PreparedStatement ps = c.prepareStatement("INSERT INTO orders (order_type,title_ru,title_kz,title_en,author,status,order_date,qr_code) VALUES ('cert',?,?,?,?,'pending',?,?)")) { ps.setString(1, ru); ps.setString(2, kz); ps.setString(3, en); ps.setString(4, au); ps.setString(5, dt); ps.setString(6, qr); ps.executeUpdate(); return; } }
        memOrders.add(0, new OrderRecord(seq.incrementAndGet(), "cert", ru, kz, en, au, "pending", dt, qr));
    }

    private static void doBroadcast(String t, String b, boolean u) throws SQLException {
        if (dbConnected) { try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass); PreparedStatement ps = c.prepareStatement("INSERT INTO notifications (title,body,time_label,urgent) VALUES (?,?,'Только что',?)")) { ps.setString(1, t); ps.setString(2, b); ps.setBoolean(3, u); ps.executeUpdate(); return; } }
        memNotifs.add(0, new NotifRecord(seq.incrementAndGet(), t, b, "Только что", u));
    }

    private static void doBuilding(String code) throws SQLException {
        if (dbConnected) { try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass); PreparedStatement ps = c.prepareStatement("UPDATE campus_buildings SET status=CASE status WHEN 'open' THEN 'online' WHEN 'online' THEN 'busy' ELSE 'open' END WHERE code=?")) { ps.setString(1, code); ps.executeUpdate(); return; } }
        for (BuildingRecord b : memBuildings) if (b.code.equals(code)) b.status = "open".equals(b.status) ? "online" : "online".equals(b.status) ? "busy" : "open";
    }

    private static String stateJson() throws SQLException {
        List<StudentRecord> stList = memStudents; List<OrderRecord> oList = memOrders; List<NotifRecord> nList = memNotifs; List<BuildingRecord> bList = memBuildings;
        if (dbConnected) {
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
                Map<Integer, StudentRecord> map = new LinkedHashMap<>();
                try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT st.id,COALESCE(u.email,''),st.full_name,st.group_code,st.faculty,st.xp,st.tuition_debt,st.discount FROM students st LEFT JOIN users u ON u.id=st.user_id ORDER BY st.id")) {
                    while (rs.next()) map.put(rs.getInt(1), new StudentRecord(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(7), rs.getInt(8)));
                }
                try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT ss.student_id,ss.subject_code,sub.name_ru,sub.name_kz,sub.name_en,ss.score,ss.nb FROM student_subjects ss JOIN subjects sub ON sub.code=ss.subject_code ORDER BY ss.id")) {
                    while (rs.next()) { StudentRecord r = map.get(rs.getInt(1)); if (r != null) r.subjects.add(new SubjectRecord(rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(7))); }
                }
                stList = new ArrayList<>(map.values());
                oList = new ArrayList<>(); try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT id,order_type,title_ru,title_kz,title_en,author,status,order_date,qr_code FROM orders ORDER BY id DESC")) { while (rs.next()) oList.add(new OrderRecord(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9))); }
                nList = new ArrayList<>(); try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT id,title,body,time_label,urgent FROM notifications ORDER BY id DESC LIMIT 30")) { while (rs.next()) nList.add(new NotifRecord(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5))); }
                bList = new ArrayList<>(); try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT code,name_ru,name_kz,name_en,load_pct,status FROM campus_buildings ORDER BY code")) { while (rs.next()) bList.add(new BuildingRecord(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getString(6))); }
            }
        }
        StringBuilder sb = new StringBuilder(32000);
        sb.append("{\"dbConnected\":").append(dbConnected).append(",\"dbInfo\":\"").append(esc(dbInfo)).append("\",\"dbUrl\":\"").append(esc(dbUrl)).append("\",\"dbUser\":\"").append(esc(dbUser)).append("\",\"students\":[");
        for (int i = 0; i < stList.size(); i++) {
            if (i > 0) sb.append(",");
            StudentRecord s = stList.get(i);
            sb.append("{\"id\":").append(s.id).append(",\"email\":\"").append(esc(s.email)).append("\",\"fullName\":\"").append(esc(s.fullName)).append("\",\"group\":\"").append(esc(s.group)).append("\",\"faculty\":\"").append(esc(s.faculty)).append("\",\"xp\":").append(s.xp).append(",\"tuitionDebt\":").append(s.tuitionDebt).append(",\"discount\":").append(s.discount).append(",\"gpa\":").append(String.format(Locale.US, "%.2f", s.gpa())).append(",\"totalNb\":").append(s.totalNb()).append(",\"subjects\":[");
            for (int j = 0; j < s.subjects.size(); j++) {
                if (j > 0) sb.append(",");
                SubjectRecord r = s.subjects.get(j);
                sb.append("{\"code\":\"").append(esc(r.code)).append("\",\"nameRu\":\"").append(esc(r.nameRu)).append("\",\"nameKz\":\"").append(esc(r.nameKz)).append("\",\"nameEn\":\"").append(esc(r.nameEn)).append("\",\"score\":").append(r.score).append(",\"nb\":").append(r.nb).append("}");
            }
            sb.append("]}");
        }
        sb.append("],\"orders\":[");
        for (int i = 0; i < oList.size(); i++) {
            if (i > 0) sb.append(",");
            OrderRecord o = oList.get(i);
            sb.append("{\"id\":").append(o.id).append(",\"type\":\"").append(esc(o.type)).append("\",\"titleRu\":\"").append(esc(o.titleRu)).append("\",\"titleKz\":\"").append(esc(o.titleKz)).append("\",\"titleEn\":\"").append(esc(o.titleEn)).append("\",\"author\":\"").append(esc(o.author)).append("\",\"status\":\"").append(esc(o.status)).append("\",\"date\":\"").append(esc(o.date)).append("\",\"qrCode\":\"").append(esc(o.qrCode)).append("\"}");
        }
        sb.append("],\"notifications\":[");
        for (int i = 0; i < nList.size(); i++) {
            if (i > 0) sb.append(",");
            NotifRecord n = nList.get(i);
            sb.append("{\"id\":").append(n.id).append(",\"title\":\"").append(esc(n.title)).append("\",\"body\":\"").append(esc(n.body)).append("\",\"time\":\"").append(esc(n.time)).append("\",\"urgent\":").append(n.urgent).append("}");
        }
        sb.append("],\"buildings\":[");
        for (int i = 0; i < bList.size(); i++) {
            if (i > 0) sb.append(",");
            BuildingRecord b = bList.get(i);
            sb.append("{\"code\":\"").append(esc(b.code)).append("\",\"nameRu\":\"").append(esc(b.nameRu)).append("\",\"nameKz\":\"").append(esc(b.nameKz)).append("\",\"nameEn\":\"").append(esc(b.nameEn)).append("\",\"loadPct\":").append(b.loadPct).append(",\"status\":\"").append(esc(b.status)).append("\"}");
        }
        return sb.append("]}").toString();
    }

    private static void seedMemory() {
        memUsers.put("director@alt.edu.kz", new UserAccount("director@alt.edu.kz", "director2026", "Ерлан Кайратович", "director", "", "Ректорат ALT University"));
        String[] cls = {"Class A", "Class B", "Class E", "Class F"}, sl = {"a", "b", "e", "f"}, fac = {"ИТ и Телеком", "Кибербезопасность", "Логистика и Транспорт", "Энергетика и АСУ"};
        String[] fn = {"Даурен","Айгерим","Алишер","Мадина","Тимур","Диана","Санжар","Амина","Нурсултан","Аружан","Бекзат","Камила","Ерасыл","Томирис","Арман","Жанель","Ислам","Алиса","Дамир","Сабина","Мирас","Айдана","Расул","Инжу","Нурали"};
        String[] ln = {"Сериков","Нурланова","Муратов","Толегенова","Ержанов","Ахметова","Касымов","Бектурова","Смагулов","Абдрахманова","Оспанов","Жунусова","Ибрагимов","Садыкова","Кенжебаев","Турсынова","Болатов","Есимова","Куанышев","Махмутова"};
        String[][] sm = {{"JAVA","Java & Backend Архитектура","Java және Backend","Java & Backend"},{"AI","Искусственный интеллект","Жасанды интеллект","Artificial Intelligence"},{"WEB","Креативный Web & UX","Креативті Web & UX","Creative Web & UX"},{"ALGO","Алгоритмы и структуры","Алгоритмдер","Algorithms & DS"},{"SQL","Базы данных и SQL","Дерекқор және SQL","Databases & SQL"}};
        int g = 0;
        for (int c = 0; c < 4; c++) for (int i = 1; i <= 25; i++) {
            g++;
            boolean d = (c == 0 && i == 1);
            String em = d ? "dauren@alt.edu.kz" : "student_" + sl[c] + String.format("%02d", i) + "@alt.edu.kz";
            String name = d ? "Даурен Сериков" : fn[(i + c * 5 - 1) % 25] + " " + ln[(g * 3 + c) % 20];
            int debt = d ? 0 : (g % 11 == 0 ? 180000 + i * 5000 : 0);
            int disc = d ? 15 : (g % 5 == 0 && debt == 0 ? 10 + (i % 3) * 5 : 0);
            int xp = d ? 2180 : 950 + ((g * 73) % 1650);
            memUsers.put(em, new UserAccount(em, "alt2026", name, "student", cls[c], fac[c]));
            StudentRecord st = new StudentRecord(g, em, name, cls[c], fac[c], xp, debt, disc);
            int base = d ? 93 : (g % 12 == 0 ? 56 : g % 4 == 0 ? 92 : g % 3 == 0 ? 83 : 76);
            for (int s = 0; s < 5; s++) {
                int sc = Math.min(100, Math.max(45, base + (((g * 7 + (s + 1) * 13) % 13) - 6)));
                int nb = base <= 60 ? 2 + ((g + s + 1) % 4) : (base >= 90 ? ((g + s + 1) % 5 == 0 ? 1 : 0) : (g + s + 1) % 3);
                st.subjects.add(new SubjectRecord(sm[s][0], sm[s][1], sm[s][2], sm[s][3], sc, nb));
            }
            memStudents.add(st);
        }
        memOrders.add(new OrderRecord(1, "cert", "Справка с места учёбы (Прил. 2)", "Оқу орнынан анықтама", "Enrollment Cert", "Даурен Сериков", "ready", "05.12.2026", "ALT-ECP-10073"));
        memOrders.add(new OrderRecord(2, "cert", "Академический транскрипт (KZ/EN)", "Академиялық транскрипт", "Academic Transcript", "Даурен Сериков", "pending", "07.12.2026", "ALT-ECP-10146"));
        memNotifs.add(new NotifRecord(1, "Добро пожаловать в ALT.edu.kz!", "4 класса (Class A, B, E, F) · 100 учеников готовы к работе.", "Сегодня", false));
        memBuildings.add(new BuildingRecord("A", "Главный корпус А (Шевченко 97)", "А бас корпусы", "Main Building A", 74, "open"));
        memBuildings.add(new BuildingRecord("V", "Лабораторный корпус В (ИТ и AI)", "В зертхана корпусы", "Lab Building V", 86, "busy"));
        memBuildings.add(new BuildingRecord("B", "Инженерный корпус Б", "Б инженерлік корпусы", "Engineering Building B", 58, "open"));
        memBuildings.add(new BuildingRecord("D", "Дом студентов №1", "№1 Студенттер үйі", "Dormitory #1", 91, "open"));
    }

    private static String userJson(UserAccount u) {
        return "{\"email\":\"" + esc(u.email) + "\",\"fullName\":\"" + esc(u.fullName) + "\",\"role\":\"" + esc(u.role) + "\",\"group\":\"" + esc(u.group) + "\",\"faculty\":\"" + esc(u.faculty) + "\"}";
    }
    private static String esc(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }
    private static int pInt(String s) {
        try { return Integer.parseInt(s == null ? "0" : s.trim()); } catch (Exception e) { return 0; }
    }
    private static void send(HttpExchange ex, int st, String body, String ct) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", ct);
        ex.sendResponseHeaders(st, b.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(b); }
    }
    private static Map<String, String> parseJson(String j) {
        Map<String, String> m = new HashMap<>();
        if (j == null) return m;
        String s = j.trim();
        if (s.startsWith("{")) s = s.substring(1);
        if (s.endsWith("}")) s = s.substring(0, s.length() - 1);
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && (s.charAt(i) <= ' ' || s.charAt(i) == ',')) i++;
            if (i >= n || s.charAt(i) != '"') break;
            i++;
            StringBuilder k = new StringBuilder();
            while (i < n && s.charAt(i) != '"') { if (s.charAt(i) == '\\' && i + 1 < n) i++; k.append(s.charAt(i++)); }
            i++;
            while (i < n && (s.charAt(i) <= ' ' || s.charAt(i) == ':')) i++;
            StringBuilder v = new StringBuilder();
            if (i < n && s.charAt(i) == '"') {
                i++;
                while (i < n && s.charAt(i) != '"') { if (s.charAt(i) == '\\' && i + 1 < n) i++; v.append(s.charAt(i++)); }
                i++;
            } else {
                while (i < n && s.charAt(i) != ',' && s.charAt(i) != '}') v.append(s.charAt(i++));
            }
            m.put(k.toString(), v.toString().trim());
        }
        return m;
    }
}