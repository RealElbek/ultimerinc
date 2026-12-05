package hotelbooking.reservations.internal;

import hotelbooking.reservations.DateRange;
import hotelbooking.reservations.Guest;
import hotelbooking.reservations.Reservation;
import hotelbooking.reservations.ReservationStatus;
import hotelbooking.reservations.OverlapRejectedException;
import hotelbooking.reservations.ReservationStore;
import hotelbooking.rooms.Room;
import jakarta.persistence.Entity;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.Session;

// One row of the reservations table in db/init.sql (Spring Boot maps guestName to guest_name).
@Entity
@Table(name = "reservations")
class ReservationRow {
    @Id String id;
    String guestName;
    String guestEmail;
    String room;
    LocalDate checkIn;
    LocalDate checkOut;
    String status;
}

// Keeps reservations in PostgreSQL. Main creates one per request (a unit of work): it remembers
// the reservations it hands out, and saveChanges writes their changes.
//
// P11: the request's transaction is now shared with PostgresIdempotencyStore, and after a refused
// booking that store still has to release the key - so a refused INSERT may no longer abort the
// transaction. save now runs its INSERT inside a savepoint, in plain JDBC (see insert), and runs
// it once more when PostgreSQL cancels it to break a deadlock.
public class PostgresReservationStore implements ReservationStore {
    private final EntityManager db;
    private final List<Room> rooms;
    private final Map<ReservationRow, Reservation> loaded = new LinkedHashMap<>();

    public PostgresReservationStore(EntityManager db, List<Room> rooms) {
        this.db = db;
        this.rooms = rooms;
    }

    @Override
    public int count() {
        return db.createQuery("SELECT count(r) FROM ReservationRow r", Long.class).getSingleResult().intValue();
    }

    @Override
    public boolean hasOverlap(Room room, DateRange stay) {
        return countConfirmed(room, stay) > 0;
    }

    // The name of the exclusion constraint in db/init.sql, and PostgreSQL's SQLSTATE for "a row
    // conflicted with an exclusion constraint". The store recognises exactly this one violation.
    private static final String NO_OVERLAP_CONSTRAINT = "reservations_no_overlap";
    private static final String EXCLUSION_VIOLATION = "23P01";

    // P11: PostgreSQL's SQLSTATE for "deadlock detected": it cancelled this statement to break a cycle.
    private static final String DEADLOCK_DETECTED = "40P01";

    // nextval never hands the same number to two callers, and it does not wait for, or roll back
    // with, the transaction that asked for it. That is exactly what an id needs, and it is what
    // stops two requests in this language both being given R101.
    @Override
    public String nextReservationId() {
        Number next = (Number) db.createNativeQuery("SELECT nextval('reservation_ids')").getSingleResult();
        return "R" + next.longValue();
    }

    @Override
    public void save(Reservation reservation) {
        ReservationRow row = new ReservationRow();
        row.id = reservation.id();
        row.guestName = reservation.guest().name();
        row.guestEmail = reservation.guest().email();
        row.room = reservation.room().number();
        row.checkIn = reservation.stay().checkIn();
        row.checkOut = reservation.stay().checkOut();
        row.status = statusName(reservation.status());
        SQLException refusal = insert(row);
        if (refusal != null && isDeadlock(refusal)) {
            // P11: two bookings of the same room for the same nights, INSERTing at the same moment,
            // can deadlock inside the exclusion constraint: each waits to see whether the other's
            // row commits, and PostgreSQL cancels one of them. The transaction is back at the
            // savepoint, before this INSERT, so running it once more is safe: this time it waits
            // for the other booking to finish, then is refused (409) or goes through (201).
            refusal = insert(row);
        }
        if (refusal == null) {
            return;
        }
        if (isOverlapRefusal(refusal)) {
            throw new OverlapRejectedException(
                    reservation.room().number() + " already has a confirmed reservation for these nights.");
        }
        throw new PersistenceException("The reservation INSERT deadlocked twice.", refusal);
    }

    // Runs the INSERT now, so the constraint answers here, not at the end of the request. Returns
    // null when the row was written, or the refusal the savepoint has already undone: the
    // exclusion constraint's (23P01) or a deadlock's (40P01). Anything else is thrown.
    //
    // P11: plain JDBC on the transaction's connection, not db.persist, and the refusal is returned
    // rather than thrown, for the reason PostgresIdempotencyStore gives: a statement failure that
    // Hibernate sees marks the whole transaction rollback-only, so an INSERT that went through on
    // its second attempt - a 201 - could never commit. Tried against PostgreSQL 18: either way
    // that 201 became a 500. The row keeps its id from the first attempt: nextval is never rolled back.
    private SQLException insert(ReservationRow row) {
        return db.unwrap(Session.class).doReturningWork(connection -> {
            // A savepoint, so a refused INSERT rolls back only this statement. Without it
            // PostgreSQL would abort the request's whole transaction and refuse every further
            // statement in it with SQLSTATE 25P02 - including the release of the idempotency key.
            Savepoint savepoint = connection.setSavepoint("save_reservation");
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO reservations (id, guest_name, guest_email, room, check_in, check_out, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?)""")) {
                insert.setString(1, row.id);
                insert.setString(2, row.guestName);
                insert.setString(3, row.guestEmail);
                insert.setString(4, row.room);
                insert.setObject(5, row.checkIn);
                insert.setObject(6, row.checkOut);
                insert.setString(7, row.status);
                insert.executeUpdate();
            } catch (SQLException failure) {
                if (!isOverlapRefusal(failure) && !isDeadlock(failure)) {
                    throw failure; // a duplicate id, or anything else: a real fault, not a double booking
                }
                connection.rollback(savepoint); // undo the refused INSERT, and only it
                return failure;
            }
            connection.releaseSavepoint(savepoint);
            return null;
        });
    }

    // Reads the whole cause chain, so the driver's error is found whether or not something wrapped it.
    private static boolean isOverlapRefusal(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql
                    && EXCLUSION_VIOLATION.equals(sql.getSQLState())
                    && String.valueOf(sql.getMessage()).contains(NO_OVERLAP_CONSTRAINT)) {
                return true;
            }
        }
        return false;
    }

    // PostgreSQL cancelled the INSERT to break a deadlock.
    private static boolean isDeadlock(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && DEADLOCK_DETECTED.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    // Returns null when no reservation has that id.
    @Override
    public Reservation find(String id) {
        ReservationRow row = db.find(ReservationRow.class, id);
        if (row == null) return null;
        Room room = rooms.stream().filter(candidate -> candidate.number().equals(row.room)).findFirst().orElseThrow();
        Reservation reservation = new Reservation(row.id, new Guest(row.guestName, row.guestEmail), room, new DateRange(row.checkIn, row.checkOut));
        if (row.status.equals("Cancelled")) reservation.cancel();
        loaded.put(row, reservation);
        return reservation;
    }

    // Confirmed reservations of this room that share at least one night with the stay.
    @Override
    public int countConfirmed(Room room, DateRange stay) {
        return db.createQuery("""
                SELECT count(r) FROM ReservationRow r WHERE r.room = :room AND r.status = 'Confirmed'
                AND r.checkIn < :checkOut AND :checkIn < r.checkOut""", Long.class)
            .setParameter("room", room.number())
            .setParameter("checkIn", stay.checkIn())
            .setParameter("checkOut", stay.checkOut())
            .getSingleResult().intValue();
    }

    // The end of the request: copy each loaded reservation's status to its row; JPA writes what changed.
    public void saveChanges() {
        loaded.forEach((row, reservation) -> row.status = statusName(reservation.status()));
        db.flush();
    }

    // The status as the reservations table writes it: Confirmed or Cancelled.
    private static String statusName(ReservationStatus status) {
        return status == ReservationStatus.CONFIRMED ? "Confirmed" : "Cancelled";
    }
}
