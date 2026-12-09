# Maid Booking Backend

A home-services backend: onboard maids, discover them, book them (instant, scheduled or recurring),
pay, and cancel with refunds. Spring Boot, in-memory storage, simulated UPI gateway.

The flow is **hold → pay → confirm → cancel**: a booking holds the maid's 30-minute slot rows for 15 minutes,
a successful payment turns them into BOOKED, and a cancellation refunds and frees them.

## Build and run

```bash
mvn test                                   # unit tests + one HTTP flow test
mvn clean package
java -jar target/maid-booking-1.0.0.jar    # http://localhost:8080
```

Java 17+, Maven 3.9+.

| What | Where |
|---|---|
| Swagger UI | http://localhost:8080/swagger-ui.html |
| OpenAPI JSON | http://localhost:8080/v3/api-docs |
| Logs | console, and `logs/maid-booking.log` (rolls at 10 MB, keeps 7 files) |

The script onboards two maids, searches, checks availability, books, makes a payment fail and then succeed,
cancels with a refund, runs a recurring booking paid in two parts and cancelled in two parts, books an instant
visit and checks the error body. It uses a fresh locality each run, so it can be re-run against the same server.

**JSON.** Spring Boot's own `ObjectMapper` is used (no custom bean); `application.yml` tunes it: dates as ISO
strings, unknown request fields rejected with 400, and null fields left out of responses.

**Logging.** `com.homecare.booking` logs at DEBUG: maids onboarded, bookings held, payments (success, failure,
lost slots), cancellations and refunds, and every 4xx reason. Change `logging.level` in `application.yml`.

App settings live in `src/main/resources/application.yml`:

| Key | Default | Meaning |
|---|---|---|
| `app.zone` | Asia/Kolkata | the one platform time zone |
| `app.hold-minutes` | 15 | how long an unpaid booking holds its slots |
| `app.payment-window-seconds` | 60 | extra hold while the gateway call runs |
| `app.instant-lead-minutes` | 30 | earliest start of an instant booking |
| `app.calendar-days` | 40 | how far ahead slots are generated |
| `app.slot-minutes` | 30 | size of one slot row |

## API

Base path `/api`. Prices are in paise. Every error has the body `{"error": "...", "details": ["..."]}`.

| Method | Path | Purpose | Status |
|---|---|---|---|
| POST | `/maids` | Onboard a maid; generates her slot calendar | 201, 400 |
| GET | `/maids/{id}` | One maid | 200, 404 |
| GET | `/maids/search?locality&serviceType&minRating&maxHourlyRatePaise&date&startTime&durationMinutes` | Discovery; the time group (all three or none) keeps only maids free then | 200, 400 |
| GET | `/maids/{id}/availability?date=` | Free windows and busy blocks for a day (no booking ids) | 200, 400, 404 |
| POST | `/bookings` | Book; holds the slots, takes no money. `maidId` optional (then `locality` is required and the best free maid is picked) | 201, 400, 404, 409 |
| GET | `/bookings/{id}` | Booking with each visit's status and payment status | 200, 404 |
| POST | `/bookings/{id}/pay` | One charge for all payable visits, or the listed ones | 200 (SUCCESS or FAILED), 400, 404, 409 |
| POST | `/bookings/{id}/cancel` | No ids = every visit still cancellable; a list = all of them or none | 200, 400, 404, 409, 502 |

### curl walkthrough

```bash
DAY=$(date -d tomorrow +%F)
DOW=$(date -d tomorrow +%A | tr a-z A-Z)

# 1. Onboard a maid who works tomorrow 09:00-18:00
MAID=$(curl -s -X POST localhost:8080/api/maids -H 'Content-Type: application/json' -d '{
  "name":"Asha","gender":"FEMALE","locality":"Indiranagar","services":["CLEANING","COOKING"],
  "skills":["ironing"],"hourlyRatePaise":30000,"rating":4.6,
  "availability":[{"dayOfWeek":"'$DOW'","startTime":"09:00","endTime":"18:00"}]}' | jq -r .id)

# 2. Search for a free maid tomorrow 10:00 for 2 hours
curl -s "localhost:8080/api/maids/search?locality=Indiranagar&serviceType=CLEANING&date=$DAY&startTime=10:00&durationMinutes=120"

# 3. Her day
curl -s "localhost:8080/api/maids/$MAID/availability?date=$DAY"

# 4. Book (holds the slots for 15 minutes)
BOOKING=$(curl -s -X POST localhost:8080/api/bookings -H 'Content-Type: application/json' -d '{
  "customerId":"c1","maidId":"'$MAID'","serviceType":"CLEANING","bookingType":"SCHEDULED",
  "durationMinutes":120,"startDateTime":"'$DAY'T10:00"}' | jq -r .id)

# 5. Same slot again -> 409
curl -s -X POST localhost:8080/api/bookings -H 'Content-Type: application/json' -d '{
  "customerId":"c2","maidId":"'$MAID'","serviceType":"CLEANING","bookingType":"SCHEDULED",
  "durationMinutes":60,"startDateTime":"'$DAY'T11:00"}'

# 6. Pay (add "simulate":"FAILURE" to details to see a failed payment)
curl -s -X POST localhost:8080/api/bookings/$BOOKING/pay -H 'Content-Type: application/json' \
  -d '{"method":"UPI","details":{"vpa":"asha@okbank"}}'

# 7. Cancel everything still cancellable, with refund breakdown
curl -s -X POST localhost:8080/api/bookings/$BOOKING/cancel -H 'Content-Type: application/json' -d '{}'
```

Other request shapes:

```json
{"bookingType":"INSTANT","durationMinutes":60, ...}
{"bookingType":"RECURRING","durationMinutes":60,
 "recurrence":{"daysOfWeek":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
               "startTime":"09:00","startDate":"<date>","endDate":"<date>"}}
{"bookingType":"RECURRING","durationMinutes":60,
 "recurrence":{"daysOfWeek":["SUNDAY"],"startTime":"09:00","startDate":"<date>","occurrences":4}}
{"occurrenceIds":["a","b"],"method":"UPI","details":{"vpa":"x@upi"}}       // pay two visits
{"occurrenceIds":["a","b","c"]}                                            // cancel three visits
```

## Requirement verification

| # | Requirement | How | Proving tests |
|---|---|---|---|
| R1 | Onboard with services, skills, locality, rate, weekly availability | `MaidService.onboard` validates windows and generates 40 days of 30-minute rows | `r01_onboardCreatesSlotRowsOnlyInsideWeeklyWindows`, `r01_calendarCoversFortyDaysAndSkipsPastSlots`, `r01_invalidMaidsAreRejected` |
| R2 | Discover by locality, service, rating, rate, free time | `MaidService.search` stream filters + slot-row check | `r02_eachFilterNarrowsTheResultAndResultsAreBestFirst`, `r02_partialTimeGroupIsRejected`, `r02_timeSearchExcludesABusyMaid` |
| R3 | Instant booking | next 30-minute boundary at or after now + 30 min | `r03_instantStartsAtNextBoundaryAfterTheLeadTime` |
| R4 | Scheduled booking | one visit at the chosen time | `r04_scheduledNeedsAFutureStartOnABoundaryInsideTheCalendar` |
| R5 | Recurring: every weekday 9am, every Sunday | weekly rule expanded once into visits | `r05_everyWeekdayForTwoWeeksIsTenVisits`, `r05_everySundayFourTimesIsFourSundays`, `r05_pastVisitsAreSkipped`, `r05_invalidRulesAreRejected`, `r05_recurringBeyondTheCalendarIsRejected` |
| R6 | Three types behind one abstraction | `BookingTypeHandler` + 3 implementations | `r06_bookingServicePicksTheHandlerByTypeAndRejectsAMissingOne` |
| R7 | No double-booking, incl. future visits of a series | slot rows + version compare-and-set | `r07_sixteenThreadsBookingTheSameSlot_exactlyOneWins`, `r07_overlappingButDifferentSlots_noTwoWinnersOverlap`, `r07_overlappingBookingIsRejectedButBackToBackIsAllowed`, `r07_aSeriesBlocksAnotherCustomersFutureDateUntilThatVisitIsCancelled`, `r07_aWriteBasedOnAStaleReadFails` |
| R8 | All slots held or none | sorted acquisition, release on first lost row | `r08_holdAllHoldsEveryRowAndBumpsTheVersion`, `r08_aRowLostMidwayReleasesTheRowsAlreadyTaken`, `r08_conflictListsEveryBlockedSlotAndHoldsNothing`, `r08_recurringBookingIsAllOrNothing` |
| R9 | Unpaid hold expires automatically | lazy: `isBlocking(now)` ignores a lapsed hold; no sweeper | `r09_aLapsedHoldIsFreeWithoutAnySweepAndCanBeHeldAgain`, `r09_anUnpaidSeriesStopsBlockingOnceItsHoldLapses` |
| R10 | BOOKED only after payment | charge first, then HELD → BOOKED | `r10_rowsStayHeldWhileTheGatewayRunsAndAreBookedOnlyAfterSuccess`, `r10_aFailedPaymentKeepsTheHoldAndARetrySucceeds`, `r10_aGatewayExceptionIsTreatedAsAFailedPayment` |
| R11 | Pluggable payment method | `PaymentMethod` + `UpiPaymentMethod` | `r11_badPaymentRequestsAndBadUpiDetailsAreRejected` |
| R12 | One payment for many visits, one record per visit | one charge → N `Payment` rows sharing `gatewayTxnId` | `r12_payingAllVisitsIsOneChargeAndOneRowPerVisit`, `r12_sixteenConcurrentPayersChargeOnlyOnce` |
| R13 | Each visit shows its own status and payment status | payment status derived from payment rows | `r13_eachVisitShowsItsOwnStatusAndPaymentStatus` |
| R14 | Pay per day or all at once | `PaymentPlan` + `FlexiblePaymentPlan` | `r14_payingSomeVisitsKeepsTheOthersHeldUntilTheirStart` |
| R15 | Cancel one, several or all | no ids = all eligible; list = all or nothing | `r15_noIdsCancelsEveryEligibleVisitAndSkipsStartedOnes`, `r15_cancellingTwoOfFiveByIdLeavesTheRestConfirmed`, `r15_aListWithOneBlockedVisitChangesNothing` |
| R16 | Started visits never cancelled or refunded | eligibility `now < start` | `r16_aStartedVisitIsNeverCancelled` |
| R17 | Refund is a new record with a breakdown | REFUND row per visit → its PAYMENT row; lines + total | `r17_refundRowsPointAtTheOriginalPaymentAndOneRefundIsMadePerCharge` |
| R18 | Pluggable refund policy | `RefundPolicy` + `FullRefundBeforeStartPolicy` | `r18_refundIsWhatWasPaidMinusWhatWasAlreadyRefunded` |
| R19 | Cancelled and refunded only once | CONFIRMED → CANCELLING claim | `r19_aVisitIsCancelledAndRefundedOnlyOnce`, `r19_sixteenConcurrentCancelsRefundOnce` |
| R20 | Freed slot is discoverable again | rows back to AVAILABLE | `r20_aCancelledSlotIsFreeAndTheMaidIsFoundAgain` |
| R21 | Pluggable pricing | `PricingStrategy` + `HourlyPricingStrategy` | `r21_priceIsRateTimesHours`, `r21_oddRatesRoundHalfUpToThePaisa` |
| R22 | Slot change later | design note below, no code | — |

`BookingFlowApiTest` runs the whole flow over HTTP and checks the error body shape.

## Design

```
MaidController / BookingController
        │
MaidService   BookingService ── PaymentService
        │          │  │  │            │
        │  BookingTypeHandler  PricingStrategy  RefundPolicy  PaymentPlan  PaymentMethod
        │          │
        └──── SlotService (only writer of slot rows)
                   │
   MaidRepository  SlotRepository  BookingRepository  PaymentRepository   (in memory)
```

**Model.** `Maid`; `MaidSlot` (one 30-minute row: status, `lockExpiresAt`, `version`); `Booking` (the series);
`BookingOccurrence` (one visit with its own price and status, and the state machine); `Payment`
(append-only PAYMENT or REFUND row). Money is `long` paise.

**Visit states.**

| From | To | When |
|---|---|---|
| PENDING_PAYMENT | PAYING | payment started (claim) |
| PAYING | CONFIRMED / PENDING_PAYMENT / EXPIRED | charge ok / charge failed / charge ok but slot lost |
| PENDING_PAYMENT | CANCELLED | unpaid visit cancelled |
| CONFIRMED | CANCELLING | cancel started (claim) |
| CANCELLING | CANCELLED / CONFIRMED | refund ok / refund failed |

An unpaid visit whose hold lapsed is shown as EXPIRED at read time; nothing is stored or swept.

### Two concurrency mechanisms

1. **Slot rows, between customers: version compare-and-set.** Every row change is
   `replace(expectedRow, newRow)` where the new row has `version + 1`. A write based on a stale read fails.
   Booking takes every row of every visit in start order; on the first lost row it releases what it took and
   returns 409. Nobody waits on a lock, so there is no deadlock.
2. **Visit status, within one booking: guarded transitions.** Paying moves PENDING_PAYMENT → PAYING and cancelling
   moves CONFIRMED → CANCELLING inside one atomic update of the booking. A second payer or canceller sees the
   claim and gets 409, so a visit is charged once and refunded once.

**Payment order.** Claim → extend the rows' lock by the payment window → one gateway charge → write PAYMENT rows →
rows HELD → BOOKED → visits CONFIRMED. If the charge outlived the window and another customer took a row, that
visit is refunded at once, marked EXPIRED and reported in `lostOccurrenceIds`.

**SQL mapping.** Row CAS = `UPDATE maid_slot SET ..., version = version + 1 WHERE maid_id = ? AND start = ? AND version = ?`
(0 rows = lost). Guarded transition = `UPDATE booking_occurrence SET status = 'PAYING' WHERE id = ? AND status = 'PENDING_PAYMENT'`.
Booking all rows = one transaction.

### Recurrence walkthrough

"Every weekday 9–10am for two weeks" at ₹300 a visit is stored as 1 `Booking`, 10 `BookingOccurrence`s and
20 HELD slot rows. Paying all of it is one gateway charge of ₹3,000 and 10 PAYMENT rows with the same
`gatewayTxnId`. Cancelling 3 future visits is one gateway refund of ₹900 against that charge, 3 REFUND rows
pointing at their PAYMENT rows, and 6 rows back to AVAILABLE. Search and conflict checks only read slot rows;
the rule is never evaluated again.

### R22: changing a slot later (design only)

Reschedule = `holdAll` the new rows, release the old ones, and record the price difference as an extra PAYMENT
row or a REFUND row against the original. The payment table already supports both.

## How to add…

| To add | Touch |
|---|---|
| A booking type (e.g. FORTNIGHTLY) | `Booking.BookingType` constant + one `BookingTypeHandler` |
| A payment method (e.g. CARD) | `Payment.Method` constant + one `PaymentMethod` |
| A refund policy (e.g. 100/50/0 by notice) | one `RefundPolicy` marked `@Primary` |
| A pricing rule (e.g. weekend surge) | one `PricingStrategy` marked `@Primary` |
| A payment plan (e.g. upfront only) | one `PaymentPlan` marked `@Primary` |
| A search filter (e.g. skills, gender) | one field in `SearchCriteria`, one request param, one `.filter(...)` in `MaidService.search` |
| Daily or monthly recurrence | expansion in `RecurringBookingHandler` + a field in `Recurrence` |

## Assumptions

- One time zone; all times are `LocalDateTime`. Prices in paise; the maid's rate is paise per hour.
- `customerId` is an opaque string; no auth, no customer entity. IDs are UUIDs.
- One maid per booking; no travel buffer between visits. Visits start on 30-minute boundaries and last
  30–480 minutes in steps of 30.
- Recurring: weekly days, a start time, a start date and either an end date or 1–30 visits; every visit must be
  inside the 40-day calendar; past dates are skipped.
- A failed payment returns 200 with `result: FAILED`; only bad requests and state conflicts use 4xx.

## Known limitations

- Expired unpaid visits stay stored as PENDING_PAYMENT (shown as EXPIRED); there is no cleanup job.
- The calendar is generated once at onboarding and does not roll forward.
- A crash during a gateway call leaves visits in PAYING; a real system needs gateway reconciliation.
- If the refund for a lost slot fails, the visit shows EXPIRED with payment status PAID until handled manually.
- Data lives in memory and is lost on restart.

## With more time

A database with the SQL above, a job that rolls the calendar forward and cleans up expired holds, gateway
reconciliation and a retry queue for refunds, idempotency keys on payment, maid leave, rescheduling,
and a customer's booking list.
