# 10. Set bad events aside, but never because of an outage

**Status:** accepted, 27 December 2026. The wallet, the case service and fraud do this.

**Context:** one event that a service cannot use holds up every payment behind it in its partition, about a sixth of the senders. After 7 days Kafka deletes it, and those behind it. Nothing in the audit log says that it was refused.

**Decision:** a bad event is tried again after 1, 2 and 4 seconds. If it fails a fourth time, the service records it and sets it aside in a topic of its own, and the payments behind it continue. After the cause is repaired, a person replays it.

**An outage is not a bad event:**

| What went wrong | What happens |
|---|---|
| The event itself: unreadable, unknown payment, other details, or a reused event ID | Three more tries, then set aside |
| Anything else: the database or Kafka is down, a time limit, or an unknown error | Tried again without end, never set aside |

During an outage every event fails, so setting them aside would empty the whole topic. Each service names the errors that mean "the event is wrong". An error missing from that list holds payments up, which somebody notices. The other way round, good payments would be set aside quietly.

**The order is audit, copy, offset:**

1. Save a `REFUSED` entry in the audit log, once for each position such as `transfer.scored/3/17`.
2. Copy the event to the service's own topic, and wait until Kafka confirms it (`acks=all`).
3. Only then move the offset on.

No transaction covers PostgreSQL and Kafka. In this order a stop at any point repeats work and loses nothing: if step 1 or 2 fails, the event is tried again from the start. A stop between 2 and 3 can leave a second copy, but the unique position keeps the audit entry single.

**One topic for each service**, because an event can be fine for the wallet and wrong for the case service. The copy has the same key and value bytes as the original. Headers that the original carried are not copied, because our events have none. Its own headers say where it came from, why and when, see `contracts/README.md`. They make the copy larger than the original. So these topics take 2 MB instead of Kafka's usual limit of about 1 MB, and an event of the largest size that Kafka accepts can still be set aside. Only a compressed event that unpacks to more than 2 MB cannot, and no service here compresses its events. A replayed event does not have the headers, so it fits its original topic again.

**30 days**, decided by the owner on 27 December 2026. The events hold IDs and amounts, no names. That gives time to repair the cause, more than the 7 days of the other topics.

**Who sees them, and who replays:** the case service reads all three topics in a consumer group of its own and saves each event as exact bytes for 29 days. Analysts see which service, why and when, never the content, and can have an event sent again. It is this service because it already has the analysts, their login and an audit log. A topic is not a database, so no service reads another's. The click and its audit entry are saved in one transaction, and a job sends the event afterwards. So a click is not lost while Kafka is down, and nothing is sent that is not recorded.

**Replaying:** the case service, or in an emergency `infra/kafka/dead-letters.sh`, sends the event to its original topic with the same key and value, and without the added headers. The same key leads to the same partition. An event without a key can land on any. Its Kafka timestamp is the time of the replay, so Kafka keeps it for another 7 days. Every service that reads the topic gets it, not only the one that refused it.

**Why repeats are harmless:** the `eventId` is still the same. The wallet and the case service ignore one they have handled, and fraud publishes its saved decision again. If the cause was not repaired, the event is set aside again, at a new position and with a new audit entry.

**The list of the script cannot show what was already replayed.** The case service can, but knows nothing of a replay with the script. Kafka cannot change or delete a single record, and a note kept elsewhere could be wrong. So a replayed event stays in the list until its 30 days are over. The list marks an event with the same content as an earlier one: a second copy, or one that came back. `--all` sends each of them once, so trying again does not double them.

**Bytes and not text:** Kafka's console tools turn text into bytes and change what is not valid UTF-8. The command therefore borrows the fraud service's image, whose Kafka library works on bytes. It believes no header blindly: the original topic must be one that this service reads, and what does not have exactly the agreed headers is neither printed nor sent. If one position holds different contents, at least one of them is false, so the command sends none. `infra/check_platform.sh` tests the command, also in CI.

**The limits:**

- **Nobody is alarmed** when an event is set aside. Analysts see how many are open, but only while they are logged in. If the case service is down, only the audit logs and the script show them.
- **The payment stays as it is**, with its money reserved, until the cause is repaired. Then the event is replayed, or the wallet asks fraud again by itself, at most a day later (ADR 0015). That also works after the 30 days, when only the audit entry is left. It also brings back a lost decision of an analyst. Until the repair, the wrong event can come back each day and is set aside again.
- **Different contents at one position are refused only by the script.** The case service lists each as a line of its own, and an analyst can have either one sent, also the false one. The list does not mark them. Two lines of one service with the same position are the sign, so look for the cause first.
- **A faulty new version** could set many good events aside within minutes. `replay` with `--all` brings them back after the repair.
- **Fraud's history has a gap:** later payments of the same sender are scored without the one that was set aside.
- **Order is lost for a replayed event.** It arrives after newer ones of the same sender.
- **A position is unique only while Kafka keeps its offsets.** If Kafka's volume is lost but the databases are kept, offsets start again at 0. A new bad event at an old position is then set aside without an audit entry of its own, because that position already has one. So reset both together, as `docker compose down -v` does.
- **A replay with the script is not in any audit log.** The usual way is now the case service, which records the analyst. The script stays for emergencies, when that service is down. It belongs to no service, so nothing records who ran it. The owner accepted this exception to rule 17 in `CLAUDE.md` for the demo on 27 December 2026.

**Rejected:** skipping a bad event after a log line, which nobody may read. One topic for all services, where a replay could not tell who refused what. Setting events aside after a number of failures of any kind, because every outage would look like bad events.
