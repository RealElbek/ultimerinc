package hotelbooking.notifications;

import java.time.LocalDate;

// Notifications' own message: exactly the five fields of the P05 event ReservationConfirmed.
// Because of this record, Notifications no longer needs Reservations' Reservation class,
// so the two modules no longer depend on each other (the gap I found in P05 is fixed).
public record Confirmation(String reservationId, String guestEmail, String roomNumber,
                           LocalDate checkIn, LocalDate checkOut) {}
