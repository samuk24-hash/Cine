import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.datastax.oss.driver.api.core.cql.*;
import com.datastax.oss.driver.api.core.uuid.Uuids;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class Db {
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    final CqlSession s;

    Db(String host) {
        CqlSession boot = CqlSession.builder().addContactPoint(new InetSocketAddress(host, 9042))
                .withLocalDatacenter("datacenter1").build();
        boot.execute("CREATE KEYSPACE IF NOT EXISTS cine WITH replication={'class':'SimpleStrategy','replication_factor':1} AND tablets={'enabled':false}");
        boot.close();
        s = CqlSession.builder().addContactPoint(new InetSocketAddress(host, 9042))
                .withLocalDatacenter("datacenter1").withKeyspace("cine")
                .withConfigLoader(DriverConfigLoader.programmaticBuilder()
                        .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(20))
                        .build())
                .build();
        s.execute("CREATE TABLE IF NOT EXISTS users (email text PRIMARY KEY, name text, preferences set<text>, created_at timestamp)");
        s.execute("CREATE TABLE IF NOT EXISTS movies (movie_id uuid PRIMARY KEY, title text, genre text, duration_min int)");
        s.execute("CREATE TABLE IF NOT EXISTS showtimes_by_movie (movie_id uuid, start_time timestamp, showtime_id uuid, room text, price decimal, PRIMARY KEY ((movie_id), start_time))");
        s.execute("CREATE TABLE IF NOT EXISTS seats_by_showtime (showtime_id uuid, seat text, status text, owner_email text, PRIMARY KEY ((showtime_id), seat))");
        s.execute("CREATE TABLE IF NOT EXISTS purchases_by_user (email text, purchase_id timeuuid, movie_title text, start_time timestamp, room text, seats list<text>, total decimal, payment_method text, PRIMARY KEY ((email), purchase_id)) WITH CLUSTERING ORDER BY (purchase_id DESC)");
    }

    ResultSet q(String cql, Object... v) { return s.execute(SimpleStatement.newInstance(cql, v)); }

    void registerUser(String email, String name, Set<String> prefs) {
        q("INSERT INTO users (email,name,preferences,created_at) VALUES (?,?,?,?)", email, name, prefs, Instant.now());
    }
    Row getUser(String email) { return q("SELECT * FROM users WHERE email=?", email).one(); }

    void addMovie(String title, String genre, int duration) {
        q("INSERT INTO movies (movie_id,title,genre,duration_min) VALUES (?,?,?,?)", UUID.randomUUID(), title, genre, duration);
    }
    List<Row> movies() { return q("SELECT * FROM movies").all(); }

    void addShowtime(UUID movieId, Instant start, String room, BigDecimal price) {
        UUID id = UUID.randomUUID();
        q("INSERT INTO showtimes_by_movie (movie_id,start_time,showtime_id,room,price) VALUES (?,?,?,?,?)", movieId, start, id, room, price);
        for (char r = 'A'; r <= 'E'; r++)
            for (int c = 1; c <= 8; c++)
                q("INSERT INTO seats_by_showtime (showtime_id,seat,status) VALUES (?,?,'FREE')", id, "" + r + c);
    }
    List<Row> showtimes(UUID movieId) { return q("SELECT * FROM showtimes_by_movie WHERE movie_id=?", movieId).all(); }

    Map<String, String> seats(UUID showId) {
        Map<String, String> m = new TreeMap<>();
        for (Row r : q("SELECT seat,status FROM seats_by_showtime WHERE showtime_id=?", showId)) m.put(r.getString("seat"), r.getString("status"));
        return m;
    }

    String buy(String email, String title, UUID showId, Instant start, String room, BigDecimal price,
               List<String> seats, String method) {
        List<String> got = new ArrayList<>();
        for (String seat : seats) {
            boolean ok = q("UPDATE seats_by_showtime SET status='SOLD', owner_email=? WHERE showtime_id=? AND seat=? IF status='FREE'",
                    email, showId, seat).wasApplied();
            if (!ok) {
                for (String g : got)
                    q("UPDATE seats_by_showtime SET status='FREE', owner_email=null WHERE showtime_id=? AND seat=? IF owner_email=?", showId, g, email);
                throw new IllegalStateException("El asiento " + seat + " ya fue vendido. Actualiza e intenta de nuevo.");
            }
            got.add(seat);
        }
        BigDecimal total = price.multiply(BigDecimal.valueOf(seats.size()));
        UUID pid = Uuids.timeBased();
        q("INSERT INTO purchases_by_user (email,purchase_id,movie_title,start_time,room,seats,total,payment_method) VALUES (?,?,?,?,?,?,?,?)",
                email, pid, title, start, room, seats, total, method);
        return "RECIBO #" + pid.toString().substring(0, 8) + "\nPelícula: " + title + "\nSala: " + room
                + "\nFunción: " + FMT.format(start) + "\nAsientos: " + seats + "\nPago: " + method + "\nTOTAL: $" + total;
    }

    List<Row> history(String email) { return q("SELECT * FROM purchases_by_user WHERE email=?", email).all(); }
}
