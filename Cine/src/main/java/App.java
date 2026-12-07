import com.datastax.oss.driver.api.core.cql.Row;
import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.*;

public class App {
    record Movie(UUID id, String title) { public String toString() { return title; } }
    record Show(UUID id, Instant start, String room, BigDecimal price) {
        public String toString() { return OUT.format(start) + " | Sala " + room + " | $" + price; }
    }
    static final DateTimeFormatter OUT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    static final DateTimeFormatter IN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    static Db db;
    static String user;
    static JLabel userLbl = new JLabel("Sin sesión");
    static JComboBox<Movie> adminMovies = new JComboBox<>(), buyMovies = new JComboBox<>();
    static JComboBox<Show> shows = new JComboBox<>();
    static JPanel seatGrid = new JPanel(new GridLayout(5, 8, 4, 4));
    static JTextArea history = new JTextArea();
    static Map<String, JToggleButton> seatBtns = new LinkedHashMap<>();

    public static void main(String[] a) {
        db = new Db(a.length > 0 ? a[0] : "127.0.0.1");
        SwingUtilities.invokeLater(App::ui);
    }

    static void msg(String m) { JOptionPane.showMessageDialog(null, m); }

    static void ui() {
        JFrame f = new JFrame("Cine - ScyllaDB");
        JTabbedPane t = new JTabbedPane();
        t.add("Usuario", userTab());
        t.add("Admin", adminTab());
        t.add("Comprar", buyTab());
        t.add("Historial", histTab());
        t.addChangeListener(e -> { loadMovies(); if (t.getSelectedIndex() == 3) loadHistory(); });
        f.add(userLbl, BorderLayout.NORTH);
        f.add(t);
        f.setSize(760, 480);
        f.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        f.setVisible(true);
        loadMovies();
    }

    static JPanel form(JComponent... c) {
        JPanel p = new JPanel(new GridLayout(0, 2, 6, 6));
        p.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        for (JComponent x : c) p.add(x);
        return p;
    }

    static JPanel userTab() {
        JTextField email = new JTextField(), name = new JTextField(), prefs = new JTextField();
        JButton reg = new JButton("Registrar"), login = new JButton("Iniciar sesión (solo correo)");
        reg.addActionListener(e -> {
            if (email.getText().isBlank() || name.getText().isBlank()) { msg("Correo y nombre son obligatorios"); return; }
            Set<String> p = new HashSet<>();
            for (String s : prefs.getText().split(",")) if (!s.isBlank()) p.add(s.trim());
            db.registerUser(email.getText().trim().toLowerCase(), name.getText().trim(), p);
            user = email.getText().trim().toLowerCase();
            userLbl.setText("Sesión: " + user);
            msg("Usuario registrado");
        });
        login.addActionListener(e -> {
            Row r = db.getUser(email.getText().trim().toLowerCase());
            if (r == null) { msg("No existe ese correo"); return; }
            user = r.getString("email");
            userLbl.setText("Sesión: " + r.getString("name") + " (" + user + ")");
        });
        return form(new JLabel("Correo"), email, new JLabel("Nombre"), name,
                new JLabel("Preferencias (género1, género2)"), prefs, reg, login);
    }

    static JPanel adminTab() {
        JTextField title = new JTextField(), genre = new JTextField(), dur = new JTextField("120");
        JButton addM = new JButton("Agregar película");
        addM.addActionListener(e -> {
            try {
                db.addMovie(title.getText().trim(), genre.getText().trim(), Integer.parseInt(dur.getText().trim()));
                loadMovies(); msg("Película agregada");
            } catch (Exception ex) { msg("Datos inválidos: " + ex.getMessage()); }
        });
        JTextField when = new JTextField("2026-12-20 19:00"), room = new JTextField("1"), price = new JTextField("12000");
        JButton addS = new JButton("Agregar función (crea 40 asientos)");
        addS.addActionListener(e -> {
            try {
                Movie m = (Movie) adminMovies.getSelectedItem();
                Instant st = LocalDateTime.parse(when.getText().trim(), IN).atZone(ZoneId.systemDefault()).toInstant();
                db.addShowtime(m.id(), st, room.getText().trim(), new BigDecimal(price.getText().trim()));
                msg("Función creada");
            } catch (Exception ex) { msg("Datos inválidos: " + ex.getMessage()); }
        });
        return form(new JLabel("Título"), title, new JLabel("Género"), genre, new JLabel("Duración (min)"), dur,
                addM, new JLabel(),
                new JLabel("Película"), adminMovies, new JLabel("Fecha (yyyy-MM-dd HH:mm)"), when,
                new JLabel("Sala"), room, new JLabel("Precio"), price, addS, new JLabel());
    }

    static JPanel buyTab() {
        JPanel p = new JPanel(new BorderLayout(6, 6));
        JPanel top = new JPanel(new GridLayout(1, 3, 6, 6));
        JButton refresh = new JButton("Actualizar asientos");
        top.add(buyMovies); top.add(shows); top.add(refresh);
        JComboBox<String> pay = new JComboBox<>(new String[]{"Tarjeta", "Efectivo", "Transferencia"});
        JButton buy = new JButton("Pagar y comprar");
        JPanel bottom = new JPanel(); bottom.add(new JLabel("Pago:")); bottom.add(pay); bottom.add(buy);
        p.add(top, BorderLayout.NORTH); p.add(seatGrid); p.add(bottom, BorderLayout.SOUTH);

        buyMovies.addActionListener(e -> {
            shows.removeAllItems();
            Movie m = (Movie) buyMovies.getSelectedItem();
            if (m == null) return;
            for (Row r : db.showtimes(m.id()))
                shows.addItem(new Show(r.getUuid("showtime_id"), r.getInstant("start_time"), r.getString("room"), r.getBigDecimal("price")));
        });
        shows.addActionListener(e -> drawSeats());
        refresh.addActionListener(e -> drawSeats());
        buy.addActionListener(e -> {
            if (user == null) { msg("Primero inicia sesión en la pestaña Usuario"); return; }
            Show s = (Show) shows.getSelectedItem();
            List<String> sel = new ArrayList<>();
            seatBtns.forEach((k, b) -> { if (b.isSelected() && b.isEnabled()) sel.add(k); });
            if (s == null || sel.isEmpty()) { msg("Elige función y asientos"); return; }
            try {
                String rec = db.buy(user, ((Movie) buyMovies.getSelectedItem()).title(), s.id(), s.start(), s.room(), s.price(), sel, (String) pay.getSelectedItem());
                msg(rec);
            } catch (Exception ex) { msg(ex.getMessage()); }
            drawSeats();
        });
        return p;
    }

    static void drawSeats() {
        seatGrid.removeAll(); seatBtns.clear();
        Show s = (Show) shows.getSelectedItem();
        if (s != null) db.seats(s.id()).forEach((seat, st) -> {
            JToggleButton b = new JToggleButton(seat);
            if (!st.equals("FREE")) { b.setEnabled(false); b.setBackground(Color.RED); }
            seatBtns.put(seat, b); seatGrid.add(b);
        });
        seatGrid.revalidate(); seatGrid.repaint();
    }

    static JPanel histTab() {
        history.setEditable(false);
        JPanel p = new JPanel(new BorderLayout());
        p.add(new JScrollPane(history));
        return p;
    }

    static void loadHistory() {
        if (user == null) { history.setText("Inicia sesión para ver tu historial."); return; }
        StringBuilder sb = new StringBuilder();
        for (Row r : db.history(user))
            sb.append(r.getString("movie_title")).append(" | ").append(OUT.format(r.getInstant("start_time")))
              .append(" | Sala ").append(r.getString("room")).append(" | ").append(r.getList("seats", String.class))
              .append(" | $").append(r.getBigDecimal("total")).append(" | ").append(r.getString("payment_method")).append("\n");
        history.setText(sb.length() == 0 ? "Sin compras." : sb.toString());
    }

    static void loadMovies() {
        adminMovies.removeAllItems(); buyMovies.removeAllItems();
        for (Row r : db.movies()) {
            Movie m = new Movie(r.getUuid("movie_id"), r.getString("title"));
            adminMovies.addItem(m); buyMovies.addItem(m);
        }
    }
}
