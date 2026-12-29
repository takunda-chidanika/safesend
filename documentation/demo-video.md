# The two-minute video

What to show and say. The words are a suggestion, so change them to your own.

## Before you record

1. Run `bash infra/demo/failure.sh` once as a rehearsal. It runs only once per database.
2. Start with a fresh database. **This deletes all demo data and cannot be undone.** The commands are under "Check it" in `README.md`.
3. Leave the fraud rules at `SHADOW`.
4. Open two browser windows, one of them private, because each login needs its own. Log in as `customer1` in the first and `analyst1` in the second.
5. Open a terminal in the project folder, with a large font.
6. Never show your settings file or type a password while recording.

## The recording

| Time | Show | Say |
|---|---|---|
| 0:00 | The payments page of `customer1`, with the demo banner | "SafeSend checks every payment for fraud before the money moves. The bank and the money are invented." |
| 0:15 | Send 100.00 to account `1000000002`. It becomes "Completed" | "A normal payment is finished in seconds. Behind it are a wallet, a fraud service and a case service, which talk through Kafka." |
| 0:30 | Send 6000.00 to the same account. It says "Being checked by a person" | "A large payment waits. The money is reserved, but has not moved." |
| 0:45 | As `analyst1`, open the case, write a note and approve it. Wait until the payment is "Completed" | "An analyst decides, and must give a reason. Every action is in an audit log." |
| 1:05 | Start `bash infra/demo/failure.sh`. Cut the waiting time | "Now I stop the fraud service and keep sending money. The payments wait. When it is back, all of them finish." |
| 1:30 | The gateway and wallet steps of the same run | "I stop a gateway, and the other one answers alone. I stop the wallet, and the failed payments are sent again with the same key, so nobody pays twice." |
| 1:45 | The last lines of the script | "Every payment exists exactly once, and the total is the same to the cent." |
| 1:55 | The page of the repository | "I built this to learn how such systems stay correct when parts of them fail." |

The script takes about a minute, so cut it or play it faster. There is only one wallet, so do not say that a second one takes over.
