import com.sun.net.httpserver.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

public class ExpenseTrackerServer {
    static final String DB_URL = System.getenv("DB_URL") != null
        ? System.getenv("DB_URL")
        : "jdbc:mysql://localhost:3306/expense_tracker_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
static final String DB_USER = System.getenv("DB_USER") != null ? System.getenv("DB_USER") : "root";
static final String DB_PASS = System.getenv("DB_PASS") != null ? System.getenv("DB_PASS") : "root1234";

    static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(DB_URL, DB_USER, DB_PASS);
    }

    // Lightweight ML-style Keyword Classifier for Auto-Categorization
    static String autoCategorize(String note, String type) {
        if ("INCOME".equalsIgnoreCase(type)) return "Salary/Income";
        String text = (note == null ? "" : note).toLowerCase();
        Map<String, String[]> rules = new LinkedHashMap<>();
        rules.put("Food", new String[]{"swiggy", "zomato", "food", "cafe", "coffee", "canteen", "lunch", "dinner", "breakfast", "snack", "pizza", "burger", "mess", "grocery"});
        rules.put("Travel", new String[]{"uber", "ola", "rapido", "bus", "metro", "bmtc", "train", "petrol", "fuel", "cab", "auto", "flight", "ticket"});
        rules.put("Shopping", new String[]{"amazon", "flipkart", "myntra", "clothes", "shoe", "mall", "shop", "watch", "bag", "order", "hoodie"});
        rules.put("Bills", new String[]{"recharge", "wifi", "jio", "airtel", "electricity", "bill", "rent", "water", "gas", "subscription", "netflix", "spotify"});
        rules.put("Education", new String[]{"book", "course", "exam", "fee", "tuition", "notebook", "xerox", "print", "lab", "stationery", "udemy"});
        rules.put("Health", new String[]{"medicine", "pharmacy", "doctor", "hospital", "gym", "clinic", "health"});
        rules.put("Entertainment", new String[]{"movie", "cinema", "game", "concert", "outing", "party", "bms"});

        String bestCat = "Other";
        int bestScore = 0;
        for (Map.Entry<String, String[]> entry : rules.entrySet()) {
            int score = 0;
            for (String kw : entry.getValue()) {
                if (text.contains(kw)) score++;
            }
            if (score > bestScore) {
                bestScore = score;
                bestCat = entry.getKey();
            }
        }
        return bestCat;
    }

    // Linear Trend / Moving Average Forecast for Next Month's Expenses
    static double forecastNextMonth(List<Double> monthlyTotals) {
        int n = monthlyTotals.size();
        if (n == 0) return 0;
        if (n == 1) return monthlyTotals.get(0);
        double sumX = 0, sumY = 0, sumXY = 0, sumXX = 0;
        for (int i = 0; i < n; i++) {
            double x = i + 1;
            double y = monthlyTotals.get(i);
            sumX += x; sumY += y; sumXY += x * y; sumXX += x * x;
        }
        double denom = (n * sumXX - sumX * sumX);
        if (denom == 0) return sumY / n;
        double slope = (n * sumXY - sumX * sumY) / denom;
        double intercept = (sumY - slope * sumX) / n;
        double pred = slope * (n + 1) + intercept;
        return Math.max(0, Math.round(pred * 100.0) / 100.0);
    }

    public static void main(String[] args) throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (Connection conn = getConnection()) {
            System.out.println("Connected to MySQL expense_tracker_db successfully!");
        }

        int port = System.getenv("PORT") != null ? Integer.parseInt(System.getenv("PORT")) : 8086;
HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        server.createContext("/", ex -> serveFile(ex, "index.html", "text/html; charset=UTF-8"));
        server.createContext("/logo.png", ex -> serveFile(ex, "logo.png", "image/png"));

        // 1. Login
        server.createContext("/api/login", ex -> {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { sendJson(ex, 405, "{}"); return; }
            Map<String, String> b = parseJson(readBody(ex));
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("SELECT id, name, email FROM users WHERE LOWER(email)=LOWER(?) AND password=?")) {
                ps.setString(1, b.getOrDefault("email", "").trim());
                ps.setString(2, b.getOrDefault("password", "").trim());
                ResultSet rs = ps.executeQuery();
                if (rs.next()) {
                    sendJson(ex, 200, String.format("{\"ok\":true,\"userId\":%d,\"name\":\"%s\",\"email\":\"%s\"}",
                            rs.getInt("id"), esc(rs.getString("name")), esc(rs.getString("email"))));
                } else {
                    sendJson(ex, 401, "{\"ok\":false,\"error\":\"Invalid email or password\"}");
                }
            } catch (Exception e) { e.printStackTrace(); sendJson(ex, 500, "{\"ok\":false}"); }
        });

        // 2. Register
        server.createContext("/api/register", ex -> {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) { sendJson(ex, 405, "{}"); return; }
            Map<String, String> b = parseJson(readBody(ex));
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("INSERT INTO users (name, email, password) VALUES (?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, b.get("name").trim());
                ps.setString(2, b.get("email").trim());
                ps.setString(3, b.get("password").trim());
                ps.executeUpdate();
                ResultSet gk = ps.getGeneratedKeys();
                int uid = gk.next() ? gk.getInt(1) : 0;
                sendJson(ex, 200, String.format("{\"ok\":true,\"userId\":%d,\"name\":\"%s\",\"email\":\"%s\"}",
                        uid, esc(b.get("name")), esc(b.get("email"))));
            } catch (SQLIntegrityConstraintViolationException dup) {
                sendJson(ex, 409, "{\"ok\":false,\"error\":\"Email already registered\"}");
            } catch (Exception e) { e.printStackTrace(); sendJson(ex, 500, "{\"ok\":false}"); }
        });

        // 3. Auto-Categorize Preview
        server.createContext("/api/predict-category", ex -> {
            Map<String, String> b = parseJson(readBody(ex));
            String cat = autoCategorize(b.getOrDefault("note", ""), b.getOrDefault("type", "EXPENSE"));
            sendJson(ex, 200, "{\"category\":\"" + esc(cat) + "\"}");
        });

        // 4. Full Dashboard State
        server.createContext("/api/state", ex -> {
            String query = ex.getRequestURI().getQuery();
            int userId = 0;
            if (query != null && query.startsWith("userId=")) userId = Integer.parseInt(query.substring(7));

            try (Connection c = getConnection()) {
                // Transactions
                StringBuilder txJson = new StringBuilder("[");
                Map<String, Double> monthlyExpenses = new TreeMap<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT * FROM transactions WHERE user_id=? ORDER BY tx_date DESC, id DESC")) {
                    ps.setInt(1, userId);
                    ResultSet rs = ps.executeQuery();
                    boolean first = true;
                    while (rs.next()) {
                        if (!first) txJson.append(",");
                        first = false;
                        String type = rs.getString("type");
                        double amt = rs.getDouble("amount");
                        String dt = rs.getString("tx_date");
                        if ("EXPENSE".equalsIgnoreCase(type) && dt.length() >= 7) {
                            String ym = dt.substring(0, 7);
                            monthlyExpenses.put(ym, monthlyExpenses.getOrDefault(ym, 0.0) + amt);
                        }
                        txJson.append(String.format("{\"id\":%d,\"type\":\"%s\",\"amount\":%.2f,\"category\":\"%s\",\"note\":\"%s\",\"date\":\"%s\"}",
                                rs.getInt("id"), esc(type), amt, esc(rs.getString("category")), esc(rs.getString("note")), esc(dt)));
                    }
                }
                txJson.append("]");

                // Budgets
                StringBuilder bJson = new StringBuilder("[");
                try (PreparedStatement ps = c.prepareStatement("SELECT * FROM budgets WHERE user_id=?")) {
                    ps.setInt(1, userId);
                    ResultSet rs = ps.executeQuery();
                    boolean first = true;
                    while (rs.next()) {
                        if (!first) bJson.append(",");
                        first = false;
                        bJson.append(String.format("{\"category\":\"%s\",\"limit\":%.2f}", esc(rs.getString("category")), rs.getDouble("monthly_limit")));
                    }
                }
                bJson.append("]");

                // Monthly Totals & Forecast
                StringBuilder mJson = new StringBuilder("[");
                List<Double> totals = new ArrayList<>();
                boolean mf = true;
                for (Map.Entry<String, Double> e : monthlyExpenses.entrySet()) {
                    if (!mf) mJson.append(",");
                    mf = false;
                    totals.add(e.getValue());
                    mJson.append(String.format("{\"month\":\"%s\",\"total\":%.2f}", e.getKey(), e.getValue()));
                }
                mJson.append("]");
                double forecast = forecastNextMonth(totals);

                sendJson(ex, 200, String.format("{\"transactions\":%s,\"budgets\":%s,\"monthly\":%s,\"forecast\":%.2f}",
                        txJson, bJson, mJson, forecast));
            } catch (Exception e) { e.printStackTrace(); sendJson(ex, 500, "{}"); }
        });

        // 5. Add Transaction
        server.createContext("/api/tx/add", ex -> {
            Map<String, String> b = parseJson(readBody(ex));
            String type = b.getOrDefault("type", "EXPENSE");
            String note = b.getOrDefault("note", "");
            String cat = b.getOrDefault("category", "AUTO");
            if (cat.isEmpty() || "AUTO".equalsIgnoreCase(cat)) cat = autoCategorize(note, type);
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("INSERT INTO transactions (user_id, type, amount, category, note, tx_date) VALUES (?,?,?,?,?,?)")) {
                ps.setInt(1, Integer.parseInt(b.get("userId")));
                ps.setString(2, type);
                ps.setDouble(3, Double.parseDouble(b.get("amount")));
                ps.setString(4, cat);
                ps.setString(5, note);
                ps.setString(6, b.get("date"));
                ps.executeUpdate();
                sendJson(ex, 200, "{\"ok\":true,\"category\":\"" + esc(cat) + "\"}");
            } catch (Exception e) { e.printStackTrace(); sendJson(ex, 500, "{\"ok\":false}"); }
        });

        // 6. Delete Transaction
        server.createContext("/api/tx/delete", ex -> {
            Map<String, String> b = parseJson(readBody(ex));
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement("DELETE FROM transactions WHERE id=?")) {
                ps.setInt(1, Integer.parseInt(b.get("id")));
                ps.executeUpdate();
                sendJson(ex, 200, "{\"ok\":true}");
            } catch (Exception e) { e.printStackTrace(); sendJson(ex, 500, "{\"ok\":false}"); }
        });

        // 7. Save Budget
        server.createContext("/api/budget/save", ex -> {
            Map<String, String> b = parseJson(readBody(ex));
            try (Connection c = getConnection();
                 PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO budgets (user_id, category, monthly_limit) VALUES (?,?,?) ON DUPLICATE KEY UPDATE monthly_limit=VALUES(monthly_limit)")) {
                ps.setInt(1, Integer.parseInt(b.get("userId")));
                ps.setString(2, b.get("category"));
                ps.setDouble(3, Double.parseDouble(b.get("limit")));
                ps.executeUpdate();
                sendJson(ex, 200, "{\"ok\":true}");
            } catch (Exception e) { e.printStackTrace(); sendJson(ex, 500, "{\"ok\":false}"); }
        });

        server.setExecutor(null);
        server.start();
        System.out.println("Smart Expense Tracker LIVE at http://localhost:8086");
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "");
    }
    static String readBody(HttpExchange ex) throws IOException {
        return new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }
    static Map<String, String> parseJson(String json) {
        Map<String, String> map = new HashMap<>();
        json = json.trim();
        if (json.startsWith("{")) json = json.substring(1);
        if (json.endsWith("}")) json = json.substring(0, json.length() - 1);
        for (String pair : json.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)")) {
            String[] kv = pair.split(":", 2);
            if (kv.length == 2) {
                map.put(kv[0].trim().replaceAll("^\"|\"$", ""),
                        kv[1].trim().replaceAll("^\"|\"$", "").replace("\\\"", "\""));
            }
        }
        return map;
    }
    static void serveFile(HttpExchange ex, String filename, String contentType) throws IOException {
        Path p = Paths.get(filename);
        if (!Files.exists(p)) { ex.sendResponseHeaders(404, -1); return; }
        byte[] bytes = Files.readAllBytes(p);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }
    static void sendJson(HttpExchange ex, int code, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }
}