# The 10 cases for the AI

Ten invented payments, always the same. Each goes through the same request and the same checks as in the service. A case passes only if its text could be used.

> **Not yet run with the real AI.** So far only a stand-in has answered, in the tests. Nobody knows yet how good the real texts are, how often they fail a check, or whether the provider accepts the request as it is. **Do not switch the AI on before all 10 cases pass.**

## Run it

This sends the invented payments to OpenAI and costs money: 10 calls, or up to 20 if the provider has errors. It needs Python 3.13 and your own key, which it reads only from the environment. In `fraud-service/`, in Bash:

```bash
python3.13 -m venv .venv
.venv/bin/pip install -r requirements.txt
read -rsp 'Key: ' OPENAI_API_KEY; echo; export OPENAI_API_KEY
.venv/bin/python -m evaluation; echo "exit code $?"
unset OPENAI_API_KEY
```

It prints one line per case, with the result, the time and the tokens. The exit code is 0 only if all 10 pass. `fraud-service/README.md` explains the results. Nothing is saved, and the key is never printed.

- **`KEY_REFUSED`, `LIMIT_REACHED` or `NO_CONNECTION`** say nothing about the texts. Repair the cause and run it again.
- **`PROVIDER_ERROR` in every case** probably means that the provider does not accept the request. The least certain part is `reasoning` in `app/client/openai_model.py`.
- **The other results** mean that a text failed. Do not make a check weaker to pass. Change the instructions in `app/domain/ai_prompt.py`, raise `PROMPT_VERSION` and run all 10 again.

A script cannot judge whether a text is helpful. An AI also answers a little differently each time, so 10 of 10 is no promise. That is why the service checks every text again.
