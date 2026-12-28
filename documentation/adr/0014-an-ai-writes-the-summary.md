# 14. An AI may write the summary, and nothing else

**Status:** accepted, 28 December 2026. The AI is switched off, and has not been tried with the real provider.

**Context:** an analyst who opens a held payment should quickly understand why it is held. An AI can write that in good sentences. But it can also be wrong, invent a number, be slow or be unavailable, and it runs at another company.

**Decision:** the fraud service can ask a model of OpenAI for the text of a summary. It is off until somebody adds a key and a second Compose file.

**What the AI may not do:** score, approve, block or change a payment, or advise a decision. Nobody can explain afterwards why a model said something, and a person must answer for the money. So the AI gets a question and returns a text, and no code reads that text to decide anything. Advice could still push the analyst, so a text with words such as "approve" or "suspicious" is not used.

**What is sent:** amount, currency, score, the rules with their explanations, and history totals. No names, IDs, account numbers or notes. The code names each field, so a new one cannot slip in, and a test compares the whole request. The library adds headers with its own version, the Python version, the operating system and the processor type. The provider also sees the internet address of the caller, and knows whose key it is.

**The provider's terms**, read in its own documentation on 28 December 2026: data that is sent through the API is not used for training by default, and logs against abuse are kept for up to 30 days. Terms can change, so whoever switches the AI on reads the current ones first.

**Text inside the data gives no orders:** the instructions and the data are sent separately, and the instructions say that the data is only data. A model can still be tricked. The checks are the real protection, because they run in our code after the answer.

**The checks rather refuse a good text than accept a wrong one.** The text must name exactly the rules that fired, contain only numbers that were sent, and be short and plain. A text that fails is never repaired, because the result would be neither the AI's text nor ours.

**A plain text always exists.** It comes from the rules, needs nobody else, and is used after every problem: refused, cut off, too slow, no credit, no network, or a failed check. So SafeSend works the same without the AI.

**Every call is recorded** in `ai_calls` before its text is used: model, prompt version, input, output, result and time. If the record cannot be saved, the text is not used. The brief planned this table in the case service. It is here because this service makes the call, and no service writes to another's database. The records are deleted after 29 days, like the summaries.

**The way out is in a separate file,** `docker-compose.ai.yml`. The fraud service reads every payment, and normally it cannot reach the internet. If the way out were in the normal file, it would be open for everybody, also with the AI off. `infra/check_platform.sh` checks both: no way out with the normal file, and with the second one only one more network and the key, both for fraud alone.

**Model and prompt are fixed in the code** and are not a setting. Another model or another sentence can change every text. As code, a change is reviewed, gets a new version and first needs the 10 cases of `fraud-service/evaluation/`.

**One call at a time, at most 20 seconds,** with the wait for the turn and one repeat. The case service waits 25 seconds for the answer. If a slow database makes it later than that, the summary is still saved, and the case service gets it when it asks again. The turn lasts until the summary is saved, so a second request for the same payment finds it and pays for no second call. Payments are scored in the same process, and go on while the call waits for the network.

**The limits:**

- The checks do not understand the text. A number that was sent can be used for the wrong thing, "no" and "many" are not checked, and advice in other words is not noticed. So the case page shows the reasons in a part of its own, and says above the text: "Written by AI. It can be wrong. You decide."
- A payment that got the plain text keeps it, even if the AI works again a minute later.
- One payment can lead to a second paid call if PostgreSQL fails after the answer and before the summary is saved, because the case service then asks again. If the record could not be saved either, there is none of the first call.
- Two copies of the fraud service can both make a call for one payment. Only one summary is saved.
- A call that is cut off by our limit can still cost money. If the service stops during a call, there is no record of it.
- Docker cannot limit the way out to one address. With the second file, an attacker inside the fraud service could send data anywhere.
- We do not know whether the model name `gpt-6.2-sol` stands for one fixed version. If not, the provider can change the model behind it without a change in our code, and the 10 cases would then have tested another one.
- We ask the provider not to store the calls. It can still keep them in its logs against abuse for up to 30 days, and our own daily job does not reach those.

**Rejected:** letting the case service call the AI, because it knows the analysts' notes. Asking while an analyst opens a case, because the page would wait. Asking again after a failed check, because it doubles the cost and the time for a text that the plain one replaces. The library's own function for structured answers, because it raises an error for a wrong text, which then cannot be recorded.
